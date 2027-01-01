// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class RoadEventsTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val now = Instant.parse("2027-01-01T12:00:00Z").toEpochMilli()

    /** Ten kilometres to the east by the N-340, then ten to the north by the C-58. A point every hundred metres. */
    private val perKm = 1 / 111.194
    private val east = 1 / (111.194 * Math.cos(Math.toRadians(41.0)))
    private fun at(eastKm: Double, northKm: Double) = SafetyPoint(41.0 + northKm * perKm, 2.0 + eastKm * east)
    private val route = OsrmRouter.Route(
        points = ((0..100).map { at(it / 10.0, 0.0) } + (1..100).map { at(10.0, it / 10.0) }).map { GpxPoint(it.latitude, it.longitude) },
        distanceM = 20_000.0, durationSec = 1_200.0,
        steps = listOf(step("depart", 10_000.0, "N-340"), step("turn", 10_000.0, "C-58"), step("arrive", 0.0, null)),
    )
    private fun step(type: String, m: Double, ref: String?) =
        OsrmRouter.RouteStep(maneuverType = type, modifier = null, roadName = ref.orEmpty(), maneuverLat = 41.0, maneuverLon = 2.0, distanceM = m, exit = null, lanes = null, ref = ref)

    private fun event(vararg p: SafetyPoint, road: String = "N-340", closed: Boolean = true, both: Boolean = false, kind: RoadEvent.Kind = RoadEvent.Kind.WORKS, bearing: Double? = null, level: Int = 0, id: String = "a") =
        RoadEvent(id = id, kind = kind, closed = closed, road = road, line = p.toList(), both = both, bearing = bearing, level = level)
    private fun along(vararg e: RoadEvent) = RoadEvents.along(route, e.toList(), now, madrid)

    @Test fun `a closed stretch in the way of the rider`() {
        val e = along(event(at(3.0, 0.0), at(5.0, 0.0))).single()
        assertTrue(e.blocks)
        assertEquals(3_000.0, e.fromM, 20.0); assertEquals(5_000.0, e.toM, 20.0)
    }

    @Test fun `the other side of the road does not count`() {
        assertTrue(along(event(at(5.0, 0.0), at(3.0, 0.0))).isEmpty())
        assertEquals(3_000.0, along(event(at(5.0, 0.0), at(3.0, 0.0), both = true)).single().fromM, 20.0)
    }

    @Test fun `another road next to it does not count`() {
        // The service road runs forty metres away with another name.
        assertTrue(along(event(at(3.0, 0.04), at(5.0, 0.04), road = "N-340a")).isEmpty())
        assertEquals(1, along(event(at(3.0, 0.04), at(5.0, 0.04))).size)
        // A road that crosses it.
        assertTrue(along(event(at(4.0, -1.0), at(4.0, 1.0), road = "C-31")).isEmpty())
    }

    @Test fun `a stretch that the route joins or leaves half way`() {
        // The works go on along the N-340 after the route has left it.
        val out = along(event(at(8.0, 0.0), at(14.0, 0.0))).single()
        assertEquals(8_000.0, out.fromM, 20.0); assertEquals(10_000.0, out.toM, 20.0)
        // They come from before the route joins the C-58.
        val joined = along(event(at(10.0, -5.0), at(10.0, 3.0), road = "C-58")).single()
        assertEquals(10_000.0, joined.fromM, 20.0); assertEquals(13_000.0, joined.toM, 20.0)
        // And the same road the other way.
        assertTrue(along(event(at(14.0, 0.0), at(8.0, 0.0))).isEmpty())
    }

    @Test fun `a road that bends a lot is still that road, and a way around it is not`() {
        // From one end to the other of the corner there are 2.8 km in a straight line, and 4 by the road.
        val corner = arrayOf(at(8.0, 0.0), at(10.0, 2.0))
        assertTrue(along(event(*corner, road = "TF-436")).isEmpty())
        assertTrue(along(event(*corner, road = "Urgell")).isEmpty())
        val bends = route.copy(steps = listOf(step("depart", 20_000.0, "TF-436")))
        assertEquals(1, RoadEvents.along(bends, listOf(event(*corner, road = "TF-436")), now, madrid).size)
        val street = route.copy(steps = listOf(step("depart", 20_000.0, null).copy(roadName = "Carrer del Comte d'Urgell")))
        assertEquals(1, RoadEvents.along(street, listOf(event(*corner, road = "Urgell")), now, madrid).size)
    }

    @Test fun `a single point needs the name of the road, and its side`() {
        assertEquals(4_000.0, along(event(at(4.0, 0.01), both = true)).single().fromM, 20.0)
        assertTrue(along(event(at(4.0, 0.01), road = "C-31", both = true)).isEmpty())
        assertTrue(along(event(at(4.0, 0.01), road = "", both = true)).isEmpty())
        assertEquals(1, along(event(at(4.0, 0.0), bearing = 80.0)).size)
        assertTrue(along(event(at(4.0, 0.0), bearing = 270.0)).isEmpty())
        // Closed, but nobody says which side: told, and not a reason to go another way.
        val unsure = along(event(at(4.0, 0.0))).single()
        assertFalse(unsure.blocks)
    }

    @Test fun `one counter is nothing and several in a row are a queue`() {
        fun counter(km: Double, level: Int, id: String) = event(at(km, 0.005), road = "Alcalá", closed = false, kind = RoadEvent.Kind.JAM, level = level, id = id)
        assertTrue(along(counter(2.0, 3, "1")).isEmpty())
        // Two in the same place: one for each side, perhaps.
        assertTrue(along(counter(2.0, 3, "1"), counter(2.02, 3, "2")).isEmpty())
        val q = along(counter(2.0, 2, "1"), counter(2.5, 3, "2"), counter(3.0, 2, "3"), counter(8.0, 3, "4")).single()
        assertEquals(2_000.0, q.fromM, 20.0); assertEquals(3_000.0, q.toM, 20.0)
        assertEquals(3, q.event.level)
        assertTrue(q.delayS > 60)
    }

    @Test fun `in force when the rider gets there`() {
        val s = now / 1000
        // The route takes twenty minutes, and this is half way: ten minutes from now.
        val half = arrayOf(at(10.0, 0.1), at(10.0, 1.0))
        assertEquals(1, along(event(*half, road = "C-58").copy(since = s + 300)).size)
        assertTrue(along(event(*half, road = "C-58").copy(since = s + 1_800)).isEmpty())
        assertTrue(along(event(*half, road = "C-58").copy(until = s + 300)).isEmpty())
        // Only at night: thirteen hours now in Madrid.
        assertTrue(along(event(*half, road = "C-58").copy(hours = 22 * 60 to 6 * 60)).isEmpty())
        assertEquals(1, along(event(*half, road = "C-58").copy(hours = 12 * 60 to 14 * 60)).size)
        val night = event(*half).copy(hours = 22 * 60 to 6 * 60)
        assertTrue(night.activeAt(Instant.parse("2027-01-01T23:30:00Z").toEpochMilli(), madrid))
        assertTrue(night.activeAt(Instant.parse("2027-01-02T04:30:00Z").toEpochMilli(), madrid))
        assertFalse(night.activeAt(Instant.parse("2027-01-02T05:30:00Z").toEpochMilli(), madrid))
    }

    @Test fun `the same thing told twice is told once, and a closed stretch keeps its ends`() {
        val works = event(at(3.0, 0.0), at(4.0, 0.0), closed = false, id = "1")
        assertEquals(1, along(works, event(at(4.2, 0.0), at(5.0, 0.0), closed = false, id = "2")).size)
        assertEquals(2, along(works, event(at(8.0, 0.0), at(9.0, 0.0), closed = false, id = "2")).size)
        val both = along(event(at(3.0, 0.0), at(7.0, 0.0), closed = true, id = "1"), event(at(4.0, 0.0), at(5.0, 0.0), closed = true, id = "2")).single()
        assertEquals(3_000.0, both.fromM, 20.0); assertEquals(7_000.0, both.toM, 20.0)
    }

    @Test fun `what matters goes first`() {
        fun rank(kind: RoadEvent.Kind, closed: Boolean = false, level: Int = 0) = RoadEventAhead(event(at(0.0, 0.0), kind = kind, closed = closed, level = level), 0.0, 0.0).rank
        val order = listOf(
            rank(RoadEvent.Kind.WORKS, closed = true), rank(RoadEvent.Kind.ACCIDENT), rank(RoadEvent.Kind.JAM, level = 3), rank(RoadEvent.Kind.SNOW),
            rank(RoadEvent.Kind.HAZARD), rank(RoadEvent.Kind.JAM, level = 2), rank(RoadEvent.Kind.WORKS), rank(RoadEvent.Kind.WEATHER),
        )
        assertEquals(order.sorted(), order); assertEquals(order.size, order.toSet().size)
    }

    @Test fun `the list of the server`() {
        val feeds = RoadEvents.parse("""{"v":1,"feeds":[
            {"source":"dgt","at":${now / 1000 - 100},"events":[{"id":"d1","k":"works","x":1,"r":"N-340","p":[41.0,2.0,41.1,2.1],"b":1,"s":5,"e":9,"h":[1320,360]},{"id":"d2","k":"new thing","p":[41,2]},{"id":"d3","k":"jam","n":3,"g":90,"p":[41.5,2.5]},{"id":"d4","k":"works","p":[]}]},
            {"source":"madrid","at":${now / 1000 - 3_600},"events":[{"id":"m1","k":"jam","n":2,"p":[40.4,-3.7]},{"id":"m2","k":"works","p":[40.4,-3.7]}]},
            {"source":"sct","at":${now / 1000 - 90_000},"events":[{"id":"s1","k":"works","p":[40.4,-3.7]}]}]}""")
        assertEquals(listOf(2, 2, 1), feeds.map { it.events.size })
        val e = feeds[0].events[0]
        assertTrue(e.closed && e.both); assertEquals(2, e.line.size); assertEquals(1320 to 360, e.hours); assertEquals(5L, e.since)
        assertEquals(90.0, feeds[0].events[1].bearing!!, 0.0); assertNull(e.bearing)
        // An hour old: the jam is no news, the works are. A day old: nothing.
        assertEquals(listOf("d1", "d3", "m2"), RoadEvents.fresh(feeds, now).map { it.id })
        assertTrue(RoadEvents.parse("{}").isEmpty())
    }
}
