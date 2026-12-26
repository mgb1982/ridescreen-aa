// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a closed app counts as "the phone closed it during a ride", and when the rider is told. */
class ClosedByPhoneTest {
    @Test fun onlyThePhonesDoingWithTheDashLive() {
        for (reason in listOf(2, 3, 9)) {   // killed by a signal, low memory, excessive use
            assertTrue(LastExit.closedByPhone(reason, live = true))
            assertFalse(LastExit.closedByPhone(reason, live = false))   // waiting for the bike, or swiped away
        }
        // Exited by itself, Java crash, native crash, ANR, permission changed, closed by the rider, app updated.
        for (reason in listOf(1, 4, 5, 6, 8, 10, 16)) assertFalse(LastExit.closedByPhone(reason, live = true))
    }

    @Test fun reportsTellARideFromAWait() {
        assertEquals("projecting / foreground service", LastExit.importanceName(125, live = true))
        assertEquals("foreground service, dash not live", LastExit.importanceName(125, live = false))
        assertEquals("in front", LastExit.importanceName(100, live = true))
        assertEquals("background", LastExit.importanceName(400, live = false))
    }

    @Test fun toldLaterAndWithNothingConnected() {
        val at = 1_800_000_000_000L
        assertFalse(ClosedByPhone.due(0L, at, inUse = false))
        assertFalse(ClosedByPhone.due(at, at + 60_000L, inUse = false))        // still on the road
        assertFalse(ClosedByPhone.due(at, at + 3_600_000L, inUse = true))
        assertTrue(ClosedByPhone.due(at, at + 3_600_000L, inUse = false))
        assertTrue(ClosedByPhone.due(at, at - 5_000L, inUse = false))          // the phone's clock went back
    }
}
