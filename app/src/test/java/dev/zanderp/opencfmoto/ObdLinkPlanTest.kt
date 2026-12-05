// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.ObdLinkPlan.Strategy.CHANNEL1
import dev.zanderp.opencfmoto.ObdLinkPlan.Strategy.INSECURE
import dev.zanderp.opencfmoto.ObdLinkPlan.Strategy.SECURE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdLinkPlanTest {
    @Test fun unknownAdapterKeepsTheOldOrder() {
        assertEquals(listOf(SECURE, INSECURE, CHANNEL1), ObdLinkPlan.order(null, pinFree = false))
    }

    @Test fun pinFreeAdapterStartsInsecure() {
        assertEquals(listOf(INSECURE, SECURE, CHANNEL1), ObdLinkPlan.order(null, pinFree = true))
    }

    @Test fun rememberedStrategyGoesFirst() {
        assertEquals(listOf(CHANNEL1, SECURE, INSECURE), ObdLinkPlan.order(CHANNEL1, pinFree = false))
        assertEquals(listOf(CHANNEL1, INSECURE, SECURE), ObdLinkPlan.order(CHANNEL1, pinFree = true))
        assertEquals(listOf(SECURE, INSECURE, CHANNEL1), ObdLinkPlan.order(SECURE, pinFree = true))
    }

    @Test fun everyStrategyIsTriedExactlyOnce() {
        for (r in listOf(null, SECURE, INSECURE, CHANNEL1)) for (p in listOf(true, false)) {
            val o = ObdLinkPlan.order(r, p)
            assertEquals(3, o.size)
            assertEquals(3, o.toSet().size)
        }
    }

    @Test fun vlinkFamilyLooksPinFree() {
        for (n in listOf("V-LINK", "vLinker MC-Android", "Vgate iCar", "VLINK BT")) assertTrue(n, ObdLinkPlan.looksPinFree(n))
        for (n in listOf("OBDII", "KONNWEI", "", null)) assertFalse("$n", ObdLinkPlan.looksPinFree(n))
    }

    @Test fun labelsRoundTrip() {
        for (s in ObdLinkPlan.Strategy.entries) assertEquals(s, ObdLinkPlan.Strategy.fromLabel(s.label))
        assertNull(ObdLinkPlan.Strategy.fromLabel("bogus"))
        assertNull(ObdLinkPlan.Strategy.fromLabel(null))
    }

    private data class Dev(val addr: String, val name: String?)
    private fun pick(list: List<Dev>, saved: String?, name: String?) =
        ObdLinkPlan.pick(list, saved, name, address = { it.addr }, nameOf = { it.name })

    @Test fun pickPrefersTheSavedAddress() {
        val a = Dev("AA:00:00:00:00:01", "OBDII")
        val b = Dev("AA:00:00:00:00:02", "OBDII")
        assertEquals(b, pick(listOf(a, b), "aa:00:00:00:00:02", "OBDII"))
    }

    @Test fun pickFindsARenamedAdapterByAddress() {
        val a = Dev("AA:00:00:00:00:01", "My vLinker")
        assertEquals(a, pick(listOf(a), "AA:00:00:00:00:01", "vLinker MC"))
    }

    @Test fun pickFallsBackToTheName() {
        val a = Dev("AA:00:00:00:00:01", "OBDII")
        assertEquals(a, pick(listOf(a), "AA:00:00:00:00:09", "OBDII"))
        assertEquals(a, pick(listOf(a), null, "OBDII"))
        assertNull(pick(listOf(a), null, "Other"))
        assertNull(pick(listOf(a), null, null))
    }
}
