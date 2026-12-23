package dev.zanderp.opencfmoto

import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PkeLivePolicyTest {
    @Test fun obdVoltageMeansNoBoxLinkForIt() {
        assertTrue(PkeLivePolicy.useObdVolt(13.9))
        assertFalse(PkeLivePolicy.useObdVolt(null))
    }
    @Test fun lockStateEvery30s() {
        assertFalse(PkeLivePolicy.lockDue(29_999))
        assertTrue(PkeLivePolicy.lockDue(30_000))
    }

    @Test fun theBoxVoltageReachesTheDashOnlyWhileRecent() {
        assertNull(PkeLivePolicy.dashVolts(null, 50_000L))
        assertEquals(13.9, PkeLivePolicy.dashVolts(13.9f to 50_000L, 50_000L)!!, 0.0)
        assertEquals(13.9, PkeLivePolicy.dashVolts(13.9f to 50_000L, 79_999L)!!, 0.0)
        assertNull(PkeLivePolicy.dashVolts(13.9f to 50_000L, 80_000L))
        assertNull(PkeLivePolicy.dashVolts(13.9f to 50_000L, 49_000L))
    }

    @Test fun theLinkIsHeldOnlyWhileSomethingShowsTheVoltage() {
        assertTrue(PkeLivePolicy.wanted(projecting = true, inFront = true, dashAskedAt = 0L, nowMs = 1_000L))
        assertFalse(PkeLivePolicy.wanted(projecting = true, inFront = false, dashAskedAt = 0L, nowMs = 1_000L))
        assertTrue(PkeLivePolicy.wanted(projecting = true, inFront = false, dashAskedAt = 100_000L, nowMs = 110_000L))
        assertFalse(PkeLivePolicy.wanted(projecting = true, inFront = false, dashAskedAt = 100_000L, nowMs = 115_000L))
        assertFalse(PkeLivePolicy.wanted(projecting = false, inFront = true, dashAskedAt = 100_000L, nowMs = 100_001L))
    }
}
