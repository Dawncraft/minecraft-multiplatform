package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.FabricProfileMeta
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.RuntimeClasspaths
import io.github.dawncraft.mmp.internal.Toolchain
import org.gradle.api.tasks.JavaExec
import org.gradle.process.CommandLineArgumentProvider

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

        ctx.kotlin.sourceSets.getByName(PlatformId.FABRIC.sourceSetName).dependencies {
            implementation("net.fabricmc:fabric-loader:$loaderVersion")
            implementation("org.slf4j:slf4j-api:${Toolchain.SLF4J}")
            if (model.flkVersion != null) {
                implementation("net.fabricmc:fabric-language-kotlin:${model.flkVersion}")
            }
            compileOnly(project.files(loaderProfileLibs))
            compileOnly(project.files(vanilla.joinedJar).builtBy(vanilla.prepareTask))
        }

        val compilation = target.compilations.getByName("main")
        val modOutputs = ctx.modOutputs(target)

        project.tasks.register("fabricRunServer", JavaExec::class.java) {
            group = "mmp"
            dependsOn(vanilla.prepareTask, compilation.compileKotlinTaskName, "fabricProcessResources")
            javaLauncher.set(ctx.javaLauncher)
            val dir = ctx.runDir("fabric-server")
            workingDir(dir)
            doFirst { ctx.prepareRunDir(dir, writeEula = true) }
            mainClass.set("net.fabricmc.loader.impl.launch.knot.KnotServer")
            classpath(loaderProfileLibs, compilation.runtimeDependencyFiles, modOutputs, project.files(vanilla.serverBundlerJar))
            jvmArgs("-Dfabric.development=true", "-Dfabric.side=server")
            jvmArgs(model.runJvmArgs)
            args("nogui")
        }

        val clientRuntimeLibs = requireNotNull(vanilla.clientRuntimeLibs)
        val assetsTask = requireNotNull(vanilla.assetsTask)
        val nativesDir = project.layout.buildDirectory.dir("mmp/natives/${model.mcVersion}").get().asFile

        val wrappedClientClasspath = RuntimeClasspaths.wrap(
            project,
            "fabricRunClient",
            project.files(
                loaderProfileLibs,
                compilation.runtimeDependencyFiles,
                modOutputs,
                project.files(vanilla.clientJar),
                clientRuntimeLibs,
            ),
        )

        project.tasks.register("fabricRunClient", JavaExec::class.java) {
            group = "mmp"
            dependsOn(vanilla.prepareTask, assetsTask, compilation.compileKotlinTaskName, "fabricProcessResources")
            javaLauncher.set(ctx.javaLauncher)
            val dir = ctx.runDir("fabric-client")
            workingDir(dir)
            doFirst {
                ctx.prepareRunDir(dir, writeEula = false)
                ctx.extractNatives(clientRuntimeLibs, nativesDir)
            }
            mainClass.set("net.fabricmc.loader.impl.launch.knot.KnotClient")
            classpath(wrappedClientClasspath)
            jvmArgs("-Dfabric.development=true", "-Dfabric.side=client")
            jvmArgs("-Djava.library.path=${nativesDir.absolutePath}")
            jvmArgs(model.runJvmArgs)
            argumentProviders.add(
                CommandLineArgumentProvider {
                    val info = vanilla.mojangMeta.versionInfo
                    listOf(
                        "--username", "Dev",
                        "--version", model.mcVersion,
                        "--assetIndex", info.assetIndexId,
                        "--assetsDir", model.caches.assetsDir(info.assetIndexId).absolutePath,
                        "--accessToken", "0",
                    )
                }
            )
        }
    }
}
