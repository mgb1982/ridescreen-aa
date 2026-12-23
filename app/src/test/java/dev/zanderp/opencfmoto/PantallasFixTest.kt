// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure rules behind the v3.2 "pantallas" fixes: widget reading age, calendar cache, background-location reminder. */
class PantallasFixTest {
    private val hour = 60 * 60 * 1000L
    private val utc = TimeZone.getTimeZone("UTC")

    @Test fun readingIsFreshUpToADay() {
        val now = 100 * 24 * hour
        assertFalse(ControlWidget.readingStale(now, now - 23 * hour))
        assertFalse(ControlWidget.readingStale(now, now - 24 * hour))
        assertTrue(ControlWidget.readingStale(now, now - 24 * hour - 1))
        // A clock that moved backwards must not make a reading "stale".
        assertFalse(ControlWidget.readingStale(now, now + hour))
    }

    @Test fun dayDiffCountsCalendarDays() {
        val midnight = 100 * 24 * hour
        assertEquals(0, ControlWidget.dayDiff(midnight + 23 * hour, midnight + 1, utc))
        assertEquals(1, ControlWidget.dayDiff(midnight + hour, midnight - hour, utc))
        assertEquals(2, ControlWidget.dayDiff(midnight + 30 * hour, midnight - hour, utc))
    }

    @Test fun calendarCacheRefreshRules() {
        val now = 1_000_000_000L
        assertTrue(QuickDestinations.needsRefresh(now, 0L))
        assertFalse(QuickDestinations.needsRefresh(now, now - 10_000L))
        assertTrue(QuickDestinations.needsRefresh(now, now - QuickDestinations.CACHE_MS))
        assertTrue(QuickDestinations.needsRefresh(now, now + 5_000L))
    }

    @Test fun cachedEventsLeaveTheWindow() {
        val now = 1_000_000_000L
        val soon = QuickDestinations.Event("a", "x", now + 60_000L)
        val justStarted = QuickDestinations.Event("b", "y", now - 10 * 60_000L)
        val old = QuickDestinations.Event("c", "z", now - 20 * 60_000L)
        assertEquals(listOf(soon, justStarted), QuickDestinations.stillUpcoming(listOf(soon, justStarted, old), now))
    }

    @Test fun backgroundLocationIsOfferedAgainAfterAMonth() {
        val now = 1_000_000_000_000L
        assertTrue(BackgroundLocationAsk.dueAgain(now, 0L))
        assertFalse(BackgroundLocationAsk.dueAgain(now, now - 29L * 24 * hour))
        assertTrue(BackgroundLocationAsk.dueAgain(now, now - BackgroundLocationAsk.REASK_MS))
        assertTrue(BackgroundLocationAsk.dueAgain(now, now + hour))
    }
}
