package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.PaperFillMeta
import io.github.dawncraft.mmp.internal.VanillaPipeline
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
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

        val paperclipFile = File(model.caches.gameDir, "paper-$mc-$paperBuild.jar")
        val workDir = File(model.caches.rootDir, "paper/$mc-$paperBuild")
        val patchedServerFile = File(workDir, "versions/$mc/paper-$mc.jar")
        val patchedLibsDir = File(workDir, "libraries")

        val preparePaperTask = project.tasks.register("mmpPreparePaper") {
            group = "mmp"
            dependsOn(vanilla.prepareTask)
            inputs.properties(mapOf("mc" to mc, "build" to paperBuild, "refresh" to model.refreshMeta))
            inputs.file(vanilla.serverBundlerJar)
            outputs.file(patchedServerFile)
            outputs.dir(patchedLibsDir)
            doLast {
                val marker = File(workDir, ".complete")
                if (!model.refreshMeta && paperclipFile.isFile && patchedServerFile.isFile && marker.isFile) {
                    VanillaPipeline.installCraftBukkitStub(model.caches.syntheticRepoDir, mc, patchedServerFile)
                    return@doLast
                }

                if (model.refreshMeta || !paperclipFile.isFile) {
                    val fillUrl = "https://fill.papermc.io/v3/projects/paper/versions/$mc/builds/$paperBuild"
                    val download = PaperFillMeta.parseBuildDownload(
                        FileDownloads.fetchTextCached(fillUrl, model.caches.metaDir, model.refreshMeta)
                    )
                    FileDownloads.download(download.url, paperclipFile, expectedSha256 = download.sha256, refresh = model.refreshMeta)
                }

                // Pre-seed Paperclip's vanilla cache so patchonly runs offline without re-downloading Mojang's bundler.
                val seededVanilla = File(workDir, "cache/mojang_$mc.jar")
                if (!seededVanilla.isFile) {
                    seededVanilla.parentFile.mkdirs()
                    Files.copy(vanilla.serverBundlerJar.toPath(), seededVanilla.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }

                ctx.runJavaTool(workDir, listOf("-Dpaperclip.patchonly=true", "-jar", paperclipFile.absolutePath), "Paperclip patchonly")
                check(patchedServerFile.isFile) { "Paperclip did not produce ${patchedServerFile.absolutePath}" }
                patchedLibsDir.mkdirs()
                marker.writeText("$mc-$paperBuild\n")
                VanillaPipeline.installCraftBukkitStub(model.caches.syntheticRepoDir, mc, patchedServerFile)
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

        val runDir = ctx.runDir("paper-server")
        project.tasks.register("paperRunServer", JavaExec::class.java) {
            group = "mmp"
            dependsOn(preparePaperTask, "paperJar")
            javaLauncher.set(ctx.javaLauncher)
            workingDir(runDir)
            doFirst {
                ctx.prepareRunDir(runDir, writeEula = true)
                val cachedMojang = runDir.resolve("cache/mojang_$mc.jar")
                if (!cachedMojang.isFile && vanilla.serverBundlerJar.isFile) {
                    cachedMojang.parentFile.mkdirs()
                    Files.copy(vanilla.serverBundlerJar.toPath(), cachedMojang.toPath())
                }
                val pluginsDir = runDir.resolve("plugins").apply { mkdirs() }
                Files.copy(
                    project.tasks.named("paperJar", Jar::class.java).get().archiveFile.get().asFile.toPath(),
                    pluginsDir.resolve("mmp-paper-plugin.jar").toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            mainClass.set("io.papermc.paperclip.Paperclip")
            classpath(project.files(paperclipFile))
            jvmArgs(model.runJvmArgs)
            args("nogui")
        }
    }
}
