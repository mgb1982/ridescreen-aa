// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadDetourTest {
    private val perKm = 1 / 111.194
    private val east = 1 / (111.194 * Math.cos(Math.toRadians(41.0)))

    /** From one town to the next, twenty kilometres to the east, bending [northKm] to the north on the way. */
    private fun road(northKm: Double, seconds: Double, label: String = "", notices: OsrmRouter.Notices? = null, lanes: String? = null, everyM: Int = 100): OsrmRouter.Route {
        val points = (0..20_000 / everyM).map { i ->
            val x = i * everyM / 1000.0
            GpxPoint(41.0 + northKm * Math.sin(Math.PI * x / 20) * perKm, 2.0 + x * east)
        }
        val m = points.zipWithNext { a, b -> GpxNav.haversineM(a.lat, a.lon, b.lat, b.lon) }.sum()
        return OsrmRouter.Route(points, m, seconds, listOf(
            OsrmRouter.RouteStep(maneuverType = "depart", modifier = null, roadName = lanes.orEmpty(), maneuverLat = 41.0, maneuverLon = 2.0, distanceM = m, exit = null, lanes = null, durationSec = seconds),
            OsrmRouter.RouteStep(maneuverType = "arrive", modifier = null, roadName = "", maneuverLat = 41.0, maneuverLon = 2.0 + 20 * east, distanceM = 0.0, exit = null, lanes = null),
        ), label = label, notices = notices)
    }
    private fun ahead(from: Double, to: Double, closed: Boolean = true, kind: RoadEvent.Kind = RoadEvent.Kind.WORKS, level: Int = 0, id: String = "e") =
        RoadEventAhead(RoadEvent(id = id, kind = kind, closed = closed, road = "N-340", line = listOf(SafetyPoint(41.0, 2.0)), level = level), from, to)

    @Test fun `a closed road goes behind the open ones`() {
        val closed = road(0.0, 900.0, "Fast", OsrmRouter.Notices(events = listOf(ahead(5_000.0, 7_000.0))))
        val open = road(3.0, 1_200.0, "Alt")
        val r = RoadDetour.order(listOf(closed, open))
        assertEquals(open.points, r[0].points); assertEquals("Fast", r[0].label); assertEquals("Alt", r[1].label)
        assertNotNull(r[0].notices!!.avoided)
        // Nowhere else to go: as it was, and the rider is told.
        assertEquals(listOf(closed), RoadDetour.order(listOf(closed)))
        assertEquals(listOf(open, closed), RoadDetour.order(listOf(open, closed)))
    }

    @Test fun `a long queue that somebody has told counts`() {
        val jam = ahead(5_000.0, 9_000.0, closed = false, kind = RoadEvent.Kind.JAM, level = 3)
        val slow = road(0.0, 900.0, "Fast", OsrmRouter.Notices(events = listOf(jam)))
        val r = RoadDetour.order(listOf(slow, road(3.0, 1_200.0, "Alt")))
        assertEquals(1_200.0, r[0].durationSec, 0.1)
        assertNull(r[0].notices!!.avoided)
        // Not for a minute.
        assertEquals(900.0, RoadDetour.order(listOf(slow.copy(notices = OsrmRouter.Notices(events = listOf(ahead(5_000.0, 5_200.0, false, RoadEvent.Kind.JAM, 2)))), road(3.0, 950.0, "Alt")))[0].durationSec, 0.1)
    }

    @Test fun `the points to keep off are inside what is closed`() {
        val r = road(0.0, 900.0, notices = OsrmRouter.Notices(events = listOf(ahead(5_000.0, 7_000.0), ahead(12_000.0, 12_000.0, id = "f"), ahead(15_000.0, 16_000.0, closed = false, id = "g"))))
        val km = RoadDetour.around(r).map { (it.lon - 2.0) / east }
        assertEquals(4, km.size)
        listOf(5.5, 6.0, 6.5, 12.0).zip(km).forEach { (a, b) -> assertEquals(a, b, 0.05) }
        // At the door of the destination there is no way around.
        assertTrue(RoadDetour.around(r.copy(notices = OsrmRouter.Notices(events = listOf(ahead(19_000.0, 19_990.0))))).isEmpty())
    }

    @Test fun `a way around that is a tour is not worth it`() {
        val closed = road(0.0, 900.0, notices = OsrmRouter.Notices(events = listOf(ahead(5_000.0, 7_000.0))))
        assertTrue(RoadDetour.worthIt(road(3.0, 2_000.0), closed))
        assertTrue(RoadDetour.worthIt(road(3.0, 3_000.0), closed)) // a slow router, for a road as long
        assertFalse(RoadDetour.worthIt(road(25.0, 3_000.0), closed))
        assertFalse(RoadDetour.worthIt(closed, closed))
        assertFalse(RoadDetour.worthIt(road(3.0, 900.0).copy(straight = true), closed))
    }

    /** The same twenty kilometres by the N-340, leaving it from kilometre [off] to [on] by a lane two to the north. */
    private fun leaving(off: Double, on: Double): OsrmRouter.Route {
        fun piece(from: Double, to: Double, north: Double) = (0..((to - from) * 20).toInt()).map { i ->
            val x = from + i / 20.0
            GpxPoint(41.0 + north * Math.sin(Math.PI * (x - from) / (to - from)) * perKm, 2.0 + x * east)
        }
        val legs = listOf("N-340" to piece(0.0, off, 0.0), "Camino" to piece(off, on, 2.0), "N-340" to piece(on, 20.0, 0.0))
        fun length(p: List<GpxPoint>) = p.zipWithNext { a, b -> GpxNav.haversineM(a.lat, a.lon, b.lat, b.lon) }.sum()
        return OsrmRouter.Route(legs.flatMap { it.second }, legs.sumOf { length(it.second) }, 1_000.0, legs.map { (name, pts) ->
            OsrmRouter.RouteStep(maneuverType = "turn", modifier = null, roadName = name, maneuverLat = pts[0].lat, maneuverLon = pts[0].lon, distanceM = length(pts), exit = null, lanes = null, durationSec = 300.0)
        })
    }

    @Test fun `a way around that takes the end of the closed road is asked again`() {
        // The A-8005 of Sevilla, 1 January 2027: a junction halfway along what is closed.
        val event = RoadEvent(id = "e", kind = RoadEvent.Kind.WORKS, closed = true, road = "N-340", line = listOf(SafetyPoint(41.0, 2.0 + 5 * east), SafetyPoint(41.0, 2.0 + 9 * east)), both = true)
        val closed = RoadDetour.withEvents(listOf(road(0.0, 900.0, lanes = "N-340")), listOf(event), 0L).first()
        assertTrue(RoadDetour.blocked(closed))
        val asked = ArrayList<List<Double>>()
        fun ask(vararg ways: OsrmRouter.Route) = { p: List<FunRoutePlanner.LatLon> -> asked += p.map { (it.lon - 2.0) / east }; ways[minOf(asked.size, ways.size) - 1] }
        val way = RoadDetour.find(closed, listOf(event), 0L, ask(leaving(4.5, 8.2), leaving(4.0, 10.0)))!!
        assertFalse(RoadDetour.blocked(way))
        assertEquals(2, asked.size)
        assertEquals(asked[0], asked[1].take(asked[0].size)) // what was known, and the piece it used
        assertTrue(asked[1].drop(asked[0].size).let { new -> new.isNotEmpty() && new.all { it in 8.2..9.0 } })
        // One that never leaves it: three times and no more.
        asked.clear()
        assertTrue(RoadDetour.blocked(RoadDetour.find(closed, listOf(event), 0L, ask(leaving(4.5, 8.2)))!!))
        assertEquals(3, asked.size)
    }

    @Test fun `each event is drawn where it begins`() {
        val pin = RoadDetour.pins(road(0.0, 900.0), listOf(ahead(5_000.0, 7_000.0))).single()
        assertEquals(2.0 + 5 * east, pin.lon, 1e-4)
        assertEquals(RoadEventIcon.Look.CLOSED, pin.look)
    }

}
