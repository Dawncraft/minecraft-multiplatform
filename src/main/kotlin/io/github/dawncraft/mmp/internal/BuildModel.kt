package io.github.dawncraft.mmp.internal

import io.github.dawncraft.mmp.KotlinRuntimeStrategy
import io.github.dawncraft.mmp.MinecraftExtension
import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.PlatformRunsConfig
import io.github.dawncraft.mmp.RelocatableConfig
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File

internal object Toolchain {
    const val KOTLIN = "2.4.20"
    const val SLF4J = "2.0.16"
    const val NFRT = "2.0.31"
    const val MAVENIZER = "0.5.21"
    const val SLIME_LAUNCHER = "0.2.3"
}

internal object GameVersions {
    fun neoforge(mcVersion: String, build: String): String = "$mcVersion.$build"
    fun paperApi(mcVersion: String, build: String): String = "$mcVersion.build.$build"
    fun spigotApi(mcVersion: String, build: String): String = "$mcVersion-$build"
    fun spongeVanilla(mcVersion: String, build: String): String = "$mcVersion-$build"

    fun paperBuildNumber(paperPinOrCoord: String): String {
        val tail = paperPinOrCoord.substringAfter(".build.", paperPinOrCoord)
        return Regex("^(\\d+)").find(tail)?.groupValues?.get(1)
            ?: throw GradleException("Cannot extract numeric Paper build from '$paperPinOrCoord'")
    }
}

internal object VersionChecks {
    private val MOD_ID_REGEX = Regex("^[a-z][a-z0-9_]{1,63}$")
    private val FLK_KOTLIN_REGEX = Regex("\\+kotlin\\.([0-9]+(?:\\.[0-9]+)*)")

    fun requireNoObfuscationEra(version: String) {
        val parts = version.split('.')
        val major = parts.getOrNull(0)?.toIntOrNull()
        val minor = parts.getOrNull(1)?.substringBefore('-')?.toIntOrNull()
        if (major == null || minor == null) {
            throw GradleException("Cannot parse Minecraft version '$version' (expected e.g. '26.1' or '26.3')")
        }
        if (major < 26 || (major == 26 && minor < 1)) {
            throw GradleException("MMP supports Minecraft 26.1+ only (the no-obfuscation era); got '$version'")
        }
    }

    fun validateModId(id: String) {
        if (!MOD_ID_REGEX.matches(id)) {
            throw GradleException(
                "Invalid modId '$id' — lowercase letters, digits, and underscores only; must start with a letter"
            )
        }
    }

    fun flkBundledKotlin(flkVersion: String): String? =
        FLK_KOTLIN_REGEX.find(flkVersion)?.groupValues?.get(1)
}

internal fun requirePinned(value: String?, setting: String, example: String): String =
    value?.takeIf { it.isNotBlank() } ?: throw GradleException(
        "MMP locks every version explicitly — set $setting (e.g. $example)"
    )

internal class MmpCacheLayout(gradleUserHomeDir: File) {
    val rootDir: File = File(gradleUserHomeDir, "caches/mmp")
    val metaDir: File = File(rootDir, "meta")
    val gameDir: File = File(rootDir, "game")
    val syntheticRepoDir: File = File(gameDir, "mmp-synthetic-repo")

    fun assetsDir(indexId: String): File = File(rootDir, "assets/$indexId")
}

