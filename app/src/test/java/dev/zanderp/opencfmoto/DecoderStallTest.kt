package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.aa.DecoderStall
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Voge SR450X, 12 Dec 2026: the decoder restarted on the first frame after a still screen. */
class DecoderStallTest {

    /** A decoder that has just answered a frame at t = 10 s. */
    private fun running() = DecoderStall().apply { onInput(9_990); onOutput(10_000) }

    @Test fun firstFrameAfterAStillScreenIsNotAStall() {
        val s = running()
        s.onInput(13_860)
        assertFalse(s.isStalled(13_860))
        s.onOutput(13_880)
        assertFalse(s.isStalled(13_881))
    }

    @Test fun aFrameHeldBackDuringThePauseIsNotAStall() {
        val s = running()
        s.onInput(10_050) // the decoder keeps it until the next one
        assertFalse(s.isStalled(10_500))
        s.onInput(20_000)
        assertFalse(s.isStalled(20_000))
    }

    @Test fun noInputIsNeverAStall() {
        assertFalse(running().isStalled(60_000))
    }

    @Test fun framesGoingInAndNoneComingOutIsAStall() {
        val s = running()
        var t = 10_100L
        while (t <= 13_000L) { s.onInput(t); assertFalse(s.isStalled(t)); t += 200 }
        s.onInput(13_200)
        assertTrue(s.isStalled(13_200))
    }

    @Test fun aDecoderThatDiesDuringThePauseIsCaughtThreeSecondsAfterVideoIsBack() {
        val s = running()
        var t = 30_000L
        while (t <= 33_000L) { s.onInput(t); assertFalse(s.isStalled(t)); t += 200 }
        s.onInput(33_200)
        assertTrue(s.isStalled(33_200))
    }

    @Test fun aDeadDecoderFedInShortBurstsIsStillCaught() {
        val s = running()
        for (burst in 0 until 4) for (i in 0 until 5) s.onInput(12_000L + burst * 2_000 + i * 50)
        assertTrue(s.isStalled(18_200))
    }

    @Test fun nothingIsDecidedBeforeTheFirstFrameOut() {
        val s = DecoderStall()
        for (t in 1_000L..9_000L step 200) s.onInput(t)
        assertFalse(s.isStalled(9_000))
    }

    @Test fun resetForgetsTheOldDecoder() {
        val s = running()
        for (t in 10_100L..14_000L step 100) s.onInput(t)
        assertTrue(s.isStalled(14_000))
        s.reset()
        s.onInput(14_100)
        assertFalse(s.isStalled(14_100))
    }
}
