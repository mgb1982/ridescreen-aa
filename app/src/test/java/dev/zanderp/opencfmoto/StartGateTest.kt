// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartGateTest {
    private val g = StartGate()

    @Test fun withNothingOnItsWayItStopsAtOnce() {
        assertTrue(g.mayStop(0))
        g.starting(100); assertFalse(g.arrived())
        assertTrue(g.mayStop(200))
    }

    @Test fun aStopWaitsForTheStartOnItsWay() {
        g.starting(100)
        assertFalse(g.mayStop(150))
        assertTrue("up: now it leaves", g.arrived())
        assertTrue(g.mayStop(300)); assertFalse("and only once", g.arrived())
    }

    @Test fun aServiceAlreadyRunningIsHeldTheSame() {
        g.starting(0); g.arrived()            // running
        g.starting(5_000)                     // one more start, e.g. the Bluetooth of the dash
        assertFalse(g.mayStop(5_050))
        assertTrue(g.arrived())
    }

    @Test fun theLastThingAskedForWins() {
        g.starting(0); assertFalse(g.mayStop(50)); g.starting(60)   // stop, and Connect again
        assertFalse(g.arrived()); assertFalse(g.arrived())
        g.starting(100); g.starting(110); assertFalse(g.mayStop(120))
        assertFalse("another one is still coming", g.arrived()); assertTrue(g.arrived())
    }

    @Test fun aStartThatNeverComesDoesNotHoldAStop() {
        g.starting(0); g.startFailed(); assertTrue(g.mayStop(10))
        g.starting(1_000); assertFalse(g.mayStop(2_000)); assertTrue(g.mayStop(1_001 + StartGate.MAX_WAIT_MS))
    }
}
