package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.PaperFillMeta
import io.github.dawncraft.mmp.internal.VanillaPipeline
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object PaperPlatform {

    fun wire(ctx: PlatformContext) {
        val project = ctx.project
        val model = ctx.model
        ctx.target(PlatformId.PAPER)
        val vanilla = ctx.requireVanilla()
        val paperApi = requireNotNull(model.paperApiVersion)
        val paperBuild = requireNotNull(model.paperBuildNumber)
        val mc = model.mcVersion
        val caches = model.caches
        val refresh = model.refreshMeta
        val launcher = ctx.javaLauncher
        val serverBundlerJar = vanilla.serverBundlerJar

        val paperclipFile = File(caches.gameDir, "paper-$mc-$paperBuild.jar")
        val workDir = File(caches.rootDir, "paper/$mc-$paperBuild")
        val patchedServerFile = File(workDir, "versions/$mc/paper-$mc.jar")
        val patchedLibsDir = File(workDir, "libraries")

        val preparePaperTask = project.tasks.register("mmpPreparePaper") {
            group = "mmp"
            dependsOn(vanilla.prepareTask)
            inputs.properties(mapOf("mc" to mc, "build" to paperBuild, "refresh" to refresh))
            inputs.file(serverBundlerJar)
            outputs.file(patchedServerFile)
            outputs.dir(patchedLibsDir)
            doLast {
                val marker = File(workDir, ".complete")
                if (!refresh && paperclipFile.isFile && patchedServerFile.isFile && marker.isFile) {
                    VanillaPipeline.installCraftBukkitStub(caches.syntheticRepoDir, mc, patchedServerFile)
                    return@doLast
                }

                if (refresh || !paperclipFile.isFile) {
                    val fillUrl = "https://fill.papermc.io/v3/projects/paper/versions/$mc/builds/$paperBuild"
                    val download = PaperFillMeta.parseBuildDownload(
                        FileDownloads.fetchTextCached(fillUrl, caches.metaDir, refresh)
                    )
                    FileDownloads.download(download.url, paperclipFile, expectedSha256 = download.sha256, refresh = refresh)
                }

                // Pre-seed Paperclip's vanilla cache so patchonly runs offline without re-downloading Mojang's bundler.
                val seededVanilla = File(workDir, "cache/mojang_$mc.jar")
                if (!seededVanilla.isFile && serverBundlerJar.isFile) {
                    seededVanilla.parentFile.mkdirs()
                    Files.copy(serverBundlerJar.toPath(), seededVanilla.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }

                val javaBin = launcher.get().executablePath.asFile.absolutePath
                PlatformContext.runJavaTool(javaBin, workDir, listOf("-Dpaperclip.patchonly=true", "-jar", paperclipFile.absolutePath), "Paperclip patchonly")
                check(patchedServerFile.isFile) { "Paperclip did not produce ${patchedServerFile.absolutePath}" }
                patchedLibsDir.mkdirs()
                marker.writeText("$mc-$paperBuild\n")
                VanillaPipeline.installCraftBukkitStub(caches.syntheticRepoDir, mc, patchedServerFile, force = refresh)
            }
        }

        val paperServerLibs = project.fileTree(patchedLibsDir) {
            include("**/*.jar")
            exclude("**/paper-api-*.jar", "**/kotlin-*.jar")
        }.builtBy(preparePaperTask)

        ctx.kotlin.sourceSets.getByName(PlatformId.PAPER.sourceSetName).dependencies {
            compileOnly("io.papermc.paper:paper-api:$paperApi")
            compileOnly(project.files(patchedServerFile).builtBy(preparePaperTask))
            compileOnly(paperServerLibs)
        }

        ctx.registerPluginServerRun(
            platform = PlatformId.PAPER,
            jarDirectoryName = "plugins",
            extraDependsOn = listOf(preparePaperTask),
            beforeLaunch = { runDir ->
                val cachedMojang = runDir.resolve("cache/mojang_$mc.jar")
                if (!cachedMojang.isFile && serverBundlerJar.isFile) {
                    cachedMojang.parentFile.mkdirs()
                    Files.copy(serverBundlerJar.toPath(), cachedMojang.toPath())
                }
            },
        ) {
            mainClass.set("io.papermc.paperclip.Paperclip")
            classpath(project.files(paperclipFile))
            args("nogui")
        }
    }
}
