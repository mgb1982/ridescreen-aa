// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WearWatchRulesTest {
    @Test fun metresRoundToTen() {
        assertEquals(0, WearSafetyRules.roundTen(null))
        assertEquals(0, WearSafetyRules.roundTen(-5.0))
        assertEquals(350, WearSafetyRules.roundTen(347.0))
        assertEquals(350, WearSafetyRules.roundTen(345.0))
        assertEquals(10, WearSafetyRules.roundTen(9.9))
    }

    @Test fun safetyFieldsOnlyWhileFresh() {
        WearSafety.update("average", 812.0, 80, true, nowMs = 1_000L)
        val o = JSONObject().also { WearSafety.put(it, nowMs = 2_000L) }
        assertEquals("average", o.getString("cam"))
        assertEquals(810, o.getInt("camM"))
        assertEquals(80, o.getInt("lim"))
        assertTrue(o.getBoolean("over"))
        val stale = JSONObject().also { WearSafety.put(it, nowMs = 60_000L) }
        assertFalse(stale.has("cam") || stale.has("lim") || stale.has("over"))
        WearSafety.update(null, null, null, false, nowMs = 70_000L)
        val none = JSONObject().also { WearSafety.put(it, nowMs = 70_001L) }
        assertEquals(0, none.length())
    }

    @Test fun marksParseAndFilterByTrip() {
        val text = """[{"t":1000,"lat":41.1,"lon":2.1},{"t":5000,"lat":41.2,"lon":2.2},{"t":0,"lat":1,"lon":1},
            {"t":7000,"lat":95,"lon":1},{"t":9000,"lat":41.3}]"""
        val all = SpotMarkRules.parse(text)
        assertEquals(listOf(1000L, 5000L), all.map { it.t })
        assertEquals(listOf(5000L), SpotMarkRules.within(all, 4000L, 4500L).map { it.t })
        assertEquals(listOf(1000L), SpotMarkRules.within(all, 0L, 1500L).filter { it.t < 4000L }.map { it.t })
        assertEquals(listOf(1000L, 5000L), SpotMarkRules.within(all, 500L, 1000L).map { it.t }) // a minute of margin at the end
        assertEquals(emptyList<SpotMarks.Mark>(), SpotMarkRules.parse(""))
    }
}
