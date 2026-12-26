// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.LockEndsTrip.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockEndsTripTest {
    private val lock = PkeUnlock.Action.LOCK

    @Test
    fun confirmedLockStandingStillEndsTheRide() {
        assertEquals(Decision.END, LockEndsTrip.decide(true, lock, ok = true, mismatch = false, speedKmh = 0.0, engineRunning = false))
        assertEquals(Decision.END, LockEndsTrip.decide(true, lock, ok = true, mismatch = false, speedKmh = null, engineRunning = null))
    }

    @Test
    fun failedOrUnconfirmedLockDoesNothing() {
        assertEquals(Decision.SKIP_NOT_LOCKED, LockEndsTrip.decide(true, lock, ok = false, mismatch = false, speedKmh = 0.0, engineRunning = false))
        assertEquals(Decision.SKIP_NOT_LOCKED, LockEndsTrip.decide(true, lock, ok = true, mismatch = true, speedKmh = 0.0, engineRunning = false))
        assertEquals(Decision.SKIP_NOT_LOCKED, LockEndsTrip.decide(true, PkeUnlock.Action.UNLOCK, ok = true, mismatch = false, speedKmh = 0.0, engineRunning = false))
    }

    @Test
    fun movingOrEngineOnKeepsTheRide() {
        assertEquals(Decision.SKIP_MOVING, LockEndsTrip.decide(true, lock, ok = true, mismatch = false, speedKmh = 12.0, engineRunning = false))
        assertEquals(Decision.END, LockEndsTrip.decide(true, lock, ok = true, mismatch = false, speedKmh = 5.0, engineRunning = false))
        assertEquals(Decision.SKIP_ENGINE, LockEndsTrip.decide(true, lock, ok = true, mismatch = false, speedKmh = 0.0, engineRunning = true))
    }

    @Test
    fun optionOff() {
        assertEquals(Decision.SKIP_OFF, LockEndsTrip.decide(false, lock, ok = true, mismatch = false, speedKmh = 0.0, engineRunning = false))
    }

    @Test
    fun lastExitOnlyReportsKillsWhileInUse() {
        assertTrue(LastExit.worthReporting(3, 125, live = true))     // low memory while projecting
        assertTrue(LastExit.worthReporting(3, 100, live = false))    // in front, on a menu
        assertFalse(LastExit.worthReporting(3, 125, live = false))   // the night waiting for the bike
        assertFalse(LastExit.worthReporting(2, 230, live = false))   // swiped out of the recents list
        assertFalse(LastExit.worthReporting(3, 400, live = false))   // cached in the background: normal
        assertFalse(LastExit.worthReporting(2, 300, live = false))
        assertTrue(LastExit.worthReporting(5, 400, live = false))    // native crash: always
        assertTrue(LastExit.worthReporting(6, 400, live = false))    // ANR: always
        assertFalse(LastExit.worthReporting(10, 100, live = true))   // user requested: never
    }

    @Test
    fun obdLiveEngineThreshold() {
        assertFalse(ObdLive.engineFromRpm(0.0))
        assertFalse(ObdLive.engineFromRpm(250.0))
        assertTrue(ObdLive.engineFromRpm(1700.0))
    }

    @Test
    fun lockRefusedWhileMoving() {
        assertTrue(LockEndsTrip.tooFastToLock(obdKmh = 2.0, gpsKmh = null))
        assertTrue(LockEndsTrip.tooFastToLock(obdKmh = 40.0, gpsKmh = 0.0))   // OBD wins over GPS
        assertFalse(LockEndsTrip.tooFastToLock(obdKmh = 0.0, gpsKmh = 30.0))  // OBD says stopped
        assertFalse(LockEndsTrip.tooFastToLock(obdKmh = 1.0, gpsKmh = null))  // 1 km/h is still allowed
        assertTrue(LockEndsTrip.tooFastToLock(obdKmh = null, gpsKmh = 12.0))
        assertFalse(LockEndsTrip.tooFastToLock(obdKmh = null, gpsKmh = 2.0))  // GPS noise at a standstill
    }

    @Test
    fun lockNeverBlockedWithoutSpeedData() {
        assertFalse(LockEndsTrip.tooFastToLock(obdKmh = null, gpsKmh = null))
    }

    @Test
    fun engineRunningKeepsTheRideAfterALock() {
        assertEquals(Decision.SKIP_ENGINE, LockEndsTrip.decide(true, lock, ok = true, mismatch = false, speedKmh = 0.0, engineRunning = true))
    }

    @Test
    fun runningEngineRefusesOnlyTheLock() {
        assertEquals(PkeUnlock.Failure.ENGINE_RUNNING, LockEndsTrip.refusal(lock, moving = false, engineRunning = true))
        assertNull(LockEndsTrip.refusal(PkeUnlock.Action.UNLOCK, moving = true, engineRunning = true))
        assertNull(LockEndsTrip.refusal(PkeUnlock.Action.OILBOX, moving = false, engineRunning = true))
        assertNull(LockEndsTrip.refusal(PkeUnlock.Action.CUSHION, moving = false, engineRunning = true))
    }

    @Test
    fun movingStillRefusesLockSeatAndFuelCap() {
        for (a in listOf(lock, PkeUnlock.Action.OILBOX, PkeUnlock.Action.CUSHION)) {
            assertEquals(PkeUnlock.Failure.MOVING, LockEndsTrip.refusal(a, moving = true, engineRunning = false))
            assertEquals(PkeUnlock.Failure.MOVING, LockEndsTrip.refusal(a, moving = true, engineRunning = true))
        }
        assertNull(LockEndsTrip.refusal(lock, moving = false, engineRunning = false))
    }

    @Test
    fun onlyAReadingAfterTheTapProvesARunningEngine() {
        val tap = 100_000L
        // Read after the tap: running for sure.
        assertEquals(LockEndsTrip.Engine.RUNNING, LockEndsTrip.engineAt(1500.0, readMs = 100_300L, tapMs = tap, nowMs = 100_400L))
        // Read before it: the rider may have just switched the bike off, so wait for another one…
        assertEquals(LockEndsTrip.Engine.WAIT, LockEndsTrip.engineAt(1500.0, readMs = 99_000L, tapMs = tap, nowMs = 100_100L))
        // …and if none comes in 5 s (the ECU is off), the lock goes.
        assertEquals(LockEndsTrip.Engine.NOT_KNOWN_RUNNING, LockEndsTrip.engineAt(1500.0, readMs = 99_000L, tapMs = tap, nowMs = 104_001L))
    }

    @Test
    fun stoppedOrUnknownEngineNeverStopsTheLock() {
        assertEquals(LockEndsTrip.Engine.NOT_KNOWN_RUNNING, LockEndsTrip.engineAt(0.0, readMs = 100_300L, tapMs = 100_000L, nowMs = 100_400L))
        assertEquals(LockEndsTrip.Engine.NOT_KNOWN_RUNNING, LockEndsTrip.engineAt(null, readMs = 100_300L, tapMs = 100_000L, nowMs = 100_400L))
    }
}
