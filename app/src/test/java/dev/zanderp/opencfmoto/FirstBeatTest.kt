// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** On the 125X our first heartbeat leaves after the dash has asked the time; on the other dashes nothing changes. */
class FirstBeatTest {
    private val held = { channel: String?, asked: Boolean, ms: Long -> PxcHandshake.holdsFirstBeat(channel, asked, ms) }

    @Test fun the125xIsWaitedForUntilItAsks() {
        for (ms in listOf(0L, 2_000L, 2_870L, 4_999L)) {
            assertTrue("$ms", held(PxcHandshake.ZONTES_CHANNEL, false, ms))
            assertFalse("$ms", held(PxcHandshake.ZONTES_CHANNEL, true, ms))
        }
    }

    @Test fun aDashThatNeverAsksIsNotLeftInSilence() {
        assertFalse(held(PxcHandshake.ZONTES_CHANNEL, false, PxcHandshake.FIRST_BEAT_CAP_MS))
        assertTrue(PxcHandshake.FIRST_BEAT_CAP_MS < 7_000L)
        // The phone's clock was changed in between: don't wait on a figure that makes no sense.
        assertFalse(held(PxcHandshake.ZONTES_CHANNEL, false, -3_600_000L))
    }

    @Test fun theOthersBeatAsBefore() {
        for (ch in listOf(null, "", "37501", "48405", "39605", PxcHandshake.ZONTES_125M_CHANNEL, PxcHandshake.ZONTES_368_CHANNEL)) {
            assertFalse("$ch", held(ch, false, 2_000L))
        }
    }
}
