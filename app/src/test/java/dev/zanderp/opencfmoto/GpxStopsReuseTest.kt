// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The map opens in the main thread: it must find the stops already worked out by the route screen. */
class GpxStopsReuseTest {
    private fun track(n: Int = 400) = GpxTrack(
        "t",
        (0 until n).map { GpxPoint(41.0 + it * 1e-4, 2.0 + kotlin.math.sin(it / 20.0) * 1e-3) },
        (1..5).map { GpxPoint(41.0 + it * 0.006, 2.0005, name = "s$it") },
    )

    @Test fun aSecondNavOfTheSameTrackDoesNotWorkTheStopsOutAgain() {
        val t = track()
        assertSame(GpxNav(t).stops, GpxNav(t).stops)
        assertEquals(5, GpxNav(t).stops.size)
    }

    @Test fun anotherTrackHasItsOwn() {
        // The last stop is beyond the end of the short track: it falls earlier along it than on the long one.
        val long = GpxNav(track()).stops
        val short = GpxNav(track(200)).stops
        assertTrue(short.last().alongM < long.last().alongM)
    }

    @Test fun theRouteTurnedRoundIsMadeOnceAndKeepsItsOwnOrder() {
        val t = track()
        GpxTrackCache.warmReversed(t)
        val back = GpxTrackCache.reversed(t)
        assertSame(back, GpxTrackCache.reversed(t))
        assertEquals(t.reversed(), back)
        assertEquals(GpxNav(t).stops.map { it.name }.reversed(), GpxNav(back).stops.map { it.name })
    }
}
