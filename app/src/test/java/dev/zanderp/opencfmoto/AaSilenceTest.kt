package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.AaSilence.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CeeC, 6 Dec 2026: ~200 relaunches in one ride, each cutting the intercom's music. */
class AaSilenceTest {

    @Test fun silenceUnderTheSaverFirstGivesTheScreenBack() {
        assertEquals(Verdict.PROBE, AaSilence.onReadTimeout(lossHeld = true, timeoutsInARow = 1))
    }

    @Test fun aSecondSilenceInARowIsReallyDead() {
        assertEquals(Verdict.DEAD, AaSilence.onReadTimeout(lossHeld = true, timeoutsInARow = 2))
        // After the probe the screen is back with Android Auto, so the next timeout comes with lossHeld = false.
        assertEquals(Verdict.DEAD, AaSilence.onReadTimeout(lossHeld = false, timeoutsInARow = 2))
    }

    @Test fun withoutTheSaverSilenceIsDeadAsBefore() {
        assertEquals(Verdict.DEAD, AaSilence.onReadTimeout(lossHeld = false, timeoutsInARow = 1))
    }

    @Test fun pingsOnlyWhileTheSaverHoldsTheScreen() {
        assertTrue(AaSilence.pingDue(lossHeld = true, nowMs = 10_000, lastPingMs = 0))
        assertFalse(AaSilence.pingDue(lossHeld = false, nowMs = 10_000, lastPingMs = 0))
    }

    @Test fun pingsAreSpacedWellUnderTheReadTimeout() {
        assertFalse(AaSilence.pingDue(true, nowMs = 13_999, lastPingMs = 10_000))
        assertTrue(AaSilence.pingDue(true, nowMs = 14_000, lastPingMs = 10_000))
        // At least three chances for an answer before the 15 s timeout.
        assertTrue(15_000 / AaSilence.PING_EVERY_MS >= 3)
    }

    // 703F, 25 Dec 2026: a still map, no saver, and a relaunch exactly 15 s after Android Auto's last message.

    @Test fun aStillMapIsAskedBeforeTheReadTimeout() {
        var last = 0L
        var pings = 0
        // The keep-alive runs once a second; Android Auto's last message was at 100 s and it never answers.
        for (now in 101_000L until 115_000L step 1_000L) {
            val quiet = AaSilence.quiet(steady = true, nowMs = now, lastMessageMs = 100_000)
            if (AaSilence.pingDue(lossHeld = false, nowMs = now, lastPingMs = last, quiet = quiet)) { last = now; pings++ }
        }
        assertEquals(3, pings)
    }

    @Test fun noPingsWhileAndroidAutoIsTalkingOrBeforeItsPicture() {
        assertFalse(AaSilence.quiet(steady = true, nowMs = 104_999, lastMessageMs = 100_000))
        assertTrue(AaSilence.quiet(steady = true, nowMs = 105_000, lastMessageMs = 100_000))
        assertFalse(AaSilence.quiet(steady = false, nowMs = 114_000, lastMessageMs = 100_000))
        assertFalse(AaSilence.quiet(steady = true, nowMs = 114_000, lastMessageMs = 0))
    }
}
