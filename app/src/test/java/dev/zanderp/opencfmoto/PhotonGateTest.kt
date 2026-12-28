// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotonGateTest {
    @Test fun typingFastAsksOnceASecondAtMost() {
        for (questions in 1..2) {
            val g = PhotonGate(); var asked = 0
            for (t in 0L until 10_000L step 100) if (g.takeTurn(t, questions) == 0L) asked += questions
            assertEquals(10, asked)
        }
    }

    @Test fun afterARefusalItWaitsLongerEachTime() {
        val g = PhotonGate(); var t = 1_000L
        for (s in listOf(3, 6, 12, 24, 48, 60, 60)) { g.refused(t); assertEquals(s * 1_000L, g.pausedMs(t)); t += s * 1_000L; assertEquals(0L, g.pausedMs(t)) }
        g.answered(); g.refused(t); assertEquals(3_000L, g.pausedMs(t))
    }

    @Test fun severalFailingTogetherCountOnce() {
        val g = PhotonGate()
        g.refused(1_000); g.refused(1_010); g.refused(1_500)
        assertEquals(3_000L, g.pausedMs(1_000)); assertTrue(g.takeTurn(2_000, 1) > 0); assertEquals(0L, g.takeTurn(4_000, 1))
    }

    @Test fun anAddressIsNotATown() {
        assertTrue(PhotonGate.mayBeATown("Cons")); assertTrue(PhotonGate.mayBeATown("Vilanova i la Geltrú")); assertTrue(PhotonGate.mayBeATown("北京"))
        assertFalse(PhotonGate.mayBeATown("Mayor 3"))
    }
}
