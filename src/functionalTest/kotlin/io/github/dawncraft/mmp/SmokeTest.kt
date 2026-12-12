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
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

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
        assertTrue("KGP duplicate jvm() target error must be suppressed, got:\n${result.output}", !result.output.contains("Kotlin Target Already Declared"))
        assertTrue("KGP internal properties warning must be suppressed, got:\n${result.output}", !result.output.contains("Usage of Internal Kotlin Gradle Plugin Properties Detected"))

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
        val projectDir = newTestProject(
            name = "paper_only",
            buildKts = """
                plugins { id("io.github.dawncraft.mmp") }
                version = "0.1.0"
                minecraft {
                    minecraftVersion = "26.4"
                    paper { version = "64-alpha" }
                }
            """.trimIndent(),
        )

        val result = runner(projectDir, "mmpPrintModel", "--console=plain").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":mmpPrintModel")?.outcome)
        assertTrue(result.output.contains("TARGET paper"))
        assertTrue(result.output.contains("'pluginMain' dependsOn=['gameMain']"))
        assertTrue(result.output.contains("'bukkitMain' dependsOn=['pluginMain']"))
        assertTrue(!result.output.contains("'modMain'"))
        assertTrue(!result.output.contains("'proxyMain'"))
    }

    @Test
    fun `bungeecord-only project resolves dependencies and side isolation check is incremental`() {
        val projectDir = newTestProject(
            name = "bungee_only",
            buildKts = """
                plugins { id("io.github.dawncraft.mmp") }
                version = "0.1.0"
                minecraft {
                    minecraftVersion = "26.4"
                    bungeecord { version = "1.21-R0.4" }
                }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/bungeecordMain/kotlin/demo/BungeeEntry.kt",
            """
            package demo
            import net.md_5.bungee.api.plugin.Plugin
            class BungeeEntry : Plugin()
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/bungeecordMain/resources/bungee.yml",
            "name: bungee_only\nmain: demo.BungeeEntry\nversion: '\${VERSION}'\n",
        )

        val first = runner(projectDir, "assemble", "check", "--stacktrace", "--console=plain").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":assemble")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, first.task(":mmpCheckSideIsolation")?.outcome)

        val second = runner(projectDir, "check", "--console=plain").build()
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":mmpCheckSideIsolation")?.outcome)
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

    @Test
    fun `shared AW, Forge AT, NeoForge AT and interface injection, and Fabric ClassTweaker compile and package`() {
        val projectDir = newTestProject(
            name = "at_aw_mod",
            buildKts = """
                plugins { id("io.github.dawncraft.mmp") }
                group = "io.github.dawncraft"
                version = "0.1.0"
                minecraft {
                    minecraftVersion = "26.4"
                    modId = "at_aw_mod"
                    mods {
                        accessWidener = file("src/modMain/resources/at_aw_mod.accesswidener")
                    }
                    fabric {
                        version = "0.20.1"
                        adapterVersion = "1.14.1+kotlin.2.4.20"
                        classTweaker = file("src/fabricMain/resources/at_aw_mod.classtweaker")
                    }
                    forge {
                        version = "67.0.4"
                        accessTransformers.from("src/forgeMain/resources/META-INF/accesstransformer.cfg")
                    }
                    neoforge {
                        version = "0.24-beta"
                        accessTransformers.from("src/neoforgeMain/resources/META-INF/accesstransformer.cfg")
                        interfaceInjectionData.from("src/neoforgeMain/resources/interfaces.json")
                    }
                }
            """.trimIndent(),
        )

        write(
            projectDir,
            "src/modMain/resources/at_aw_mod.accesswidener",
            "accessWidener v2 official\naccessible field net/minecraft/world/level/block/Block defaultBlockState Lnet/minecraft/world/level/block/state/BlockState;\n",
        )
        write(
            projectDir,
            "src/fabricMain/resources/at_aw_mod.classtweaker",
            "classTweaker v1 official\naccessible field net/minecraft/world/level/block/Block item Lnet/minecraft/world/item/Item;\ninject-interface net/minecraft/world/level/block/Block demo/FabricBlockMarker\n",
        )
        write(projectDir, "src/forgeMain/resources/META-INF/accesstransformer.cfg", "public net.minecraft.world.level.block.Block item\n")
        write(projectDir, "src/neoforgeMain/resources/META-INF/accesstransformer.cfg", "public net.minecraft.world.level.block.Block item\n")
        write(projectDir, "src/neoforgeMain/resources/interfaces.json", """{"net/minecraft/world/item/Item": ["demo/NeoItemMarker"]}""")

        write(
            projectDir,
            "src/modMain/kotlin/demo/SharedAccess.kt",
            """
            package demo
            import net.minecraft.world.level.block.Block
            import net.minecraft.world.level.block.state.BlockState

            interface FabricBlockMarker { fun fabricTag(): String = "fabric" }
            fun readSharedPrivateField(block: Block): BlockState = block.defaultBlockState
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/fabricMain/kotlin/demo/FabricAccess.kt",
            """
            package demo
            import net.minecraft.world.item.Item
            import net.minecraft.world.level.block.Block

            fun checkFabric(block: Block): Pair<Item?, String> {
                val marker: FabricBlockMarker = block
                return block.item to marker.fabricTag()
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/forgeMain/kotlin/demo/ForgeAccess.kt",
            """
            package demo
            import net.minecraft.world.item.Item
            import net.minecraft.world.level.block.Block

            fun checkForge(block: Block): Item? = block.item
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/neoforgeMain/kotlin/demo/NeoAccess.kt",
            """
            package demo
            import net.minecraft.world.item.Item
            import net.minecraft.world.level.block.Block

            interface NeoItemMarker { fun neoTag(): String = "neoforge" }
            fun checkNeo(block: Block, item: Item): Pair<Item?, String> {
                val marker: NeoItemMarker = item
                return block.item to marker.neoTag()
            }
            """.trimIndent(),
        )
        writeModDescriptors(projectDir, "at_aw_mod")

        val first = runner(projectDir, "--configuration-cache", "assemble", "check", "--stacktrace", "--console=plain").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":assemble")?.outcome)
        // First run materializes project-local transformed repositories under build/mmp; subsequent steady-state runs reuse the cache.
        val second = runner(projectDir, "--configuration-cache", "assemble", "check", "--stacktrace", "--console=plain").build()
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":assemble")?.outcome)
        val third = runner(projectDir, "--configuration-cache", "assemble", "check", "--stacktrace", "--console=plain").build()
        assertEquals(TaskOutcome.UP_TO_DATE, third.task(":assemble")?.outcome)
        assertTrue("expected configuration cache reuse, got:\n${third.output}", third.output.contains("Reusing configuration cache"))

        val libs = projectDir.resolve("build/libs").listFiles().orEmpty().map { it.name }
        ZipFile(jar(projectDir, libs, "-fabric-")).use { zip ->
            val fmj = read(zip, "fabric.mod.json")
            assertTrue("fabric.mod.json must point to merged classtweaker, got: $fmj", fmj.contains("\"accessWidener\": \"at_aw_mod-mmp.classtweaker\""))
            val mergedCt = read(zip, "at_aw_mod-mmp.classtweaker")
            assertTrue(mergedCt.contains("defaultBlockState"))
            assertTrue(mergedCt.contains("inject-interface net/minecraft/world/level/block/Block demo/FabricBlockMarker"))
        }
        ZipFile(jar(projectDir, libs, "-forge-")).use { zip ->
            val at = read(zip, "META-INF/accesstransformer.cfg")
            assertTrue("Forge AT must contain translated shared rule, got: $at", at.contains("public net.minecraft.world.level.block.Block defaultBlockState"))
            assertTrue("Forge AT must contain Forge-specific rule, got: $at", at.contains("public net.minecraft.world.level.block.Block item"))
        }
        ZipFile(jar(projectDir, libs, "-neoforge-")).use { zip ->
            val toml = read(zip, "META-INF/neoforge.mods.toml")
            assertTrue("neoforge.mods.toml must declare shared AT, got: $toml", toml.contains("META-INF/mmp-shared-at.cfg"))
            val sharedAt = read(zip, "META-INF/mmp-shared-at.cfg")
            assertTrue(sharedAt.contains("public net.minecraft.world.level.block.Block defaultBlockState"))
        }
    }

    @Test
    fun `shared classTweaker with inject-interface fails clearly when Forge is enabled`() {
        val projectDir = newTestProject(
            name = "forge_ii_reject",
            buildKts = """
                plugins { id("io.github.dawncraft.mmp") }
                version = "0.1.0"
                minecraft {
                    minecraftVersion = "26.4"
                    modId = "forge_ii_reject"
                    mods { classTweaker = file("src/modMain/resources/shared.classtweaker") }
                    forge { version = "67.0.4" }
                }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/modMain/resources/shared.classtweaker",
            "classTweaker v1 official\ninject-interface net/minecraft/world/level/block/Block demo/MyIface\n",
        )

        val result = runner(projectDir, "help", "--console=plain").buildAndFail()
        assertTrue(
            "expected Forge inject-interface rejection, got: ${result.output}",
            result.output.contains("inject-interface") && result.output.contains("Forge"),
        )
    }

    @Test
    fun `platform runs DSL configures DataGen, GameTest, overrides, and dynamic IDEA runs`() {
        val projectDir = newTestProject(
            name = "runs_dsl",
            buildKts = """
                plugins { id("io.github.dawncraft.mmp") }
                version = "0.1.0"
                minecraft {
                    minecraftVersion = "26.4"
                    modId = "runs_dsl"
                    fabric {
                        version = "0.20.1"
                        adapterVersion = "1.14.1+kotlin.2.4.20"
                        runs {
                            server { enabled = false }
                            client {
                                jvmArgs("-Dcustom.fabric=1")
                                environment("FAB_ENV", "yes")
                            }
                            datagen {
                                outputDir.set(file("src/modMain/generated"))
                            }
                        }
                    }
                    forge {
                        version = "67.0.4"
                        runs {
                            data { programArgs("--all", "--mod", "runs_dsl") }
                            gameTestServer { }
                        }
                    }
                    neoforge {
                        version = "0.24-beta"
                        runs {
                            clientData { outputDir.set(file("src/modMain/generated")) }
                            gameTestServer { }
                        }
                    }
                    paper {
                        version = "64-alpha"
                        runs {
                            server {
                                workingDir = "run/custom-paper"
                                systemProperty("paper.debug", "true")
                            }
                        }
                    }
                }
                tasks.register("verifyRuns") {
                    doLast {
                        val fabClient = tasks.named("fabricRunClient", JavaExec::class.java).get()
                        check("-Dcustom.fabric=1" in fabClient.jvmArgs)
                        check(fabClient.classpath.isEmpty)
                        check(fabClient.allJvmArgs.any { it.startsWith("@") && it.endsWith("fabricRunClient.args") })
                        check(fabClient.environment["FAB_ENV"] == "yes")
                        check(tasks.findByName("fabricRunServer") == null)

                        val fabDatagen = tasks.named("fabricRunDatagen", JavaExec::class.java).get()
                        check(fabDatagen.jvmArgs.any { it == "-Dfabric-api.datagen" })
                        check(fabDatagen.jvmArgs.any { it.startsWith("-Dfabric-api.datagen.output-dir=") })
                        check(fabDatagen.allJvmArgs.any { it.startsWith("@") && it.endsWith("fabricRunDatagen.args") })

                        val forgeClient = tasks.named("forgeRunClient", JavaExec::class.java).get()
                        check(forgeClient.classpath.isEmpty)
                        check(forgeClient.allJvmArgs.any { it.startsWith("@") && it.endsWith("forgeRunClient.args") })
                        check(forgeClient.systemProperties["net.minecraftforge.launcher.skip.assets"] == "true")
                        check(forgeClient.taskDependencies.getDependencies(forgeClient).any { it.name == "mmpDownloadAssets" })

                        val forgeServer = tasks.named("forgeRunServer", JavaExec::class.java).get()
                        check(forgeServer.systemProperties["terminal.jline"] == "false")

                        val neoClient = tasks.named("neoforgeRunClient", JavaExec::class.java).get()
                        check(neoClient.classpath.isEmpty)
                        check(neoClient.allJvmArgs.any { it.startsWith("@") && it.endsWith("neoforgeRunClient.args") })

                        val paperServer = tasks.named("paperRunServer", JavaExec::class.java).get()
                        check(paperServer.workingDir.name == "custom-paper")
                        check(paperServer.systemProperties["paper.debug"] == "true")

                        check(tasks.findByName("forgeRunData") != null)
                        check(tasks.findByName("forgeRunGameTestServer") != null)
                        check(tasks.findByName("neoforgeRunClientData") != null)
                        check(tasks.findByName("neoforgeRunGameTestServer") != null)
                    }
                }
            """.trimIndent(),
        )

        val result = runner(projectDir, "verifyRuns", "mmpGenIdeaRuns", "--console=plain").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyRuns")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":mmpGenIdeaRuns")?.outcome)

        val ideaDir = projectDir.resolve(".idea/runConfigurations")
        assertTrue(ideaDir.resolve("fabricRunClient.xml").isFile)
        assertTrue(!ideaDir.resolve("fabricRunServer.xml").isFile)
        assertTrue(ideaDir.resolve("fabricRunDatagen.xml").isFile)
        assertTrue(ideaDir.resolve("forgeRunData.xml").isFile)
        assertTrue(ideaDir.resolve("forgeRunGameTestServer.xml").isFile)
        assertTrue(ideaDir.resolve("neoforgeRunClientData.xml").isFile)
        assertTrue(ideaDir.resolve("neoforgeRunGameTestServer.xml").isFile)
        assertTrue(ideaDir.resolve("paperRunServer.xml").isFile)
    }

    @Test
    fun `unified packaging merges modInclude, JarJar metadata, fabric jars, and shaded relocations`() {
        val projectDir = newTestProject(
            name = "pkg_mod",
            buildKts = """
                plugins { id("io.github.dawncraft.mmp") }
                group = "io.github.dawncraft"
                version = "0.1.0"
                minecraft {
                    minecraftVersion = "26.4"
                    modId = "pkg_mod"
                    proxies {
                        relocate("org.jetbrains.annotations", "demo.proxy.annotations")
                    }
                    fabric {
                        version = "0.20.1"
                        adapterVersion = "1.14.1+kotlin.2.4.20"
                    }
                    forge { version = "67.0.4" }
                    neoforge { version = "0.24-beta" }
                    paper {
                        version = "64-alpha"
                        relocate("org.jetbrains.annotations", "demo.shaded.annotations")
                    }
                    velocity { version = "4.3.1" }
                }
                dependencies {
                    modInclude("org.jetbrains:annotations:24.1.0")
                    pluginShade("org.jetbrains:annotations:24.1.0")
                    proxyShade("org.jetbrains:annotations:24.1.0")
                }
            """.trimIndent(),
        )
        write(projectDir, "src/commonMain/kotlin/demo/Common.kt", "package demo\nfun hello() = \"hi\"\n")
        write(projectDir, "src/modMain/resources/override-check.txt", "source=modMain placeholder=\\\${LITERAL_PLAYER}\n")
        write(projectDir, "src/fabricMain/resources/override-check.txt", "source=fabricMain placeholder=\\\${LITERAL_PLAYER}\n")
        write(
            projectDir,
            "src/proxyMain/kotlin/demo/ProxyShared.kt",
            "package demo\nimport org.jetbrains.annotations.Nullable\n@Nullable fun proxyTag(): String? = hello()\n",
        )
        write(
            projectDir,
            "src/paperMain/kotlin/demo/PaperEntry.kt",
            """
            package demo
            import org.jetbrains.annotations.NotNull
            class PaperEntry {
                @NotNull fun tag(): String = hello()
            }
            """.trimIndent(),
        )
        writeModDescriptors(projectDir, "pkg_mod")
        write(
            projectDir,
            "src/paperMain/resources/plugin.yml",
            "name: pkg_mod\nversion: '${'$'}{VERSION}'\nmain: demo.PaperEntry\napi-version: '${'$'}{MC_VERSION}'\n",
        )

        val result = runner(projectDir, "assemble", "--stacktrace", "--console=plain").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":assemble")?.outcome)

        val libs = projectDir.resolve("build/libs").listFiles().orEmpty().map { it.name }
        ZipFile(jar(projectDir, libs, "-fabric-")).use { zip ->
            assertNotNull(zip.getEntry("META-INF/jars/annotations-24.1.0.jar"))
            assertNotNull(zip.getEntry("META-INF/jars/fabric-language-kotlin-1.14.1+kotlin.2.4.20.jar"))
            val fmj = read(zip, "fabric.mod.json")
            assertTrue(fmj.contains("META-INF/jars/annotations-24.1.0.jar"))
            assertTrue(fmj.contains("META-INF/jars/fabric-language-kotlin-1.14.1+kotlin.2.4.20.jar"))
            assertEquals("source=fabricMain placeholder=\${LITERAL_PLAYER}", read(zip, "override-check.txt").trim())
        }
        ZipFile(jar(projectDir, libs, "-forge-")).use { zip ->
            assertNotNull(zip.getEntry("META-INF/jarjar/annotations-24.1.0.jar"))
            assertNotNull(zip.getEntry("META-INF/jarjar/kotlin-stdlib-2.4.20.jar"))
            val meta = read(zip, "META-INF/jarjar/metadata.json")
            assertTrue(meta.contains("\"artifact\":\"kotlin-stdlib\""))
            assertTrue(meta.contains("\"artifact\":\"annotations\""))
            assertEquals("source=modMain placeholder=\${LITERAL_PLAYER}", read(zip, "override-check.txt").trim())
        }
        ZipFile(jar(projectDir, libs, "-neoforge-")).use { zip ->
            assertNotNull(zip.getEntry("META-INF/jarjar/annotations-24.1.0.jar"))
            val meta = read(zip, "META-INF/jarjar/metadata.json")
            assertTrue(meta.contains("\"artifact\":\"kotlin-stdlib\""))
            assertTrue(meta.contains("\"artifact\":\"annotations\""))
        }
        ZipFile(jar(projectDir, libs, "-paper-")).use { zip ->
            assertNull("original package must be relocated", zip.getEntry("org/jetbrains/annotations/NotNull.class"))
            assertNotNull("relocated package must exist", zip.getEntry("demo/shaded/annotations/NotNull.class"))
            assertNotNull(zip.getEntry("demo/PaperEntry.class"))
        }
        ZipFile(jar(projectDir, libs, "-velocity-")).use { zip ->
            assertNull(zip.getEntry("org/jetbrains/annotations/Nullable.class"))
            assertNotNull(zip.getEntry("demo/proxy/annotations/Nullable.class"))
            assertNotNull(zip.getEntry("demo/ProxySharedKt.class"))
        }
    }

    @Test
    fun `shared Java Mixin, Forge MixinConfigs manifest, and upstream transitive AT and AW work`() {
        val projectDir = newTestProject(
            name = "mixin_mod",
            buildKts = """
                plugins { id("io.github.dawncraft.mmp") }
                group = "io.github.dawncraft"
                version = "0.1.0"
                minecraft {
                    minecraftVersion = "26.4"
                    modId = "mixin_mod"
                    mods { mixinHotSwap = true }
                    fabric {
                        version = "0.20.1"
                        adapterVersion = "1.14.1+kotlin.2.4.20"
                    }
                    forge {
                        version = "67.0.4"
                        mixinConfigs.add("mixin_mod.mixins.json")
                    }
                    neoforge { version = "0.24-beta" }
                }
                kotlin {
                    sourceSets {
                        named("modMain") {
                            dependencies {
                                implementation(files("libs/upstream-mod.jar"))
                            }
                        }
                    }
                }
            """.trimIndent(),
        )

        val upstreamLibJar = projectDir.resolve("libs/upstream-mod.jar").apply { parentFile.mkdirs() }
        ZipOutputStream(upstreamLibJar.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("fabric.mod.json"))
            zos.write("""{"schemaVersion":1,"id":"upstream_lib","accessWidener":"upstream.accesswidener"}""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("upstream.accesswidener"))
            zos.write(
                """
                accessWidener v2 official
                transitive-accessible field net/minecraft/world/level/block/Block defaultBlockState Lnet/minecraft/world/level/block/state/BlockState;
                """.trimIndent().toByteArray()
            )
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/accesstransformer.cfg"))
            zos.write("public net.minecraft.world.level.block.Block defaultBlockState\n".toByteArray())
            zos.closeEntry()
        }

        write(
            projectDir,
            "src/modMain/java/demo/mixin/SharedBlockMixin.java",
            """
            package demo.mixin;
            import net.minecraft.world.level.block.Block;
            import org.spongepowered.asm.mixin.Mixin;

            @Mixin(Block.class)
            public abstract class SharedBlockMixin {
                public static String mixinMarker() { return "shared-java-mixin"; }
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/modMain/java/demo/mixin/BlockStateAccessor.java",
            """
            package demo.mixin;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(Block.class)
            public interface BlockStateAccessor {
                @Accessor("defaultBlockState")
                BlockState mmp${'$'}getDefaultState();
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/modMain/kotlin/demo/logic/UpstreamConsumer.kt",
            """
            package demo.logic
            import demo.mixin.BlockStateAccessor
            import net.minecraft.world.level.block.Block
            import net.minecraft.world.level.block.state.BlockState

            fun readFromUpstream(block: Block): BlockState = block.defaultBlockState
            fun readViaMixinAccessor(block: Block): BlockState = (block as BlockStateAccessor).`mmp${'$'}getDefaultState`()
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/modMain/kotlin/demo/client/ClientHelper.kt",
            """
            package demo.client
            import net.minecraft.client.Minecraft
            fun allowedClientRef(): String = Minecraft::class.java.simpleName
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/modMain/resources/mixin_mod.mixins.json",
            """{"required": true, "package": "demo.mixin", "mixins": ["SharedBlockMixin", "BlockStateAccessor"]}""",
        )
        writeModDescriptors(
            projectDir,
            modId = "mixin_mod",
            fabricExtraJson = "\"mixins\": [\"mixin_mod.mixins.json\"],",
            neoTomlExtra = "#[[mixins]]\n#config = \"commented_out.mixins.json\"\n[[mixins]]\nconfig = \"mixin_mod.mixins.json\"\n",
        )

        val ok = runner(projectDir, "-Didea.sync.active=true", "assemble", "check", "--stacktrace", "--console=plain").build()
        assertEquals(TaskOutcome.SUCCESS, ok.task(":assemble")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, ok.task(":check")?.outcome)

        val libs = projectDir.resolve("build/libs").listFiles().orEmpty().map { it.name }
        ZipFile(jar(projectDir, libs, "-fabric-")).use { zip ->
            assertNotNull("shared Java mixin must compile into fabric", zip.getEntry("demo/mixin/SharedBlockMixin.class"))
            assertNotNull("shared Java accessor must compile into fabric", zip.getEntry("demo/mixin/BlockStateAccessor.class"))
        }
        ZipFile(jar(projectDir, libs, "-forge-")).use { zip ->
            assertNotNull("shared Java mixin must compile into forge", zip.getEntry("demo/mixin/SharedBlockMixin.class"))
            assertNotNull("shared Java accessor must compile into forge", zip.getEntry("demo/mixin/BlockStateAccessor.class"))
            val manifest = read(zip, "META-INF/MANIFEST.MF")
            assertTrue("Forge MANIFEST.MF must declare MixinConfigs, got: $manifest", manifest.contains("MixinConfigs: mixin_mod.mixins.json"))
        }
        ZipFile(jar(projectDir, libs, "-neoforge-")).use { zip ->
            assertNotNull("shared Java mixin must compile into neoforge", zip.getEntry("demo/mixin/SharedBlockMixin.class"))
            assertNotNull("shared Java accessor must compile into neoforge", zip.getEntry("demo/mixin/BlockStateAccessor.class"))
        }
        val gradleHome = File(System.getProperty("mmp.gradleUserHome"))
        val mixinStub = gradleHome.resolve("caches/mmp/game/mmp-synthetic-repo/mmp/synthetic/mixin-contract/26.4/mixin-contract-26.4.jar")
        val extrasStub = gradleHome.resolve("caches/mmp/game/mmp-synthetic-repo/mmp/synthetic/mixinextras-contract/26.4/mixinextras-contract-26.4.jar")
        assertTrue("modMain IDE Mixin stub must be materialized during IDEA sync", mixinStub.isFile)
        assertTrue("modMain IDE MixinExtras stub must be materialized during IDEA sync", extrasStub.isFile)
    }

    private fun newTestProject(name: String, buildKts: String): File {
        val projectDir = tmp.newFolder("$name-${System.nanoTime()}")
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
            rootProject.name = "$name"
            """.trimIndent(),
        )
        write(projectDir, "build.gradle.kts", buildKts)
        return projectDir
    }

    private fun writeModDescriptors(
        projectDir: File,
        modId: String,
        fabricExtraJson: String = "",
        neoTomlExtra: String = "",
    ) {
        write(
            projectDir,
            "src/fabricMain/resources/fabric.mod.json",
            """
            {
              "schemaVersion": 1,
              "id": "$modId",
              "version": "${'$'}{VERSION}",
              "name": "$modId",
              "environment": "*",
              $fabricExtraJson
              "depends": { "fabricloader": ">=0.20", "minecraft": "${'$'}{MC_VERSION}" }
            }
            """.trimIndent(),
        )
        write(
            projectDir,
            "src/forgeMain/resources/META-INF/mods.toml",
            "modLoader = \"javafml\"\nloaderVersion = \"[67,)\"\nlicense = \"MIT\"\n[[mods]]\nmodId = \"$modId\"\nversion = \"${'$'}{VERSION}\"\ndisplayName = \"$modId\"\n",
        )
        write(
            projectDir,
            "src/neoforgeMain/resources/META-INF/neoforge.mods.toml",
            "license = \"MIT\"\n[[mods]]\nmodId = \"$modId\"\nversion = \"${'$'}{VERSION}\"\ndisplayName = \"$modId\"\n$neoTomlExtra",
        )
    }

    private fun writeProject(modId: String = "smoke_mod"): File {
        val projectDir = newTestProject(
            name = "smoke_mod",
            buildKts = """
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
