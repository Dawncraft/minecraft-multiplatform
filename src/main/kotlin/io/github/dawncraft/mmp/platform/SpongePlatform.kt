package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import java.io.File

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
        ctx.registerPluginServerRun(
            platform = PlatformId.SPONGE,
            jarDirectoryName = "mods",
            beforeLaunch = { runDir ->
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
            },
        ) {
            mainClass.set("org.spongepowered.vanilla.installer.InstallerMain")
            classpath(universalJar)
        }
    }
}
