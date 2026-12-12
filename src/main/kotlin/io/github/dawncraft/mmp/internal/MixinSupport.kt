package io.github.dawncraft.mmp.internal

import com.google.gson.JsonParser
import io.github.dawncraft.mmp.PlatformId
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.file.FileCollection
import org.gradle.api.logging.Logging
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import java.io.File

internal object MixinSupport {

    private val TOML_MIXIN_CONFIG_REGEX =
        Regex("""\[\[mixins\]\]\s*(?:[^\[]*?)\bconfig\s*=\s*["']([^"']+)["']""", RegexOption.DOT_MATCHES_ALL)

    private const val FALLBACK_FORGE_MIXIN = "org.spongepowered:mixin:0.8.7"
    private const val FALLBACK_MIXIN_EXTRAS = "io.github.llamalad7:mixinextras-common:0.5.0"

    private val SYSTEM_GROUPS = setOf(
        SyntheticRepo.GROUP,
        "org.jetbrains.kotlin",
        "org.slf4j",
        "net.minecraftforge",
        "net.neoforged",
        "net.minecraft",
    )

    private val SYSTEM_FABRIC_MODULES = setOf(
        "fabric-loader",
        "fabric-language-kotlin",
    )

    /**
     * Exposes src/modMain/java to every enabled Mod target's JavaCompile task (and Kotlin/IDE symbol lookup)
     * and attaches synthetic Mixin + MixinExtras contracts to modMain so IDE analysis resolves @Mixin/@Accessor.
     */
    fun wireSharedModJava(project: Project, kotlin: KotlinMultiplatformExtension, model: BuildModel) {
        if (!model.anyMod) return
        val modJavaDir = project.file("src/modMain/java")

        kotlin.sourceSets.findByName("modMain")?.let { modMain ->
            modMain.kotlin.srcDir(modJavaDir)
            modMain.dependencies {
                compileOnly(SyntheticRepo.coordinate(SyntheticRepo.MIXIN, model.mcVersion))
                compileOnly(SyntheticRepo.coordinate(SyntheticRepo.MIXIN_EXTRAS, model.mcVersion))
            }
        }
        var refreshedContractsOnce = false
        project.configurations.findByName("modMainCompileOnly")?.withDependencies {
            val force = model.refreshMeta && !refreshedContractsOnce
            if (force) refreshedContractsOnce = true
            materializeMixinContracts(project, model, force)
        }
        if (System.getProperty("idea.sync.active") == "true") {
            val force = model.refreshMeta && !refreshedContractsOnce
            if (force) refreshedContractsOnce = true
            materializeMixinContracts(project, model, force)
        }

        for (platform in model.enabledPlatforms.filter { it.isMod }) {
            val javaTaskName = "compile" + platform.sourceSetName.replaceFirstChar { it.uppercase() } + "Java"
            project.tasks.matching { it.name == javaTaskName }
                .withType(JavaCompile::class.java)
                .configureEach {
                    source(modJavaDir)
                }
        }
    }

