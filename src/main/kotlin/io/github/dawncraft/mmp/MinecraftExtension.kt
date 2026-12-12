package io.github.dawncraft.mmp

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

enum class KotlinRuntimeStrategy {
    ADAPTER,
    LIBRARIES,
    BUNDLE,
    NONE,
}

enum class PlatformId(
    val targetName: String,
    val isGame: Boolean,
    val isMod: Boolean,
    val isPlugin: Boolean,
    val isFml: Boolean,
    val isBukkit: Boolean,
    val isProxy: Boolean,
    val defaultRuntime: KotlinRuntimeStrategy,
) {
    FABRIC("fabric", isGame = true, isMod = true, isPlugin = false, isFml = false, isBukkit = false, isProxy = false, KotlinRuntimeStrategy.ADAPTER),
    FORGE("forge", isGame = true, isMod = true, isPlugin = false, isFml = true, isBukkit = false, isProxy = false, KotlinRuntimeStrategy.NONE),
    NEOFORGE("neoforge", isGame = true, isMod = true, isPlugin = false, isFml = true, isBukkit = false, isProxy = false, KotlinRuntimeStrategy.NONE),
    PAPER("paper", isGame = true, isMod = false, isPlugin = true, isFml = false, isBukkit = true, isProxy = false, KotlinRuntimeStrategy.LIBRARIES),
    SPIGOT("spigot", isGame = true, isMod = false, isPlugin = true, isFml = false, isBukkit = true, isProxy = false, KotlinRuntimeStrategy.LIBRARIES),
    SPONGE("sponge", isGame = true, isMod = false, isPlugin = true, isFml = false, isBukkit = false, isProxy = false, KotlinRuntimeStrategy.BUNDLE),
    VELOCITY("velocity", isGame = false, isMod = false, isPlugin = false, isFml = false, isBukkit = false, isProxy = true, KotlinRuntimeStrategy.BUNDLE),
    BUNGEECORD("bungeecord", isGame = false, isMod = false, isPlugin = false, isFml = false, isBukkit = false, isProxy = true, KotlinRuntimeStrategy.BUNDLE);

    val hasClient: Boolean get() = isMod
    val sourceSetName: String get() = "${targetName}Main"
}

open class RunsConfig(project: Project) {
    val eula: Property<Boolean> = project.objects.property(Boolean::class.javaObjectType).convention(true)
    val dir: Property<String> = project.objects.property(String::class.java).convention("run")
    val jvmArgs: ListProperty<String> = project.objects.listProperty(String::class.java).convention(listOf("-Xmx2G"))
}

open class MinecraftExtension(project: Project) {
    val minecraftVersion: Property<String> = project.objects.property(String::class.java)
    val modId: Property<String> = project.objects.property(String::class.java)
    val jvmTarget: Property<String> = project.objects.property(String::class.java).convention("25")
    val autoRepositories: Property<Boolean> = project.objects.property(Boolean::class.javaObjectType).convention(true)

    val fabric: FabricConfig = FabricConfig(project)
    val forge: PlatformConfig = PlatformConfig(project, PlatformId.FORGE.defaultRuntime)
    val neoforge: PlatformConfig = PlatformConfig(project, PlatformId.NEOFORGE.defaultRuntime)
    val paper: PlatformConfig = PlatformConfig(project, PlatformId.PAPER.defaultRuntime)
    val spigot: PlatformConfig = PlatformConfig(project, PlatformId.SPIGOT.defaultRuntime)
    val sponge: SpongeConfig = SpongeConfig(project)
    val velocity: PlatformConfig = PlatformConfig(project, PlatformId.VELOCITY.defaultRuntime)
    val bungeecord: PlatformConfig = PlatformConfig(project, PlatformId.BUNGEECORD.defaultRuntime)
    val runs: RunsConfig = RunsConfig(project)

    internal var onPlatformEnabled: ((PlatformId) -> Unit)? = null

    fun fabric(action: Action<FabricConfig>) = enable(PlatformId.FABRIC, fabric, action)
    fun forge(action: Action<PlatformConfig>) = enable(PlatformId.FORGE, forge, action)
    fun neoforge(action: Action<PlatformConfig>) = enable(PlatformId.NEOFORGE, neoforge, action)
    fun paper(action: Action<PlatformConfig>) = enable(PlatformId.PAPER, paper, action)
    fun spigot(action: Action<PlatformConfig>) = enable(PlatformId.SPIGOT, spigot, action)
    fun sponge(action: Action<SpongeConfig>) = enable(PlatformId.SPONGE, sponge, action)
    fun velocity(action: Action<PlatformConfig>) = enable(PlatformId.VELOCITY, velocity, action)
    fun bungeecord(action: Action<PlatformConfig>) = enable(PlatformId.BUNGEECORD, bungeecord, action)
    fun runs(action: Action<RunsConfig>) = action.execute(runs)

    internal fun configFor(platform: PlatformId): PlatformConfig = when (platform) {
        PlatformId.FABRIC -> fabric
        PlatformId.FORGE -> forge
        PlatformId.NEOFORGE -> neoforge
        PlatformId.PAPER -> paper
        PlatformId.SPIGOT -> spigot
        PlatformId.SPONGE -> sponge
        PlatformId.VELOCITY -> velocity
        PlatformId.BUNGEECORD -> bungeecord
    }

    private fun <T : PlatformConfig> enable(platform: PlatformId, config: T, action: Action<T>) {
        config.present.set(true)
        onPlatformEnabled?.invoke(platform)
        action.execute(config)
    }

    open class PlatformConfig(project: Project, defaultRuntime: KotlinRuntimeStrategy) {
        internal val present: Property<Boolean> = project.objects.property(Boolean::class.javaObjectType).convention(false)
        val version: Property<String> = project.objects.property(String::class.java)
        val kotlinRuntime: Property<KotlinRuntimeStrategy> =
            project.objects.property(KotlinRuntimeStrategy::class.java).convention(defaultRuntime)

        internal fun isEnabled(): Boolean = present.get() || version.isPresent
    }

    class FabricConfig(project: Project) : PlatformConfig(project, PlatformId.FABRIC.defaultRuntime) {
        val adapterVersion: Property<String> = project.objects.property(String::class.java)
    }

    class SpongeConfig(project: Project) : PlatformConfig(project, PlatformId.SPONGE.defaultRuntime) {
        val vanillaBuild: Property<String> = project.objects.property(String::class.java)
    }
}
