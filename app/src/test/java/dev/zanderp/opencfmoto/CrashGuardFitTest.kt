package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashGuardFitTest {
    private val mark = "\n=== LogBus snapshot ===\n"

    @Test fun shortTextIsUntouched() { assertEquals("abc", CrashGuard.fitReport("abc", 100)) }

    @Test fun crashKeepsStackAndTheEndOfTheLog() {
        val log = (1..2000).joinToString("\n") { "line $it" }
        val text = "=== FATAL ===\nstack trace here" + mark + log
        val out = CrashGuard.fitReport(text, 1000)
        assertTrue(out.length <= 1000)
        assertTrue(out.startsWith("=== FATAL ===\nstack trace here"))
        assertTrue(out.endsWith("line 2000"))
        assertTrue(out.contains("cut to fit"))
    }

    @Test fun textWithoutSnapshotKeepsItsStart() {
        val out = CrashGuard.fitReport("x".repeat(50) + "END", 20)
        assertEquals(20, out.length)
        assertTrue(!out.contains("END"))
    }
}
