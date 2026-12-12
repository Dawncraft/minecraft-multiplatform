package io.github.dawncraft.mmp

import com.google.gson.JsonParser
import io.github.dawncraft.mmp.internal.HostOs
import io.github.dawncraft.mmp.internal.MojangVersionMeta
import io.github.dawncraft.mmp.internal.OsFamily
import io.github.dawncraft.mmp.internal.PaperFillMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonAndMetadataTest {

    @Test
    fun `mojang rules filter OS-specific and feature-gated entries accurately`() {
        val winOnly = JsonParser.parseString("""[{"action": "allow", "os": {"name": "windows"}}]""").asJsonArray
        assertTrue(HostOs.allowsMojangRules(winOnly, OsFamily.WINDOWS, "x86_64"))
        assertFalse(HostOs.allowsMojangRules(winOnly, OsFamily.LINUX, "x86_64"))

        val nonMac = JsonParser.parseString(
            """[{"action": "allow"}, {"action": "disallow", "os": {"name": "osx"}}]"""
        ).asJsonArray
        assertTrue(HostOs.allowsMojangRules(nonMac, OsFamily.WINDOWS, "x86_64"))
        assertFalse(HostOs.allowsMojangRules(nonMac, OsFamily.MACOS, "arm64"))

        val demoOnly = JsonParser.parseString(
            """[{"action": "allow", "features": {"is_demo_user": true}}]"""
        ).asJsonArray
        assertFalse(HostOs.allowsMojangRules(demoOnly, OsFamily.WINDOWS, "x86_64"))
    }

    @Test
    fun `mojang version parser separates shared vs client-only compile coordinates per OS`() {
        val versionJson = """
            {
              "assetIndex": {"id": "26", "url": "https://example.com/26.json", "sha1": "abc", "size": 10},
              "downloads": {
                "client": {"url": "https://example.com/client.jar", "sha1": "c1", "size": 100},
                "server": {"url": "https://example.com/server.jar", "sha1": "s1", "size": 100}
              },
              "libraries": [
                {"name": "com.mojang:brigadier:1.3.11"},
                {"name": "org.lwjgl:lwjgl:3.4.1"},
                {
                  "name": "org.lwjgl:lwjgl:3.4.1:natives-windows",
                  "rules": [{"action": "allow", "os": {"name": "windows"}}]
                },
                {
                  "name": "org.lwjgl:lwjgl:3.4.1:natives-linux",
                  "rules": [{"action": "allow", "os": {"name": "linux"}}]
                }
              ]
            }
        """.trimIndent()

        val info = MojangVersionMeta.parseVersionInfo(versionJson, OsFamily.WINDOWS, "x86_64")
        assertEquals(listOf("com.mojang:brigadier:1.3.11"), info.sharedCompileCoordinates)
        assertEquals(listOf("org.lwjgl:lwjgl:3.4.1"), info.clientOnlyCompileCoordinates)
        assertEquals(
            listOf(
                "com.mojang:brigadier:1.3.11@jar",
                "org.lwjgl:lwjgl:3.4.1@jar",
                "org.lwjgl:lwjgl:3.4.1:natives-windows@jar",
            ),
            info.runtimeCoordinates,
        )
    }

    @Test
    fun `paper fill v3 parser extracts server default download and sha256`() {
        val fillJson = """
            {
              "id": 157,
              "downloads": {
                "server:default": {
                  "name": "paper-26.3-157.jar",
                  "checksums": { "sha256": "deadbeef" },
                  "url": "https://fill-data.papermc.io/v1/objects/paper-26.3-157.jar"
                }
              }
            }
        """.trimIndent()
        val parsed = PaperFillMeta.parseBuildDownload(fillJson)
        assertEquals("https://fill-data.papermc.io/v1/objects/paper-26.3-157.jar", parsed.url)
        assertEquals("deadbeef", parsed.sha256)
    }
}
