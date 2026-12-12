package io.github.dawncraft.mmp.internal

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.Configuration
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.TaskProvider
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal inline fun atomicWrite(target: File, block: (File) -> Unit) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.part")
    try {
        block(tmp)
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}

internal fun Project.detachedSingleJar(notation: String): Configuration =
    configurations.detachedConfiguration(dependencies.create(notation)).apply { isTransitive = false }

internal fun Configuration.applyJvmRuntimeAttributes(objects: ObjectFactory) {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, LibraryElements.JAR))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM))
        attribute(KotlinPlatformType.attribute, KotlinPlatformType.jvm)
    }
}

internal object SideJarDiff {

    internal fun isSignatureFile(name: String): Boolean =
        name.startsWith("META-INF/") &&
            (name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA"))

    fun entries(zip: File, prefix: String = ""): Set<String> =
        ZipFile(zip).use { zf ->
            zf.entries().asSequence().filter { !it.isDirectory && it.name.startsWith(prefix) }.map { it.name }.toSet()
        }

    fun exclusiveEntries(ownJar: File, otherJar: File): Set<String> =
        entries(ownJar) - entries(otherJar)

    fun filterJar(input: File, output: File, excludePrefix: String): Int {
        var removed = 0
        transformJars(listOf(input), output) { name ->
            (!name.startsWith(excludePrefix)).also { keep -> if (!keep) removed++ }
        }
        return removed
    }

    fun extractPrefixJar(input: File, output: File, includePrefix: String): Int =
        transformJars(listOf(input), output) { it.startsWith(includePrefix) }

    fun mergeJoinedJar(clientJar: File, serverClassesJar: File, output: File) {
        transformJars(listOf(clientJar, serverClassesJar), output) { true }
    }

    fun buildGameSurfaceJar(clientJar: File, serverClassesJar: File, output: File) {
        val serverSet = entries(serverClassesJar)
        transformJars(listOf(clientJar), output) { name ->
            name in serverSet && !name.startsWith("net/minecraft/client/")
        }
    }

    fun writeDistManifestJar(gameJar: File, clientJar: File, serverJar: File, output: File) {
        val clientOnly = exclusiveEntries(clientJar, serverJar)
        val serverOnly = exclusiveEntries(serverJar, clientJar)
        val manifest = ZipFile(gameJar).use { zf ->
            zf.getEntry("META-INF/MANIFEST.MF")?.let { zf.getInputStream(it).use(::Manifest) } ?: Manifest()
        }
        manifest.mainAttributes.putValue("Minecraft-Dists", "client server")
        manifest.entries.clear()
        clientOnly.forEach { manifest.entries.getOrPut(it, ::Attributes).putValue("Minecraft-Dist", "client") }
        serverOnly.forEach { manifest.entries.getOrPut(it, ::Attributes).putValue("Minecraft-Dist", "server") }
        transformJars(listOf(gameJar), output, manifest) { true }
    }

    fun extractBundlerServerJar(bundlerJar: File, output: File) {
        ZipFile(bundlerJar).use { zip ->
            val listEntry = zip.getEntry("META-INF/versions.list")
                ?: error("META-INF/versions.list missing from ${bundlerJar.name}")
            val innerPath = zip.getInputStream(listEntry).bufferedReader().useLines { lines ->
                lines.firstOrNull { it.isNotBlank() }?.trim()?.split(Regex("\\s+"))?.last()?.removePrefix("*")
            } ?: error("Cannot parse META-INF/versions.list in ${bundlerJar.name}")
            val inner = zip.getEntry("META-INF/versions/$innerPath")
                ?: error("META-INF/versions/$innerPath missing from ${bundlerJar.name}")
            output.parentFile.mkdirs()
            zip.getInputStream(inner).use { Files.copy(it, output.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        }
    }

    fun extractBundlerLibraries(bundlerJar: File, libsDir: File) {
        libsDir.mkdirs()
        ZipFile(bundlerJar).use { zip ->
            for (entry in zip.entries().asSequence()) {
                if (entry.isDirectory || !entry.name.startsWith("META-INF/libraries/") || !entry.name.endsWith(".jar")) continue
                val dest = File(libsDir, entry.name.substringAfterLast('/'))
                if (!dest.isFile) {
                    zip.getInputStream(entry).use { Files.copy(it, dest.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                }
            }
        }
    }

    private fun transformJars(
        sources: List<File>,
        output: File,
        manifest: Manifest? = null,
        accept: (String) -> Boolean,
    ): Int {
        var written = 0
        atomicWrite(output) { tmp ->
            val seen = HashSet<String>()
            ZipOutputStream(tmp.outputStream().buffered()).use { zos ->
                if (manifest != null) {
                    zos.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
                    manifest.write(zos)
                    zos.closeEntry()
                    seen += "META-INF/MANIFEST.MF"
                }
                for (src in sources) {
                    ZipFile(src).use { archive ->
                        for (entry in archive.entries().asSequence()) {
                            if (entry.isDirectory || isSignatureFile(entry.name)) continue
                            if (!accept(entry.name) || !seen.add(entry.name)) continue
                            zos.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                            archive.getInputStream(entry).use { it.transferTo(zos) }
                            zos.closeEntry()
                            written++
                        }
                    }
                }
            }
        }
        return written
    }
}

internal object SyntheticRepo {
    const val GROUP = "mmp.synthetic"
    const val GAME = "minecraft-game"
    const val MOD = "minecraft-mod"
    const val SERVER = "minecraft-server"
    const val CRAFTBUKKIT = "craftbukkit-contract"
    const val MIXIN = "mixin-contract"
    const val MIXIN_EXTRAS = "mixinextras-contract"

    fun coordinate(artifactId: String, mcVersion: String): String = "$GROUP:$artifactId:$mcVersion"

    fun isInstalled(repoDir: File, artifactId: String, mcVersion: String): Boolean {
        val dir = repoDir.resolve("${GROUP.replace('.', '/')}/$artifactId/$mcVersion")
        return dir.resolve("$artifactId-$mcVersion.jar").isFile &&
            dir.resolve("$artifactId-$mcVersion.pom").isFile
    }

    fun install(repoDir: File, artifactId: String, mcVersion: String, sourceJar: File, force: Boolean = false) {
        val dir = repoDir.resolve("${GROUP.replace('.', '/')}/$artifactId/$mcVersion").apply { mkdirs() }
        val targetJar = dir.resolve("$artifactId-$mcVersion.jar")
        if (force || !targetJar.isFile || targetJar.length() != sourceJar.length()) {
            Files.copy(sourceJar.toPath(), targetJar.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        val pom = dir.resolve("$artifactId-$mcVersion.pom")
        if (!pom.isFile) {
            pom.writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>$GROUP</groupId>
                  <artifactId>$artifactId</artifactId>
                  <version>$mcVersion</version>
                  <packaging>jar</packaging>
                </project>
                """.trimIndent() + "\n"
            )
        }
    }
}

// Collapses long launch classpaths to stay under Windows ~32k CreateProcess limit.
// Prefer configureArgFile for JVM 9+ launches so launchers scanning java.class.path directly (Fabric Knot, ForgeBootstrap)
// still observe real JAR/directory paths rather than a single wrapper jar.
internal object RuntimeClasspaths {

    private val ARGFILE_CHARSET: Charset by lazy {
        runCatching { Charset.forName(System.getProperty("native.encoding")) }
            .getOrElse { Charset.defaultCharset() }
    }

    data class PreparedArgFile(
        val writeTask: TaskProvider<Task>,
        val jvmArgProvider: CommandLineArgumentProvider,
    ) {
        fun attachTo(task: JavaExec) {
            task.dependsOn(writeTask)
            task.jvmArgumentProviders.add(jvmArgProvider)
        }
    }

    fun prepareArgFile(project: Project, name: String, files: FileCollection): PreparedArgFile {
        val argFile = project.layout.buildDirectory.file("mmp/classpath/$name.args")
        val writeTask: TaskProvider<Task> = project.tasks.register(
            "mmp${name.replaceFirstChar { it.uppercase() }}ClasspathArgFile"
        ) {
            group = "mmp"
            inputs.files(files)
            outputs.file(argFile)
            doLast {
                val content = argFileContentFor(files.files)
                atomicWrite(argFile.get().asFile) { tmp ->
                    tmp.writeText(content, ARGFILE_CHARSET)
                }
            }
        }
        return PreparedArgFile(writeTask, ArgFileJvmProvider(argFile))
    }

    private class ArgFileJvmProvider(
        private val argFile: Provider<RegularFile>,
    ) : CommandLineArgumentProvider {
        override fun asArguments(): Iterable<String> = listOf("@${argFile.get().asFile.absolutePath}")
    }

    fun argFileContentFor(entries: Iterable<File>): String {
        val joined = entries.joinToString(File.pathSeparator) { it.absolutePath }
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return "-cp \"$joined\"\n"
    }

    fun wrap(project: Project, name: String, files: FileCollection): FileCollection {
        val wrapper = project.layout.buildDirectory.file("mmp/classpath/$name.jar")
        val task: TaskProvider<Task> = project.tasks.register(
            "mmp${name.replaceFirstChar { it.uppercase() }}ClasspathWrapper"
        ) {
            group = "mmp"
            inputs.files(files)
            outputs.file(wrapper)
            doLast {
                atomicWrite(wrapper.get().asFile) { tmp ->
                    JarOutputStream(tmp.outputStream().buffered(), manifestFor(files.files.toList())).use { it.finish() }
                }
            }
        }
        return project.files(wrapper).builtBy(task)
    }

    fun manifestFor(entries: List<File>): Manifest = Manifest().apply {
        mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        mainAttributes[Attributes.Name.CLASS_PATH] = entries.joinToString(" ") { it.toURI().toString() }
    }
}
