package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureSizeTest {
    private val given = ArrayList<Pair<Int, Int>>()
    private val resize = { w: Int, h: Int -> given.add(w to h); Unit }

    /** The case of 27 Dec 2026: the display was asked for lying down and Android says "upright" before we have it. */
    @Test
    fun aSizeSaidBeforeTheDisplayIsThereIsNotLost() {
        val c = CaptureSize(3120 to 1440)
        assertTrue(c.say(1440 to 3120))
        assertEquals(emptyList<Pair<Int, Int>>(), given)
        c.ready(resize)
        assertEquals(listOf(1440 to 3120), given)
    }

    @Test
    fun theLastOneSaidIsTheOneThatCounts() {
        val c = CaptureSize(3120 to 1440)
        c.say(1440 to 3120)
        c.say(1080 to 1080)
        c.ready(resize)
        assertEquals(listOf(1080 to 1080), given)
    }

    @Test
    fun withTheDisplayThereEachTurnGoesStraightToIt() {
        val c = CaptureSize(1440 to 3120)
        c.ready(resize)
        assertEquals(emptyList<Pair<Int, Int>>(), given)
        assertTrue(c.say(3120 to 1440))
        assertFalse(c.say(3120 to 1440))
        assertTrue(c.say(1440 to 3120))
        assertEquals(listOf(3120 to 1440, 1440 to 3120), given)
    }

    @Test
    fun turnedAndBackBeforeTheDisplayIsThereNeedsNothing() {
        val c = CaptureSize(3120 to 1440)
        c.say(1440 to 3120)
        c.say(3120 to 1440)
        c.ready(resize)
        assertEquals(emptyList<Pair<Int, Int>>(), given)
    }

    /** Android's thread and ours at once, many times: whatever the order, the display ends with the size said. */
    @Test
    fun saidAtTheVeryMomentTheDisplayArrives() {
        repeat(2_000) {
            var last = 3120 to 1440
            val c = CaptureSize(last)
            val android = Thread { c.say(1440 to 3120) }
            android.start()
            c.ready { w, h -> last = w to h }
            android.join()
            assertEquals(1440 to 3120, last)
        }
    }
}
