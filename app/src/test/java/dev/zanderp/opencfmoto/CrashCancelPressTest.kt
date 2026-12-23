// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashCancelPressTest {
    private fun cancelled(vararg presses: Pair<String, Long>): Boolean {
        val p = CancelPresses()
        return presses.any { (b, t) -> p.press(b, 100_000L + t) }
    }

    @Test fun threePressesOfTheSameButtonCancel() {
        assertTrue(cancelled("select" to 0L, "select" to 400L, "select" to 800L))
        assertTrue("a bike that only sends the key when held", cancelled("select" to 0L, "select" to 1_500L, "select" to 3_000L))
        assertTrue("after a stray one", cancelled("volume UP" to 0L, "select" to 300L, "select" to 700L, "select" to 1_100L))
    }

    @Test fun oneOrTwoDoNot() {
        assertFalse(cancelled("select" to 0L))
        assertFalse(cancelled("select" to 0L, "select" to 400L))
        // An intercom in a log of 29 Nov 2026: PAUSE, again 1.25 s later, and once more 5 s after.
        assertFalse(cancelled("select" to 0L, "select" to 1_253L, "select" to 6_371L))
        // Another one, 20 Dec 2026: a PLAY every now and then.
        assertFalse(cancelled("select" to 0L, "select" to 18_400L, "select" to 32_065L))
    }

    @Test fun differentButtonsDoNotAddUp() {
        assertFalse(cancelled("volume UP" to 0L, "volume DOWN" to 400L, "volume UP" to 800L, "volume DOWN" to 1_200L))
    }

    @Test fun aPressToldTwiceCountsOnce() {
        assertFalse(cancelled("select" to 0L, "select" to 30L, "select" to 400L, "select" to 430L))
    }

    @Test fun aVolumeKeyHeldDownNeverCancels() {
        // Android repeats a held key after 400-500 ms and then every 50: a phone squashed against something.
        for (first in listOf(400L, 500L)) {
            val held = listOf(0L) + (first..20_000L step 50).toList()
            assertFalse(cancelled(*held.map { "volume UP" to it }.toTypedArray()))
        }
    }

    @Test fun aNewAlarmStartsFromZero() {
        val p = CancelPresses()
        p.press("select", 1_000L); p.press("select", 1_400L)
        p.reset()
        assertFalse(p.press("select", 1_800L))
    }

    @Test fun theLogTellsIfTheSensorWentQuiet() {
        val s = SensorGaps(10_000L)
        for (t in 10_020L..12_000L step 20) s.add(t)
        assertEquals("100 samples in 180 s, longest silence 178000 ms", s.text(190_000L))
    }
}
