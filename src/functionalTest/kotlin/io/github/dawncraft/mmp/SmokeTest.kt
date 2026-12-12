package io.github.dawncraft.mmp

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class SmokeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `builds one jar per platform with gameMain, modMain, pluginMain, and bukkitMain`() {
        val projectDir = writeProject()

        val result = runner(projectDir, "assemble", "check", "--stacktrace", "--console=plain")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":assemble")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":check")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":mmpCheckSideIsolation")?.outcome)

        val libs = projectDir.resolve("build/libs").listFiles().orEmpty().map { it.name }
        assertTrue("fabric jar missing, got: $libs", libs.any { it.contains("-fabric-") })
        assertTrue("forge jar missing, got: $libs", libs.any { it.contains("-forge-") })
        assertTrue("neoforge jar missing, got: $libs", libs.any { it.contains("-neoforge-") })
        assertTrue("paper jar missing, got: $libs", libs.any { it.contains("-paper-") })
        assertTrue("spigot jar missing, got: $libs", libs.any { it.contains("-spigot-") })
        assertTrue("sponge jar missing, got: $libs", libs.any { it.contains("-sponge-") })

        val fabricJar = jar(projectDir, libs, "-fabric-")
        ZipFile(fabricJar).use { zip ->
            val json = read(zip, "fabric.mod.json")
            assertTrue(json.contains("\"id\": \"smoke_mod\""))
            assertTrue(json.contains("\"version\": \"0.1.0\""))
            assertTrue(json.contains("\"minecraft\": \"26.4\""))
            assertTrue(json.contains("fabric-language-kotlin-1.14.1+kotlin.2.4.20.jar"))
            assertNotNull(zip.getEntry("META-INF/jars/fabric-language-kotlin-1.14.1+kotlin.2.4.20.jar"))
            assertNotNull("sharedExtra must compile into fabric", zip.getEntry("demo/SharedExtraKt.class"))
            assertNotNull("modMain must compile into fabric", zip.getEntry("demo/SharedMod.class"))
            assertNotNull("gameMain NMS must compile into fabric", zip.getEntry("demo/SharedGameNms.class"))
            assertNull("pluginMain must stay out of fabric", zip.getEntry("demo/SharedPlugin.class"))
            assertNull("bukkit bridge must stay out of fabric", zip.getEntry("demo/BukkitBridgeKt.class"))
        }

        val paperJar = jar(projectDir, libs, "-paper-")
        ZipFile(paperJar).use { zip ->
            val yml = read(zip, "plugin.yml")
            assertTrue(yml.contains("main: demo.PaperPlugin"))
            assertTrue(yml.contains("version: '0.1.0'"))
            assertTrue(yml.contains("api-version: '26.4'"))
            assertTrue(yml.contains("org.jetbrains.kotlin:kotlin-stdlib:2.4.20"))
            assertNull("sharedExtra must stay out of paper", zip.getEntry("demo/SharedExtraKt.class"))
            assertNull("modMain must stay out of paper", zip.getEntry("demo/SharedMod.class"))
            assertNotNull("gameMain NMS must compile into paper", zip.getEntry("demo/SharedGameNms.class"))
            assertNotNull("pluginMain must compile into paper", zip.getEntry("demo/SharedPlugin.class"))
            assertNotNull("bukkit CraftBukkit bridge must compile into paper", zip.getEntry("demo/BukkitBridgeKt.class"))
        }

        val spigotJar = jar(projectDir, libs, "-spigot-")
        ZipFile(spigotJar).use { zip ->
            val yml = read(zip, "plugin.yml")
            assertTrue(yml.contains("main: demo.SpigotPlugin"))
            assertTrue(yml.contains("version: '0.1.0'"))
            assertTrue(yml.contains("org.jetbrains.kotlin:kotlin-stdlib:2.4.20"))
            assertNull("modMain must stay out of spigot", zip.getEntry("demo/SharedMod.class"))
            assertNotNull("gameMain NMS must compile into spigot", zip.getEntry("demo/SharedGameNms.class"))
            assertNotNull("pluginMain must compile into spigot", zip.getEntry("demo/SharedPlugin.class"))
            assertNotNull("bukkit CraftBukkit bridge must compile into spigot", zip.getEntry("demo/BukkitBridgeKt.class"))
        }

        val neoJar = jar(projectDir, libs, "-neoforge-")
        ZipFile(neoJar).use { zip ->
            val toml = read(zip, "META-INF/neoforge.mods.toml")
            assertTrue(toml.contains("modId = \"smoke_mod\""))
            assertTrue(toml.contains("version = \"0.1.0\""))
            assertNotNull(zip.getEntry("META-INF/jarjar/kotlin-stdlib-2.4.20.jar"))
            assertNotNull(zip.getEntry("demo/SharedGameNms.class"))
            assertNotNull(zip.getEntry("demo/SharedMod.class"))
            assertNull(zip.getEntry("demo/SharedPlugin.class"))
        }

        val forgeJar = jar(projectDir, libs, "-forge-")
        ZipFile(forgeJar).use { zip ->
            val toml = read(zip, "META-INF/mods.toml")
            assertTrue(toml.contains("modLoader = \"javafml\""))
            assertTrue(toml.contains("modId = \"smoke_mod\""))
            assertTrue(toml.contains("version = \"0.1.0\""))
            assertNotNull(zip.getEntry("META-INF/jarjar/kotlin-stdlib-2.4.20.jar"))
            assertNotNull(zip.getEntry("demo/SharedGameNms.class"))
            assertNotNull(zip.getEntry("demo/SharedMod.class"))
            assertNull(zip.getEntry("demo/SharedPlugin.class"))
        }

        val spongeJar = jar(projectDir, libs, "-sponge-")
        ZipFile(spongeJar).use { zip ->
            val meta = read(zip, "META-INF/sponge_plugins.json")
            assertTrue(meta.contains("\"id\": \"smoke_mod\""))
            assertTrue(meta.contains("\"entrypoint\": \"demo.SpongeInit\""))
            assertTrue(meta.contains("\"version\": \"0.1.0\""))
            assertNotNull(zip.getEntry("kotlin/jvm/internal/Intrinsics.class"))
            assertNull(zip.getEntry("module-info.class"))
            assertNotNull(zip.getEntry("demo/SharedGameNms.class"))
            assertNotNull(zip.getEntry("demo/SharedPlugin.class"))
            assertNull(zip.getEntry("demo/SharedMod.class"))
            assertNull(zip.getEntry("demo/BukkitBridgeKt.class"))
        }
    }

    @Test
    fun `paper-only project configures without requiring spigot pin or modId`() {
        val projectDir = tmp.newFolder("paper-only-${System.nanoTime()}")
        write(
            projectDir,
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    mavenCentral()
                    gradlePluginPortal()
                }
                includeBuild("${pluginDirPath()}")
            }
            rootProject.name = "paper_only"
            """.trimIndent(),
        )
        write(
            projectDir,
            "build.gradle.kts",
            """
            plugins { id("io.github.dawncraft.mmp") }
            version = "0.1.0"
            minecraft {
                minecraftVersion = "26.4"
                paper { version = "64-alpha" }
            }
            """.trimIndent(),
        )

        val result = runner(projectDir, "mmpPrintModel", "--console=plain")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":mmpPrintModel")?.outcome)
        assertTrue(result.output.contains("TARGET paper"))
        assertTrue(result.output.contains("'pluginMain' dependsOn=['gameMain']"))
        assertTrue(result.output.contains("'bukkitMain' dependsOn=['pluginMain']"))
        assertTrue(!result.output.contains("'modMain'"))
        assertTrue(!result.output.contains("'proxyMain'"))
    }

    @Test
    fun `configuration rejects an invalid mod id`() {
        val projectDir = writeProject(modId = "Invalid Id!")

        val result = runner(projectDir, "help", "--console=plain")
            .buildAndFail()

        assertTrue(
            "expected invalid-modId failure, got: ${result.output}",
            result.output.contains("Invalid modId"),
        )
    }

    @Test
    fun `unknown resource token fails the build`() {
        val projectDir = writeProject()
        write(projectDir, "src/fabricMain/resources/token-probe.txt", "probe = ${'$'}{TYPO}\n")

        val result = runner(projectDir, "fabricProcessResources", "--console=plain")
            .buildAndFail()

        assertTrue(
            "expected unknown-token failure, got: ${result.output}",
            result.output.contains("Unknown resource token") && result.output.contains("VERSION"),
        )
    }

    @Test
    fun `side isolation check fails on forbidden client and dedicated references`() {
        val projectDir = writeProject()

        write(
            projectDir,
            "src/gameMain/kotlin/demo/BadClientInGame.kt",
            """
            package demo
            fun badGameClient(): String = net.minecraft.client.Minecraft::class.java.simpleName
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/gameMain/kotlin/demo/BadDedicatedInGame.kt",
            """
            package demo
            import net.minecraft.server.dedicated.DedicatedServer
            fun badGameDedicated(): String = DedicatedServer::class.java.simpleName
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/pluginMain/kotlin/demo/BadClientInPlugin.kt",
            """
            package demo
            fun badPluginClient(): String = net.minecraft.client.Minecraft::class.java.simpleName
            """.trimIndent(),
        )

        val result = runner(projectDir, "mmpCheckSideIsolation", "--console=plain")
            .buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":mmpCheckSideIsolation")?.outcome)
        assertTrue(result.output.contains("BadClientInGame.kt"))
        assertTrue(result.output.contains("BadDedicatedInGame.kt"))
        assertTrue(result.output.contains("BadClientInPlugin.kt"))
    }

    private fun writeProject(modId: String = "smoke_mod"): File {
        val projectDir = tmp.newFolder("mod-${System.nanoTime()}")

        write(
            projectDir,
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    mavenCentral()
                    gradlePluginPortal()
                }
                includeBuild("${pluginDirPath()}")
            }
            rootProject.name = "smoke_mod"
            """.trimIndent(),
        )

        write(
            projectDir,
            "build.gradle.kts",
            """
            plugins {
                id("io.github.dawncraft.mmp")
            }
            group = "io.github.dawncraft"
            version = "0.1.0"
            minecraft {
                minecraftVersion = "26.4"
                modId = "$modId"
                fabric {
                    version = "0.20.1"
                    adapterVersion = "1.14.1+kotlin.2.4.20"
                }
                neoforge { version = "0.24-beta" }
                forge { version = "67.0.4" }
                paper { version = "64-alpha" }
                spigot { version = "R0.1-SNAPSHOT" }
                sponge {
                    version = "22.0.0-SNAPSHOT"
                    vanillaBuild = "22.0.0-RC2952"
                }
            }
            kotlin {
                val sharedExtra = sourceSets.create("sharedExtra") {
                    dependsOn(sourceSets["modMain"])
                }
                targets.matching { it.name == "fabric" || it.name == "forge" || it.name == "neoforge" }
                    .configureEach { compilations.getByName("main").defaultSourceSet.dependsOn(sharedExtra) }
            }
            """.trimIndent(),
        )

        write(
            projectDir,
            "src/commonMain/kotlin/demo/Platform.kt",
            """
            package demo
            expect fun platformName(): String
            fun greet(): String = "hello from " + platformName()
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/gameMain/kotlin/demo/SharedGameNms.kt",
            """
            package demo
            import net.minecraft.network.chat.Component
            import net.minecraft.server.MinecraftServer
            import net.minecraft.server.level.ServerPlayer

            object SharedGameNms {
                fun summary(server: MinecraftServer): String =
                    server.serverModName + ":" + server.tickCount
                fun notify(player: ServerPlayer, msg: String) {
                    player.sendSystemMessage(Component.literal(msg))
                }
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/modMain/kotlin/demo/SharedMod.kt",
            """
            package demo
            import net.minecraft.client.Minecraft

            object SharedMod {
                fun clientClassName(): String = Minecraft::class.java.simpleName
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/pluginMain/kotlin/demo/SharedPlugin.kt",
            """
            package demo
            import net.minecraft.server.dedicated.DedicatedServer

            object SharedPlugin {
                fun dedicatedSummary(server: DedicatedServer): String = SharedGameNms.summary(server)
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/bukkitMain/kotlin/demo/BukkitBridge.kt",
            """
            package demo
            import net.minecraft.server.MinecraftServer
            import net.minecraft.server.level.ServerPlayer
            import org.bukkit.Server
            import org.bukkit.craftbukkit.CraftServer
            import org.bukkit.craftbukkit.entity.CraftPlayer
            import org.bukkit.entity.Player

            fun Server.nmsServer(): MinecraftServer = (this as CraftServer).server
            fun Player.nmsPlayer(): ServerPlayer = (this as CraftPlayer).handle
            fun Server.sharedSummary(): String = SharedGameNms.summary(nmsServer())
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/sharedExtra/kotlin/demo/SharedExtra.kt",
            """
            package demo
            fun sharedExtra(): String = platformName() + "-extra-" + SharedMod.clientClassName()
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/fabricMain/kotlin/demo/PlatformActual.kt",
            """
            package demo
            import net.minecraft.server.MinecraftServer
            actual fun platformName(): String = "fabric"
            class FabricInit {
                fun onInitialize() { println(greet() + " " + sharedExtra()) }
                fun checkNms(server: MinecraftServer): String = SharedGameNms.summary(server)
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/neoforgeMain/kotlin/demo/PlatformActual.kt",
            """
            package demo
            import net.minecraft.server.MinecraftServer
            actual fun platformName(): String = "neoforge"
            fun neoNms(server: MinecraftServer): String = SharedGameNms.summary(server)
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/forgeMain/kotlin/demo/PlatformActual.kt",
            """
            package demo
            import net.minecraft.server.MinecraftServer
            actual fun platformName(): String = "forge"
            fun forgeNms(server: MinecraftServer): String = SharedGameNms.summary(server)
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/paperMain/kotlin/demo/PlatformActual.kt",
            """
            package demo
            import ca.spottedleaf.moonrise.patches.chunk_system.player.ChunkSystemServerPlayer
            import org.bukkit.Server
            import org.bukkit.entity.Player
            actual fun platformName(): String = "paper"
            class PaperPlugin {
                fun onLoad(server: Server) { println(greet() + " " + server.sharedSummary()) }
                fun isPaperRealPlayer(player: Player): Boolean =
                    (player.nmsPlayer() as ChunkSystemServerPlayer).`moonrise${'$'}isRealPlayer`()
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/spigotMain/kotlin/demo/PlatformActual.kt",
            """
            package demo
            import org.bukkit.Server
            import org.bukkit.entity.Player
            actual fun platformName(): String = "spigot"
            class SpigotPlugin {
                fun onLoad(server: Server) { println(greet() + " " + server.sharedSummary()) }
                fun hasCookieConn(player: Player): Boolean =
                    player.nmsPlayer().transferCookieConnection != null
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/spongeMain/kotlin/demo/PlatformActual.kt",
            """
            package demo
            import net.minecraft.server.MinecraftServer
            import net.minecraft.server.dedicated.DedicatedServer
            actual fun platformName(): String = "sponge"
            class SpongeInit {
                fun onConstruct() { println(greet()) }
                fun spongeNms(server: MinecraftServer): String = SharedGameNms.summary(server)
                fun dedicated(server: DedicatedServer): String = SharedPlugin.dedicatedSummary(server)
            }
            """.trimIndent(),
        )

        write(
            projectDir,
            "src/fabricMain/resources/fabric.mod.json",
            """
            {
              "schemaVersion": 1,
              "id": "smoke_mod",
              "version": "${'$'}{VERSION}",
              "name": "Smoke Mod",
              "environment": "*",
              "entrypoints": {
                "main": ["demo.FabricInit"]
              },
              "depends": {
                "fabricloader": ">=0.20",
                "minecraft": "${'$'}{MC_VERSION}"
              },
              "jars": [
                { "file": "META-INF/jars/fabric-language-kotlin-${'$'}{FLK_VERSION}.jar" }
              ]
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/forgeMain/resources/META-INF/mods.toml",
            """
            modLoader = "javafml"
            loaderVersion = "[67,)"
            license = "MIT"

            [[mods]]
            modId = "smoke_mod"
            version = "${'$'}{VERSION}"
            displayName = "Smoke Mod"
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/neoforgeMain/resources/META-INF/neoforge.mods.toml",
            """
            license = "MIT"

            [[mods]]
            modId = "smoke_mod"
            version = "${'$'}{VERSION}"
            displayName = "Smoke Mod"
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/paperMain/resources/plugin.yml",
            """
            name: smoke_mod
            version: '${'$'}{VERSION}'
            main: demo.PaperPlugin
            api-version: '${'$'}{MC_VERSION}'
            libraries:
              - 'org.jetbrains.kotlin:kotlin-stdlib:${'$'}{KOTLIN_VERSION}'
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/spigotMain/resources/plugin.yml",
            """
            name: smoke_mod
            version: '${'$'}{VERSION}'
            main: demo.SpigotPlugin
            api-version: '${'$'}{MC_VERSION}'
            libraries:
              - 'org.jetbrains.kotlin:kotlin-stdlib:${'$'}{KOTLIN_VERSION}'
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/spongeMain/resources/META-INF/sponge_plugins.json",
            """
            {
              "loader": { "name": "java_plain", "version": "1.0" },
              "license": "MIT",
              "plugins": [
                {
                  "id": "smoke_mod",
                  "name": "Smoke Mod",
                  "version": "${'$'}{VERSION}",
                  "entrypoint": "demo.SpongeInit",
                  "dependencies": [
                    { "id": "spongeapi", "version": "22.0.0", "load-order": "AFTER" }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        return projectDir
    }

    private fun runner(projectDir: File, vararg args: String): GradleRunner {
        val gradleHome = System.getProperty("mmp.gradleUserHome")?.takeIf { it.isNotBlank() }
        val fullArgs = buildList {
            if (gradleHome != null) {
                add("-g")
                add(gradleHome)
            }
            addAll(args)
        }
        return GradleRunner.create()
            .withProjectDir(projectDir)
            .withArguments(fullArgs)
    }

    private fun jar(projectDir: File, libs: List<String>, infix: String): File =
        projectDir.resolve("build/libs/${libs.first { it.contains(infix) }}")

    private fun read(zip: ZipFile, entry: String): String =
        zip.getInputStream(zip.getEntry(entry)).readBytes().decodeToString()

    private fun pluginDirPath(): String =
        File(System.getProperty("plugin.dir")).absolutePath.replace('\\', '/')

    private fun write(projectDir: File, relativePath: String, content: String) {
        val file = projectDir.resolve(relativePath)
        file.parentFile.mkdirs()
        file.writeText(content)
    }
}
