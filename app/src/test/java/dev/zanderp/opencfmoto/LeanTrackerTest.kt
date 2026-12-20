// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeanTrackerTest {
    private fun feed(t: LeanTracker, trip: Long, from: Long, n: Int, lean: Double?, gLat: Double? = 0.0, gLon: Double? = 0.0) {
        for (i in 0 until n) t.update(trip, from + i * 250L, lean, gLat, gLon)
    }

    @Test fun notCalibratedShowsNoNumbers() {
        val t = LeanTracker()
        feed(t, 1, 1_000, 20, 30.0)
        val r = t.reading(false, 6_000)
        assertFalse(r.calibrated)
        assertNull(r.leanDeg); assertNull(r.g)
        assertEquals(0.0, r.maxLeftDeg, 0.0); assertEquals(0.0, r.maxRightDeg, 0.0)
    }

    @Test fun smoothingFollowsASteadyLean() {
        val t = LeanTracker()
        feed(t, 1, 0, 40, 30.0)
        assertEquals(30.0, t.reading(true, 9_750)!!.leanDeg!!, 0.01)
    }

    @Test fun smoothingDampsASingleSpike() {
        val t = LeanTracker()
        feed(t, 1, 0, 20, 10.0)
        t.update(1, 5_000, 60.0, 0.0, 0.0)   // one noisy sample
        val r = t.reading(true, 5_000)
        assertTrue(r.leanDeg!! < 45.0)
        assertTrue(r.maxRightDeg < 45.0)     // the peak comes from the smoothed value, not the raw spike
    }

    @Test fun peaksPerSideAndSignConvention() {
        val t = LeanTracker()
        feed(t, 1, 0, 40, -40.0)
        feed(t, 1, 10_000, 40, 25.0)
        val r = t.reading(true, 19_750)
        assertEquals(40.0, r.maxLeftDeg, 0.5)
        assertEquals(25.0, r.maxRightDeg, 0.5)
        assertEquals(25.0, r.leanDeg!!, 0.5)
    }

    @Test fun uprightNoiseIsNotAPeak() {
        val t = LeanTracker()
        feed(t, 1, 0, 40, 3.0)
        val r = t.reading(true, 9_750)
        assertEquals(0.0, r.maxRightDeg, 0.0)
        assertEquals(0.0, r.maxLeftDeg, 0.0)
    }

    @Test fun newTripResetsTheMaxima() {
        val t = LeanTracker()
        feed(t, 1, 0, 40, 45.0)
        assertTrue(t.reading(true, 9_750).maxRightDeg > 40.0)
        t.update(2, 20_000, 3.0, 0.0, 0.0)
        val r = t.reading(true, 20_000)
        assertEquals(0.0, r.maxRightDeg, 0.0)
        assertEquals(3.0, r.leanDeg!!, 0.01)
    }

    @Test fun resetClearsEverything() {
        val t = LeanTracker()
        feed(t, 1, 0, 40, 45.0, 0.5, 0.2)
        t.reset()
        val r = t.reading(true, 9_750)
        assertNull(r.leanDeg); assertNull(r.g); assertEquals(0.0, r.maxRightDeg, 0.0)
    }

    @Test fun staleReadingsDisappearButPeaksStay() {
        val t = LeanTracker()
        feed(t, 1, 0, 40, 30.0, 0.3, 0.0)
        val r = t.reading(true, 9_750 + 3_000)
        assertNull(r.leanDeg); assertNull(r.g)
        assertEquals(30.0, r.maxRightDeg, 0.5)
    }

    @Test fun gCombinesLateralAndLongitudinal() {
        assertEquals(0.5, LeanDashMath.combinedG(0.3, 0.4)!!, 1e-9)
        assertEquals(0.3, LeanDashMath.combinedG(0.3, null)!!, 1e-9)
        assertNull(LeanDashMath.combinedG(null, null))
        val t = LeanTracker()
        feed(t, 1, 0, 40, 0.0, 0.3, 0.4)
        assertEquals(0.5, t.reading(true, 9_750).g!!, 0.01)
    }

    @Test fun nullSamplesKeepTheLastReadingUntilStale() {
        val t = LeanTracker()
        feed(t, 1, 0, 20, 20.0)
        t.update(1, 5_250, null, null, null)
        assertNotNull(t.reading(true, 5_250).leanDeg)
        assertNull(t.reading(true, 8_000).leanDeg)
    }

    @Test fun textFormatting() {
        assertEquals("L32", LeanDashMath.compact(-32.4))
        assertEquals("R18", LeanDashMath.compact(17.6))
        assertEquals("0", LeanDashMath.compact(0.4))
        assertEquals("—", LeanDashMath.compact(null))
        assertEquals("", LeanDashMath.side(0.9))
        assertEquals("L", LeanDashMath.side(-5.0))
        assertEquals("L45 R–", LeanDashMath.maxText(45.2, 2.0))
        assertEquals("G 0.4", LeanDashMath.gText(0.42))
    }

    @Test fun signatureBucketsLimitRepaints() {
        fun r(l: Double, g: Double = 0.4) = LeanTracker.Reading(true, l, 40.0, 30.0, g)
        assertEquals(LeanDashMath.signature(r(20.1)), LeanDashMath.signature(r(20.4)))
        assertNotEquals(LeanDashMath.signature(r(20.0)), LeanDashMath.signature(r(23.0)))
        assertNotEquals(LeanDashMath.signature(r(20.0, 0.4)), LeanDashMath.signature(r(20.0, 0.7)))
        assertEquals("nc", LeanDashMath.signature(LeanTracker.Reading(false, null, 0.0, 0.0, null)))
        assertEquals("nc", LeanDashMath.signature(null))
    }
}
