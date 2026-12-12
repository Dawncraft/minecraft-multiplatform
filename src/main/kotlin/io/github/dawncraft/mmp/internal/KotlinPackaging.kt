package io.github.dawncraft.mmp.internal

import io.github.dawncraft.mmp.KotlinRuntimeStrategy
import io.github.dawncraft.mmp.PlatformId
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.util.PatternSet
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject

internal interface ArchiveOpsHolder {
    @get:Inject
    val archives: ArchiveOperations
}

internal object ResourceTokens {

    private val TOKEN_REGEX = Regex("""\\(\$\{\w+\}|@\w+@)|\$\{(\w+)\}|@(\w+)@""")
    private val TEXT_PATTERNS = listOf(
        "**/*.json", "**/*.toml", "**/*.yml", "**/*.yaml", "**/*.properties",
        "**/*.mcmeta", "**/*.txt", "**/*.cfg", "**/*.lang",
    )

    fun expand(line: String, tokens: Map<String, String>): String =
        TOKEN_REGEX.replace(line) { match ->
            val escaped = match.groupValues[1]
            if (escaped.isNotEmpty()) return@replace escaped
            val key = match.groupValues[2].ifEmpty { match.groupValues[3] }.uppercase()
            tokens[key] ?: throw GradleException(
                "Unknown resource token '${match.value}' — known tokens: ${tokens.keys.joinToString(", ")} " +
                    "(escape literal placeholders as '\\${match.value}')"
            )
        }

    fun wireProcessResources(project: Project, model: BuildModel) {
        val tokens = buildMap {
            put("VERSION", project.version.toString())
            put("MC_VERSION", model.mcVersion)
            put("KOTLIN_VERSION", Toolchain.KOTLIN)
            model.flkVersion?.let { put("FLK_VERSION", it) }
            model.modId?.let { put("MOD_ID", it) }
            model.extraResourceTokens.forEach { (k, v) -> put(k.uppercase(), v) }
        }
        val excludes = model.resourceTokenExcludes
        val patternSpec = PatternSet().include(TEXT_PATTERNS).apply {
            if (excludes.isNotEmpty()) exclude(excludes)
        }.asSpec
        for (platform in model.enabledPlatforms) {
            project.tasks.matching { it.name == "${platform.targetName}ProcessResources" }
                .withType(Copy::class.java)
                .configureEach {
                    // Leaf platform source sets are added before parent source sets; EXCLUDE lets child resources override parents.
                    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
                    inputs.properties(tokens)
                    if (excludes.isNotEmpty()) inputs.property("tokenExcludes", excludes)
                    doFirst { destinationDir.deleteRecursively() }
                    eachFile {
                        if (patternSpec.isSatisfiedBy(this)) {
                            filter { expand(it, tokens) }
                        }
                    }
                }
        }
    }
}

internal object JarRelocator {

    private val MR_PREFIX_REGEX = Regex("^(META-INF/versions/\\d+/)(.+)$")

