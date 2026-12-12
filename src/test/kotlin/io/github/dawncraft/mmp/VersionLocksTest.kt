package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.GameVersions
import io.github.dawncraft.mmp.internal.VersionChecks
import io.github.dawncraft.mmp.internal.requirePinned
import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VersionLocksTest {

    @Test
    fun `joins produce the full platform coordinates`() {
        assertEquals("26.3.0.51-beta", GameVersions.neoforge("26.3", "0.51-beta"))
        assertEquals("26.3.build.157-beta", GameVersions.paperApi("26.3", "157-beta"))
        assertEquals("157", GameVersions.paperBuildNumber("157-beta"))
        assertEquals("157", GameVersions.paperBuildNumber("26.3.build.157-beta"))
        assertEquals("26.3-R0.1-SNAPSHOT", GameVersions.spigotApi("26.3", "R0.1-SNAPSHOT"))
        assertEquals("26.3-21.0.0-RC2745", GameVersions.spongeVanilla("26.3", "21.0.0-RC2745"))
    }

    @Test
    fun `rejects pre-26 unobfuscated floor`() {
        try {
            VersionChecks.requireNoObfuscationEra("1.21.4")
            fail("expected GradleException for 1.21.4")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("26.1+"))
        }
        try {
            VersionChecks.requireNoObfuscationEra("1.21.5-rc1")
            fail("expected GradleException for 1.21.5-rc1")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("26.1+"))
        }
        VersionChecks.requireNoObfuscationEra("26.1")
        VersionChecks.requireNoObfuscationEra("26.1-pre1")
        VersionChecks.requireNoObfuscationEra("26.2-snapshot-1")
        VersionChecks.requireNoObfuscationEra("26.3")
        VersionChecks.requireNoObfuscationEra("26.4-rc2")
        VersionChecks.requireNoObfuscationEra("26.4.1")
    }

    @Test
    fun `missing pin fails naming the setting and an example`() {
        try {
            requirePinned(null, "minecraft { paper { version } }", "\"157-beta\"")
            fail("expected GradleException for a missing pin")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("locks every version explicitly"))
            assertTrue(e.message!!.contains("paper { version }"))
            assertTrue(e.message!!.contains("157-beta"))
        }
    }

    @Test
    fun `present pin passes through unchanged`() {
        assertEquals("66.0.9", requirePinned("66.0.9", "whatever", "\"66.0.9\""))
    }
}
