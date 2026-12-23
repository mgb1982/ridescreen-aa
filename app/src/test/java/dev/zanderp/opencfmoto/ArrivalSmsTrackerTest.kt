package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.ArrivalSmsTracker.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArrivalSmsTrackerTest {
    @Test fun sentOnlyWhenEveryPartLeft() {
        val t = ArrivalSmsTracker(2)
        assertNull(t.onPart(true))
        assertEquals(Result.SENT, t.onPart(true))
        assertNull(t.onPart(true))
    }

    @Test fun firstFailureFailsAndStaysFinished() {
        val t = ArrivalSmsTracker(3)
        assertNull(t.onPart(true))
        assertEquals(Result.FAILED, t.onPart(false))
        assertNull(t.onPart(true))
    }

    @Test fun singlePart() { assertEquals(Result.SENT, ArrivalSmsTracker(1).onPart(true)) }
}
