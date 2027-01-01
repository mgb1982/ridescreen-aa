// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReelFeedTest {
    private var t = 1_000L
    private fun feed(n: Int, whole: Boolean = true) = ReelFeed(15) { t }.apply { repeat(n) { add(it * 1000L / 15, byteArrayOf(it.toByte())) }; if (whole) finish() }

    @Test fun everyPictureInOrderAndOnce() {
        val f = feed(20)
        for (i in 0 until 20) { assertArrayEquals(byteArrayOf(i.toByte()), f.next(0)); t += 67 }
        assertTrue(f.over)
        assertNull(f.next(0))
        assertEquals(15.0, f.rate, 0.2)
        assertEquals(67L, f.longestGap)
        assertEquals(0, f.starved)
    }

    @Test fun aFasterDashDoesNotHurryTheFilm() {
        val f = feed(40)
        var got = 0
        while (t < 2_000) { if (f.next(0) != null) got++; t += 5 }
        assertTrue("$got", got in 14..17)
    }

    @Test fun afterACutItGoesOnWithoutRunning() {
        val f = feed(40)
        repeat(5) { f.next(0); t += 67 }
        t += 900
        assertArrayEquals(byteArrayOf(5), f.next(0))
        assertNull(f.next(0))
        t += 67
        assertArrayEquals(byteArrayOf(6), f.next(0))
    }

    @Test fun theClockIsThatOfThePictureOnTheDash() {
        val f = feed(30)
        assertEquals(0L, f.now())
        repeat(10) { f.next(0); t += 67 }
        assertEquals(9 * 1000L / 15 + 66, f.now())
        t += 5_000
        assertEquals("it stops with the dash", 9 * 1000L / 15 + 66, f.now())
    }

    @Test fun itSaysWhenItIsEnding() {
        val f = feed(10, whole = false)
        repeat(8) { f.next(0); t += 67 }
        assertFalse("there may be more", f.handing)
        f.finish()
        assertTrue(f.handing)
        assertTrue(f.ending)
        assertFalse(f.over)
        repeat(2) { f.next(0); t += 67 }
        assertTrue(f.over)
    }

    /** What comes after it is painted first, and made into video later: the other way round the bare map was seen. */
    @Test fun whatComesNextIsPaintedBeforeItIsNeeded() {
        val f = feed(40)
        var ending = -1; var handing = -1
        for (i in 1..40) { f.next(0); t += 67; if (ending < 0 && f.ending) ending = i; if (handing < 0 && f.handing) handing = i }
        assertEquals(26, ending)
        assertEquals(36, handing)
    }

    @Test fun askedBeforeItIsMade() {
        val f = feed(1, whole = false)
        f.next(0); t += 67
        assertNull(f.next(0))
        assertEquals(1, f.starved)
        f.add(67, byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), f.next(0))
    }

    @Test fun theNextReelGoesAtThePaceOfTheDash() {
        assertEquals(15, ReelFeed.fpsAfter(15, 15.4))
        assertEquals(15, ReelFeed.fpsAfter(15, 14.3))
        assertEquals(11, ReelFeed.fpsAfter(15, 11.6))
        assertEquals(12, ReelFeed.fpsAfter(11, 11.5))
        assertEquals(8, ReelFeed.fpsAfter(15, 3.0))
    }
}
