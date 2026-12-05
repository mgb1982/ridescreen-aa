// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapViewGuardTest {
    @Test fun aNewMapIsUsable() {
        val g = MapViewGuard()
        assertTrue(g.usable)
        assertNull(g.reason)
    }

    @Test fun detachingEndsTheMapForGood() {
        val g = MapViewGuard()
        assertTrue(g.markDead("detached"))
        assertFalse(g.usable)
        assertEquals("detached", g.reason)
    }

    @Test fun onlyTheFirstCauseIsKeptAndReportedOnce() {
        val g = MapViewGuard()
        assertTrue(g.markDead("detached"))
        assertFalse(g.markDead("destroyed"))
        assertFalse(g.markDead("detached"))
        assertEquals("detached", g.reason)
        assertFalse(g.usable)
    }
}