    fun relocateJar(
        jarFile: File,
        relocations: Map<String, String>,
        extraServiceJars: Collection<File> = emptyList(),
    ) {
        if (!jarFile.isFile) return

        val internalPrefixes = relocations.entries
            .map { (from, to) -> normalizeSlashPrefix(from) to normalizeSlashPrefix(to) }
            .sortedByDescending { it.first.length }
        val dotPrefixes = relocations.entries
            .map { (from, to) -> normalizeDotPrefix(from) to normalizeDotPrefix(to) }
            .sortedByDescending { it.first.length }

        val extraServices = LinkedHashMap<String, LinkedHashSet<String>>()
        for (extra in extraServiceJars) {
            if (extra.isFile && extra.extension == "jar") {
                ZipFile(extra).use { collectServices(it, dotPrefixes, extraServices) }
            }
        }
        if (relocations.isEmpty() && extraServices.isEmpty()) return

        val remapper = object : Remapper(Opcodes.ASM9) {
            override fun map(internalName: String): String {
                for ((from, to) in internalPrefixes) {
                    if (internalName.startsWith(from)) {
                        return to + internalName.substring(from.length)
                    }
                }
                return internalName
            }

            override fun mapValue(value: Any?): Any? {
                if (value is String) {
                    for ((from, to) in dotPrefixes) {
                        if (value.startsWith(from)) {
                            return to + value.substring(from.length)
                        }
                    }
                    for ((from, to) in internalPrefixes) {
                        if (value.startsWith(from)) {
                            return to + value.substring(from.length)
                        }
                    }
                }
                return super.mapValue(value)
            }
        }

        atomicWrite(jarFile) { tmp ->
            val seen = HashSet<String>()
            val mergedServices = LinkedHashMap<String, LinkedHashSet<String>>()
            ZipFile(jarFile).use { zf ->
                collectServices(zf, dotPrefixes, mergedServices)
                extraServices.forEach { (svc, providers) -> mergedServices.getOrPut(svc, ::LinkedHashSet).addAll(providers) }

                ZipOutputStream(tmp.outputStream().buffered()).use { zos ->
                    for (entry in zf.entries().asSequence()) {
                        if (entry.isDirectory || entry.name.startsWith("META-INF/services/")) continue
                        if (relocations.isNotEmpty() && entry.name.endsWith(".class")) {
                            val bytes = zf.getInputStream(entry).readBytes()
                            val cr = ClassReader(bytes)
                            val cw = ClassWriter(0)
                            cr.accept(KotlinAwareClassRemapper(cw, remapper, internalPrefixes), 0)
                            val rawName = entry.name.removeSuffix(".class")
                            val mrMatch = MR_PREFIX_REGEX.matchEntire(rawName)
                            val newPath = if (mrMatch != null) {
                                mrMatch.groupValues[1] + remapper.map(mrMatch.groupValues[2]) + ".class"
                            } else {
                                remapper.map(rawName) + ".class"
                            }
                            if (seen.add(newPath)) {
                                zos.putNextEntry(ZipEntry(newPath).apply { time = entry.time })
                                zos.write(cw.toByteArray())
                                zos.closeEntry()
                            }
                        } else if (seen.add(entry.name)) {
                            zos.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                            zf.getInputStream(entry).use { it.transferTo(zos) }
                            zos.closeEntry()
                        }
                    }
                    for ((serviceName, providers) in mergedServices) {
                        if (providers.isEmpty()) continue
                        val path = "META-INF/services/$serviceName"
                        if (seen.add(path)) {
                            zos.putNextEntry(ZipEntry(path))
                            zos.write((providers.joinToString("\n") + "\n").toByteArray())
                            zos.closeEntry()
                        }
                    }
                }
            }
        }
    }

    private fun collectServices(
        zf: ZipFile,
        dotPrefixes: List<Pair<String, String>>,
        into: MutableMap<String, LinkedHashSet<String>>,
    ) {
        for (entry in zf.entries().asSequence()) {
            if (entry.isDirectory || !entry.name.startsWith("META-INF/services/")) continue
            val rawService = entry.name.removePrefix("META-INF/services/").trim()
            if (rawService.isEmpty() || '/' in rawService) continue
            val mappedService = remapDotName(rawService, dotPrefixes)
            val providers = into.getOrPut(mappedService, ::LinkedHashSet)
            zf.getInputStream(entry).bufferedReader().useLines { lines ->
                for (line in lines) {
                    val provider = line.substringBefore('#').trim()
                    if (provider.isNotEmpty()) providers += remapDotName(provider, dotPrefixes)
                }
            }
        }
    }

    private class KotlinAwareClassRemapper(
        cv: ClassVisitor,
        remapper: Remapper,
        private val internalPrefixes: List<Pair<String, String>>,
    ) : ClassRemapper(Opcodes.ASM9, cv, remapper) {
        override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? {
            if (descriptor == "Lkotlin/Metadata;") {
                val av = cv.visitAnnotation(descriptor, visible) ?: return null
                return object : AnnotationVisitor(Opcodes.ASM9, av) {
                    override fun visitArray(name: String?): AnnotationVisitor? {
                        val arrayAv = super.visitArray(name) ?: return null
                        if (name != "d2") return arrayAv // Preserve binary protobuf d1 untouched
                        return object : AnnotationVisitor(Opcodes.ASM9, arrayAv) {
                            override fun visit(itemName: String?, value: Any?) {
                                val mapped = if (value is String) remapMetadataD2(value, remapper, internalPrefixes) else value
                                super.visit(itemName, mapped)
                            }
                        }
                    }
                }
            }
            return super.visitAnnotation(descriptor, visible)
        }
    }

