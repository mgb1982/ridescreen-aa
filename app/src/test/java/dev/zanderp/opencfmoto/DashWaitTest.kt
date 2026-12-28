package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** QJ 125 (channel 37501), 22 and 25 Dec 2026: linked for minutes, never asked for the picture, and the app said nothing. */
class DashWaitTest {

    @Test fun aLinkedDashThatAsksForNothingGetsTheHint() {
        assertTrue(DashWait.hintDue(8_000, yunmo = false, phase = Phase.PXC_CONNECTING))
        assertTrue(DashWait.hintDue(60_000, yunmo = false, phase = Phase.RECONNECTING))
    }

    @Test fun ordinaryLinksNeverSeeIt() {
        assertFalse(DashWait.hintDue(0, yunmo = false, phase = Phase.PXC_CONNECTING))      // not linked, or it asked
        assertFalse(DashWait.hintDue(5_700, yunmo = false, phase = Phase.PXC_CONNECTING))  // the slowest ordinary one
        assertFalse(DashWait.hintDue(60_000, yunmo = true, phase = Phase.PXC_CONNECTING))
        for (p in listOf(Phase.STREAMING, Phase.MIRRORING, Phase.ERROR, Phase.STOPPED, Phase.IDLE)) {
            assertFalse(p.name, DashWait.hintDue(60_000, yunmo = false, phase = p))
        }
    }

    @Test fun aGreetedDashThatDoesNotCallIsGreetedAgain() {
        // 95 % call back within 0.8 s, so an ordinary one never gets a second greeting.
        assertEquals(5_000L, DashWait.nextGreetingAfter(1))
        assertEquals(5_000L, DashWait.nextGreetingAfter(6))
        // It goes on for as long as the rider waits, less often.
        assertEquals(15_000L, DashWait.nextGreetingAfter(7))
        assertEquals(15_000L, DashWait.nextGreetingAfter(500))
    }

    @Test fun theHintLeavesWithTheFirstPictureAndTheNameIsBack() {
        val hint = ConnectionDetail("My bike").next(Phase.PXC_CONNECTING, "hint", newPassing = true)
        assertEquals("hint", hint.text)
        assertEquals("My bike", hint.next(Phase.STREAMING, null, newPassing = false).text)
        val second = hint.next(Phase.RECONNECTING, "another hint", newPassing = true)
        assertEquals("another hint", second.text)
        assertEquals("My bike", second.next(Phase.STREAMING, null, newPassing = false).text)
        assertEquals("", ConnectionDetail().next(Phase.PXC_CONNECTING, "hint", newPassing = true).next(Phase.STREAMING, null, newPassing = false).text)
    }

    @Test fun theBikeNameStillStaysOnceConnected() {
        val named = ConnectionDetail().next(Phase.PXC_CONNECTING, "My bike", newPassing = false)
        assertEquals("My bike", named.next(Phase.STREAMING, null, newPassing = false).text)
    }

    @Test fun anErrorStillLeavesOnceThingsRecover() {
        val error = ConnectionDetail("My bike").next(Phase.ERROR, "lost bike link", newPassing = false)
        assertEquals("lost bike link", error.text)
        assertEquals("", error.next(Phase.PXC_CONNECTING, null, newPassing = false).text)
        assertEquals("My bike", error.next(Phase.STARTING_AA, "My bike", newPassing = false).text)
    }

    @Test fun logsKeepTheEnglishOfAMessageInAnotherLanguage() {
        val shown = ConnectionDetail("My bike").next(Phase.ERROR, "se perdió el enlace", false, "lost bike link")
        assertEquals("se perdió el enlace", shown.text)
        assertEquals("lost bike link", shown.english)
        assertEquals("", shown.next(Phase.STREAMING, null, false).english)
        assertEquals("My bike", ConnectionDetail("My bike").next(Phase.STREAMING, null, false).english)
    }
}
