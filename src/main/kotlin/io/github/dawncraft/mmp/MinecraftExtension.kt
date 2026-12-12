package io.github.dawncraft.mmp

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import java.io.File

enum class KotlinRuntimeStrategy {
    ADAPTER,
    JARJAR,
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
    FORGE("forge", isGame = true, isMod = true, isPlugin = false, isFml = true, isBukkit = false, isProxy = false, KotlinRuntimeStrategy.JARJAR),
    NEOFORGE("neoforge", isGame = true, isMod = true, isPlugin = false, isFml = true, isBukkit = false, isProxy = false, KotlinRuntimeStrategy.JARJAR),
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

open class RunSpec(val name: String, project: Project) {
    val enabled: Property<Boolean> = project.objects.property(Boolean::class.javaObjectType).convention(true)
    val workingDir: Property<String> = project.objects.property(String::class.java)
    val jvmArgs: ListProperty<String> = project.objects.listProperty(String::class.java).convention(emptyList())
    val programArgs: ListProperty<String> = project.objects.listProperty(String::class.java).convention(emptyList())
    val environment: MapProperty<String, String> =
        project.objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
    val systemProperties: MapProperty<String, String> =
        project.objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
    val eula: Property<Boolean> = project.objects.property(Boolean::class.javaObjectType)
    val outputDir: DirectoryProperty = project.objects.directoryProperty()
    val devPlugins: ConfigurableFileCollection = project.objects.fileCollection()

    fun jvmArgs(vararg args: String) = jvmArgs.addAll(*args)
    fun programArgs(vararg args: String) = programArgs.addAll(*args)
    fun environment(key: String, value: String) = environment.put(key, value)
    fun systemProperty(key: String, value: String) = systemProperties.put(key, value)
}

open class PlatformRunsConfig(private val project: Project) {
    internal val specs: MutableMap<String, RunSpec> = LinkedHashMap()

    fun named(name: String, action: Action<RunSpec>) {
        val spec = specs.getOrPut(name) { RunSpec(name, project) }
        action.execute(spec)
    }

    fun client(action: Action<RunSpec>) = named("client", action)
    fun server(action: Action<RunSpec>) = named("server", action)
    fun data(action: Action<RunSpec>) = named("data", action)
    fun datagen(action: Action<RunSpec>) = named("datagen", action)
    fun clientData(action: Action<RunSpec>) = named("clientData", action)
    fun serverData(action: Action<RunSpec>) = named("serverData", action)
    fun gameTestServer(action: Action<RunSpec>) = named("gameTestServer", action)

    internal fun specOrNull(name: String): RunSpec? = specs[name]
    internal fun isEnabled(name: String, defaultEnabled: Boolean): Boolean =
        specs[name]?.enabled?.get() ?: defaultEnabled
}

interface AccessFileConfig {
    val accessWidener: RegularFileProperty
    val classTweaker: RegularFileProperty
}

internal fun AccessFileConfig.resolvedAccessFile(scope: String): File? {
    val aw = accessWidener.orNull?.asFile
    val ct = classTweaker.orNull?.asFile
    if (aw != null && ct != null) {
        throw GradleException("Set either minecraft { $scope { accessWidener } } or classTweaker, not both")
    }
    return aw ?: ct
}

interface RelocatableConfig {
    val relocations: MapProperty<String, String>

    fun relocate(from: String, to: String) {
        relocations.put(from, to)
    }
}

open class ModsSharedConfig(project: Project) : AccessFileConfig {
    override val accessWidener: RegularFileProperty = project.objects.fileProperty()
    override val classTweaker: RegularFileProperty = project.objects.fileProperty()
    val mixinHotSwap: Property<Boolean> = project.objects.property(Boolean::class.javaObjectType).convention(false)

    internal fun resolvedAccessFile(): File? = resolvedAccessFile("mods")
}

open class PluginsSharedConfig(project: Project) : RelocatableConfig {
    override val relocations: MapProperty<String, String> =
        project.objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
}

open class ProxiesSharedConfig(project: Project) : RelocatableConfig {
    override val relocations: MapProperty<String, String> =
        project.objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
}

open class MinecraftExtension(project: Project) {
    val minecraftVersion: Property<String> = project.objects.property(String::class.java)
    val modId: Property<String> = project.objects.property(String::class.java)
    val jvmTarget: Property<String> = project.objects.property(String::class.java).convention("25")
    val autoRepositories: Property<Boolean> = project.objects.property(Boolean::class.javaObjectType).convention(true)
    val resourceTokens: MapProperty<String, String> =
        project.objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
    val resourceTokenExcludes: ListProperty<String> =
        project.objects.listProperty(String::class.java).convention(emptyList())

