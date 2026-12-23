// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [RideOnWatch]: a bump the rider rides on from, or a slide. */
class CrashRideOnTest {
    /** ms after the blow at which it is dismissed, or null in [forMs]. A position a second, samples every 20 ms. */
    private fun dismissedAt(forMs: Long = 30_000L, tilt: (Long) -> Double?, kmh: (Long) -> Float?): Long? {
        val w = RideOnWatch(15f, 5_000L, 40.0)
        for (t in 20L..forMs step 20) {
            val fix = t / 1000 * 1000
            if (w.add(50_000L + t, if (fix == 0L) null else kmh(fix), tilt(t))) return t
        }
        return null
    }

    private fun line(from: Float, to: Float, overMs: Long) = { t: Long -> from + (to - from) * (t.coerceAtMost(overMs).toFloat() / overMs) }

    /** Speed at the blow and 5 s later, from the logs of Nov-Dec 2026 (impacts of 4.0-7.1 g, all bumps). */
    @Test fun theBumpsOfTheLogsAreStillDismissedAtOnce() {
        val bumps = listOf(43 to 50, 50 to 46, 48 to 53, 22 to 57, 29 to 44, 46 to 39, 48 to 29, 34 to 64, 59 to 41, 57 to 44, 72 to 66, 107 to 102, 26 to 44)
        for ((a, b) in bumps) {
            val at = dismissedAt(tilt = { 12.0 }, kmh = line(a.toFloat(), b.toFloat(), 5_000L))
            assertTrue("$a → $b km/h: $at", at != null && at <= 6_100L)
        }
    }

    @Test fun aLongSlideOnItsSideIsNeverRidingOn() {
        for (start in listOf(60f, 90f, 120f, 150f)) for (ms2 in listOf(2.0f, 3.5f, 6f)) {
            assertNull("$start km/h at $ms2 m/s²", dismissedAt(tilt = { 80.0 }) { t -> (start - ms2 * 3.6f * t / 1000f).coerceAtLeast(0f) })
        }
    }

    @Test fun aSlideWithThePhoneByChanceAsBeforeIsNotRidingOnEither() {
        for (start in listOf(60f, 90f, 120f)) {
            assertNull("$start km/h", dismissedAt(tilt = { 20.0 }) { t -> (start - 3.5f * 3.6f * t / 1000f).coerceAtLeast(0f) })
        }
    }

    @Test fun aPhoneTurnedInItsMountIsDismissedOnceTheSpeedHolds() {
        assertEquals(11_000L, dismissedAt(tilt = { 75.0 }, kmh = { t -> if (t / 1000 % 2 == 0L) 50f else 47f }))
        assertNull("not with a slide's loss of speed", dismissedAt(12_000L, tilt = { 75.0 }, kmh = line(120f, 40f, 12_000L)))
    }

    @Test fun theAttitudeHasToHold() {
        // Tumbling: it passes by the riding attitude now and then.
        assertNull(dismissedAt(9_900L, tilt = { t -> if (t / 1500 % 2 == 0L) 20.0 else 90.0 }, kmh = { 50f }))
        // No riding attitude known: only the speed that holds.
        assertEquals(11_000L, dismissedAt(tilt = { null }, kmh = { 50f }))
    }

    @Test fun slowOrUnknownIsNotRidingOn() {
        assertNull(dismissedAt(tilt = { 5.0 }, kmh = { 14f }))
        assertNull(dismissedAt(tilt = { 5.0 }, kmh = { null }))
        assertNull("stops before the 5 s", dismissedAt(tilt = { 5.0 }, kmh = { t -> if (t <= 4_000L) 30f else 0f }))
    }
}
