package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckerForkTest {
    @Test
    fun newerReleaseIsOffered() {
        assertEquals(true, UpdateChecker.isNewerFork("v2", "1", manual = false))
        assertEquals(true, UpdateChecker.isNewerFork("v1.1", "1", manual = false))
    }

    @Test
    fun sameOrOlderReleaseIsNot() {
        assertEquals(false, UpdateChecker.isNewerFork("v1", "1", manual = false))
        assertEquals(false, UpdateChecker.isNewerFork("v1", "1.1", manual = true))
    }

    @Test
    fun devBuildOnlyOnManualCheck() {
        assertEquals(false, UpdateChecker.isNewerFork("v1", "1-dev", manual = false))
        assertEquals(true, UpdateChecker.isNewerFork("v1", "1-dev", manual = true))
    }

    @Test
    fun preRenameBuildsAreOffered() {
        assertEquals(true, UpdateChecker.isNewerFork("v1", "2.0.18-zontes2", manual = false))
    }

    @Test
    fun foreignTagFallsBack() {
        assertNull(UpdateChecker.isNewerFork("zontes-3", "1", manual = false))
        assertNull(UpdateChecker.isNewerFork("2.0.19-pre", "1", manual = false))
    }

    @Test
    fun releaseCandidateIsOfferedItsFinal() {
        assertEquals(true, UpdateChecker.isNewerFork("v2.5.1", "2.5.1-rc2", manual = false))
        assertEquals(true, UpdateChecker.isNewerFork("v2.5.1", "2.5.1-rc1", manual = false))
        assertEquals(true, UpdateChecker.isNewerFork("v2.5.1", "2.5.1-RC3", manual = true))
    }

    @Test
    fun releaseCandidateIsNotOfferedAnOlderRelease() {
        assertEquals(false, UpdateChecker.isNewerFork("v2.5", "2.5.1-rc2", manual = false))
        assertEquals(false, UpdateChecker.isNewerFork("v2.5", "2.5.1-rc2", manual = true))
    }

    @Test
    fun releaseCandidateIsOfferedALaterRelease() {
        assertEquals(true, UpdateChecker.isNewerFork("v2.5.2", "2.5.1-rc2", manual = false))
        assertEquals(true, UpdateChecker.isNewerFork("v2.6", "2.5.1-rc2", manual = false))
    }

    @Test
    fun finalIsNotOfferedItself() {
        assertEquals(false, UpdateChecker.isNewerFork("v2.5.1", "2.5.1", manual = false))
        assertEquals(false, UpdateChecker.isNewerFork("v2.5", "2.5.1", manual = false))
    }

    @Test
    fun versionCompare() {
        assertEquals(true, UpdateChecker.isNewer("v1.0.16", "1.0.15"))
        assertEquals(false, UpdateChecker.isNewer("1.0.15", "1.0.16"))
        assertEquals(true, UpdateChecker.isNewer("0.1.2.1", "0.1.2"))
    }
}