    val mods: ModsSharedConfig = ModsSharedConfig(project)
    val plugins: PluginsSharedConfig = PluginsSharedConfig(project)
    val proxies: ProxiesSharedConfig = ProxiesSharedConfig(project)
    val fabric: FabricConfig = FabricConfig(project)
    val forge: ForgeConfig = ForgeConfig(project)
    val neoforge: NeoForgeConfig = NeoForgeConfig(project)
    val paper: PaperConfig = PaperConfig(project)
    val spigot: SpigotConfig = SpigotConfig(project)
    val sponge: SpongeConfig = SpongeConfig(project)
    val velocity: VelocityConfig = VelocityConfig(project)
    val bungeecord: BungeeCordConfig = BungeeCordConfig(project)
    val runs: RunsConfig = RunsConfig(project)

    internal var onPlatformEnabled: ((PlatformId) -> Unit)? = null

    fun mods(action: Action<ModsSharedConfig>) = action.execute(mods)
    fun plugins(action: Action<PluginsSharedConfig>) = action.execute(plugins)
    fun proxies(action: Action<ProxiesSharedConfig>) = action.execute(proxies)
    fun fabric(action: Action<FabricConfig>) = enable(PlatformId.FABRIC, fabric, action)
    fun forge(action: Action<ForgeConfig>) = enable(PlatformId.FORGE, forge, action)
    fun neoforge(action: Action<NeoForgeConfig>) = enable(PlatformId.NEOFORGE, neoforge, action)
    fun paper(action: Action<PaperConfig>) = enable(PlatformId.PAPER, paper, action)
    fun spigot(action: Action<SpigotConfig>) = enable(PlatformId.SPIGOT, spigot, action)
    fun sponge(action: Action<SpongeConfig>) = enable(PlatformId.SPONGE, sponge, action)
    fun velocity(action: Action<VelocityConfig>) = enable(PlatformId.VELOCITY, velocity, action)
    fun bungeecord(action: Action<BungeeCordConfig>) = enable(PlatformId.BUNGEECORD, bungeecord, action)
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
        val runs: PlatformRunsConfig = PlatformRunsConfig(project)

        fun runs(action: Action<PlatformRunsConfig>) = action.execute(runs)

        internal fun isEnabled(): Boolean = present.get() || version.isPresent
    }

    open class FabricConfig(project: Project) : PlatformConfig(project, PlatformId.FABRIC.defaultRuntime), AccessFileConfig {
        val adapterVersion: Property<String> = project.objects.property(String::class.java)
        override val accessWidener: RegularFileProperty = project.objects.fileProperty()
        override val classTweaker: RegularFileProperty = project.objects.fileProperty()

        internal fun resolvedAccessFile(): File? = resolvedAccessFile("fabric")
    }

    open class ForgeConfig(project: Project) : PlatformConfig(project, PlatformId.FORGE.defaultRuntime) {
        val accessTransformers: ConfigurableFileCollection = project.objects.fileCollection()
        val mixinConfigs: ListProperty<String> = project.objects.listProperty(String::class.java).convention(emptyList())
    }

    open class NeoForgeConfig(project: Project) : PlatformConfig(project, PlatformId.NEOFORGE.defaultRuntime) {
        val accessTransformers: ConfigurableFileCollection = project.objects.fileCollection()
        val interfaceInjectionData: ConfigurableFileCollection = project.objects.fileCollection()
    }

    open class PluginPlatformConfig(project: Project, defaultRuntime: KotlinRuntimeStrategy) :
        PlatformConfig(project, defaultRuntime), RelocatableConfig {
        override val relocations: MapProperty<String, String> =
            project.objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
    }

    open class PaperConfig(project: Project) : PluginPlatformConfig(project, PlatformId.PAPER.defaultRuntime)
    open class SpigotConfig(project: Project) : PluginPlatformConfig(project, PlatformId.SPIGOT.defaultRuntime)

    open class SpongeConfig(project: Project) : PluginPlatformConfig(project, PlatformId.SPONGE.defaultRuntime) {
        val vanillaBuild: Property<String> = project.objects.property(String::class.java)
    }

    open class VelocityConfig(project: Project) : PluginPlatformConfig(project, PlatformId.VELOCITY.defaultRuntime)
    open class BungeeCordConfig(project: Project) : PluginPlatformConfig(project, PlatformId.BUNGEECORD.defaultRuntime)
}
