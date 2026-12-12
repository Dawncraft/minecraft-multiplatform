package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.ResourceTokens
import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ResourceTokensTest {

    private val tokens = mapOf("VERSION" to "0.1.0", "MC_VERSION" to "26.3")

    @Test
    fun `expands both token syntaxes`() {
        assertEquals("v 0.1.0 mc 26.3", ResourceTokens.expand("v \${VERSION} mc \${MC_VERSION}", tokens))
        assertEquals("v 0.1.0 mc 26.3", ResourceTokens.expand("v @VERSION@ mc @MC_VERSION@", tokens))
    }

    @Test
    fun `token names are case-insensitive`() {
        assertEquals("0.1.0", ResourceTokens.expand("\${version}", tokens))
        assertEquals("26.3", ResourceTokens.expand("@Mc_Version@", tokens))
    }

    @Test
    fun `lines without tokens pass through unchanged and escaped tokens unescape`() {
        assertEquals("price = \$5 at me@home", ResourceTokens.expand("price = \$5 at me@home", tokens))
        assertEquals("msg = \${player} tag = @role@", ResourceTokens.expand("msg = \\\${player} tag = \\@role@", tokens))
        assertEquals("", ResourceTokens.expand("", tokens))
    }

    @Test
    fun `unknown token fails naming the known tokens`() {
        try {
            ResourceTokens.expand("version = \${TYPO}", tokens)
            fail("expected GradleException for an unknown token")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("TYPO"))
            assertTrue(e.message!!.contains("VERSION"))
            assertTrue(e.message!!.contains("MC_VERSION"))
        }
    }
}
