package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.SideJarDiff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SideJarDiffTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun zip(name: String, vararg entries: Pair<String, String>): File {
        val file = File(tmp.root, name)
        ZipOutputStream(file.outputStream()).use { zos ->
            entries.forEach { (path, content) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
        }
        return file
    }

    private fun names(jar: File): Set<String> =
        ZipFile(jar).use { z -> z.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toSet() }

    private fun clientJar() = zip(
        "client.jar",
        "net/minecraft/client/Minecraft.class" to "C1",
        "net/minecraft/client/gui/Screen.class" to "C2",
        "net/minecraft/server/MinecraftServer.class" to "S1",
        "net/minecraft/world/Level.class" to "W1",
        "assets/minecraft/lang/en_us.json" to "{}",
    )

    private fun serverJar() = zip(
        "server-classes.jar",
        "net/minecraft/server/MinecraftServer.class" to "S1",
        "net/minecraft/server/dedicated/DedicatedServer.class" to "S2",
        "net/minecraft/world/Level.class" to "W1",
    )

    @Test
    fun `entries filters by prefix and skips directories`() {
        val jar = tmp.newFile("dirs.jar")
        ZipOutputStream(jar.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("net/minecraft/server/")); zos.closeEntry()
            zos.putNextEntry(ZipEntry("net/minecraft/server/A.class")); zos.closeEntry()
        }
        assertEquals(setOf("net/minecraft/server/A.class"), SideJarDiff.entries(jar, "net/minecraft/server/"))
        assertEquals(emptySet<String>(), SideJarDiff.entries(jar, "net/minecraft/client/"))
    }

    @Test
    fun `filterJar removes prefix entries and preserves the rest`() {
        val view = tmp.newFile("client-view.jar")
        val removed = SideJarDiff.filterJar(clientJar(), view, "net/minecraft/server/")
        assertEquals(1, removed)
        assertEquals(
            setOf(
                "net/minecraft/client/Minecraft.class",
                "net/minecraft/client/gui/Screen.class",
                "net/minecraft/world/Level.class",
                "assets/minecraft/lang/en_us.json",
            ),
            names(view),
        )
    }

    @Test
    fun `mergeJoinedJar combines client and dedicated-only server entries`() {
        val joined = tmp.newFile("joined.jar")
        SideJarDiff.mergeJoinedJar(clientJar(), serverJar(), joined)
        assertEquals(
            setOf(
                "net/minecraft/client/Minecraft.class",
                "net/minecraft/client/gui/Screen.class",
                "net/minecraft/server/MinecraftServer.class",
                "net/minecraft/server/dedicated/DedicatedServer.class",
                "net/minecraft/world/Level.class",
                "assets/minecraft/lang/en_us.json",
            ),
            names(joined),
        )
    }

    @Test
    fun `buildGameSurfaceJar keeps entries shared by client and server without client packages`() {
        val surface = tmp.newFile("game-surface.jar")
        SideJarDiff.buildGameSurfaceJar(clientJar(), serverJar(), surface)
        assertEquals(
            setOf(
                "net/minecraft/server/MinecraftServer.class",
                "net/minecraft/world/Level.class",
            ),
            names(surface),
        )
    }

    @Test
    fun `exclusive entries are the set difference of the two distributions`() {
        val clientOnly = SideJarDiff.exclusiveEntries(clientJar(), serverJar())
        val serverOnly = SideJarDiff.exclusiveEntries(serverJar(), clientJar())
        assertEquals(
            setOf("net/minecraft/client/Minecraft.class", "net/minecraft/client/gui/Screen.class", "assets/minecraft/lang/en_us.json"),
            clientOnly,
        )
        assertEquals(setOf("net/minecraft/server/dedicated/DedicatedServer.class"), serverOnly)
        assertNotEquals(clientOnly, serverOnly)
    }
}
