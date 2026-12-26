// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdZeroSpeedTest {
    private var now = 1_000_000L

    /** [seconds] of riding: the bike answers [obd] five times a second and the phone has a new fix at [gps] km/h each second. */
    private fun ObdZeroSpeed.ride(seconds: Int, obd: Double?, gps: Double?): ObdZeroSpeed {
        repeat(seconds * 5) { i ->
            now += 200
            onObd(obd, now)
            if (i % 5 == 0 && gps != null) onGps(gps, now - 100, now)
        }
        return this
    }

    @Test fun aZeroThatNeverMovesIsNoSpeed() {
        val z = ObdZeroSpeed()
        z.ride(4, 0.0, 40.0)
        assertFalse(z.stuck)
        z.ride(1, 0.0, 40.0)
        assertTrue(z.stuck)
        assertFalse(z.wantsFix(now))
        val before = ObdLive.Snapshot(4000.0, 0.0, 90.0, 20.0, now - 200)
        val (speed, at) = ObdLive.speedOf(0.0, before, z, now)
        assertNull(speed)
        assertEquals(0L, at)
        // Nor does it reach the recorded trip.
        assertNull(ObdLive.Snapshot(4000.0, speed, 90.0, 20.0, now, speedAtMs = at).asTripSample().speedKmh)
    }

    @Test fun aStoppedBikeKeepsItsZero() {
        val z = ObdZeroSpeed().ride(120, 0.0, 0.0).ride(60, 0.0, 6.0)
        assertFalse(z.stuck)
        assertEquals(0.0 to now, ObdLive.speedOf(0.0, null, z, now))
    }

    @Test fun aShortJumpOfTheGpsProvesNothing() {
        val z = ObdZeroSpeed()
        repeat(10) { z.ride(3, 0.0, 15.0).ride(1, 0.0, 3.0) }
        assertFalse(z.stuck)
    }

    @Test fun aBikeThatGivesSpeedsNeedsFarMoreProof() {
        val z = ObdZeroSpeed().ride(30, 60.0, 60.0)
        // Braking to a stop: the GPS is a few seconds late.
        z.ride(5, 0.0, 25.0).ride(20, 0.0, 0.0)
        assertFalse(z.stuck)
        z.ride(20, 0.0, 50.0)
        assertFalse(z.stuck)
        z.ride(1, 0.0, 50.0)
        assertTrue(z.stuck)
    }

    @Test fun anySpeedMakesItGoodAgainAtOnce() {
        val z = ObdZeroSpeed(stuckBefore = true)
        z.ride(60, 0.0, 0.0)
        assertTrue("remembered from the last ride", z.stuck)
        now += 200
        z.onObd(3.0, now)
        assertFalse(z.stuck)
        assertEquals(3.0 to now, ObdLive.speedOf(3.0, null, z, now))
    }

    @Test fun theSameFixAgainIsNotAnotherOne() {
        val z = ObdZeroSpeed()
        val fix = now
        repeat(60) { now += 200; z.onObd(0.0, now); z.onGps(80.0, fix, now) }   // into a garage: the last fix stays
        assertFalse(z.stuck)
    }

    @Test fun aBikeThatDoesNotAnswerIsNotSayingZero() {
        val z = ObdZeroSpeed().ride(1, 0.0, 40.0).ride(6, null, 40.0).ride(3, 0.0, 40.0)
        assertFalse(z.stuck)
        assertFalse(ObdZeroSpeed().ride(60, null, 40.0).stuck)
    }

    @Test fun fixesFarApartDoNotAddUp() {
        val z = ObdZeroSpeed()
        repeat(10) { z.ride(4, 0.0, null).ride(1, 0.0, 40.0) }
        assertFalse(z.stuck)
    }

    @Test fun theGpsIsAskedOnlyWhileTheZeroIsInDoubt() {
        val z = ObdZeroSpeed()
        assertFalse(z.wantsFix(now))
        z.onObd(0.0, now)
        assertTrue(z.wantsFix(now))
        z.onObd(12.0, now + 200)
        assertFalse(z.wantsFix(now + 200))
    }

    @Test fun aRecordedTripThatSaidZeroAllTheWay() {
        fun obd(vararg kmh: Double?) = kmh.mapIndexed { i, v -> ObdTripSample(i * 1_000L, rpm = 4000.0, speedKmh = v) }
        fun route(vararg kmh: Int) = kmh.mapIndexed { i, v -> TrackPoint(41.0, 2.0, i * 1_000L, v / 3.6f) }
        val moving = route(0, 12, 30, 50, 60, 55, 20, 0)
        assertTrue(ObdZeroSpeed.wholeTrip(obd(0.0, 0.0, 0.0, null), moving))
        assertFalse(ObdZeroSpeed.wholeTrip(obd(0.0, 25.0, 0.0), moving))
        assertFalse(ObdZeroSpeed.wholeTrip(obd(null, null), moving))
        assertFalse(ObdZeroSpeed.wholeTrip(emptyList(), moving))
        assertFalse(ObdZeroSpeed.wholeTrip(obd(0.0, 0.0), route(0, 1, 0, 14, 2, 0)))
    }

    @Test
    fun aSpeedInDoubtProvesNothing() {
        assertEquals(36.0, ObdZeroSpeed.provenKmh(10f, null), 0.01)
        assertEquals(36.0, ObdZeroSpeed.provenKmh(10f, 1f), 0.01)
        assertEquals(36.0, ObdZeroSpeed.provenKmh(10f, 5f), 0.01)
        assertEquals(0.0, ObdZeroSpeed.provenKmh(4f, 2.5f), 0.0)
        assertEquals(0.0, ObdZeroSpeed.provenKmh(0f, 0.3f), 0.0)
    }
}
