package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.SideJarDiff
import io.github.dawncraft.mmp.internal.VanillaPipeline
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object SpigotPlatform {

    private const val BUILD_TOOLS_URL =
        "https://hub.spigotmc.org/jenkins/job/BuildTools/lastSuccessfulBuild/artifact/target/BuildTools.jar"

    fun wire(ctx: PlatformContext) {
        val project = ctx.project
        val model = ctx.model
        ctx.target(PlatformId.SPIGOT)
        val spigotApi = requireNotNull(model.spigotApiVersion)
        val mc = model.mcVersion

        val spigotWorkDir = File(model.caches.gameDir, "spigot/$mc")
        val buildToolsFile = File(model.caches.gameDir, "BuildTools.jar")
        val bundlerFile = File(spigotWorkDir, "spigot-$mc.jar")
        val unpackedServerFile = File(spigotWorkDir, "spigot-$mc-unpacked.jar")
        val unpackedLibsDir = File(spigotWorkDir, "unpacked-libs")

        val prepareSpigotTask = project.tasks.register("mmpPrepareSpigot") {
            group = "mmp"
            inputs.property("mc", mc)
            outputs.file(unpackedServerFile)
            outputs.dir(unpackedLibsDir)
            doLast {
                if (unpackedServerFile.isFile && !unpackedLibsDir.listFiles { f -> f.extension == "jar" }.isNullOrEmpty()) {
                    VanillaPipeline.installCraftBukkitStub(model.caches.syntheticRepoDir, mc, unpackedServerFile)
                    return@doLast
                }

                if (!bundlerFile.isFile) {
                    if (!buildToolsFile.isFile) FileDownloads.download(BUILD_TOOLS_URL, buildToolsFile)
                    spigotWorkDir.mkdirs()
                    ctx.runJavaTool(spigotWorkDir, listOf("-jar", buildToolsFile.absolutePath, "--rev", mc), "Spigot BuildTools")
                    check(bundlerFile.isFile) { "BuildTools did not produce ${bundlerFile.absolutePath}" }
                }

                if (!unpackedServerFile.isFile) SideJarDiff.extractBundlerServerJar(bundlerFile, unpackedServerFile)
                if (unpackedLibsDir.listFiles { f -> f.extension == "jar" }.isNullOrEmpty()) {
                    SideJarDiff.extractBundlerLibraries(bundlerFile, unpackedLibsDir)
                }
                VanillaPipeline.installCraftBukkitStub(model.caches.syntheticRepoDir, mc, unpackedServerFile)
            }
        }

        val spigotServerLibs = project.fileTree(unpackedLibsDir) {
            include("*.jar")
            exclude("spigot-api-*.jar", "kotlin-*.jar")
        }.builtBy(prepareSpigotTask)

        ctx.kotlin.sourceSets.getByName(PlatformId.SPIGOT.sourceSetName).dependencies {
            compileOnly("org.spigotmc:spigot-api:$spigotApi")
            compileOnly(project.files(unpackedServerFile).builtBy(prepareSpigotTask))
            compileOnly(spigotServerLibs)
        }

        val runDir = ctx.runDir("spigot-server")
        project.tasks.register("spigotRunServer", JavaExec::class.java) {
            group = "mmp"
            dependsOn(prepareSpigotTask, "spigotJar")
            javaLauncher.set(ctx.javaLauncher)
            workingDir(runDir)
            doFirst {
                ctx.prepareRunDir(runDir, writeEula = true)
                val pluginsDir = runDir.resolve("plugins").apply { mkdirs() }
                Files.copy(
                    project.tasks.named("spigotJar", Jar::class.java).get().archiveFile.get().asFile.toPath(),
                    pluginsDir.resolve("mmp-spigot-plugin.jar").toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            mainClass.set("org.bukkit.craftbukkit.Main")
            classpath(
                project.files(unpackedServerFile),
                project.fileTree(unpackedLibsDir) { include("*.jar") },
            )
            // Skips CraftBukkit's build-age check, which fails on BuildTools' reproducible ISO Implementation-Vendor.
            jvmArgs("-DIReallyKnowWhatIAmDoingISwear")
            jvmArgs(model.runJvmArgs)
            args("nogui")
        }
    }
}
