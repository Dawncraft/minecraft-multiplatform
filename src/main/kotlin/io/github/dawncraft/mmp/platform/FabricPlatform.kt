package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.AccessWidenerParser
import io.github.dawncraft.mmp.internal.FabricProfileMeta
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.JarBytecodeTransformer
import io.github.dawncraft.mmp.internal.MixinSupport
import io.github.dawncraft.mmp.internal.ResourceAugmenter
import io.github.dawncraft.mmp.internal.RuntimeClasspaths
import io.github.dawncraft.mmp.internal.Toolchain
import io.github.dawncraft.mmp.internal.UpstreamAccessScanner
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.JavaExec
import org.gradle.process.CommandLineArgumentProvider
import java.io.File

internal object FabricPlatform {

    fun wire(ctx: PlatformContext) {
        val project = ctx.project
        val model = ctx.model
        val target = ctx.target(PlatformId.FABRIC)
        val vanilla = ctx.requireVanilla()
        val loaderVersion = requireNotNull(model.fabricLoaderVersion)

        val loaderProfileLibs = project.configurations.maybeCreate("mmpFabricLoaderLibs").apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            withDependencies {
                val url = "https://meta.fabricmc.net/v2/versions/loader/${model.mcVersion}/$loaderVersion/profile/json"
                val json = FileDownloads.fetchTextCached(url, model.caches.metaDir, model.refreshMeta)
                FabricProfileMeta.parseLibraries(json).forEach { add(project.dependencies.create(it)) }
            }
        }

        val accessFiles = listOfNotNull(model.sharedModAccessFile, model.fabricAccessFile)
        val upstreamJars = MixinSupport.resolveUserModDependencyJars(project, PlatformId.FABRIC)
        val upstreamSpec = UpstreamAccessScanner.scanFabricTransitive(upstreamJars)
        val compileGameJar = if (accessFiles.isEmpty() && upstreamSpec.isEmpty) {
            project.files(vanilla.joinedJar).builtBy(vanilla.prepareTask)
        } else {
            val ownSpec = model.fabricAccessFile?.let { model.sharedModSpec.merge(AccessWidenerParser.parse(it)) }
                ?: model.sharedModSpec
            val mergedSpec = ownSpec.merge(upstreamSpec)
            val extraKeys = if (upstreamSpec.isEmpty) emptyList() else listOf(upstreamSpec.toAccessWidenerOrClassTweakerText())
            val hash = JarBytecodeTransformer.computeHash(model.mcVersion, accessFiles, extraKeys)
            val joinedJar = vanilla.joinedJar
            val widenedJar = File(model.projectMmpBuildDir, "transformed/fabric-$hash/joined-${model.mcVersion}-widened.jar")
            val transformTask = project.tasks.register("mmpFabricTransformGame") {
                group = "mmp"
                dependsOn(vanilla.prepareTask)
                inputs.files(accessFiles)
                if (extraKeys.isNotEmpty()) inputs.property("upstreamAw", extraKeys.single())
                inputs.file(joinedJar)
                outputs.file(widenedJar)
                doLast {
                    JarBytecodeTransformer.applyClassTweaker(joinedJar, widenedJar, mergedSpec)
                }
            }
            if (System.getProperty("idea.sync.active") == "true" && joinedJar.isFile && !widenedJar.isFile) {
                JarBytecodeTransformer.applyClassTweaker(joinedJar, widenedJar, mergedSpec)
            }

            if (accessFiles.isNotEmpty()) {
                val resourceRoots = ctx.resourceRootsFor(target)
                val fallbackPrefix = model.modId ?: project.name
                project.tasks.matching { it.name == "fabricProcessResources" }
                    .withType(Copy::class.java)
                    .configureEach {
                        inputs.files(accessFiles)
                        doLast {
                            val dest = destinationDir
                            val awResPath = if (accessFiles.size == 1) {
                                val single = accessFiles.single()
                                PlatformContext.stageResourceFile(resourceRoots, single, dest, single.name)
                            } else {
                                val ext = if (ownSpec.hasClassTweakerFeatures) "classtweaker" else "accesswidener"
                                val mergedName = "$fallbackPrefix-mmp.$ext"
                                File(dest, mergedName).writeText(ownSpec.toAccessWidenerOrClassTweakerText())
                                mergedName
                            }
                            ResourceAugmenter.ensureFabricAccessWidener(File(dest, "fabric.mod.json"), awResPath)
                        }
                    }
            }

            project.files(widenedJar).builtBy(transformTask)
        }

        ctx.kotlin.sourceSets.getByName(PlatformId.FABRIC.sourceSetName).dependencies {
            implementation("net.fabricmc:fabric-loader:$loaderVersion")
            implementation("org.slf4j:slf4j-api:${Toolchain.SLF4J}")
            if (model.flkVersion != null) {
                implementation("net.fabricmc:fabric-language-kotlin:${model.flkVersion}")
            }
            compileOnly(project.files(loaderProfileLibs))
            compileOnly(compileGameJar)
        }

        val compilation = target.compilations.getByName("main")
        val modOutputs = ctx.modOutputs(target)
        val loaderAgentClasspath = project.files(loaderProfileLibs)
        val runs = model.runsFor(PlatformId.FABRIC)