    private fun remapMetadataD2(
        raw: String,
        remapper: Remapper,
        internalPrefixes: List<Pair<String, String>>,
    ): String {
        val direct = remapper.mapValue(raw) as String
        if (direct != raw || internalPrefixes.none { (from, _) -> "L$from" in raw }) return direct
        return when (raw.firstOrNull()) {
            'L', '[' -> runCatching { remapper.mapSignature(raw, true) }.getOrDefault(raw)
            '(', '<' -> runCatching { remapper.mapSignature(raw, false) }.getOrDefault(raw)
            else -> raw
        }
    }

    private fun normalizeSlashPrefix(pkg: String): String =
        pkg.trim().replace('.', '/').trimEnd('/') + "/"

    private fun normalizeDotPrefix(pkg: String): String =
        pkg.trim().replace('/', '.').trimEnd('.') + "."

    private fun remapDotName(name: String, dotPrefixes: List<Pair<String, String>>): String {
        for ((from, to) in dotPrefixes) {
            if (name.startsWith(from)) return to + name.substring(from.length)
        }
        return name
    }
}

internal object KotlinPackaging {

    private val PROVIDED_PLUGIN_MODULES = listOf(
        "io.papermc.paper" to "paper-api",
        "org.spigotmc" to "spigot-api",
        "org.bukkit" to "bukkit",
        "org.spongepowered" to "spongeapi",
        "com.velocitypowered" to "velocity-api",
        "net.md-5" to "bungeecord-api",
    )

    fun precreateConfigurations(project: Project) {
        val names = listOf(
            "modInclude",
            "fabricInclude",
            "forgeJarJar",
            "neoforgeJarJar",
            "pluginShade",
            "proxyShade",
            "paperShade",
            "spigotShade",
            "spongeShade",
            "velocityShade",
            "bungeecordShade",
        )
        for (name in names) {
            project.configurations.maybeCreate(name).apply {
                isCanBeConsumed = false
                isCanBeResolved = false
            }
        }
    }

