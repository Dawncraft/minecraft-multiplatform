package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.FmlConfigMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FmlConfigsTest {

    private val forgeUserdev = """
        {
          "spec": 1,
          "runs": {
            "client": {
              "name": "client",
              "main": "net.minecraftforge.bootstrap.ForgeBootstrap",
              "args": ["--gameDir", ".", "--launchTarget", "forge_userdev_client",
                        "--version", "MOD_DEV", "--assetIndex", "{asset_index}",
                        "--assetsDir", "{assets_root}"],
              "jvmArgs": ["-Djava.net.preferIPv6Addresses=system",
                          "-XX:+UseCompactObjectHeaders",
                          "-XX:StackShadowPages\u003d32"],
              "env": { "MCP_MAPPINGS": "{mcp_mappings}" }
            },
            "server": {
              "name": "server",
              "main": "net.minecraftforge.bootstrap.ForgeBootstrap",
              "args": ["--gameDir", ".", "--launchTarget", "forge_userdev_server"],
              "jvmArgs": ["-XX:StackShadowPages\u003d32"]
            }
          }
        }
    """.trimIndent()

    @Test
    fun `parseRun reads Forge userdev client template including env`() {
        val run = FmlConfigMeta.parseRun(forgeUserdev, "client")!!
        assertEquals("net.minecraftforge.bootstrap.ForgeBootstrap", run.main)
        assertEquals(
            listOf(
                "--gameDir", ".", "--launchTarget", "forge_userdev_client",
                "--version", "MOD_DEV", "--assetIndex", "{asset_index}", "--assetsDir", "{assets_root}",
            ),
            run.args,
        )
        assertEquals(mapOf("MCP_MAPPINGS" to "{mcp_mappings}"), run.env)
    }

    @Test
    fun `string values are JSON-unescaped`() {
        val run = FmlConfigMeta.parseRun(forgeUserdev, "server")!!
        assertEquals(listOf("-XX:StackShadowPages=32"), run.jvmArgs)
    }

    @Test
    fun `substitute replaces whole braced tokens`() {
        val out = FmlConfigMeta.substitute(
            listOf("--assetIndex", "{asset_index}", "--assetsDir", "{assets_root}"),
            mapOf("asset_index" to "34", "assets_root" to "C:/mc assets"),
        )
        assertEquals(listOf("--assetIndex", "34", "--assetsDir", "C:/mc assets"), out)
    }

    @Test
    fun `unknown sides and missing sections parse to null`() {
        assertNull(FmlConfigMeta.parseRun(forgeUserdev, "datagen"))
        assertNull(FmlConfigMeta.parseRun("""{"nope": 1}""", "client"))
        assertNull(FmlConfigMeta.parseRun("""{"runs": [1]}""", "client"))
    }

    @Test
    fun `parseFlatRuns parses Forge metadata launcher runs json including props`() {
        val runsJson = """
            {
              "data": {
                "main": "net.minecraftforge.bootstrap.ForgeBootstrap",
                "args": ["--launchTarget", "forge_userdev_data"],
                "jvmArgs": ["-XX:StackShadowPages=32"],
                "props": { "forge.enableGameTest": "true" }
              }
            }
        """.trimIndent()
        val run = FmlConfigMeta.parseFlatRuns(runsJson, "data")!!
        assertEquals("net.minecraftforge.bootstrap.ForgeBootstrap", run.main)
        assertEquals(listOf("--launchTarget", "forge_userdev_data"), run.args)
        assertEquals(mapOf("forge.enableGameTest" to "true"), run.props)
    }

    @Test
    fun `parseModdevLibraries merges modules and libraries without false matches`() {
        val moddevJson = """
            {
              "spec": 2,
              "mcp": "net.neoforged:neoform:26.3-1:mappings@txt",
              "modules": ["cpw.mods:bootstraplauncher:2.0.2", "cpw.mods:securejarhandler:3.0.1"],
              "libraries": ["net.neoforged.fancymodloader:loader:12.0.1", "cpw.mods:bootstraplauncher:2.0.2"]
            }
        """.trimIndent()
        assertEquals(
            listOf(
                "cpw.mods:bootstraplauncher:2.0.2",
                "cpw.mods:securejarhandler:3.0.1",
                "net.neoforged.fancymodloader:loader:12.0.1",
            ),
            FmlConfigMeta.parseModdevLibraries(moddevJson),
        )
    }
}
