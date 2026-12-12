package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object SpongePlatform {

    fun wire(ctx: PlatformContext) {
        val project = ctx.project
        val model = ctx.model
        ctx.target(PlatformId.SPONGE)
        val vanilla = ctx.requireVanilla()
        val spongeApi = requireNotNull(model.spongeApiVersion)
        val spongeVanilla = requireNotNull(model.spongeVanillaVersion)

        ctx.kotlin.sourceSets.getByName(PlatformId.SPONGE.sourceSetName).dependencies {
            compileOnly("org.spongepowered:spongeapi:$spongeApi")
            compileOnly(project.files(vanilla.serverClassesJar).builtBy(vanilla.prepareTask))
        }

        val universalJar = ctx.singleJar("org.spongepowered:spongevanilla:$spongeVanilla:universal@jar")
        val runDir = ctx.runDir("sponge-server")

        project.tasks.register("spongeRunServer", JavaExec::class.java) {
            group = "mmp"
            dependsOn("spongeJar")
            javaLauncher.set(ctx.javaLauncher)
            workingDir(runDir)
            doFirst {
                ctx.prepareRunDir(runDir, writeEula = true)
                val modsDir = runDir.resolve("mods").apply { mkdirs() }
                Files.copy(
                    project.tasks.named("spongeJar", Jar::class.java).get().archiveFile.get().asFile.toPath(),
                    modsDir.resolve("mmp-sponge-plugin.jar").toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                val launchProps = File(runDir, "config/sponge/launch.properties")
                if (!launchProps.isFile) {
                    launchProps.parentFile.mkdirs()
                    launchProps.writeText(
                        """
                        args=--nogui
                        additional-plugins-directory=${'$'}{MODS_DIR}/plugins
                        libraries-directory=${'$'}{BASE_DIR}/libraries
                        auto-download-libraries=true
                        """.trimIndent() + "\n"
                    )
                }
            }
            mainClass.set("org.spongepowered.vanilla.installer.InstallerMain")
            classpath(universalJar)
            jvmArgs(model.runJvmArgs)
        }
    }
}
