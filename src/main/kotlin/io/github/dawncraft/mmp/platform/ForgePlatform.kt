package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.CurrentOsDisambiguationRule
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.FmlConfigMeta
import io.github.dawncraft.mmp.internal.HostOs
import io.github.dawncraft.mmp.internal.Toolchain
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

        val mavenizerRoot = File(model.caches.rootDir, "mavenizer/forge-$versionTag")
        val mavenizerRepo = File(mavenizerRoot, "repo")
        val markerMetadata = File(mavenizerRepo, "net/minecraftforge/forge/$versionTag/forge-$versionTag-metadata.zip")

        val mavenizerTask = project.tasks.register("mmpForgeMavenize", JavaExec::class.java) {
            group = "mmp"
            javaLauncher.set(ctx.javaLauncher)
            classpath(ctx.singleJar("net.minecraftforge:minecraft-mavenizer:${Toolchain.MAVENIZER}@jar"))
            mainClass.set("net.minecraftforge.mcmaven.cli.Main")
            jvmArgs("-Xmx3g", "-Djava.net.preferIPv4Stack=true")
            args(
                buildList {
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
                    if (model.refreshMeta) add("--ignore-cache")
                }
            )
            onlyIf { model.refreshMeta || !markerMetadata.isFile }
        }

        project.dependencies.add("${target.name}MainImplementation", "net.minecraftforge:forge:$versionTag")

        val compilation = target.compilations.getByName("main")

        // Dev jar omits JarJar-nested kotlin-stdlib to avoid duplicate module kotlin.stdlib in JPMS layer.
        val devModJar = project.tasks.register("forgeDevModJar", Jar::class.java) {
            group = "mmp"
            archiveFileName.set("$modId-forge-dev.jar")
            destinationDirectory.set(project.layout.buildDirectory.dir("mmp/forge"))
            from(compilation.output)
            dependsOn(mavenizerTask, compilation.compileKotlinTaskName, "forgeProcessResources")
        }

        val consumers = setOf(
            "kmpPartiallyResolvedDependenciesChecker",
            compilation.compileKotlinTaskName,
            "forgeJar",
            "forgeRunServer",
            "forgeRunClient",
        )
        project.tasks.matching { it.name in consumers }.configureEach { dependsOn(mavenizerTask) }

        fun fetchUserdevConfig(): String {
            val userdevFile = FileDownloads.download(
                "https://maven.minecraftforge.net/net/minecraftforge/forge/$versionTag/forge-$versionTag-userdev.jar",
                File(model.caches.gameDir, "forge-$versionTag-userdev.jar"),
                refresh = model.refreshMeta,
            )
            return ZipFile(userdevFile).use { zip ->
                val entry = zip.getEntry("config.json") ?: error("config.json missing from ${userdevFile.name}")
                zip.getInputStream(entry).bufferedReader().readText()
            }
        }

        val slimeClasspath = ctx.singleJar("net.minecraftforge:slime-launcher:${Toolchain.SLIME_LAUNCHER}@jar")
        val slimeCacheDir = project.layout.buildDirectory.dir("mmp/forge/slime-cache")
        val runtimeClasspath = project.configurations.getByName("${target.name}MainRuntimeClasspath")

        fun registerSlimeRun(taskName: String, side: String, writeEula: Boolean) {
            project.tasks.register(taskName, JavaExec::class.java) {
                group = "mmp"
                dependsOn(mavenizerTask, devModJar)
                javaLauncher.set(ctx.javaLauncher)
                val dir = ctx.runDir("forge-$side")
                workingDir(dir)
                // ForgeBootstrap parses java.class.path directly; manifest Class-Path wrapper cannot be used here.
                classpath(slimeClasspath, runtimeClasspath)
                mainClass.set("net.minecraftforge.launcher.Main")
                environment("MCP_MAPPINGS", "official")
                jvmArgumentProviders.add(
                    CommandLineArgumentProvider {
                        FmlConfigMeta.parseRun(fetchUserdevConfig(), side)?.jvmArgs
                            ?: error("Forge userdev config.json ($versionTag) missing '$side' run")
                    }
                )
                jvmArgs("--add-opens", "java.base/java.lang.invoke=ALL-UNNAMED")
                jvmArgs(model.runJvmArgs)
                argumentProviders.add(
                    CommandLineArgumentProvider {
                        val template = FmlConfigMeta.parseRun(fetchUserdevConfig(), side)
                            ?: error("Forge userdev config.json ($versionTag) missing '$side' run")
                        val indexId = vanilla.mojangMeta.versionInfo.assetIndexId
                        val assetsDir = File(model.caches.rootDir, "slime-assets/$indexId")
                        val vars = mapOf("asset_index" to indexId, "assets_root" to assetsDir.absolutePath)
                        buildList {
                            addAll(
                                listOf(
                                    "--launcher-side", side,
                                    "--main", template.main,
                                    "--cache", slimeCacheDir.get().asFile.absolutePath,
                                    "--metadata", markerMetadata.absolutePath,
                                )
                            )
                            if (side == "client") addAll(listOf("--assets", assetsDir.absolutePath))
                            add("--")
                            addAll(FmlConfigMeta.substitute(template.args, vars))
                            if (side == "server") add("nogui")
                        }
                    }
                )
                doFirst {
                    ctx.prepareRunDir(dir, writeEula = writeEula)
                    val modsDir = dir.resolve("mods").apply { mkdirs() }
                    Files.copy(
                        devModJar.get().archiveFile.get().asFile.toPath(),
                        modsDir.resolve("$modId-forge-dev.jar").toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }
        }

        registerSlimeRun("forgeRunServer", "server", writeEula = true)
        registerSlimeRun("forgeRunClient", "client", writeEula = false)
    }
}
