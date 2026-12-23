// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObdSpeedFreshTest {
    @Test fun aNewReadingIsTakenWithItsOwnTime() {
        assertEquals(80.0 to 5_000L, ObdLive.carrySpeed(80.0, 60.0, 1_000L, 5_000L))
    }

    @Test fun aMissedRoundKeepsTheLastSpeedOnlyBriefly() {
        assertEquals(60.0 to 4_000L, ObdLive.carrySpeed(null, 60.0, 4_000L, 5_500L))
        val old = ObdLive.carrySpeed(null, 60.0, 4_000L, 6_001L)
        assertNull(old.first)
    }

    @Test fun noSpeedBeforeStaysNone() {
        assertNull(ObdLive.carrySpeed(null, null, 0L, 1_000L).first)
    }

    @Test fun withoutSpeedKeepsTheRest() {
        val s = ObdLive.Snapshot(3000.0, 70.0, 90.0, 20.0, 100L, speedAtMs = 50L)
        val t = s.withoutSpeed()
        assertNull(t.speed)
        assertEquals(3000.0, t.rpm!!, 0.0)
        assertEquals(100L, t.atMs)
    }
}

class FrenchRuralLimitTest {
    @Test fun implicitFrenchRuralIsUnknown() {
        assertNull(OsmSpeedLimit.kmh("FR:rural"))
        // An explicit number is kept as it is.
        assertEquals(80.0, OsmSpeedLimit.kmh("80")!!, 0.0)
    }
}
