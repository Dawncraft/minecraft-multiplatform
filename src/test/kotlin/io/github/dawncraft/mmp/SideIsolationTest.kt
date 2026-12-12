package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.SideIsolation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SideIsolationTest {

    private val gameForbidden = listOf("net.minecraft.client", "net.minecraft.server.dedicated")

    @Test
    fun `detects both imports and fully qualified forbidden references`() {
        val source = """
            package demo
            import net.minecraft.server.MinecraftServer
            import net.minecraft.client.Minecraft
            fun a() = net.minecraft.server.dedicated.DedicatedServer::class.java
            fun b() = net.minecraft.client.gui.screens.Screen::class.java
        """.trimIndent()

        val violations = SideIsolation.findViolations(source, gameForbidden)
        assertEquals(3, violations.size)
        assertEquals(3, violations[0].line)
        assertEquals("net.minecraft.client", violations[0].prefix)
        assertEquals(4, violations[1].line)
        assertEquals("net.minecraft.server.dedicated", violations[1].prefix)
        assertEquals(5, violations[2].line)
        assertEquals("net.minecraft.client", violations[2].prefix)
    }

    @Test
    fun `allows logical server classes in gameMain`() {
        val source = """
            package demo
            import net.minecraft.server.MinecraftServer
            import net.minecraft.server.level.ServerLevel
            import net.minecraft.server.level.ServerPlayer
            fun ok(server: MinecraftServer, level: ServerLevel, player: ServerPlayer) = player.name
        """.trimIndent()

        assertTrue(SideIsolation.findViolations(source, gameForbidden).isEmpty())
    }

    @Test
    fun `ignores comments, strings, raw strings, and char literals`() {
        val source = """
            package demo
            // import net.minecraft.client.Minecraft
            /*
             * /* nested net.minecraft.server.dedicated.DedicatedServer */
             * net.minecraft.client.Minecraft
             */
            val q = '"'
            val s = "net.minecraft.client.Minecraft"
            val raw = ${"\"\"\""}
                net.minecraft.server.dedicated.DedicatedServer
            ${"\"\"\""}
        """.trimIndent()

        assertTrue(SideIsolation.findViolations(source, gameForbidden).isEmpty())
    }

    @Test
    fun `detects same-package declaration without trailing dot while allowing distinct suffixed packages`() {
        val badPkg = """
            package net.minecraft.client
            class SneakyClientAccess
        """.trimIndent()
        val violations = SideIsolation.findViolations(badPkg, gameForbidden)
        assertEquals(1, violations.size)
        assertEquals("net.minecraft.client", violations[0].prefix)

        val safePkg = """
            package net.minecraft.client_bridge
            class SafeBridge
        """.trimIndent()
        assertTrue(SideIsolation.findViolations(safePkg, gameForbidden).isEmpty())
    }
}