    private fun materializeMixinContracts(project: Project, model: BuildModel, force: Boolean = false) {
        val repo = model.caches.syntheticRepoDir
        val mc = model.mcVersion
        val needMixin = force || !SyntheticRepo.isInstalled(repo, SyntheticRepo.MIXIN, mc)
        val needExtras = force || !SyntheticRepo.isInstalled(repo, SyntheticRepo.MIXIN_EXTRAS, mc)
        if (!needMixin && !needExtras) return

        val platformLibs: List<String> = when {
            model.isEnabled(PlatformId.FABRIC) -> {
                val url = "https://meta.fabricmc.net/v2/versions/loader/$mc/${requireNotNull(model.fabricLoaderVersion)}/profile/json"
                runCatching { FabricProfileMeta.parseLibraries(FileDownloads.fetchTextCached(url, model.caches.metaDir, model.refreshMeta)) }
                    .getOrDefault(emptyList())
            }
            model.isEnabled(PlatformId.NEOFORGE) -> {
                val neoVer = requireNotNull(model.neoforgeVersion)
                val url = "https://maven.neoforged.net/releases/net/neoforged/neoforge/$neoVer/neoforge-$neoVer-moddev-config.json"
                runCatching { FmlConfigMeta.parseModdevLibraries(FileDownloads.fetchTextCached(url, model.caches.metaDir, model.refreshMeta)) }
                    .getOrDefault(emptyList())
            }
            else -> emptyList()
        }

        if (needMixin) {
            val coord = platformLibs.firstOrNull { ":sponge-mixin:" in it || it.startsWith("org.spongepowered:mixin:") }
                ?.substringBefore('@')
                ?: FALLBACK_FORGE_MIXIN
            runCatching { project.detachedSingleJar("$coord@jar").singleFile }
                .onSuccess { SyntheticRepo.install(repo, SyntheticRepo.MIXIN, mc, it, force = force) }
                .onFailure { project.logger.warn("MMP: Could not materialize synthetic Mixin contract ($coord): ${it.message}") }
        }

        if (needExtras) {
            val coord = platformLibs.firstOrNull { ":mixinextras-" in it }
                ?.substringBefore('@')
                ?: FALLBACK_MIXIN_EXTRAS
            runCatching { project.detachedSingleJar("$coord@jar").singleFile }
                .onSuccess { SyntheticRepo.install(repo, SyntheticRepo.MIXIN_EXTRAS, mc, it, force = force) }
                .onFailure { project.logger.warn("MMP: Could not materialize synthetic MixinExtras contract ($coord): ${it.message}") }
        }
    }

    /**
     * Injects Forge MixinConfigs into MANIFEST.MF of both forgeDevModJar and forgeJar, and validates
     * every declared Mixin config file exists in processed resources for Forge, NeoForge, and Fabric.
     */
    fun wireMixinManifestsAndChecks(project: Project, model: BuildModel) {
        if (model.isEnabled(PlatformId.FORGE)) {
            if (model.forgeMixinConfigs.isNotEmpty()) {
                val configsAttr = model.forgeMixinConfigs.joinToString(",")
                project.tasks.matching { it.name == "forgeDevModJar" || it.name == "forgeJar" }
                    .withType(Jar::class.java)
                    .configureEach {
                        manifest { attributes(mapOf("MixinConfigs" to configsAttr)) }
                    }
            }
            val dslConfigs = model.forgeMixinConfigs
            onProcessResources(project, "forgeProcessResources", inputs = dslConfigs) { dest ->
                verifyMixinConfigs(dest, "Forge (minecraft { forge { mixinConfigs } })", dslConfigs)
                val toml = File(dest, "META-INF/mods.toml")
                if (toml.isFile) {
                    val tomlConfigs = TOML_MIXIN_CONFIG_REGEX.findAll(stripTomlComments(toml.readText())).map { it.groupValues[1] }.toList()
                    verifyMixinConfigs(dest, "Forge (META-INF/mods.toml)", tomlConfigs)
                }
            }
        }

        if (model.isEnabled(PlatformId.FABRIC)) {
            onProcessResources(project, "fabricProcessResources") { dest ->
                val fmj = File(dest, "fabric.mod.json")
                if (!fmj.isFile) return@onProcessResources
                val mixins = JsonParser.parseString(fmj.readText()).asJsonObject.getAsJsonArray("mixins") ?: return@onProcessResources
                val configs = mixins.mapNotNull { el ->
                    when {
                        el.isJsonPrimitive -> el.asString
                        el.isJsonObject -> el.asJsonObject.get("config")?.asString
                        else -> null
                    }
                }
                verifyMixinConfigs(dest, "Fabric (fabric.mod.json)", configs)
            }
        }

        if (model.isEnabled(PlatformId.NEOFORGE)) {
            onProcessResources(project, "neoforgeProcessResources") { dest ->
                val toml = File(dest, "META-INF/neoforge.mods.toml")
                if (!toml.isFile) return@onProcessResources
                val configs = TOML_MIXIN_CONFIG_REGEX.findAll(stripTomlComments(toml.readText())).map { it.groupValues[1] }.toList()
                verifyMixinConfigs(dest, "NeoForge (META-INF/neoforge.mods.toml)", configs)
            }
        }
    }

