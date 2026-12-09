// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxNavDecisionTest {
    @Test fun nothingToDoIsNotAnnounced() {
        assertFalse(GpxNav.isDecision("new name", "straight"))
        assertFalse(GpxNav.isDecision("new name", "slight left"))   // the same road under another name
        assertFalse(GpxNav.isDecision("notification", null))
        assertFalse(GpxNav.isDecision("use lane", "straight"))
        assertFalse(GpxNav.isDecision("continue", null))
        assertFalse(GpxNav.isDecision("continue", "straight"))
        assertFalse(GpxNav.isDecision("turn", "straight"))
        assertFalse(GpxNav.isDecision("exit roundabout", "right"))   // the entry already said which exit
        assertFalse(GpxNav.isDecision("exit rotary", null))
    }

    @Test fun realManeuversAre() {
        assertTrue(GpxNav.isDecision("turn", "left"))
        assertTrue(GpxNav.isDecision("turn", "sharp right"))
        assertTrue(GpxNav.isDecision("turn", "uturn"))
        assertTrue(GpxNav.isDecision("continue", "left"))            // the road bends at a junction: stay on it
        assertTrue(GpxNav.isDecision("roundabout", "right"))
        assertTrue(GpxNav.isDecision("rotary", null))
        assertTrue(GpxNav.isDecision("fork", "slight left"))
        assertTrue(GpxNav.isDecision("merge", "slight right"))
        assertTrue(GpxNav.isDecision("on ramp", "right"))
        assertTrue(GpxNav.isDecision("off ramp", "right"))
        assertTrue(GpxNav.isDecision("end of road", "left"))
        assertTrue(GpxNav.isDecision("arrive", null))
    }

    @Test fun caseDoesNotMatter() {
        assertFalse(GpxNav.isDecision("New Name", "Straight"))
        assertTrue(GpxNav.isDecision("Turn", "Left"))
    }
}
