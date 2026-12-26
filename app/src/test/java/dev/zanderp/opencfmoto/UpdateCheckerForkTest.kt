package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun editionBuildNumberComesFromItsOwnVersionsOnly() {
        assertEquals(656, UpdateChecker.editionBuild("3.1-china.656"))
        assertEquals("its tag", 656, UpdateChecker.editionBuild("v3.1-china.656"))
        assertEquals(12, UpdateChecker.editionBuild("4-china.12"))
        for (other in listOf("v3.2", "1-dev.900", "test-china-slim-656", "3.1-china", "3.1-china.", "")) {
            assertNull(other, UpdateChecker.editionBuild(other))
        }
    }

    @Test
    fun editionIsOfferedOnlyANewerBuildOfItself() {
        assertTrue(UpdateChecker.isNewerEdition("v3.1-china.1002", "3.1-china.656"))
        assertTrue("the build counts, not the version", UpdateChecker.isNewerEdition("v3.2-china.700", "3.1-china.656"))
        assertFalse(UpdateChecker.isNewerEdition("v3.1-china.656", "3.1-china.656"))
        assertFalse(UpdateChecker.isNewerEdition("v3.1-china.655", "3.1-china.656"))
        assertFalse("the normal app would bring back what it leaves out", UpdateChecker.isNewerEdition("v3.2", "3.1-china.656"))
        assertTrue("a local build has no number", UpdateChecker.isNewerEdition("v3.1-china.656", "3.1-china"))
    }
}
