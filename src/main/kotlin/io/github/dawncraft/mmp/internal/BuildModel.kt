package io.github.dawncraft.mmp.internal

import io.github.dawncraft.mmp.KotlinRuntimeStrategy
import io.github.dawncraft.mmp.MinecraftExtension
import io.github.dawncraft.mmp.PlatformId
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
        if (parts.size < 2 || parts.take(2).any { it.toIntOrNull() == null }) {
            throw GradleException("Cannot parse Minecraft version '$version' (expected e.g. '26.1' or '26.3')")
        }
        val major = parts[0].toInt()
        val minor = parts[1].toInt()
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
    private val ext: MinecraftExtension,
    val mcVersion: String,
    val modId: String?,
    val jvmTarget: JvmTarget,
    val refreshMeta: Boolean,
    val enabledPlatforms: Set<PlatformId>,
    val caches: MmpCacheLayout,
) {
    val jvmReleaseInt: Int = jvmTarget.target.toInt()
    val autoRepositories: Boolean = ext.autoRepositories.get()
    val runDirBase: String = ext.runs.dir.get()
    val runEula: Boolean = ext.runs.eula.get()
    val runJvmArgs: List<String> = ext.runs.jvmArgs.get()

    fun isEnabled(platform: PlatformId): Boolean = platform in enabledPlatforms
    fun runtimeStrategy(platform: PlatformId): KotlinRuntimeStrategy = ext.configFor(platform).kotlinRuntime.get()

    val anyGame: Boolean = enabledPlatforms.any { it.isGame }
    val anyMod: Boolean = enabledPlatforms.any { it.isMod }
    val anyPlugin: Boolean = enabledPlatforms.any { it.isPlugin }
    val anyClient: Boolean = enabledPlatforms.any { it.hasClient }
    val anyBukkit: Boolean = enabledPlatforms.any { it.isBukkit }
    val anyProxy: Boolean = enabledPlatforms.any { it.isProxy }

    val fabricLoaderVersion: String? = pinIfEnabled(PlatformId.FABRIC, "\"0.20.1\"")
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

    val forgeBuild: String? = pinIfEnabled(PlatformId.FORGE, "\"67.0.4\"")
    val neoforgeVersion: String? = pinIfEnabled(PlatformId.NEOFORGE, "\"0.24-beta\"")?.let { GameVersions.neoforge(mcVersion, it) }

    private val paperPin: String? = pinIfEnabled(PlatformId.PAPER, "\"64-alpha\"")
    val paperApiVersion: String? = paperPin?.let { GameVersions.paperApi(mcVersion, it) }
    val paperBuildNumber: String? = paperPin?.let(GameVersions::paperBuildNumber)
    val spigotApiVersion: String? = pinIfEnabled(PlatformId.SPIGOT, "\"R0.1-SNAPSHOT\"")?.let { GameVersions.spigotApi(mcVersion, it) }

    val bukkitContractCoordinate: String? = when {
        spigotApiVersion != null -> "org.spigotmc:spigot-api:$spigotApiVersion"
        paperApiVersion != null -> "io.papermc.paper:paper-api:$paperApiVersion"
        else -> null
    }

    val spongeApiVersion: String? = pinIfEnabled(PlatformId.SPONGE, "\"22.0.0-SNAPSHOT\"")
    val spongeVanillaVersion: String? = if (isEnabled(PlatformId.SPONGE)) {
        GameVersions.spongeVanilla(
            mcVersion,
            requirePinned(ext.sponge.vanillaBuild.orNull, "minecraft { sponge { vanillaBuild } }", "\"22.0.0-RC2952\""),
        )
    } else null

    val velocityApiVersion: String? = pinIfEnabled(PlatformId.VELOCITY, "\"4.3.1\"")
    val bungeecordApiVersion: String? = pinIfEnabled(PlatformId.BUNGEECORD, "\"1.21-R0.4\"")

    private fun pinIfEnabled(platform: PlatformId, example: String): String? =
        if (isEnabled(platform)) {
            requirePinned(ext.configFor(platform).version.orNull, "minecraft { ${platform.targetName} { version } }", example)
        } else null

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
