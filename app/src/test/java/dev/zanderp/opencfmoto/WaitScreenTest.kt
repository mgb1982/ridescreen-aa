package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitScreenTest {
    @Test fun secondsFromTicks() {
        assertTrue(WaitScreen.clockLine(0).endsWith(" 0 s"))
        assertTrue(WaitScreen.clockLine(536).endsWith(" 53 s"))
    }

    @Test fun theLineKeepsChangingSoFramesKeepFlowing() {
        assertNotEquals(WaitScreen.clockLine(0), WaitScreen.clockLine(2))
    }

    @Test fun hintAfterThirtySeconds() {
        assertFalse(WaitScreen.showHint(299))
        assertTrue(WaitScreen.showHint(300))
        assertEquals(300, WaitScreen.HINT_AFTER_TICKS)
    }
}
