// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnrTraceTest {
    private val dump = """
        ----- pid 4242 at 2026-12-23 23:35:01.000000000+0100 -----
        Cmd line: dev.zanderp.opencfmoto

        "Signal Catcher" daemon prio=10 tid=6 Runnable
          at dev.zanderp.opencfmoto.Other.thing(Other.kt:1)

        "main" prio=5 tid=1 Runnable
          | group="main" sCount=0 ucsCount=0 flags=0 obj=0x71e0a3c8 self=0xb400007a
          | held mutexes= "mutator lock"(shared held)
          at java.util.regex.Matcher.find(Matcher.java:700)
          at kotlin.text.Regex.find(Regex.kt:120)
          at dev.zanderp.opencfmoto.GpxParser.parse(GpxParser.kt:130)
          - locked <0x0c0ffee1> (a java.lang.Object)
          at dev.zanderp.opencfmoto.GpxDashUi.bind(GpxDashUi.kt:90)
          at android.os.Handler.dispatchMessage(Handler.java:110)

        "OkHttp" daemon prio=5 tid=9 Native
          at dev.zanderp.opencfmoto.Net.call(Net.kt:9)
    """.trimIndent()

    @Test fun theMainThreadAndOnlyItIsRead() {
        val m = AnrTrace.mainThread(dump.lineSequence())!!
        assertEquals("GpxParser.parse(GpxParser.kt:130)", m.where)
        assertEquals("at java.util.regex.Matcher.find(Matcher.java:700)", m.stack.first())
        assertTrue(m.stack.any { "GpxDashUi.bind" in it })
        assertFalse(m.stack.any { "Other" in it || "Net.call" in it || "0x" in it })
    }

    @Test fun waitingForALockSaysWhichThreadHoldsIt() {
        val t = "\"main\" prio=5 tid=1 Blocked\n  at a.B.c(B.java:1)\n  - waiting to lock <0x0d15ea5e> (a java.lang.Object) held by thread 23\n"
        assertEquals("- waiting to lock <> (a java.lang.Object) held by thread 23", AnrTrace.mainThread(t.lineSequence())!!.stack[1])
    }

    @Test fun noMainThreadIsNoAnswer() {
        assertNull(AnrTrace.mainThread(emptySequence()))
        assertNull(AnrTrace.mainThread(sequenceOf("\"main\" prio=5", "  | group", "")))
    }

    @Test fun theSameFaultGivesTheSameFirstLineWhateverTheWindow() {
        fun report(hex: String) = AnrTrace.report("Previous process ended: ANR", "user request after error: $hex dev.zanderp.opencfmoto/dev.zanderp.opencfmoto.GpxActivity is not responding. Waited 5000ms for FocusEvent(hasFocus=false)", AnrTrace.mainThread(dump.lineSequence())).lines()
        fun first(hex: String) = report(hex).first()
        assertEquals(first("1a2b3c4"), first("e5f6a78"))
        assertTrue(first("1a2b3c4").startsWith("Previous process ended: ANR · at GpxParser.parse(GpxParser.kt:130)"))
        // Every phone's own words, on the second line: on the first they made another error of each.
        assertTrue("Waited 5000ms" in report("1a2b3c4")[1])
    }

    @Test fun aReportWithoutADumpIsTheOldOne() =
        assertEquals("Head\nGpxActivity is not responding", AnrTrace.report("Head", "GpxActivity is not responding", null))
}
