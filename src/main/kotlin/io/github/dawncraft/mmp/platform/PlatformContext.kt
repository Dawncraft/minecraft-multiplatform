package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.RunSpec
import io.github.dawncraft.mmp.internal.BuildModel
import io.github.dawncraft.mmp.internal.FmlConfigMeta
import io.github.dawncraft.mmp.internal.VanillaArtifacts
import io.github.dawncraft.mmp.internal.detachedSingleJar
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

internal class PlatformContext(
    val project: Project,
    val kotlin: KotlinMultiplatformExtension,
    val model: BuildModel,
    val targets: Map<PlatformId, KotlinJvmTarget>,
    val vanilla: VanillaArtifacts?,
) {
    val registeredRunTasks: MutableList<String> = mutableListOf()

    val javaLauncher: Provider<JavaLauncher> =
        project.extensions.getByType(JavaToolchainService::class.java).launcherFor {
            languageVersion.set(JavaLanguageVersion.of(model.jvmReleaseInt))
        }

    fun target(id: PlatformId): KotlinJvmTarget =
        targets[id] ?: error("Target ${id.targetName} is not enabled")

    fun requireVanilla(): VanillaArtifacts =
        vanilla ?: error("Vanilla artifacts not initialized")

    fun modOutputs(target: KotlinJvmTarget): FileCollection =
        target.compilations.getByName("main").output.allOutputs

    fun singleJar(notation: String): Configuration = project.detachedSingleJar(notation)

    fun runDir(subdir: String, spec: RunSpec? = null): File =
        spec?.workingDir?.orNull?.let(project::file) ?: project.projectDir.resolve("${model.runDirBase}/$subdir")

    fun recordRunTask(taskName: String) {
        if (taskName !in registeredRunTasks) registeredRunTasks += taskName
    }

    fun applyRunOverrides(task: JavaExec, spec: RunSpec?, includeProgramArgs: Boolean = true) {
        task.jvmArgs(model.runJvmArgs)
        if (spec == null) return
        val extraJvm = spec.jvmArgs.get()
        if (extraJvm.isNotEmpty()) task.jvmArgs(extraJvm)
        spec.systemProperties.get().forEach { (k, v) -> task.systemProperty(k, v) }
        spec.environment.get().forEach { (k, v) -> task.environment(k, v) }
        if (includeProgramArgs) {
            val extraArgs = spec.programArgs.get()
            if (extraArgs.isNotEmpty()) {
                task.argumentProviders.add(CommandLineArgumentProvider { extraArgs })
            }
        }
    }

    fun resourceRootsFor(target: KotlinJvmTarget): List<File> =
        target.compilations.getByName("main").allKotlinSourceSets.flatMap { it.resources.srcDirs }

    fun registerPluginServerRun(
        platform: PlatformId,
        jarDirectoryName: String,
        extraDependsOn: List<Any> = emptyList(),
        beforeLaunch: (File) -> Unit = {},
        configureExec: JavaExec.(File) -> Unit,
    ) {
        val runs = model.runsFor(platform)
        if (!runs.isEnabled("server", defaultEnabled = true)) return
        val spec = runs.specOrNull("server")
        val name = platform.targetName
        val taskName = "${name}RunServer"
        val jarTaskName = "${name}Jar"
        recordRunTask(taskName)
        val dir = runDir("$name-server", spec)
        val writeEula = effectiveEula(defaultWriteEula = true, spec)
        val launcher = javaLauncher
        val devPlugins = spec?.devPlugins
        val builtJarFile = project.tasks.named(jarTaskName, Jar::class.java).flatMap { it.archiveFile }
        project.tasks.register(taskName, JavaExec::class.java) {
            group = "mmp"
            dependsOn(extraDependsOn, jarTaskName)
            javaLauncher.set(launcher)
            workingDir(dir)
            doFirst {
                prepareRunDir(dir, writeEula = writeEula)
                beforeLaunch(dir)
                val dropDir = dir.resolve(jarDirectoryName).apply { mkdirs() }
                copyDevPluginFiles(devPlugins, dropDir)
                Files.copy(
                    builtJarFile.get().asFile.toPath(),
                    dropDir.resolve("mmp-$name-plugin.jar").toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            configureExec(dir)
            applyRunOverrides(this, spec)
        }
    }

    fun effectiveEula(defaultWriteEula: Boolean, spec: RunSpec?): Boolean =
        spec?.eula?.orNull ?: (defaultWriteEula && model.runEula)

    companion object {
        private val NATIVE_EXTENSIONS = setOf("dll", "so", "dylib", "jnilib")

        fun prepareRunDir(dir: File, writeEula: Boolean = true) {
            dir.mkdirs()
            if (writeEula) {
                dir.resolve("eula.txt").writeText("eula=true\n")
            }
        }

        fun copyDevPluginFiles(devPlugins: FileCollection?, destDir: File) {
            val files = devPlugins?.files?.filter { it.isFile }.orEmpty()
            if (files.isEmpty()) return
            destDir.mkdirs()
            files.forEach { file ->
                Files.copy(file.toPath(), destDir.resolve(file.name).toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }

        fun applyTemplateEnv(task: JavaExec, env: Map<String, String>, vars: Map<String, String>, userEnvKeys: Set<String>) {
            for ((k, v) in env) {
                if (k !in userEnvKeys) task.environment(k, FmlConfigMeta.substitute(v, vars))
            }
        }

        fun stageResourceFile(roots: List<File>, sourceFile: File, destDir: File, externalDestPath: String): String {
            val normalizedSource = sourceFile.toPath().normalize()
            val rel = roots.firstNotNullOfOrNull { root ->
                val normalizedRoot = root.toPath().normalize()
                if (normalizedSource.startsWith(normalizedRoot)) {
                    sourceFile.relativeTo(root).invariantSeparatorsPath
                } else null
            }
            val destPath = rel ?: externalDestPath
            val targetFile = File(destDir, destPath)
            if (rel == null || !targetFile.isFile) {
                targetFile.parentFile.mkdirs()
                Files.copy(sourceFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return destPath
        }

        fun runJavaTool(javaBin: String, workingDir: File, args: List<String>, failureLabel: String) {
            val proc = ProcessBuilder(listOf(javaBin) + args)
                .directory(workingDir)
                .redirectErrorStream(true)
                .start()
            val log = proc.inputStream.bufferedReader().readText()
            val exit = proc.waitFor()
            if (exit != 0) error("$failureLabel failed (exit $exit):\n${log.takeLast(3000)}")
        }

        fun extractNatives(runtimeLibs: FileCollection, nativesDir: File) {
            val marker = File(nativesDir, ".complete")
            if (marker.isFile) return
            val nativeJars = runtimeLibs.files.filter { it.isFile && it.name.contains("natives") }
            if (nativeJars.isEmpty()) return
            nativesDir.mkdirs()
            for (jar in nativeJars) {
                ZipFile(jar).use { zf ->
                    for (entry in zf.entries().asSequence()) {
                        if (entry.isDirectory || entry.name.startsWith("META-INF/")) continue
                        val fileName = entry.name.substringAfterLast('/')
                        val ext = fileName.substringAfterLast('.', "").lowercase()
                        if (ext !in NATIVE_EXTENSIONS) continue
                        zf.getInputStream(entry).use {
                            Files.copy(it, File(nativesDir, fileName).toPath(), StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                }
            }
            marker.writeText("ok\n")
        }
    }
}
