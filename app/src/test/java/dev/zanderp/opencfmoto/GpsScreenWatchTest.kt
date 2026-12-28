package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.GpsScreenWatch.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsScreenWatchTest {
    private val w = GpsScreenWatch()
    private var now = 1_000_000L
    private var fix = 0L
    private val said = ArrayList<Step>()

    /** [seconds] of ride in ticks of 5 s; [gps]: positions keep coming. */
    private fun ride(seconds: Int, screen: Boolean, gps: Boolean, saver: Boolean = false, map: Boolean = true): List<Step> {
        said.clear()
        repeat(seconds / 5) {
            now += 5_000L
            if (gps) fix = now - 300L
            w.tick(now, map, screen, fix, saver).let { if (it != Step.NONE) said.add(it) }
        }
        return said.toList()
    }

    @Test fun aSaverThatCutsTheGpsLightsTheScreenAndHoldsIt() {
        assertEquals(emptyList<Step>(), ride(30, screen = true, gps = true, saver = true))
        assertEquals(listOf(Step.LIGHT), ride(5, screen = false, gps = false, saver = true))
        assertTrue(w.holds)
        assertEquals(listOf(Step.CONFIRMED), ride(60, screen = true, gps = true, saver = true))
        assertTrue(w.holds)
        // Its saver off: the phone may lock again.
        assertEquals(listOf(Step.LET_GO), ride(20, screen = true, gps = true, saver = false))
        assertFalse(w.holds)
    }

    @Test fun connectedFromThePocketWithNoFirstPosition() {
        assertEquals(listOf(Step.LIGHT), ride(10, screen = false, gps = false, saver = true))
        // A garage: no GPS with the screen on either, but letting go would only cut it again.
        assertEquals(emptyList<Step>(), ride(120, screen = true, gps = false, saver = true))
        assertEquals(listOf(Step.CONFIRMED), ride(10, screen = true, gps = true, saver = true))
    }

    @Test fun anUnknownCauseWaitsLongerAndIsHeldTheSecondTime() {
        ride(30, screen = true, gps = true)
        assertEquals(emptyList<Step>(), ride(60, screen = false, gps = true))
        assertEquals(emptyList<Step>(), ride(15, screen = false, gps = false))
        assertEquals(listOf(Step.LIGHT), ride(5, screen = false, gps = false))
        assertEquals(listOf(Step.LET_GO), ride(30, screen = true, gps = true))
        // The screen goes off by itself and the GPS with it, again: it is the phone.
        assertEquals(listOf(Step.LIGHT), ride(5, screen = false, gps = false))
        assertEquals(listOf(Step.CONFIRMED), ride(60, screen = true, gps = true))
        // Known by now: turned off by hand, it does not take 20 s again.
        assertEquals(listOf(Step.LIGHT), ride(5, screen = false, gps = false))
    }

    @Test fun aTunnelLetsTheScreenGoAndDoesNotTryAgain() {
        ride(30, screen = true, gps = true)
        ride(30, screen = false, gps = true)
        assertEquals(listOf(Step.LIGHT), ride(20, screen = false, gps = false))
        assertEquals(listOf(Step.LET_GO), ride(30, screen = true, gps = false))
        assertEquals(emptyList<Step>(), ride(300, screen = false, gps = false))
        // Out of it, and into another one.
        assertEquals(emptyList<Step>(), ride(30, screen = false, gps = true))
        assertEquals(listOf(Step.LIGHT), ride(20, screen = false, gps = false))
    }

    @Test fun shortTunnelsDoNotLeaveTheScreenOnForTheRestOfTheRide() {
        ride(30, screen = true, gps = true)
        repeat(4) {
            ride(300, screen = false, gps = true)
            assertEquals(listOf(Step.LIGHT), ride(20, screen = false, gps = false))
            assertEquals(listOf(Step.LET_GO), ride(20, screen = true, gps = true))
            assertFalse(w.holds)
        }
    }

    @Test fun screenOffWhenTheGpsWasAlreadyLost() {
        ride(30, screen = true, gps = true)
        ride(40, screen = true, gps = false)
        assertEquals(emptyList<Step>(), ride(120, screen = false, gps = false))
    }

    @Test fun neverAPositionAndNoSaverSaysNothing() {
        assertEquals(emptyList<Step>(), ride(300, screen = false, gps = false))
    }

    @Test fun theRiderWhoKeepsTurningItOffWins() {
        ride(10, screen = true, gps = true, saver = true)
        assertEquals(listOf(Step.LIGHT, Step.LIGHT, Step.LIGHT, Step.LET_GO), ride(20, screen = false, gps = false, saver = true))
        assertEquals(emptyList<Step>(), ride(60, screen = false, gps = false, saver = true))
        // On again by hand: a new start.
        ride(10, screen = true, gps = true, saver = true)
        assertEquals(listOf(Step.LIGHT), ride(5, screen = false, gps = false, saver = true))
    }

    @Test fun theMapEndsAndTheScreenIsLetGo() {
        ride(10, screen = true, gps = true, saver = true)
        ride(5, screen = false, gps = false, saver = true)
        assertEquals(listOf(Step.LET_GO), ride(10, screen = true, gps = true, saver = true, map = false))
        assertEquals(emptyList<Step>(), ride(60, screen = false, gps = false, saver = true, map = false))
    }

    @Test fun saverModes() {
        assertFalse(GpsScreenWatch.saverCuts(false, 1))
        assertEquals(listOf(false, true, true, false, true), (0..4).map { GpsScreenWatch.saverCuts(true, it) })
    }
}
