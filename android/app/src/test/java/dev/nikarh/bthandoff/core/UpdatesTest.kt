package dev.nikarh.bthandoff.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test
    fun newerByMajorMinorPatch() {
        assertTrue(Updates.newer("0.2.0", "0.1.9"))
        assertTrue(Updates.newer("1.0.0", "0.10.3"))
        assertTrue(Updates.newer("0.1.10", "0.1.9"))
        assertFalse(Updates.newer("0.1.0", "0.1.0"))
        assertFalse(Updates.newer("0.1.0", "0.2.0"))
    }

    @Test
    fun buildsOfMainAreTheReleaseBeforeThem() {
        assertFalse(Updates.newer("0.1.0", "0.1.0-dev.205+abc1234"))
        assertTrue(Updates.newer("0.1.1", "0.1.0-dev.205+abc1234"))
    }

    @Test
    fun nonsenseIsNeverNewer() {
        assertFalse(Updates.newer("latest", "0.1.0"))
        assertFalse(Updates.newer("0.2.0", "unknown"))
    }

    @Test
    fun onlyThisRepositorysApkOfAPlainVersion() {
        val url = "https://github.com/nikarh/bt-handoff/releases/download/v0.2.0/bt-handoff.apk"
        assertEquals(Updates.Release("0.2.0", url), Updates.release("v0.2.0", url))
        assertNull(Updates.release("latest", "https://github.com/nikarh/bt-handoff/releases/download/latest/bt-handoff.apk"))
        assertNull(Updates.release("v0.2.0-rc.1", url))
        assertNull(Updates.release("v0.2.0", "https://example.com/bt-handoff.apk"))
        assertNull(Updates.release("v0.2.0", "https://github.com/nikarh/bt-handoff/releases/download/v0.1.0/bt-handoff.apk"))
        assertNull(Updates.release("v0.2.0", null))
    }
}
