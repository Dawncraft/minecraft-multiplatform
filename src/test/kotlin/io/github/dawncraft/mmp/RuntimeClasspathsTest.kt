package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.RuntimeClasspaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class RuntimeClasspathsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `class path lists every entry as a uri`() {
        val a = tmp.newFile("slime.jar")
        val b = tmp.newFolder("lib dir with spaces")
        val jarInDir = File(b, "neo.jar").apply { writeText("x") }
        val manifest = RuntimeClasspaths.manifestFor(listOf(a, jarInDir, b))
        val classPath = manifest.mainAttributes[Attributes.Name.CLASS_PATH] as String
        assertEquals(
            listOf(a.toURI().toString(), jarInDir.toURI().toString(), b.toURI().toString()),
            classPath.split(" "),
        )
        assertTrue("space-containing paths must be percent-encoded", "%20" in classPath)
        assertEquals("1.0", manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION])
    }

    @Test
    fun `manifest survives a jar write-read roundtrip`() {
        val entries = (1..40).map { tmp.newFile("lib-$it.jar") }
        val jar = tmp.newFile("wrapper.jar")
        JarOutputStream(
            jar.outputStream(),
            RuntimeClasspaths.manifestFor(entries),
        ).use { it.finish() }
        JarFile(jar).use { opened ->
            val manifest = opened.manifest
            assertEquals(
                entries.map { it.toURI().toString() },
                (manifest.mainAttributes[Attributes.Name.CLASS_PATH] as String).split(" "),
            )
            assertEquals("META-INF/MANIFEST.MF", opened.entries().nextElement().name)
        }
    }

    @Test
    fun `argfile escapes backslashes and quotes while preserving spaces`() {
        val a = tmp.newFile("knot-loader.jar")
        val b = File(tmp.newFolder("dir with spaces"), "client.jar").apply { writeText("x") }
        val content = RuntimeClasspaths.argFileContentFor(listOf(a, b))
        assertTrue("argfile must declare -cp flag", content.startsWith("-cp \"") && content.endsWith("\"\n"))
        val expectedJoined = listOf(a.absolutePath, b.absolutePath)
            .joinToString(File.pathSeparator)
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        assertEquals("-cp \"$expectedJoined\"\n", content)
    }
}
