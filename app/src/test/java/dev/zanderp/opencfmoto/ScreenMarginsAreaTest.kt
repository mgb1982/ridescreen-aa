package dev.zanderp.opencfmoto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMarginsAreaTest {
    @Test fun normalMarginsPass() {
        assertTrue(ScreenMargins.leavesUsableArea(800, 480, 22, 0, 0, 0))
        assertTrue(ScreenMargins.leavesUsableArea(800, 480, 100, 100, 100, 100))
    }

    @Test fun marginsThatLeaveOnePixelAreRefused() {
        assertFalse(ScreenMargins.leavesUsableArea(800, 480, 400, 400, 0, 0))   // 480 - 800 < 0
        assertFalse(ScreenMargins.leavesUsableArea(800, 480, 0, 0, 400, 399))   // 1 px wide
        assertFalse(ScreenMargins.leavesUsableArea(800, 480, 0, 361, 0, 0))     // 119 px high
        assertTrue(ScreenMargins.leavesUsableArea(800, 480, 0, 360, 0, 0))      // 120 px high
        assertTrue(ScreenMargins.leavesUsableArea(800, 480, 0, 0, 320, 320))    // 160 px wide
    }

    @Test fun unknownCanvasDoesNotRefuse() {
        assertTrue(ScreenMargins.leavesUsableArea(0, 0, 400, 400, 400, 400))
    }

    @Test fun smallCanvasUsesFortyPercent() {
        assertTrue(ScreenMargins.leavesUsableArea(200, 100, 0, 0, 120, 0))   // 80 x 100: 40 % of 200 = 80
        assertFalse(ScreenMargins.leavesUsableArea(200, 100, 0, 0, 121, 0))
    }

    @Test fun badStoredMarginsFallBackToTheProfileDefault() {
        val mine = intArrayOf(400, 400, 0, 0)
        val profile = intArrayOf(22, 0, 0, 0)
        assertArrayEquals(profile, ScreenMargins.pick(800, 480, mine, profile))
        assertArrayEquals(intArrayOf(10, 10, 10, 10), ScreenMargins.pick(800, 480, intArrayOf(10, 10, 10, 10), profile))
        // A default that does not fit either: no margins at all.
        assertArrayEquals(intArrayOf(0, 0, 0, 0), ScreenMargins.pick(800, 480, mine, intArrayOf(300, 300, 0, 0)))
    }
}
