// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GreenDiagFormatTest {
    @Test fun ages() {
        assertEquals("never", GreenDiagFormat.age(10_000, 0))
        assertEquals("850ms", GreenDiagFormat.age(10_850, 10_000))
        assertEquals("12.3s", GreenDiagFormat.age(22_350, 10_000))
        assertEquals("0ms", GreenDiagFormat.age(5_000, 6_000))   // clock skew never goes negative
    }

    @Test fun locks() {
        assertEquals("none", GreenDiagFormat.lock(exists = false, held = false))
        assertEquals("held", GreenDiagFormat.lock(exists = true, held = true))
        assertEquals("free", GreenDiagFormat.lock(exists = true, held = false))
    }

    @Test fun keyframeAskedButNeverEncodedIsFlagged() {
        val s = GreenDiagFormat.keyframes(20_000, requestedAt = 15_000, requestReason = "resume", encodedAt = 9_000, servedAt = 9_100, awaitingKey = true)
        assertTrue(s, s.contains("ASKED-NOT-ENCODED"))
        assertTrue(s, s.contains("(resume)"))
        assertTrue(s, s.contains("dropping-P-until-key"))
        assertFalse(s, s.contains("ENCODED-NOT-SERVED"))
    }

    @Test fun keyframeEncodedButNotServedIsFlagged() {
        val s = GreenDiagFormat.keyframes(20_000, requestedAt = 15_000, requestReason = null, encodedAt = 16_000, servedAt = 9_000, awaitingKey = false)
        assertTrue(s, s.contains("ENCODED-NOT-SERVED"))
        assertFalse(s, s.contains("ASKED-NOT-ENCODED"))
    }

    @Test fun healthyChainHasNoFlags() {
        val s = GreenDiagFormat.keyframes(20_000, 15_000, "manual", 15_100, 15_200, false)
        assertEquals("key asked=5.0s(manual) encoded=4.9s served=4.8s", s)
    }

    @Test fun followUpsAreIncreasing() {
        val f = GreenDiagFormat.FOLLOW_UPS_MS
        for (i in 1 until f.size) assertTrue(f[i] > f[i - 1])
    }
}
