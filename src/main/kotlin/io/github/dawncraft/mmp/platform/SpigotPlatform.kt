package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.FileDownloads
import io.github.dawncraft.mmp.internal.SideJarDiff
import io.github.dawncraft.mmp.internal.VanillaPipeline
import java.io.File

internal object SpigotPlatform {

    private const val BUILD_TOOLS_URL =
        "https://hub.spigotmc.org/jenkins/job/BuildTools/lastSuccessfulBuild/artifact/target/BuildTools.jar"

    fun wire(ctx: PlatformContext) {
        val project = ctx.project
        val model = ctx.model
        ctx.target(PlatformId.SPIGOT)
        val spigotApi = requireNotNull(model.spigotApiVersion)
        val mc = model.mcVersion
        val refresh = model.refreshMeta
        val syntheticRepoDir = model.caches.syntheticRepoDir
        val launcher = ctx.javaLauncher

        val spigotWorkDir = File(model.caches.gameDir, "spigot/$mc")
        val buildToolsFile = File(model.caches.gameDir, "BuildTools.jar")
        val bundlerFile = File(spigotWorkDir, "spigot-$mc.jar")
        val unpackedServerFile = File(spigotWorkDir, "spigot-$mc-unpacked.jar")
        val unpackedLibsDir = File(spigotWorkDir, "unpacked-libs")

        val prepareSpigotTask = project.tasks.register("mmpPrepareSpigot") {
            group = "mmp"
            inputs.properties(mapOf("mc" to mc, "refresh" to refresh))
            outputs.file(unpackedServerFile)
            outputs.dir(unpackedLibsDir)
            doLast {
                if (!refresh && unpackedServerFile.isFile && !unpackedLibsDir.listFiles { f -> f.extension == "jar" }.isNullOrEmpty()) {
                    VanillaPipeline.installCraftBukkitStub(syntheticRepoDir, mc, unpackedServerFile)
                    return@doLast
                }

                if (refresh || !bundlerFile.isFile) {
                    FileDownloads.download(BUILD_TOOLS_URL, buildToolsFile, refresh = refresh)
                    spigotWorkDir.mkdirs()
                    val javaBin = launcher.get().executablePath.asFile.absolutePath
                    PlatformContext.runJavaTool(javaBin, spigotWorkDir, listOf("-jar", buildToolsFile.absolutePath, "--rev", mc), "Spigot BuildTools")
                    check(bundlerFile.isFile) { "BuildTools did not produce ${bundlerFile.absolutePath}" }
                }

                if (refresh || !unpackedServerFile.isFile) {
                    SideJarDiff.extractBundlerServerJar(bundlerFile, unpackedServerFile)
                }
                if (refresh || unpackedLibsDir.listFiles { f -> f.extension == "jar" }.isNullOrEmpty()) {
                    if (refresh && unpackedLibsDir.isDirectory) unpackedLibsDir.deleteRecursively()
                    SideJarDiff.extractBundlerLibraries(bundlerFile, unpackedLibsDir)
                }
                VanillaPipeline.installCraftBukkitStub(syntheticRepoDir, mc, unpackedServerFile, force = refresh)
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

        ctx.registerPluginServerRun(
            platform = PlatformId.SPIGOT,
            jarDirectoryName = "plugins",
            extraDependsOn = listOf(prepareSpigotTask),
        ) {
            mainClass.set("org.bukkit.craftbukkit.Main")
            classpath(
                project.files(unpackedServerFile),
                project.fileTree(unpackedLibsDir) { include("*.jar") },
            )
            // Skips CraftBukkit's build-age check, which fails on BuildTools' reproducible ISO Implementation-Vendor.
            jvmArgs("-DIReallyKnowWhatIAmDoingISwear")
            args("nogui")
        }
    }
}
