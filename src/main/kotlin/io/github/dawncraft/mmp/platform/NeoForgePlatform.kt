package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.AwToAtTranslator
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.FmlConfigMeta
import io.github.dawncraft.mmp.internal.InterfaceInjectionParser
import io.github.dawncraft.mmp.internal.JarBytecodeTransformer
import io.github.dawncraft.mmp.internal.MixinSupport
import io.github.dawncraft.mmp.internal.ResourceAugmenter
import io.github.dawncraft.mmp.internal.RuntimeClasspaths
import io.github.dawncraft.mmp.internal.SideJarDiff
import io.github.dawncraft.mmp.internal.Toolchain
import io.github.dawncraft.mmp.internal.UpstreamAccessScanner
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.JavaExec
import org.gradle.process.CommandLineArgumentProvider
import java.io.File

internal object NeoForgePlatform {

    fun wire(ctx: PlatformContext) {
        val project = ctx.project
        val model = ctx.model
        val target = ctx.target(PlatformId.NEOFORGE)
        val vanilla = ctx.requireVanilla()
        val neoforgeVersion = requireNotNull(model.neoforgeVersion)
        val modId = requireNotNull(model.modId)

        val refresh = model.refreshMeta
        val metaDir = model.caches.metaDir

        val upstreamJars = MixinSupport.resolveUserModDependencyJars(project, PlatformId.NEOFORGE)
        val upstreamAt = UpstreamAccessScanner.scanFmlAccessTransformers(upstreamJars)
        val hasUpstreamAt = !upstreamAt.isEmpty

        val sharedAtSpec = AwToAtTranslator.toAccessTransformer(model.sharedModSpec)
        val hasSharedAt = !sharedAtSpec.isEmpty
        val sharedIfaces = model.sharedModSpec.injectedInterfaces
        val atInputFiles = model.neoforgeAccessTransformers + listOfNotNull(if (hasSharedAt) model.sharedModAccessFile else null)
        val iiInputFiles = model.neoforgeInterfaceInjectionData + listOfNotNull(if (sharedIfaces.isNotEmpty()) model.sharedModAccessFile else null)
        val hasOwnAt = atInputFiles.isNotEmpty()
        val hasAt = hasOwnAt || hasUpstreamAt
        val hasIi = iiInputFiles.isNotEmpty()

        val upstreamAtKey = if (hasUpstreamAt) listOf(upstreamAt.toAtText()) else emptyList()
        val atHash = if (hasAt) JarBytecodeTransformer.computeHash(neoforgeVersion, atInputFiles, upstreamAtKey) else null
        val transformDir = if (atHash != null) File(model.projectMmpBuildDir, "transformed/neoforge-$atHash") else null
        val sharedAtFile = if (hasSharedAt && transformDir != null) File(transformDir, "mmp-shared-at.cfg") else null
        val upstreamAtFile = if (hasUpstreamAt && transformDir != null) File(transformDir, "mmp-upstream-at.cfg") else null

        val nfrtGameJar = if (transformDir != null) {
            File(transformDir, "neoforge-game-$neoforgeVersion.jar")
        } else {
            File(model.caches.gameDir, "neoforge-game-$neoforgeVersion.jar")
        }
        val distJarFile = if (transformDir != null) {
            File(transformDir, "neoforge-game-dist-$neoforgeVersion.jar")
        } else {
            File(model.caches.gameDir, "neoforge-game-dist-$neoforgeVersion.jar")
        }

        val artifactsTask = project.tasks.register("mmpNeoForgeArtifacts", JavaExec::class.java) {
            group = "mmp"
            javaLauncher.set(ctx.javaLauncher)
            classpath(ctx.singleJar("net.neoforged:neoform-runtime:${Toolchain.NFRT}:all@jar"))
            mainClass.set("net.neoforged.neoform.runtime.cli.Main")
            jvmArgs("-Xmx2g", "-Djava.net.preferIPv4Stack=true")
            if (hasOwnAt) inputs.files(atInputFiles)
            if (hasUpstreamAt) inputs.property("upstreamAt", upstreamAtKey.single())
            doFirst {
                if (sharedAtFile != null) {
                    sharedAtFile.parentFile.mkdirs()
                    sharedAtFile.writeText(sharedAtSpec.toAtText())
                }
                if (upstreamAtFile != null) {
                    upstreamAtFile.parentFile.mkdirs()
                    upstreamAtFile.writeText(upstreamAt.toAtText())
                }
            }
            args(
                buildList {
                    addAll(
                        listOf(
                            "run",
                            "--neoforge=net.neoforged:neoforge:$neoforgeVersion:userdev@jar",
                            "--dist=joined",
                            "--write-result=gameJarNoRecomp:${nfrtGameJar.absolutePath}",
                            "--home-dir=${File(model.caches.rootDir, "nfrt").absolutePath}",
                        )
                    )
                    model.neoforgeAccessTransformers.forEach { add("--access-transformer=${it.absolutePath}") }
                    if (sharedAtFile != null) add("--access-transformer=${sharedAtFile.absolutePath}")
                    if (upstreamAtFile != null) add("--access-transformer=${upstreamAtFile.absolutePath}")
                }
            )
            outputs.file(nfrtGameJar)
            onlyIf { refresh || !nfrtGameJar.isFile }
        }

        val universalConfig = ctx.singleJar("net.neoforged:neoforge:$neoforgeVersion:universal@jar")
        val moddevLibs = project.configurations.maybeCreate("mmpNeoForgeModdevLibs").apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            withDependencies {
                FmlConfigMeta.parseModdevLibraries(fetchModdevJson(neoforgeVersion, metaDir, refresh)).forEach {
                    add(project.dependencies.create(it))
                }
            }
        }