internal class BuildModel private constructor(
    project: Project,
    ext: MinecraftExtension,
    val mcVersion: String,
    val modId: String?,
    val jvmTarget: JvmTarget,
    val refreshMeta: Boolean,
    val enabledPlatforms: Set<PlatformId>,
    val caches: MmpCacheLayout,
) {
    val projectMmpBuildDir: File = project.layout.buildDirectory.dir("mmp").get().asFile
    val jvmReleaseInt: Int = jvmTarget.target.toInt()
    val autoRepositories: Boolean = ext.autoRepositories.get()
    val extraResourceTokens: Map<String, String> = ext.resourceTokens.get()
    val resourceTokenExcludes: List<String> = ext.resourceTokenExcludes.get()
    val runDirBase: String = ext.runs.dir.get()
    val runEula: Boolean = ext.runs.eula.get()
    val runJvmArgs: List<String> = ext.runs.jvmArgs.get()

    private val runtimeStrategies: Map<PlatformId, KotlinRuntimeStrategy> =
        PlatformId.entries.associateWith { ext.configFor(it).kotlinRuntime.get() }
    @Transient
    private val runsByPlatform: Map<PlatformId, PlatformRunsConfig> =
        PlatformId.entries.associateWith { ext.configFor(it).runs }

    fun isEnabled(platform: PlatformId): Boolean = platform in enabledPlatforms
    fun runtimeStrategy(platform: PlatformId): KotlinRuntimeStrategy = runtimeStrategies.getValue(platform)
    fun runsFor(platform: PlatformId): PlatformRunsConfig = runsByPlatform.getValue(platform)

    val anyGame: Boolean = enabledPlatforms.any { it.isGame }
    val anyMod: Boolean = enabledPlatforms.any { it.isMod }
    val anyPlugin: Boolean = enabledPlatforms.any { it.isPlugin }
    val anyClient: Boolean = enabledPlatforms.any { it.hasClient }
    val anyBukkit: Boolean = enabledPlatforms.any { it.isBukkit }
    val anyProxy: Boolean = enabledPlatforms.any { it.isProxy }

    // Mod shared & per-platform bytecode transformation inputs
    val sharedModAccessFile: File? = ext.mods.resolvedAccessFile()?.also { requireExistingFile(it, "minecraft { mods { accessWidener / classTweaker } }") }
    val sharedModSpec: ClassTweakerSpec = if (sharedModAccessFile != null) AccessWidenerParser.parse(sharedModAccessFile) else ClassTweakerSpec.EMPTY
    val mixinHotSwap: Boolean = ext.mods.mixinHotSwap.get()

    val fabricAccessFile: File? = ext.fabric.resolvedAccessFile()?.also { requireExistingFile(it, "minecraft { fabric { accessWidener / classTweaker } }") }
    val forgeAccessTransformers: List<File> = ext.forge.accessTransformers.files.sortedBy { it.absolutePath }
        .onEach { requireExistingFile(it, "minecraft { forge { accessTransformers } }") }
    val forgeMixinConfigs: List<String> = ext.forge.mixinConfigs.get()
    val neoforgeAccessTransformers: List<File> = ext.neoforge.accessTransformers.files.sortedBy { it.absolutePath }
        .onEach { requireExistingFile(it, "minecraft { neoforge { accessTransformers } }") }
    val neoforgeInterfaceInjectionData: List<File> = ext.neoforge.interfaceInjectionData.files.sortedBy { it.absolutePath }
        .onEach { requireExistingFile(it, "minecraft { neoforge { interfaceInjectionData } }") }

    val pluginRelocations: Map<String, String> = ext.plugins.relocations.get()
    val proxyRelocations: Map<String, String> = ext.proxies.relocations.get()
    private val relocationsByPlatform: Map<PlatformId, Map<String, String>> = PlatformId.entries.associateWith { platform ->
        val cfg = ext.configFor(platform)
        val platformMap = if (cfg is RelocatableConfig) cfg.relocations.get() else emptyMap()
        when {
            platform.isPlugin -> pluginRelocations + platformMap
            platform.isProxy -> proxyRelocations + platformMap
            else -> platformMap
        }
    }
    fun relocationsFor(platform: PlatformId): Map<String, String> = relocationsByPlatform.getValue(platform)

    private fun pinIfEnabled(ext: MinecraftExtension, platform: PlatformId, example: String): String? =
        if (isEnabled(platform)) {
            requirePinned(ext.configFor(platform).version.orNull, "minecraft { ${platform.targetName} { version } }", example)
        } else null

    val fabricLoaderVersion: String? = pinIfEnabled(ext, PlatformId.FABRIC, "\"0.20.1\"")
    val flkVersion: String? = if (isEnabled(PlatformId.FABRIC) &&
        runtimeStrategy(PlatformId.FABRIC) == KotlinRuntimeStrategy.ADAPTER
    ) {
        requirePinned(ext.fabric.adapterVersion.orNull, "minecraft { fabric { adapterVersion } }", "\"1.14.1+kotlin.${Toolchain.KOTLIN}\"")
            .also { pinned ->
                val bundled = VersionChecks.flkBundledKotlin(pinned)
                if (bundled != null && bundled != Toolchain.KOTLIN) {
                    throw GradleException("FLK '$pinned' bundles Kotlin $bundled, expected ${Toolchain.KOTLIN}")
                }
            }
    } else null

    val forgeBuild: String? = pinIfEnabled(ext, PlatformId.FORGE, "\"67.0.4\"")
    val neoforgeVersion: String? = pinIfEnabled(ext, PlatformId.NEOFORGE, "\"0.24-beta\"")?.let { GameVersions.neoforge(mcVersion, it) }

    // Layer-2 isolated caches for shared mod stub & Forge AT overlay
    val sharedModHash: String? = if (anyMod && !sharedModSpec.isEmpty) {
        JarBytecodeTransformer.computeHash(mcVersion, listOfNotNull(sharedModAccessFile))
    } else null

    val projectSyntheticRepoDir: File? = if (sharedModHash != null) {
        File(projectMmpBuildDir, "transformed/synthetic-repo")
    } else null

    val modStubVersion: String = if (sharedModHash != null) "$mcVersion-$sharedModHash" else mcVersion

    init {
        for (platform in enabledPlatforms) {
            val strategy = runtimeStrategy(platform)
            val invalid = when (strategy) {
                KotlinRuntimeStrategy.JARJAR -> !platform.isFml
                KotlinRuntimeStrategy.ADAPTER -> !platform.isMod
                KotlinRuntimeStrategy.LIBRARIES -> !platform.isBukkit && platform != PlatformId.BUNGEECORD
                KotlinRuntimeStrategy.BUNDLE, KotlinRuntimeStrategy.NONE -> false
            }
            if (invalid) {
                throw GradleException(
                    "KotlinRuntimeStrategy.$strategy is not supported on platform '${platform.targetName}'"
                )
            }
        }
        if (isEnabled(PlatformId.FORGE) && sharedModSpec.injectedInterfaces.isNotEmpty()) {
            val targets = sharedModSpec.injectedInterfaces.keys.joinToString(", ")
            throw GradleException(
                "Shared classTweaker declares 'inject-interface' ($targets), which Forge does not support at compile time. " +
                    "Move interface injection to fabric { classTweaker } and neoforge { interfaceInjectionData }."
            )
        }
    }

    private val paperPin: String? = pinIfEnabled(ext, PlatformId.PAPER, "\"64-alpha\"")
    val paperApiVersion: String? = paperPin?.let { GameVersions.paperApi(mcVersion, it) }
    val paperBuildNumber: String? = paperPin?.let(GameVersions::paperBuildNumber)
    val spigotApiVersion: String? = pinIfEnabled(ext, PlatformId.SPIGOT, "\"R0.1-SNAPSHOT\"")?.let { GameVersions.spigotApi(mcVersion, it) }

    val bukkitContractCoordinate: String? = when {
        spigotApiVersion != null -> "org.spigotmc:spigot-api:$spigotApiVersion"
        paperApiVersion != null -> "io.papermc.paper:paper-api:$paperApiVersion"
        else -> null
    }

    val spongeApiVersion: String? = pinIfEnabled(ext, PlatformId.SPONGE, "\"22.0.0-SNAPSHOT\"")
    val spongeVanillaVersion: String? = if (isEnabled(PlatformId.SPONGE)) {
        GameVersions.spongeVanilla(
            mcVersion,
            requirePinned(ext.sponge.vanillaBuild.orNull, "minecraft { sponge { vanillaBuild } }", "\"22.0.0-RC2952\""),
        )
    } else null

    val velocityApiVersion: String? = pinIfEnabled(ext, PlatformId.VELOCITY, "\"4.3.1\"")
    val bungeecordApiVersion: String? = pinIfEnabled(ext, PlatformId.BUNGEECORD, "\"1.21-R0.4\"")

    private fun requireExistingFile(file: File, setting: String) {
        if (!file.isFile) {
            throw GradleException("File configured in $setting does not exist: ${file.absolutePath}")
        }
    }

    companion object {
        fun resolve(project: Project, ext: MinecraftExtension): BuildModel {
            val mc = ext.minecraftVersion.orNull?.takeIf { it.isNotBlank() }
                ?: throw GradleException("minecraft { minecraftVersion } is required")
            VersionChecks.requireNoObfuscationEra(mc)

            val enabled = PlatformId.entries.filterTo(LinkedHashSet()) { ext.configFor(it).isEnabled() }
            val modId = ext.modId.orNull?.takeIf { it.isNotBlank() }?.also(VersionChecks::validateModId)
            if (enabled.any { it.isFml } && modId == null) {
                throw GradleException("minecraft { modId } is required when forge or neoforge is enabled")
            }

            return BuildModel(
                project = project,
                ext = ext,
                mcVersion = mc,
                modId = modId,
                jvmTarget = JvmTarget.fromTarget(ext.jvmTarget.get()),
                refreshMeta = project.hasProperty("mmp.refreshMeta"),
                enabledPlatforms = enabled,
                caches = MmpCacheLayout(project.gradle.gradleUserHomeDir),
            )
        }
    }
}