    private fun onProcessResources(project: Project, taskName: String, inputs: List<String>? = null, action: (File) -> Unit) {
        project.tasks.matching { it.name == taskName }
            .withType(Copy::class.java)
            .configureEach {
                if (inputs != null) this.inputs.property("mixinConfigs", inputs)
                doLast { action(destinationDir) }
            }
    }

    private fun verifyMixinConfigs(destDir: File, sourceLabel: String, configs: Iterable<String>) {
        for (cfg in configs) {
            val file = File(destDir, cfg)
            if (!file.isFile) {
                throw GradleException("Mixin config '$cfg' declared in $sourceLabel was not found in processed resources (${file.absolutePath})")
            }
        }
    }

    /**
     * Attaches Sponge Mixin jar as -javaagent on Mod dev runs when minecraft { mods { mixinHotSwap = true } }.
     */
    fun attachHotSwapAgent(task: JavaExec, enabled: Boolean, classpath: FileCollection) {
        if (!enabled) return
        task.jvmArgumentProviders.add(HotSwapAgentProvider(task.name, classpath))
    }

    private class HotSwapAgentProvider(
        private val taskName: String,
        private val classpath: FileCollection,
    ) : CommandLineArgumentProvider {
        override fun asArguments(): Iterable<String> {
            val agentJar = findMixinAgentJar(classpath.files)
            if (agentJar != null) return listOf("-javaagent:${agentJar.absolutePath}")
            Logging.getLogger(MixinSupport::class.java)
                .warn("MMP: mixinHotSwap is enabled on '$taskName', but no Sponge Mixin jar was found on its classpath")
            return emptyList()
        }
    }

    internal fun findMixinAgentJar(files: Collection<File>): File? =
        files.firstOrNull { f ->
            f.isFile && f.extension == "jar" &&
                (f.name.startsWith("sponge-mixin-") || (f.name.startsWith("mixin-") && !f.name.startsWith("mixinextras")))
        }

    /**
     * Collects user-declared Mod dependency jars (excluding platform/system artifacts) for upstream
     * transitive AT/AW discovery without introducing circular references to transformed game jars.
     */
    fun resolveUserModDependencyJars(project: Project, platform: PlatformId): List<File> {
        val bucketNames = buildList {
            for (scope in listOf("modMain", "${platform.targetName}Main")) {
                add("${scope}Implementation")
                add("${scope}Api")
                add("${scope}CompileOnly")
            }
            add("modInclude")
            if (platform == PlatformId.FABRIC) add("fabricInclude")
            if (platform.isFml) add("${platform.targetName}JarJar")
        }
        val userDeps = bucketNames
            .mapNotNull { project.configurations.findByName(it) }
            .flatMap { it.dependencies }
            .filter { dep ->
                if (dep is ProjectDependency) return@filter false
                val g = dep.group.orEmpty()
                val n = dep.name
                g !in SYSTEM_GROUPS && !(g == "net.fabricmc" && n in SYSTEM_FABRIC_MODULES)
            }
        if (userDeps.isEmpty()) return emptyList()

        val detached: Configuration = project.configurations.detachedConfiguration(*userDeps.toTypedArray()).apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = true
            applyJvmRuntimeAttributes(project.objects)
            SYSTEM_GROUPS.forEach { exclude(mapOf("group" to it)) }
        }
        return runCatching { detached.files.filter { it.isFile && it.extension == "jar" }.sortedBy { it.name } }
            .onFailure { project.logger.warn("MMP: Failed to scan upstream mod dependencies for ${platform.targetName}: ${it.message}") }
            .getOrElse { emptyList() }
    }
}
