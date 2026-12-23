// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.OfflineAreaNames.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAreaNamesTest {
    private val a = Box(41.0, 40.0, 3.0, 2.0)
    private val aAgain = Box(41.01, 40.01, 3.01, 2.01)
    private val elsewhere = Box(38.0, 37.0, -3.0, -4.0)

    @Test fun sameAreaIsAnUpdate() {
        assertTrue(OfflineAreaNames.sameArea(a, aAgain))
        assertFalse(OfflineAreaNames.sameArea(a, elsewhere))
        assertEquals("Near me", OfflineAreaNames.unique("Near me", aAgain, listOf("Near me" to a)))
    }

    @Test fun differentAreaGetsAnotherName() {
        assertEquals("Near me (2)", OfflineAreaNames.unique("Near me", elsewhere, listOf("Near me" to a)))
        assertEquals(
            "Near me (3)",
            OfflineAreaNames.unique("Near me", elsewhere, listOf("Near me" to a, "Near me (2)" to Box(10.0, 9.0, 1.0, 0.0))),
        )
        assertEquals("Free", OfflineAreaNames.unique("Free", elsewhere, listOf("Near me" to a)))
    }
}
