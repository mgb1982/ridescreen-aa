package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashPackBudgetTest {
    @Test fun biggestPublishedDesignStillFits() {
        // sakura: 75 pictures, 16.7 M px in all (the largest of the published designs checked on 23 Dec).
        val sizes = List(75) { 472 to 472 }   // ~16.7 M px
        assertTrue(DashPackBudget.withinBudget(sizes))
        assertTrue(DashPackBudget.withinBudget(List(4) { 2048 to 2048 }))   // 16.8 M px
    }

    @Test fun manyBigPicturesAreRefused() {
        assertFalse(DashPackBudget.withinBudget(List(128) { 2048 to 2048 }))
        assertFalse(DashPackBudget.withinBudget(List(6) { 2048 to 2048 }))   // 25.2 M px
    }

    @Test fun overflowIsNotAProblem() {
        assertFalse(DashPackBudget.withinBudget(List(10) { Int.MAX_VALUE to Int.MAX_VALUE }))
        assertTrue(DashPackBudget.withinBudget(emptyList()))
    }

    @Test fun listedEntriesAreCappedBeforeListing() {
        assertFalse(DashPackBudget.tooManyListed(DashPack.MAX_ENTRIES + 5))   // junk entries of zip tools are still fine
        assertTrue(DashPackBudget.tooManyListed(300_000))
    }

    @Test fun failedPictureIsTriedAgainLater() {
        assertTrue(DashPackBudget.mayRetry(null, 1_000))
        assertFalse(DashPackBudget.mayRetry(1_000, 1_000 + DashPackBudget.RETRY_MS - 1))
        assertTrue(DashPackBudget.mayRetry(1_000, 1_000 + DashPackBudget.RETRY_MS))
        assertTrue(DashPackBudget.mayRetry(5_000, 100))   // clock went back: not stuck
    }

    @Test fun oldSharedCopiesGoButNotTheNewOne() {
        val now = 10L * 3_600_000
        assertTrue(DashPackBudget.staleShare(now - 2 * 3_600_000, now, isJustShared = false))
        assertFalse(DashPackBudget.staleShare(now - 2 * 3_600_000, now, isJustShared = true))
        assertFalse(DashPackBudget.staleShare(now - 10 * 60_000, now, isJustShared = false))
        assertEquals(3_600_000L, DashPackBudget.SHARE_KEEP_MS)
    }

    @Test
    fun theDesignOnTheDashKeepsItsPicturesWhileOthersAreLookedAt() {
        // Nothing on the dash: the last two looked at.
        assertEquals(listOf("c", "b"), DashPackBudget.keep(null, listOf("c", "b", "a")))
        // One after another go by in the list of designs: the one on the dash never goes, and there are never more than two.
        assertEquals(listOf("a", "c"), DashPackBudget.keep("a", listOf("c", "b")))
        assertEquals(listOf("a", "b"), DashPackBudget.keep("a", listOf("a", "b")))
        assertEquals(listOf("a"), DashPackBudget.keep("a", listOf("a")))
    }
}
