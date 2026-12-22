package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupDashTest {
    private fun info(id: String, meters: Double?, relation: GroupRelation, state: GroupMemberState = GroupMemberState.MOVING) =
        GroupMemberInfo(
            member = GroupMember(id, "Rider $id", if (meters == null) null else 41.0, if (meters == null) null else 2.0, 40, 0, 0L, state),
            isYou = false, initials = id.take(2).uppercase(), colourIndex = 0, distanceMeters = meters, bearingDegrees = 0.0,
            relation = relation, ageSeconds = 1,
        )

    @Test
    fun theListReadsLikeTheRoad() {
        val infos = listOf(
            info("a", 400.0, GroupRelation.BEHIND), info("b", 900.0, GroupRelation.AHEAD), info("c", 200.0, GroupRelation.AHEAD),
            info("d", 1500.0, GroupRelation.BEHIND), info("e", 20.0, GroupRelation.NEAR), info("f", 300.0, GroupRelation.UNKNOWN),
            info("g", null, GroupRelation.UNKNOWN),
        )
        val data = GroupDashLogic.build(8, infos, null, emptyMap(), null)
        // Ahead, the furthest first; then the ones whose side is not known, nearest first; then behind, nearest first.
        assertEquals(listOf("b", "c", "e", "f", "g", "a", "d"), data.rows.map { it.id })
        assertEquals(1.5, data.lastKm!!, 1e-9)
        assertEquals(0.9, data.firstKm!!, 1e-9)
        assertNull(data.stopKm)
        assertEquals(8, data.count)
        // Nearer than 30 m there is no ahead or behind.
        assertEquals(GroupSide.UNKNOWN, data.rows.first { it.id == "e" }.side)
    }

    @Test
    fun onASharedRouteTheRouteDecides() {
        // By my course "a" is ahead at 500 m in a straight line; along the route he is 800 m behind me.
        val infos = listOf(info("a", 500.0, GroupRelation.AHEAD), info("b", 300.0, GroupRelation.BEHIND))
        val data = GroupDashLogic.build(3, infos, 5_000.0, mapOf("a" to 4_200.0), 2_500.0)
        val a = data.rows.first { it.id == "a" }
        assertEquals(GroupSide.BEHIND, a.side)
        assertEquals(800.0, a.meters!!, 1e-9)
        // "b" is off the route: my course decides for him.
        assertEquals(GroupSide.BEHIND, data.rows.first { it.id == "b" }.side)
        assertEquals(2.5, data.stopKm!!, 1e-9)
        assertEquals(0.8, data.lastKm!!, 1e-9)
        assertNull(data.firstKm)
    }

    @Test
    fun whenTheyDoNotFitTheMiddleOnesGo() {
        val rows = GroupDashLogic.rows(
            listOf(
                info("a1", 2000.0, GroupRelation.AHEAD), info("a2", 900.0, GroupRelation.AHEAD), info("a3", 100.0, GroupRelation.AHEAD),
                info("b1", 150.0, GroupRelation.BEHIND), info("b2", 700.0, GroupRelation.BEHIND), info("b3", 3000.0, GroupRelation.BEHIND),
            ),
            null, emptyMap(),
        )
        val (all, none) = GroupDashLogic.visible(rows, 6)
        assertEquals(6, all.size); assertEquals(0, none)
        // Four rows: three riders and the "+3". The nearest ahead, the nearest behind and the last always stay.
        val (shown, more) = GroupDashLogic.visible(rows, 4)
        assertEquals(listOf("a3", "b1", "b3"), shown.map { it.id })
        assertEquals(3, more)
        // Five rows: one more place, for the rider nearest to me among the rest.
        val (five, left) = GroupDashLogic.visible(rows, 5)
        assertEquals(listOf("a3", "b1", "b2", "b3"), five.map { it.id })
        assertEquals(2, left)
    }

    @Test
    fun theDistanceText() {
        assertEquals(Pair("0", "m"), GroupDashLogic.distanceParts(9.0))
        assertEquals(Pair("20", "m"), GroupDashLogic.distanceParts(21.0))
        assertEquals(Pair("350", "m"), GroupDashLogic.distanceParts(352.0))
        assertEquals(Pair("990", "m"), GroupDashLogic.distanceParts(994.0))
        assertEquals(Pair("1.0", "km"), GroupDashLogic.distanceParts(996.0))
        assertEquals(Pair("1.2", "km"), GroupDashLogic.distanceParts(1_240.0))
        assertEquals(Pair("9.9", "km"), GroupDashLogic.distanceParts(9_940.0))
        assertEquals(Pair("10", "km"), GroupDashLogic.distanceParts(9_960.0))
        assertEquals(Pair("14", "km"), GroupDashLogic.distanceParts(14_400.0))
    }

    @Test
    fun initialsContrastWithTheRidersColour() {
        assertTrue(GroupDashLogic.darkInitials(0xFFFFFF))
        assertFalse(GroupDashLogic.darkInitials(0x2E86DE))
        assertFalse(GroupDashLogic.darkInitials(0x000000))
    }

    @Test
    fun coloursDoNotRepeatAndNeverChange() {
        val ids = (1..12).map { "rider$it" }
        val first = GroupRideLogic.stickyColours(emptyMap(), ids.take(7))
        assertEquals(7, first.values.toSet().size)
        // Whoever keeps his own colour when it is free.
        assertEquals(GroupRideLogic.colourIndex("rider1"), first["rider1"])
        // More riders join: the ones already there keep theirs, and the twelve end up with twelve colours.
        val all = GroupRideLogic.stickyColours(first, ids)
        for (id in ids.take(7)) assertEquals(first[id], all[id])
        assertEquals(12, all.values.toSet().size)
        // A thirteenth has no free colour left: his own, repeated.
        val more = GroupRideLogic.stickyColours(all, ids + "rider13")
        assertEquals(GroupRideLogic.colourIndex("rider13"), more["rider13"])
        // Somebody leaves and another one comes: nobody present changes, and the newcomer may take the freed colour.
        val after = GroupRideLogic.stickyColours(all, ids.drop(1) + "late")
        for (id in ids.drop(1)) assertEquals(all[id], after[id])
        assertEquals(all["rider1"], after["rider1"])
        assertTrue(after["late"] !in ids.drop(1).map { all[it] })
    }

    @Test
    fun formatTwoBringsTheGroupListAndItsReadings() {
        fun pack(format: Int, layer: String) = """{"format":$format,"id":"t","name":"T","night":{"layers":[$layer]}}"""
        val list = """{"type":"group_list","x":412,"y":92,"w":376,"h":192,"rows":4,"gap":6,"row":{"src":"row.png"}}"""
        val parsed = DashPack.parse(pack(2, list))
        val layer = parsed.night.single() as DashPack.Layer.GroupList
        assertEquals(4, layer.rows)
        assertEquals("row.png", layer.row)
        assertTrue(parsed.listsGroup(false))
        assertTrue("row.png" in parsed.images)
        val text = """{"type":"text","bind":"group_count","x":10,"y":20,"size":19,"font":"archivo-black","color":"#ffffff"}"""
        DashPack.parse(pack(2, text))
        // In a design of format 1 what is new is refused, with a reason that says what to do.
        for (bad in listOf(list, text)) {
            try { DashPack.parse(pack(1, bad)); assertTrue("accepted in format 1", false) }
            catch (e: DashPack.Invalid) { assertTrue(e.message!!.contains("format")) }
        }
        try { DashPack.parse(pack(3, text)); assertTrue("format 3 accepted", false) }
        catch (e: DashPack.Invalid) { assertTrue(e.message!!.contains("unsupported format 3")) }
        try { DashPack.parse(pack(2, list.replace("\"rows\":4", "\"rows\":9"))); assertTrue("9 rows accepted", false) }
        catch (e: DashPack.Invalid) { assertTrue(e.message!!.contains("rows")) }
    }

    @Test
    fun whatTheEditorSavesIsRead() {
        fun rows(layer: String) = (DashPack.parse("""{"format":2,"id":"t","name":"T","night":{"layers":[$layer]}}""").night.single() as DashPack.Layer.GroupList).rows
        // The layer the editor adds, and the same one pinched down to its smallest size (rows of 24, rounded to 2 decimals).
        assertEquals(4, rows("""{"type":"group_list","x":412,"y":92,"w":376,"h":192,"rows":4,"gap":6,"font":"archivo-extrabold","numFont":"archivo-black","color":"#ffffff","aheadColor":"#ffb21a","behindColor":"#a2a9b3","dim":"#80ffffff"}"""))
        assertEquals(4, rows("""{"type":"group_list","x":400.12,"y":198.92,"w":160,"h":96.28,"rows":4,"gap":0.06,"font":"archivo-extrabold","numFont":"archivo-black","color":"#ffffff","aheadColor":"#ffb21a","behindColor":"#a2a9b3","dim":"#80ffffff"}"""))
    }
}
