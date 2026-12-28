// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationCoordsTest {
    @Test fun readsPlainCoordinates() {
        assertEquals(40.416775 to -3.70379, DestinationFlow.coords("40.416775,-3.703790"))
        assertEquals(41.0 to 2.0, DestinationFlow.coords(" 41 , 2 "))
    }

    @Test fun destinationsGoToOurMapOnlyWhileItIsOnTheBike() {
        try {
            GpxSession.clear(); DashRemote.setHandler(null)
            assertFalse(DestinationFlow.ownMapOnBike)
            GpxSession.prepareFreeRide()
            assertFalse("a map nobody is showing on the bike", DestinationFlow.ownMapOnBike)
            DashRemote.setHandler { _, _ -> }
            assertTrue(DestinationFlow.ownMapOnBike)
            GpxSession.clear()
            assertFalse("a handler left behind by a session that ended", DestinationFlow.ownMapOnBike)
        } finally {
            GpxSession.clear(); DashRemote.setHandler(null)
        }
    }

    @Test fun aSavedPlaceKeepsTheNameTheRiderGaveIt() {
        assertEquals(MapPlace("Casa", 41.5, 2.25), DestinationFlow.placeOf("41.5,2.25", "Casa"))
        assertEquals(MapPlace("41.5,2.25", 41.5, 2.25), DestinationFlow.placeOf("41.5,2.25", ""))
        assertNull("an address has to be looked up", DestinationFlow.placeOf("Calle Mayor 5, Madrid", "Casa"))
    }

    @Test fun leavesAddressesAlone() {
        assertNull(DestinationFlow.coords("Calle Mayor 5, Madrid"))
        assertNull(DestinationFlow.coords("28001"))
    }

    @Test fun rejectsOutOfRange() {
        assertNull(DestinationFlow.coords("95.0,10.0"))
        assertNull(DestinationFlow.coords("10.0,190.0"))
        assertNull(DestinationFlow.coords("40,416775"))
    }
}
