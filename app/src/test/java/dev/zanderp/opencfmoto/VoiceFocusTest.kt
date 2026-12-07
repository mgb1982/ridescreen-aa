package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceFocusTest {
    @Test fun onePromptAsksAndGivesBack() {
        val f = VoiceFocus()
        assertTrue(f.begin("a"))
        assertTrue(f.end("a"))
    }

    @Test fun aPromptThatFlushesAnotherKeepsTheFocus() {
        val f = VoiceFocus()
        assertTrue(f.begin("a"))
        assertFalse(f.begin("b"))      // focus already held
        assertFalse(f.end("a"))        // the flushed one ends late: "b" is still speaking
        assertTrue(f.end("b"))
    }

    @Test fun unknownOrRepeatedEndsDoNothing() {
        val f = VoiceFocus()
        assertFalse(f.end("x"))
        assertFalse(f.end(null))
        f.begin("a")
        assertTrue(f.end("a"))
        assertFalse(f.end("a"))
    }

    @Test fun resetTellsWhetherFocusWasHeld() {
        val f = VoiceFocus()
        assertFalse(f.reset())
        f.begin("a")
        assertTrue(f.reset())
        assertTrue(f.begin("b"))       // starts clean
    }
}
