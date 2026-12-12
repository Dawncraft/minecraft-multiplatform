package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.AccessTransformerParser
import io.github.dawncraft.mmp.internal.AccessTransformerSpec
import io.github.dawncraft.mmp.internal.AwToAtTranslator
import io.github.dawncraft.mmp.internal.CurrentOsDisambiguationRule
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.FmlConfigMeta
import io.github.dawncraft.mmp.internal.HostOs
import io.github.dawncraft.mmp.internal.JarBytecodeTransformer
import io.github.dawncraft.mmp.internal.MixinSupport
import io.github.dawncraft.mmp.internal.RuntimeClasspaths
import io.github.dawncraft.mmp.internal.Toolchain
import io.github.dawncraft.mmp.internal.UpstreamAccessScanner
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
import org.gradle.process.CommandLineArgumentProvider
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

internal object ForgePlatform {

    fun wire(ctx: PlatformContext) {
        val project = ctx.project
        val model = ctx.model
        val target = ctx.target(PlatformId.FORGE)
        val vanilla = ctx.requireVanilla()
        val forgeBuild = requireNotNull(model.forgeBuild)
        val modId = requireNotNull(model.modId)
        val versionTag = "${model.mcVersion}-$forgeBuild"

        project.dependencies.attributesSchema.attribute(HostOs.FORGE_NATIVE_OS_ATTRIBUTE) {
            disambiguationRules.add(CurrentOsDisambiguationRule::class.java)
        }

        val refresh = model.refreshMeta
        val mavenizerRoot = File(model.caches.rootDir, "mavenizer/forge-$versionTag")
        val mavenizerRepo = File(mavenizerRoot, "repo")
        val markerMetadata = File(mavenizerRepo, "net/minecraftforge/forge/$versionTag/forge-$versionTag-metadata.zip")
        val mavenizerJar = ctx.singleJar("net.minecraftforge:minecraft-mavenizer:${Toolchain.MAVENIZER}@jar")
        val mavenizerArgs = buildList {
            addAll(
                listOf(
                    "--maven",
                    "--cache", File(mavenizerRoot, "cache").absolutePath,
                    "--jdk-cache", File(mavenizerRoot, "cache/jdks").absolutePath,
                    "--output", mavenizerRepo.absolutePath,
                    "--output-json", File(mavenizerRoot, "output.json").absolutePath,
                    "--artifact", "net.minecraftforge:forge",
                    "--version", versionTag,
                    "--global-auxiliary-variants",
                    "--repository", "forge,https://maven.minecraftforge.net/",
                    "--repository", "minecraft,https://libraries.minecraft.net/",
                )
            )
            if (refresh) add("--ignore-cache")
        }

        fun ensureBaseMavenizerRepo() {
            if (markerMetadata.isFile) return
            val javaBin = ctx.javaLauncher.get().executablePath.asFile.absolutePath
            val cmd = listOf("-Xmx3g", "-Djava.net.preferIPv4Stack=true", "-cp", mavenizerJar.singleFile.absolutePath, "net.minecraftforge.mcmaven.cli.Main") + mavenizerArgs
            PlatformContext.runJavaTool(javaBin, project.projectDir, cmd, "Forge Mavenizer ($versionTag)")
        }

        val mavenizerTask = project.tasks.register("mmpForgeMavenize", JavaExec::class.java) {
            group = "mmp"
            javaLauncher.set(ctx.javaLauncher)
            classpath(mavenizerJar)
            mainClass.set("net.minecraftforge.mcmaven.cli.Main")
            jvmArgs("-Xmx3g", "-Djava.net.preferIPv4Stack=true")
            args(mavenizerArgs)
            onlyIf { refresh || !markerMetadata.isFile }
        }

        val compilation = target.compilations.getByName("main")
        val upstreamJars = MixinSupport.resolveUserModDependencyJars(project, PlatformId.FORGE)
        val upstreamAt = UpstreamAccessScanner.scanFmlAccessTransformers(upstreamJars)
        val sharedAtSpec = AwToAtTranslator.toAccessTransformer(model.sharedModSpec)
        val ownAtSpec = (listOf(sharedAtSpec) + model.forgeAccessTransformers.map(AccessTransformerParser::parse))
            .reduce(AccessTransformerSpec::merge)
        val effectiveAtSpec = ownAtSpec.merge(upstreamAt)

        val (forgeCoordinate, forgeReadyTask, ensureOverlayReady) = if (effectiveAtSpec.isEmpty) {
            Triple("net.minecraftforge:forge:$versionTag", mavenizerTask, ::ensureBaseMavenizerRepo)
        } else {
            val atInputs = model.forgeAccessTransformers + listOfNotNull(model.sharedModAccessFile)
            val extraKeys = if (upstreamAt.isEmpty) emptyList() else listOf(upstreamAt.toAtText())
            val effectiveHash = JarBytecodeTransformer.computeHash(versionTag, atInputs, extraKeys)
            val overlayVer = "$versionTag-at.$effectiveHash"
            val overlayRepoDir = File(model.projectMmpBuildDir, "transformed/forge-overlay/repo")
            val overlayModule = overlayRepoDir.resolve("net/minecraftforge/forge/$overlayVer/forge-$overlayVer.module")

            val transformTask = project.tasks.register("mmpForgeTransformAt") {
                group = "mmp"
                dependsOn(mavenizerTask)
                inputs.files(atInputs)
                if (extraKeys.isNotEmpty()) inputs.property("upstreamAt", extraKeys.single())
                outputs.file(overlayModule)
                doLast {
                    JarBytecodeTransformer.publishForgeOverlayRepo(
                        baseRepoDir = mavenizerRepo,
                        baseVersion = versionTag,
                        overlayRepoDir = overlayRepoDir,
                        overlayVersion = overlayVer,
                        atSpec = effectiveAtSpec,
                    )
                }
            }

            val materializeOverlay = {
                ensureBaseMavenizerRepo()
                if (!overlayModule.isFile) {
                    JarBytecodeTransformer.publishForgeOverlayRepo(
                        baseRepoDir = mavenizerRepo,
                        baseVersion = versionTag,
                        overlayRepoDir = overlayRepoDir,
                        overlayVersion = overlayVer,
                        atSpec = effectiveAtSpec,
                    )
                }
            }

            if (System.getProperty("idea.sync.active") == "true") {
                materializeOverlay()
            }

            if (!ownAtSpec.isEmpty) {
                val sourceAtFiles = compilation.allKotlinSourceSets
                    .flatMap { it.resources.srcDirs }
                    .map { File(it, "META-INF/accesstransformer.cfg") }
                project.tasks.matching { it.name == "forgeProcessResources" }
                    .withType(Copy::class.java)
                    .configureEach {
                        inputs.files(atInputs)
                        doLast {
                            val sourceSpecs = sourceAtFiles.filter { it.isFile }.map(AccessTransformerParser::parse)
                            val finalSpec = (sourceSpecs + ownAtSpec).reduce(AccessTransformerSpec::merge)
                            val outAt = File(destinationDir, "META-INF/accesstransformer.cfg")
                            outAt.parentFile.mkdirs()
                            outAt.writeText(finalSpec.toAtText())
                        }
                    }
            }

            Triple("net.minecraftforge:forge:$overlayVer", transformTask, materializeOverlay)
        }

        val forgeImplConfigName = "${target.name}MainImplementation"
        project.dependencies.add(forgeImplConfigName, forgeCoordinate)
        // Ensure local mavenized / AT-overlay repositories exist before Gradle snapshots forgeCompileClasspath for configuration cache.
        project.configurations.getByName(forgeImplConfigName).withDependencies {
            ensureOverlayReady()
        }

        // Dev jar omits JarJar-nested kotlin-stdlib to avoid duplicate module kotlin.stdlib in JPMS layer.
        val devModJar = project.tasks.register("forgeDevModJar", Jar::class.java) {
            group = "mmp"
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            archiveFileName.set("$modId-forge-dev.jar")
            destinationDirectory.set(project.layout.buildDirectory.dir("mmp/forge"))
            from(compilation.output)
            dependsOn(forgeReadyTask, compilation.compileAllTaskName)
        }

        val consumers = setOf(
            "kmpPartiallyResolvedDependenciesChecker",
            compilation.compileKotlinTaskName,
            "compileForgeMainJava",
            "forgeJar",
        )
        project.tasks.matching { it.name in consumers }.configureEach { dependsOn(forgeReadyTask) }

        val assetsTask = requireNotNull(vanilla.assetsTask)
        val slimeClasspath = ctx.singleJar("net.minecraftforge:slime-launcher:${Toolchain.SLIME_LAUNCHER}@jar")
        val slimeCacheDir = project.layout.buildDirectory.dir("mmp/forge/slime-cache")
        val runtimeClasspath = project.configurations.getByName("${target.name}MainRuntimeClasspath")
        val runtimeAgentClasspath = project.files(runtimeClasspath)
        val gameCacheDir = model.caches.gameDir
        val caches = model.caches
        val runs = model.runsFor(PlatformId.FORGE)

        fun registerSlimeRun(
            taskName: String,
            runName: String,
            launcherSide: String,
            needsAssets: Boolean,
            defaultWriteEula: Boolean,
            defaultEnabled: Boolean,
            trailingArgs: List<String> = emptyList(),
        ) {
            if (!runs.isEnabled(runName, defaultEnabled)) return
            val spec = runs.specOrNull(runName)
            ctx.recordRunTask(taskName)
            val dir = ctx.runDir("forge-$runName", spec)
            val writeEula = ctx.effectiveEula(defaultWriteEula, spec)
            val devPlugins = spec?.devPlugins
            val userEnvKeys = spec?.environment?.get()?.keys.orEmpty()
            val userSysPropKeys = spec?.systemProperties?.get()?.keys.orEmpty()
            val extraProgramArgs = spec?.programArgs?.get().orEmpty()
            val configuredOutDir = spec?.outputDir?.orNull?.asFile
            val devModArchive = devModJar.flatMap { it.archiveFile }
            val mojangMeta = vanilla.mojangMeta
            val preparedClasspath = RuntimeClasspaths.prepareArgFile(
                project,
                taskName,
                project.files(slimeClasspath, runtimeClasspath),
            )

            project.tasks.register(taskName, JavaExec::class.java) {
                group = "mmp"
                dependsOn(forgeReadyTask, devModJar)
                if (needsAssets) dependsOn(assetsTask)
                javaLauncher.set(ctx.javaLauncher)
                workingDir(dir)
                // JVM @argfile keeps Windows CreateProcess command-line short while preserving real entries in java.class.path for ForgeBootstrap.
                preparedClasspath.attachTo(this)
                mainClass.set("net.minecraftforge.launcher.Main")
                environment("MCP_MAPPINGS", "official")
                jvmArgumentProviders.add(
                    CommandLineArgumentProvider {
                        val template = fetchRunTemplate(markerMetadata, gameCacheDir, versionTag, refresh, runName)
                        template.jvmArgs + template.props.map { (k, v) -> "-D$k=$v" }
                    }
                )
                jvmArgs("--add-opens", "java.base/java.lang.invoke=ALL-UNNAMED")
                if (needsAssets && !refresh && "net.minecraftforge.launcher.skip.assets" !in userSysPropKeys) {
                    // Assets are already downloaded and verified in parallel by mmpDownloadAssets.
                    systemProperty("net.minecraftforge.launcher.skip.assets", "true")
                }
                if (launcherSide == "server" && "terminal.jline" !in userSysPropKeys) {
                    // Prevent Forge's JLine TerminalHandler from looping on EndOfFileException when JavaExec stdin is non-interactive.
                    systemProperty("terminal.jline", "false")
                }
                MixinSupport.attachHotSwapAgent(this, model.mixinHotSwap, runtimeAgentClasspath)
                ctx.applyRunOverrides(this, spec, includeProgramArgs = false)
                argumentProviders.add(
                    CommandLineArgumentProvider {
                        val template = fetchRunTemplate(markerMetadata, gameCacheDir, versionTag, refresh, runName)
                        val indexId = mojangMeta.versionInfo.assetIndexId
                        val assetsDir = caches.assetsDir(indexId)
                        val vars = mapOf("asset_index" to indexId, "assets_root" to assetsDir.absolutePath)
                        val dataOutputArgs = if ((runName == "data" || runName == "clientData") && configuredOutDir != null &&
                            "--output" !in extraProgramArgs && "--output" !in template.args
                        ) {
                            listOf("--output", configuredOutDir.absolutePath)
                        } else emptyList()
                        buildList {
                            addAll(
                                listOf(
                                    "--launcher-side", launcherSide,
                                    "--main", template.main,
                                    "--cache", slimeCacheDir.get().asFile.absolutePath,
                                    "--metadata", markerMetadata.absolutePath,
                                )
                            )
                            if (launcherSide == "client") addAll(listOf("--assets", assetsDir.absolutePath))
                            add("--")
                            addAll(FmlConfigMeta.substitute(template.args, vars))
                            addAll(trailingArgs)
                            addAll(dataOutputArgs)
                            addAll(extraProgramArgs)
                        }
                    }
                )
                doFirst {
                    PlatformContext.prepareRunDir(dir, writeEula = writeEula)
                    PlatformContext.applyTemplateEnv(
                        this as JavaExec,
                        fetchRunTemplate(markerMetadata, gameCacheDir, versionTag, refresh, runName).env,
                        mapOf("mcp_mappings" to "official"),
                        userEnvKeys,
                    )
                    val modsDir = dir.resolve("mods").apply { mkdirs() }
                    PlatformContext.copyDevPluginFiles(devPlugins, modsDir)
                    Files.copy(
                        devModArchive.get().asFile.toPath(),
                        modsDir.resolve("$modId-forge-dev.jar").toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }
        }

        registerSlimeRun("forgeRunServer", "server", "server", needsAssets = false, defaultWriteEula = true, defaultEnabled = true, trailingArgs = listOf("nogui"))
        registerSlimeRun("forgeRunClient", "client", "client", needsAssets = true, defaultWriteEula = false, defaultEnabled = true)
        registerSlimeRun("forgeRunData", "data", "server", needsAssets = true, defaultWriteEula = false, defaultEnabled = false)
        registerSlimeRun("forgeRunClientData", "clientData", "client", needsAssets = true, defaultWriteEula = false, defaultEnabled = false)
        registerSlimeRun("forgeRunGameTestServer", "gameTestServer", "server", needsAssets = false, defaultWriteEula = true, defaultEnabled = false)
    }

    private fun fetchRunTemplate(
        markerMetadata: File,
        gameCacheDir: File,
        versionTag: String,
        refresh: Boolean,
        runName: String,
    ): FmlConfigMeta.FmlRunTemplate {
        if (markerMetadata.isFile) {
            ZipFile(markerMetadata).use { zip ->
                val entry = zip.getEntry("launcher/runs.json")
                if (entry != null) {
                    val parsed = FmlConfigMeta.parseFlatRuns(zip.getInputStream(entry).bufferedReader().readText(), runName)
                    if (parsed != null) return parsed
                }
            }
        }
        val userdevFile = FileDownloads.download(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/$versionTag/forge-$versionTag-userdev.jar",
            File(gameCacheDir, "forge-$versionTag-userdev.jar"),
            refresh = refresh,
        )
        val configText = ZipFile(userdevFile).use { zip ->
            val entry = zip.getEntry("config.json") ?: error("config.json missing from ${userdevFile.name}")
            zip.getInputStream(entry).bufferedReader().readText()
        }
        return FmlConfigMeta.parseRun(configText, runName)
            ?: error("Forge run metadata ($versionTag) missing '$runName' run")
    }
}
