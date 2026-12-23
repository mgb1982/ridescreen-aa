// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** QJ ATR 125, 23 Dec 2026: "free ride" with the map on the dash closed the session and dropped the Wi‑Fi Direct group. */
class MapSwitchTest {
    @Test fun aNewRideStaysOnTheMapThatIsOnTheDash() {
        assertTrue(MapSwitch.inPlace(Phase.STREAMING, mapOnDash = true, restart = false))
        // Android Auto or the mirror is what is on the dash: the projection has to change.
        assertFalse(MapSwitch.inPlace(Phase.STREAMING, mapOnDash = false, restart = false))
        // The rider pressed Connect: that is asking for a new link.
        assertFalse(MapSwitch.inPlace(Phase.STREAMING, mapOnDash = true, restart = true))
    }

    @Test fun onlyAWorkingLinkIsKept() {
        for (p in Phase.entries) {
            assertEquals(p.name, p == Phase.STREAMING, MapSwitch.inPlace(p, mapOnDash = true, restart = false))
            assertEquals(p.name, p == Phase.STREAMING, MapSwitch.keepGroup(p, groupUp = true, waitsForAndroidAuto = false))
        }
    }

    @Test fun theGroupIsNotKeptForAndroidAutoNorWhenItIsDown() {
        assertFalse(MapSwitch.keepGroup(Phase.STREAMING, groupUp = true, waitsForAndroidAuto = true))
        assertFalse(MapSwitch.keepGroup(Phase.STREAMING, groupUp = false, waitsForAndroidAuto = false))
    }
}
