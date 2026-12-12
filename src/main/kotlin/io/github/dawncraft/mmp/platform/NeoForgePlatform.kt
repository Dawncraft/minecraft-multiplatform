package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.FmlConfigMeta
import io.github.dawncraft.mmp.internal.RuntimeClasspaths
import io.github.dawncraft.mmp.internal.SideJarDiff
import io.github.dawncraft.mmp.internal.Toolchain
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

        val mavenBase = "https://maven.neoforged.net/releases/net/neoforged/neoforge/$neoforgeVersion"
        fun fetchModdevJson(): String = FileDownloads.fetchTextCached(
            "$mavenBase/neoforge-$neoforgeVersion-moddev-config.json",
            model.caches.metaDir,
            model.refreshMeta,
        )

        val nfrtGameJar = File(model.caches.gameDir, "neoforge-game-$neoforgeVersion.jar")
        val artifactsTask = project.tasks.register("mmpNeoForgeArtifacts", JavaExec::class.java) {
            group = "mmp"
            javaLauncher.set(ctx.javaLauncher)
            classpath(ctx.singleJar("net.neoforged:neoform-runtime:${Toolchain.NFRT}:all@jar"))
            mainClass.set("net.neoforged.neoform.runtime.cli.Main")
            jvmArgs("-Xmx2g", "-Djava.net.preferIPv4Stack=true")
            args(
                "run",
                "--neoforge=net.neoforged:neoforge:$neoforgeVersion:userdev@jar",
                "--dist=joined",
                "--write-result=gameJarNoRecomp:${nfrtGameJar.absolutePath}",
                "--home-dir=${File(model.caches.rootDir, "nfrt").absolutePath}",
            )
            outputs.file(nfrtGameJar)
            onlyIf { model.refreshMeta || !nfrtGameJar.isFile }
        }

        val universalConfig = ctx.singleJar("net.neoforged:neoforge:$neoforgeVersion:universal@jar")
        val moddevLibs = project.configurations.maybeCreate("mmpNeoForgeModdevLibs").apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            withDependencies {
                FmlConfigMeta.parseModdevLibraries(fetchModdevJson()).forEach { add(project.dependencies.create(it)) }
            }
        }

        // Universal jar must precede NFRT game jar so FML's RequiredSystemFiles probe sees FML-System-Mods manifest.
        ctx.kotlin.sourceSets.getByName(PlatformId.NEOFORGE.sourceSetName).dependencies {
            compileOnly(project.files(universalConfig, nfrtGameJar).builtBy(artifactsTask))
            compileOnly(project.files(moddevLibs))
        }

        val distJarFile = File(model.caches.gameDir, "neoforge-game-dist-$neoforgeVersion.jar")
        val distManifestTask = project.tasks.register("mmpNeoForgeDistManifest") {
            group = "mmp"
            dependsOn(artifactsTask, vanilla.prepareTask)
            inputs.files(nfrtGameJar, vanilla.clientJar, vanilla.serverClassesJar)
            outputs.file(distJarFile)
            onlyIf { model.refreshMeta || !distJarFile.isFile }
            doLast {
                SideJarDiff.writeDistManifestJar(nfrtGameJar, vanilla.clientJar, vanilla.serverClassesJar, distJarFile)
            }
        }

        val runGameClasspath = project.files(universalConfig, distJarFile, moddevLibs).builtBy(distManifestTask)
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

        fun registerRun(taskName: String, side: String, writeEula: Boolean, trailingArgs: List<String>) {
            val wrappedClasspath = RuntimeClasspaths.wrap(
                project,
                taskName,
                project.files(runGameClasspath, clientRuntimeLibs, compilation.runtimeDependencyFiles, modOutputs),
            )

            project.tasks.register(taskName, JavaExec::class.java) {
                group = "mmp"
                dependsOn(distManifestTask, compilation.compileKotlinTaskName, "neoforgeProcessResources")
                if (side == "client") dependsOn(assetsTask)
                javaLauncher.set(ctx.javaLauncher)
                val dir = ctx.runDir("neoforge-$side")
                workingDir(dir)
                doFirst {
                    ctx.prepareRunDir(dir, writeEula = writeEula)
                    val roots = compilation.output.classesDirs.files + compilation.output.resourcesDir
                    environment("MOD_CLASSES", roots.joinToString(File.pathSeparator) { "$modId%%${it.absolutePath}" })
                }
                mainClass.set(
                    project.provider {
                        FmlConfigMeta.parseRun(fetchModdevJson(), side)?.main
                            ?: error("NeoForge moddev-config.json ($neoforgeVersion) missing '$side' run")
                    }
                )
                classpath(wrappedClasspath)
                jvmArgs(baseFmlJvmArgs)
                jvmArgumentProviders.add(
                    CommandLineArgumentProvider { FmlConfigMeta.parseRun(fetchModdevJson(), side)?.jvmArgs.orEmpty() }
                )
                jvmArgs(model.runJvmArgs)
                argumentProviders.add(
                    CommandLineArgumentProvider {
                        val template = FmlConfigMeta.parseRun(fetchModdevJson(), side)
                            ?: error("NeoForge moddev-config.json ($neoforgeVersion) missing '$side' run")
                        val info = vanilla.mojangMeta.versionInfo
                        val vars = mapOf(
                            "asset_index" to info.assetIndexId,
                            "assets_root" to model.caches.assetsDir(info.assetIndexId).absolutePath,
                        )
                        FmlConfigMeta.substitute(template.args, vars) + trailingArgs
                    }
                )
            }
        }

        registerRun("neoforgeRunServer", "server", writeEula = true, trailingArgs = listOf("nogui"))
        registerRun("neoforgeRunClient", "client", writeEula = false, trailingArgs = emptyList())
    }
}
