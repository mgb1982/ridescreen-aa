package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullWaitTest {
    @Test fun waitsOnButStaysUnderTheDashTimeout() {
        assertTrue(PullWait.keepWaiting(0))
        assertTrue(PullWait.keepWaiting(5_999))
        assertFalse(PullWait.keepWaiting(6_000))
        // 1.5 s first wait + the extra + one last step must end before the dash gives up at about 9 s.
        assertTrue(1_500 + PullWait.MAX_EXTRA_MS + PullWait.STEP_MS < 9_000)
    }
}
