// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RivalClientTest {
    @Test fun `each copy suspects the other one first and never itself`() {
        assertEquals(MoveRules.PLAY, RivalClient.others(MoveRules.OUTSIDE).first())
        assertEquals(MoveRules.OUTSIDE, RivalClient.others(MoveRules.PLAY).first())
        assertFalse(MoveRules.OUTSIDE in RivalClient.others(MoveRules.OUTSIDE))
        assertFalse(MoveRules.PLAY in RivalClient.others(MoveRules.PLAY))
    }

    @Test fun `the two copies are told apart by name`() {
        assertEquals("RideScreen (Google Play)", RivalClient.nameFor(MoveRules.PLAY, "RideScreen"))
        assertEquals("RideScreen (ridescreen.app)", RivalClient.nameFor(MoveRules.OUTSIDE, "RideScreen"))
        assertEquals("OpenCfMoto", RivalClient.nameFor(MoveRules.OUTSIDE, "OpenCfMoto"))
        assertEquals("Zontes Smart", RivalClient.nameFor("tayo.com.ZontesIntelligence", "Zontes Smart"))
    }

    @Test fun `with two suspects the second gets its turn`() {
        val two = listOf("a", "b")
        assertEquals(listOf("a", "b", "a"), (0..2).map { RivalClient.pick(two, it) })
        assertNull(RivalClient.pick(emptyList<String>(), 3))
    }
}
