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

    @Test fun quickMessagesParseAndGoToTheWatch() {
        val a = org.json.JSONArray("""[{"id":"AB12CD","from":"R1","k":"fuel","t":1000,"lat":41.5,"lon":2.1,"n":"Repsol"},
            {"id":"X","from":"R2","k":"party","t":2000},{"id":"Y","from":"ME","k":"ok","t":3000},{"from":"R3","k":"wait","t":1}]""")
        val mq = GroupRideLogic.parseMq(a)
        assertEquals(listOf("AB12CD", "Y"), mq.map { it.id })
        assertEquals("Repsol", mq[0].name)
        val d = GroupDashData(
            count = 3, lastKm = null, firstKm = 0.32, stopKm = 6.234,
            rows = listOf(GroupDashRow("R1", "MA", "Marta con un nombre largo", 0, GroupMemberState.STOPPED, 318.0, GroupSide.AHEAD)),
        )
        val g = WearGroupRules.json(d, mq, mapOf("R1" to "Marta"), "ME", nowMs = 5000L)
        assertEquals(3, g.getInt("n"))
        assertEquals(6230, g.getInt("stop"))
        val r = g.getJSONArray("r").getJSONObject(0)
        assertEquals(listOf("MA", "Marta con un nom", "stopped", "ahead", "320"), listOf(r.getString("i"), r.getString("n"), r.getString("st"), r.getString("d"), r.get("m").toString()))
        val al = g.getJSONArray("al")
        assertEquals("Y", al.getJSONObject(0).getString("id"))
        assertEquals("", al.getJSONObject(0).getString("from"))  // mine
        assertEquals("Marta", al.getJSONObject(1).getString("from"))
        assertEquals(4L, al.getJSONObject(1).getLong("ago"))
    }
}