        val compileGameFiles = if (!hasIi) {
            project.files(universalConfig, nfrtGameJar).builtBy(artifactsTask)
        } else {
            val mergedIfaces = InterfaceInjectionParser.merge(
                listOf(sharedIfaces) + model.neoforgeInterfaceInjectionData.map(InterfaceInjectionParser::parseNeoForgeJson)
            )
            val iiHash = JarBytecodeTransformer.computeHash(neoforgeVersion, atInputFiles + iiInputFiles, upstreamAtKey)
            val iiJar = File(model.projectMmpBuildDir, "transformed/neoforge-ii-$iiHash/neoforge-game-$neoforgeVersion.jar")
            val iiTask = project.tasks.register("mmpNeoForgeInjectInterfaces") {
                group = "mmp"
                dependsOn(artifactsTask)
                inputs.files(iiInputFiles)
                inputs.file(nfrtGameJar)
                outputs.file(iiJar)
                doLast {
                    JarBytecodeTransformer.applyInterfaceInjection(nfrtGameJar, iiJar, mergedIfaces)
                }
            }
            if (System.getProperty("idea.sync.active") == "true" && nfrtGameJar.isFile && !iiJar.isFile) {
                JarBytecodeTransformer.applyInterfaceInjection(nfrtGameJar, iiJar, mergedIfaces)
            }
            project.files(universalConfig, iiJar).builtBy(iiTask)
        }

        if (hasOwnAt) {
            val resourceRoots = ctx.resourceRootsFor(target)
            val neoAts = model.neoforgeAccessTransformers
            project.tasks.matching { it.name == "neoforgeProcessResources" }
                .withType(Copy::class.java)
                .configureEach {
                    inputs.files(atInputFiles)
                    doLast {
                        val dest = destinationDir
                        val pathsToDeclare = mutableListOf<String>()
                        if (hasSharedAt) {
                            val sharedResPath = "META-INF/mmp-shared-at.cfg"
                            File(dest, sharedResPath).apply {
                                parentFile.mkdirs()
                                writeText(sharedAtSpec.toAtText())
                            }
                            pathsToDeclare += sharedResPath
                        }
                        for (atFile in neoAts) {
                            val resPath = PlatformContext.stageResourceFile(resourceRoots, atFile, dest, "META-INF/mmp-at-${atFile.name}")
                            if (resPath != "META-INF/accesstransformer.cfg" || hasSharedAt || neoAts.size > 1) {
                                pathsToDeclare += resPath
                            }
                        }
                        ResourceAugmenter.ensureNeoForgeAccessTransformers(
                            File(dest, "META-INF/neoforge.mods.toml"),
                            pathsToDeclare.distinct(),
                        )
                    }
                }
        }

        // Universal jar must precede NFRT game jar so FML's RequiredSystemFiles probe sees FML-System-Mods manifest.
        ctx.kotlin.sourceSets.getByName(PlatformId.NEOFORGE.sourceSetName).dependencies {
            compileOnly(compileGameFiles)
            compileOnly(project.files(moddevLibs))
        }

        val clientJar = vanilla.clientJar
        val serverClassesJar = vanilla.serverClassesJar
        val distManifestTask = project.tasks.register("mmpNeoForgeDistManifest") {
            group = "mmp"
            dependsOn(artifactsTask, vanilla.prepareTask)
            inputs.files(nfrtGameJar, clientJar, serverClassesJar)
            outputs.file(distJarFile)
            if (transformDir == null) onlyIf { refresh || !distJarFile.isFile }
            doLast {
                SideJarDiff.writeDistManifestJar(nfrtGameJar, clientJar, serverClassesJar, distJarFile)
            }
        }

        val runGameClasspath = project.files(universalConfig, distJarFile, moddevLibs).builtBy(distManifestTask)
        val moddevAgentClasspath = project.files(moddevLibs)
        val clientRuntimeLibs = requireNotNull(vanilla.clientRuntimeLibs)
        val assetsTask = requireNotNull(vanilla.assetsTask)
        val compilation = target.compilations.getByName("main")
        val modOutputs = ctx.modOutputs(target)

        val baseFmlJvmArgs = listOf(
            "--sun-misc-unsafe-memory-access=allow",
            "--enable-native-access=ALL-UNNAMED",
            "--add-opens", "java.base/java.lang.invoke=ALL-UNNAMED",
            "--add-exports", "jdk.naming.dns/com.sun.jndi.dns=java.naming",
            "-XX:StackShadowPages=32",
        )

