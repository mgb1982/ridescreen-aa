// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashFlowTest {
    @Test fun countsDownFromSixtyAndNeverNegative() {
        val f = CrashFlow(60)
        assertEquals(0, f.secondsLeft(1_000L))
        assertTrue(f.start(1_000L, test = false))
        assertEquals(60, f.secondsLeft(1_000L))
        assertEquals(45, f.secondsLeft(16_000L))
        assertEquals(0, f.secondsLeft(500_000L))
    }

    @Test fun secondStartWhileCountingIsIgnored() {
        val f = CrashFlow(60)
        assertTrue(f.start(1_000L, false))
        assertFalse(f.start(5_000L, false))
        assertEquals(56, f.secondsLeft(5_000L))
    }

    @Test fun cancelStopsTheCountAndBlocksSendAndCall() {
        val f = CrashFlow(60)
        f.start(1_000L, false)
        assertTrue(f.cancel())
        assertFalse(f.counting)
        assertEquals(0, f.secondsLeft(2_000L))
        assertFalse(f.send())
        assertFalse(f.takeCall(hasContact = true, canCall = true))
        assertFalse(f.cancel())
    }

    @Test fun sendOnlyOnceAndOnlyWhileCounting() {
        val f = CrashFlow(60)
        assertFalse(f.send())
        f.start(1_000L, false)
        assertTrue(f.send())
        assertFalse(f.send())
        assertFalse(f.cancel())   // too late: already sent
    }

    @Test fun callsTheFirstContactExactlyOnce() {
        val f = CrashFlow(60)
        f.start(1_000L, false)
        assertFalse("not before sending", f.takeCall(true, true))
        f.send()
        assertTrue(f.takeCall(true, true))
        assertFalse(f.takeCall(true, true))
    }

    @Test fun noCallWithoutPermissionContactOrOnSimulation() {
        val a = CrashFlow(60); a.start(1L, false); a.send()
        assertFalse(a.takeCall(hasContact = true, canCall = false))
        assertFalse(a.takeCall(hasContact = false, canCall = true))
        val sim = CrashFlow(60); sim.start(1L, test = true); sim.send()
        assertFalse(sim.takeCall(true, true))
    }

    @Test fun aNewAlarmCanCallAgain() {
        val f = CrashFlow(60)
        f.start(1L, false); f.send(); assertTrue(f.takeCall(true, true))
        assertTrue(f.start(1_000_000L, false)); f.send()
        assertTrue(f.takeCall(true, true))
    }
}