        if (runs.isEnabled("server", defaultEnabled = true)) {
            val spec = runs.specOrNull("server")
            val taskName = "fabricRunServer"
            ctx.recordRunTask(taskName)
            val dir = ctx.runDir("fabric-server", spec)
            val writeEula = ctx.effectiveEula(defaultWriteEula = true, spec)
            val devPlugins = spec?.devPlugins
            val serverClasspath = RuntimeClasspaths.prepareArgFile(
                project,
                taskName,
                project.files(loaderProfileLibs, compilation.runtimeDependencyFiles, modOutputs, project.files(vanilla.serverBundlerJar)),
            )
            project.tasks.register(taskName, JavaExec::class.java) {
                group = "mmp"
                dependsOn(vanilla.prepareTask, compilation.compileAllTaskName)
                javaLauncher.set(ctx.javaLauncher)
                workingDir(dir)
                doFirst {
                    PlatformContext.prepareRunDir(dir, writeEula = writeEula)
                    PlatformContext.copyDevPluginFiles(devPlugins, dir.resolve("mods"))
                }
                mainClass.set("net.fabricmc.loader.impl.launch.knot.KnotServer")
                serverClasspath.attachTo(this)
                jvmArgs("-Dfabric.development=true", "-Dfabric.side=server")
                args("nogui")
                MixinSupport.attachHotSwapAgent(this, model.mixinHotSwap, loaderAgentClasspath)
                ctx.applyRunOverrides(this, spec)
            }
        }

        if (runs.isEnabled("client", defaultEnabled = true)) {
            val spec = runs.specOrNull("client")
            val taskName = "fabricRunClient"
            ctx.recordRunTask(taskName)
            val clientRuntimeLibs = project.files(requireNotNull(vanilla.clientRuntimeLibs))
            val assetsTask = requireNotNull(vanilla.assetsTask)
            val nativesDir = project.layout.buildDirectory.dir("mmp/natives/${model.mcVersion}").get().asFile
            val dir = ctx.runDir("fabric-client", spec)
            val writeEula = ctx.effectiveEula(defaultWriteEula = false, spec)
            val devPlugins = spec?.devPlugins
            val mcVer = model.mcVersion
            val caches = model.caches
            val mojangMeta = vanilla.mojangMeta

            val clientClasspath = RuntimeClasspaths.prepareArgFile(
                project,
                taskName,
                project.files(
                    loaderProfileLibs,
                    compilation.runtimeDependencyFiles,
                    modOutputs,
                    project.files(vanilla.clientJar),
                    clientRuntimeLibs,
                ),
            )

            project.tasks.register(taskName, JavaExec::class.java) {
                group = "mmp"
                dependsOn(vanilla.prepareTask, assetsTask, compilation.compileAllTaskName)
                javaLauncher.set(ctx.javaLauncher)
                workingDir(dir)
                doFirst {
                    PlatformContext.prepareRunDir(dir, writeEula = writeEula)
                    PlatformContext.copyDevPluginFiles(devPlugins, dir.resolve("mods"))
                    PlatformContext.extractNatives(clientRuntimeLibs, nativesDir)
                }
                mainClass.set("net.fabricmc.loader.impl.launch.knot.KnotClient")
                clientClasspath.attachTo(this)
                jvmArgs("-Dfabric.development=true", "-Dfabric.side=client")
                jvmArgs("-Djava.library.path=${nativesDir.absolutePath}")
                MixinSupport.attachHotSwapAgent(this, model.mixinHotSwap, loaderAgentClasspath)
                argumentProviders.add(
                    CommandLineArgumentProvider {
                        val info = mojangMeta.versionInfo
                        listOf(
                            "--username", "Dev",
                            "--version", mcVer,
                            "--assetIndex", info.assetIndexId,
                            "--assetsDir", caches.assetsDir(info.assetIndexId).absolutePath,
                            "--accessToken", "0",
                        )
                    }
                )
                ctx.applyRunOverrides(this, spec)
            }
        }

        if (runs.isEnabled("datagen", defaultEnabled = false)) {
            val spec = runs.specOrNull("datagen")
            val taskName = "fabricRunDatagen"
            ctx.recordRunTask(taskName)
            val dir = ctx.runDir("fabric-datagen", spec)
            val outDir = spec?.outputDir?.orNull?.asFile ?: project.file("src/modMain/generated")
            val modId = model.modId
            val datagenClasspath = RuntimeClasspaths.prepareArgFile(
                project,
                taskName,
                project.files(loaderProfileLibs, compilation.runtimeDependencyFiles, modOutputs, project.files(vanilla.serverBundlerJar)),
            )
            project.tasks.register(taskName, JavaExec::class.java) {
                group = "mmp"
                dependsOn(vanilla.prepareTask, compilation.compileAllTaskName)
                javaLauncher.set(ctx.javaLauncher)
                workingDir(dir)
                doFirst {
                    PlatformContext.prepareRunDir(dir, writeEula = false)
                    outDir.mkdirs()
                }
                mainClass.set("net.fabricmc.loader.impl.launch.knot.KnotServer")
                datagenClasspath.attachTo(this)
                jvmArgs(
                    "-Dfabric.development=true",
                    "-Dfabric.side=server",
                    "-Dfabric-api.datagen",
                    "-Dfabric-api.datagen.output-dir=${outDir.absolutePath}",
                )
                modId?.let { jvmArgs("-Dfabric-api.datagen.modid=$it") }
                ctx.applyRunOverrides(this, spec)
            }
        }
    }
}
