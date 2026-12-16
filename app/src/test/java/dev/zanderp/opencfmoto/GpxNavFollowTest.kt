package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxNavFollowTest {
    private val origin = SafetyPoint(41.40, 2.10)
    private fun at(north: Double, east: Double = 0.0, name: String? = null): GpxPoint {
        val p = RoadFollow.straight(RoadFollow.straight(origin, 0.0, north), 90.0, east)
        return GpxPoint(p.latitude, p.longitude, null, name)
    }
    // Out 3 km north and back down the same road, 8 m to the east.
    private val out = (0..60).map { at(it * 50.0) }
    private val back = (60 downTo 0).map { at(it * 50.0, 8.0) }

    @Test fun onAnOutAndBackRouteTheWayOutIsNotTakenForTheWayBack() {
        val nav = GpxNav(GpxTrack("t", out + back, emptyList()))
        var last = 0.0
        for (m in 0..3000 step 25) {
            // Riding the way out a little to the east of it, that is, nearer the way back.
            val p = at(m.toDouble(), 6.0)
            val done = nav.progress(p.lat, p.lon)!!.doneM
            assertTrue("at $m m the progress is $done", done < m + 80.0 && done >= last - 45.0)
            last = done
        }
        // And the way back counts on from the turn.
        val p = at(2000.0, 8.0)
        assertEquals(4000.0, nav.progress(p.lat, p.lon)!!.doneM, 80.0)
    }

    @Test fun theNextStopAndItsDistanceFollowTheRoute() {
        val stops = listOf(at(2500.0, 0.0, "B"), at(1000.0, 0.0, "A"))
        val nav = GpxNav(GpxTrack("t", out, stops))
        val p = at(200.0)
        val prog = nav.progress(p.lat, p.lon)!!
        assertEquals("A", prog.nextStop!!.name)
        assertEquals(800.0, prog.nextWaypointM!!, 20.0)
        val q = at(1000.0)
        nav.progress(q.lat, q.lon)
        val events = nav.takeStopEvents()
        assertEquals(1, events.size)
        assertTrue(events[0] is GpxStops.Event.Reached)
        assertTrue(nav.takeStopEvents().isEmpty())
        val r = at(1200.0)
        assertEquals("B", nav.progress(r.lat, r.lon)!!.nextStop!!.name)
    }

    @Test fun theStopsAheadAreKeptWhileOnTheWayToTheRoute() {
        val nav = GpxNav(GpxTrack("t", out, listOf(at(1000.0, 0.0, "A"), at(2500.0, 0.0, "B"))))
        // The route is opened at home, 1.5 km to the side of its middle: A has not been passed, nor left behind.
        val home = at(2000.0, 1500.0)
        val prog = nav.progress(home.lat, home.lon)!!
        assertEquals("A", prog.nextStop!!.name)
        assertEquals(1803.0, prog.nextWaypointM!!, 10.0)   // straight there, not "0 m"
        assertTrue(nav.takeStopEvents().isEmpty())
        // Joining the road past A does leave it behind.
        val joined = at(2000.0)
        assertEquals("B", nav.progress(joined.lat, joined.lon)!!.nextStop!!.name)
    }

    @Test fun startingHalfWayFindsThePlaceOnTheTrack() {
        val nav = GpxNav(GpxTrack("t", out, emptyList()))
        val p = at(2200.0, 5.0)
        assertEquals(2200.0, nav.progress(p.lat, p.lon)!!.doneM, 40.0)
    }
}