    fun wireAll(project: Project, model: BuildModel) {
        val modInclude = project.configurations.getByName("modInclude")
        val pluginShade = project.configurations.getByName("pluginShade")
        val proxyShade = project.configurations.getByName("proxyShade")

        if (model.anyMod) {
            project.configurations.findByName("modMainCompileOnly")?.extendsFrom(modInclude)
        }
        if (model.anyPlugin) {
            project.configurations.findByName("pluginMainCompileOnly")?.extendsFrom(pluginShade)
        }
        if (model.anyProxy) {
            project.configurations.findByName("proxyMainCompileOnly")?.extendsFrom(proxyShade)
        }

        for (platform in model.enabledPlatforms) {
            val strategy = model.runtimeStrategy(platform)
            when (platform) {
                PlatformId.FABRIC -> {
                    val fabricInclude = project.configurations.getByName("fabricInclude")
                    project.configurations.findByName("fabricMainCompileOnly")?.extendsFrom(fabricInclude)
                    project.configurations.findByName("fabricMainRuntimeOnly")?.extendsFrom(modInclude, fabricInclude)
                    val resolvedInclude = resolvableSubset(project, "mmpFabricIncludeClasspath", modInclude, fabricInclude)
                    wireFabricJarInJar(
                        project = project,
                        flkVersion = if (strategy == KotlinRuntimeStrategy.ADAPTER) model.flkVersion else null,
                        extraIncludes = resolvedInclude,
                    )
                    if (strategy == KotlinRuntimeStrategy.BUNDLE) {
                        wireShadeAndBundle(project, platform.targetName, bundleStdlib = true, shadeConfig = null, relocations = emptyMap())
                    }
                }
                PlatformId.FORGE, PlatformId.NEOFORGE -> {
                    val jarJarCfg = project.configurations.getByName("${platform.targetName}JarJar")
                    project.configurations.findByName("${platform.targetName}MainCompileOnly")?.extendsFrom(jarJarCfg)
                    project.configurations.findByName("${platform.targetName}MainRuntimeOnly")?.extendsFrom(modInclude, jarJarCfg)
                    val resolvedJarJar = resolvableSubset(
                        project,
                        "mmp${platform.targetName.replaceFirstChar { it.uppercase() }}JarJarClasspath",
                        modInclude,
                        jarJarCfg,
                    )
                    wireFmlJarJar(
                        project = project,
                        targetName = platform.targetName,
                        includeStdlib = strategy == KotlinRuntimeStrategy.JARJAR,
                        extraJarJars = resolvedJarJar,
                    )
                    if (strategy == KotlinRuntimeStrategy.BUNDLE) {
                        wireShadeAndBundle(project, platform.targetName, bundleStdlib = true, shadeConfig = null, relocations = emptyMap())
                    }
                }
                PlatformId.PAPER, PlatformId.SPIGOT, PlatformId.SPONGE,
                PlatformId.VELOCITY, PlatformId.BUNGEECORD -> {
                    val platformShade = project.configurations.getByName("${platform.targetName}Shade")
                    project.configurations.findByName("${platform.targetName}MainCompileOnly")?.extendsFrom(platformShade)
                    val bundleStdlib = strategy == KotlinRuntimeStrategy.BUNDLE
                    val buckets = when {
                        platform.isPlugin -> arrayOf(pluginShade, platformShade)
                        platform.isProxy -> arrayOf(proxyShade, platformShade)
                        else -> arrayOf(platformShade)
                    }
                    val resolvedShade = resolvableSubset(
                        project = project,
                        name = "mmp${platform.targetName.replaceFirstChar { it.uppercase() }}ShadeClasspath",
                        transitive = true,
                        excludeKotlinStdlib = !bundleStdlib,
                        buckets = buckets,
                    )
                    wireShadeAndBundle(
                        project = project,
                        targetName = platform.targetName,
                        bundleStdlib = bundleStdlib,
                        shadeConfig = resolvedShade,
                        relocations = model.relocationsFor(platform),
                    )
                }
            }
        }
    }