        val runs = model.runsFor(PlatformId.NEOFORGE)

        fun registerRun(
            taskName: String,
            runName: String,
            needsAssets: Boolean,
            defaultWriteEula: Boolean,
            defaultEnabled: Boolean,
            trailingArgs: List<String> = emptyList(),
        ) {
            if (!runs.isEnabled(runName, defaultEnabled)) return
            val spec = runs.specOrNull(runName)
            ctx.recordRunTask(taskName)

            val preparedClasspath = RuntimeClasspaths.prepareArgFile(
                project,
                taskName,
                project.files(runGameClasspath, clientRuntimeLibs, compilation.runtimeDependencyFiles, modOutputs),
            )

            val dir = ctx.runDir("neoforge-$runName", spec)
            val writeEula = ctx.effectiveEula(defaultWriteEula, spec)
            val devPlugins = spec?.devPlugins
            val userEnvKeys = spec?.environment?.get()?.keys.orEmpty()
            val extraProgramArgs = spec?.programArgs?.get().orEmpty()
            val configuredOutDir = spec?.outputDir?.orNull?.asFile
            val classesDirs = compilation.output.classesDirs
            val resourcesDir = compilation.output.resourcesDir
            val mojangMeta = vanilla.mojangMeta
            val caches = model.caches
            val mainClassProvider = project.provider {
                FmlConfigMeta.parseRun(fetchModdevJson(neoforgeVersion, metaDir, refresh), runName)?.main
                    ?: error("NeoForge moddev-config.json ($neoforgeVersion) missing '$runName' run")
            }

            project.tasks.register(taskName, JavaExec::class.java) {
                group = "mmp"
                dependsOn(distManifestTask, compilation.compileAllTaskName)
                if (needsAssets) dependsOn(assetsTask)
                javaLauncher.set(ctx.javaLauncher)
                workingDir(dir)
                doFirst {
                    PlatformContext.prepareRunDir(dir, writeEula = writeEula)
                    PlatformContext.copyDevPluginFiles(devPlugins, dir.resolve("mods"))
                    FmlConfigMeta.parseRun(fetchModdevJson(neoforgeVersion, metaDir, refresh), runName)?.let { template ->
                        PlatformContext.applyTemplateEnv(this as JavaExec, template.env, emptyMap(), userEnvKeys)
                    }
                    val roots = classesDirs.files + resourcesDir
                    environment("MOD_CLASSES", roots.joinToString(File.pathSeparator) { "$modId%%${it.absolutePath}" })
                }
                mainClass.set(mainClassProvider)
                preparedClasspath.attachTo(this)
                jvmArgs(baseFmlJvmArgs)
                MixinSupport.attachHotSwapAgent(this, model.mixinHotSwap, moddevAgentClasspath)
                jvmArgumentProviders.add(
                    CommandLineArgumentProvider {
                        val template = FmlConfigMeta.parseRun(fetchModdevJson(neoforgeVersion, metaDir, refresh), runName)
                        template?.jvmArgs.orEmpty() + template?.props.orEmpty().map { (k, v) -> "-D$k=$v" }
                    }
                )
                argumentProviders.add(
                    CommandLineArgumentProvider {
                        val template = FmlConfigMeta.parseRun(fetchModdevJson(neoforgeVersion, metaDir, refresh), runName)
                            ?: error("NeoForge moddev-config.json ($neoforgeVersion) missing '$runName' run")
                        val info = mojangMeta.versionInfo
                        val vars = mapOf(
                            "asset_index" to info.assetIndexId,
                            "assets_root" to caches.assetsDir(info.assetIndexId).absolutePath,
                        )
                        val dataOutputArgs = if ((runName == "clientData" || runName == "serverData") &&
                            configuredOutDir != null && "--output" !in extraProgramArgs && "--output" !in template.args
                        ) {
                            listOf("--output", configuredOutDir.absolutePath)
                        } else emptyList()
                        FmlConfigMeta.substitute(template.args, vars) + trailingArgs + dataOutputArgs
                    }
                )
                ctx.applyRunOverrides(this, spec)
            }
        }

        registerRun("neoforgeRunServer", "server", needsAssets = false, defaultWriteEula = true, defaultEnabled = true, trailingArgs = listOf("nogui"))
        registerRun("neoforgeRunClient", "client", needsAssets = true, defaultWriteEula = false, defaultEnabled = true)
        registerRun("neoforgeRunClientData", "clientData", needsAssets = true, defaultWriteEula = false, defaultEnabled = false)
        registerRun("neoforgeRunServerData", "serverData", needsAssets = false, defaultWriteEula = false, defaultEnabled = false)
        registerRun("neoforgeRunGameTestServer", "gameTestServer", needsAssets = false, defaultWriteEula = true, defaultEnabled = false)
    }

    private fun fetchModdevJson(neoforgeVersion: String, metaDir: File, refresh: Boolean): String =
        FileDownloads.fetchTextCached(
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/$neoforgeVersion/neoforge-$neoforgeVersion-moddev-config.json",
            metaDir,
            refresh,
        )
}