    private fun resolvableSubset(
        project: Project,
        name: String,
        vararg buckets: Configuration,
        transitive: Boolean = false,
        excludeKotlinStdlib: Boolean = false,
    ): Configuration =
        project.configurations.maybeCreate(name).apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = transitive
            applyJvmRuntimeAttributes(project.objects)
            if (transitive) {
                exclude(mapOf("group" to SyntheticRepo.GROUP))
                PROVIDED_PLUGIN_MODULES.forEach { (g, m) -> exclude(mapOf("group" to g, "module" to m)) }
                if (excludeKotlinStdlib) exclude(mapOf("group" to "org.jetbrains.kotlin"))
            }
            buckets.forEach { extendsFrom(it) }
        }

    private fun wireFabricJarInJar(
        project: Project,
        flkVersion: String?,
        extraIncludes: Configuration,
    ) {
        val flk = flkVersion?.let { project.detachedSingleJar("net.fabricmc:fabric-language-kotlin:$it") }
        val allJars = project.files(listOfNotNull(flk, extraIncludes))

        project.tasks.matching { it.name == "fabricProcessResources" }
            .withType(Copy::class.java)
            .configureEach {
                inputs.files(allJars)
                doLast {
                    val paths = allJars.files
                        .filter { it.isFile && it.extension == "jar" }
                        .sortedBy { it.name }
                        .map { "META-INF/jars/${it.name}" }
                    if (paths.isNotEmpty()) {
                        ResourceAugmenter.ensureFabricJars(File(destinationDir, "fabric.mod.json"), paths)
                    }
                }
            }

        project.tasks.matching { it.name == "fabricJar" }
            .withType(Jar::class.java)
            .configureEach {
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
                into("META-INF/jars") { from(allJars) }
            }
    }

    private fun wireFmlJarJar(
        project: Project,
        targetName: String,
        includeStdlib: Boolean,
        extraJarJars: Configuration,
    ) {
        val stdlib = if (includeStdlib) project.detachedSingleJar("org.jetbrains.kotlin:kotlin-stdlib:${Toolchain.KOTLIN}") else null
        val metadataOutDir = project.layout.buildDirectory.dir("mmp/jarjar/$targetName")
        val artifactsProvider = extraJarJars.incoming.artifacts.resolvedArtifacts

        val genMetaTask = project.tasks.register("mmp${targetName.replaceFirstChar { it.uppercase() }}JarJarMetadata") {
            group = "mmp"
            inputs.files(extraJarJars)
            inputs.property("includeStdlib", includeStdlib)
            outputs.dir(metadataOutDir)
            doLast {
                val entries = mutableListOf<Map<String, Any>>()
                if (includeStdlib) {
                    entries += jarJarEntry(
                        group = "org.jetbrains.kotlin",
                        artifact = "kotlin-stdlib",
                        version = Toolchain.KOTLIN,
                        fileName = "kotlin-stdlib-${Toolchain.KOTLIN}.jar",
                    )
                }
                for (art in artifactsProvider.get().sortedBy { it.file.name }) {
                    val id = art.id.componentIdentifier
                    if (id is ModuleComponentIdentifier) {
                        entries += jarJarEntry(
                            group = id.group,
                            artifact = id.module,
                            version = id.version,
                            fileName = art.file.name,
                        )
                    } else {
                        entries += jarJarEntry(
                            group = "mmp.local",
                            artifact = art.file.nameWithoutExtension,
                            version = "1.0.0",
                            fileName = art.file.name,
                        )
                    }
                }
                val root = metadataOutDir.get().asFile
                root.deleteRecursively()
                root.mkdirs()
                if (entries.isNotEmpty()) {
                    File(root, "META-INF/jarjar/metadata.json").apply {
                        parentFile.mkdirs()
                        writeText(GSON.toJson(mapOf("jars" to entries)))
                    }
                }
            }
        }

        project.tasks.matching { it.name == "${targetName}Jar" }
            .withType(Jar::class.java)
            .configureEach {
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
                from(genMetaTask) { includeEmptyDirs = false }
                into("META-INF/jarjar") {
                    if (stdlib != null) from(stdlib)
                    from(extraJarJars)
                }
            }
    }

    private fun jarJarEntry(group: String, artifact: String, version: String, fileName: String): Map<String, Any> =
        mapOf(
            "identifier" to mapOf("group" to group, "artifact" to artifact),
            "version" to mapOf("range" to "[$version,)", "artifactVersion" to version),
            "path" to "META-INF/jarjar/$fileName",
            "isObfuscated" to false,
        )

    private val BUNDLE_EXCLUDES = listOf(
        "META-INF/MANIFEST.MF", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA",
        "module-info.class", "META-INF/versions/*/module-info.class",
        "META-INF/services/**",
    )

    private fun wireShadeAndBundle(
        project: Project,
        targetName: String,
        bundleStdlib: Boolean,
        shadeConfig: Configuration?,
        relocations: Map<String, String>,
    ) {
        val archives = project.objects.newInstance(ArchiveOpsHolder::class.java).archives
        val stdlib = if (bundleStdlib) project.detachedSingleJar("org.jetbrains.kotlin:kotlin-stdlib:${Toolchain.KOTLIN}") else null
        val serviceSourceJars = project.files(listOfNotNull(stdlib, shadeConfig))
        project.tasks.matching { it.name == "${targetName}Jar" }
            .withType(Jar::class.java)
            .configureEach {
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
                if (stdlib != null || shadeConfig != null) {
                    manifest { attributes(mapOf("Multi-Release" to "true")) }
                }
                if (stdlib != null) {
                    from(stdlib.elements.map { files -> files.map { archives.zipTree(it) } }) {
                        exclude(BUNDLE_EXCLUDES)
                    }
                }
                if (shadeConfig != null) {
                    from(shadeConfig.elements.map { files -> files.map { archives.zipTree(it) } }) {
                        exclude(BUNDLE_EXCLUDES)
                    }
                }
                if (stdlib != null || shadeConfig != null || relocations.isNotEmpty()) {
                    if (relocations.isNotEmpty()) inputs.properties(relocations.mapKeys { "reloc.${it.key}" })
                    doLast {
                        JarRelocator.relocateJar(archiveFile.get().asFile, relocations, serviceSourceJars.files)
                    }
                }
            }
    }
}
