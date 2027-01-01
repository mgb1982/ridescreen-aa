// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadGuideTest {
    private var now = 1_000_000L
    private val guide = RoadGuide { now }
    private fun ahead(id: String, from: Double, to: Double = from, closed: Boolean = false, kind: RoadEvent.Kind = RoadEvent.Kind.ACCIDENT) =
        RoadEventAhead(RoadEvent(id = id, kind = kind, closed = closed, road = "R$id", line = listOf(SafetyPoint(41.0, 2.0))), from, to)
    private fun route(notices: OsrmRouter.Notices?) = OsrmRouter.Route(listOf(GpxPoint(41.0, 2.0), GpxPoint(41.2, 2.0)), 22_000.0, 1_200.0, notices = notices)
    private fun told(vararg e: RoadEventAhead, avoided: RoadEventAhead? = null) = OsrmRouter.Notices(events = e.toList(), avoided = avoided)

    @Test fun `all of it once when setting off, and again on getting near`() {
        guide.take(route(told(ahead("1", 5_000.0), ahead("2", 15_000.0, kind = RoadEvent.Kind.WORKS))), fresh = true)
        assertEquals(2, guide.news(0.0)!!.events.size)
        assertFalse(guide.hasNews()); assertNull(guide.news(0.0))
        assertNull(guide.near(2_000.0, 25.0))
        val n = guide.near(4_000.0, 25.0)!!
        assertEquals("1", n.ahead.event.id); assertEquals(1_000.0, n.metres, 0.1); assertTrue(n.isNew)
        assertFalse(guide.near(4_500.0, 25.0)!!.isNew)
        assertNull(guide.near(5_100.0, 25.0))
    }

    @Test fun `at the door it is not said twice`() {
        guide.take(route(told(ahead("1", 800.0))), fresh = true)
        assertNotNull(guide.news(0.0))
        assertFalse(guide.near(100.0, 15.0)!!.isNew)
    }

    @Test fun `nothing on the way, nothing to say`() {
        guide.take(route(told()), fresh = true)
        assertFalse(guide.hasNews())
        guide.take(route(told(avoided = ahead("9", 4_000.0, closed = true))), fresh = true)
        assertEquals("9", guide.news(0.0)!!.avoided!!.event.id)
    }

    @Test fun `a new route after a wrong turn does not tell the old again`() {
        guide.take(route(told(ahead("1", 9_000.0), avoided = ahead("9", 4_000.0, closed = true))), fresh = true)
        guide.news(0.0)
        guide.take(route(told(ahead("1", 7_000.0), avoided = ahead("9", 4_000.0, closed = true))), fresh = false)
        assertFalse(guide.hasNews())
        guide.take(route(told(ahead("1", 7_000.0), ahead("2", 8_000.0), ahead("3", 9_000.0, kind = RoadEvent.Kind.WORKS))), fresh = false)
        assertEquals(listOf("2"), guide.news(0.0)!!.events.map { it.event.id })
    }

    @Test fun `what had not been said yet is not lost with a new route`() {
        guide.take(route(told(ahead("1", 9_000.0), ahead("2", 12_000.0, kind = RoadEvent.Kind.WORKS))), fresh = true)
        guide.take(route(told(ahead("1", 8_500.0), ahead("2", 11_500.0, kind = RoadEvent.Kind.WORKS))), fresh = false)
        assertEquals(listOf(8_500.0, 11_500.0), guide.news(0.0)!!.events.map { it.fromM })
    }

    @Test fun `nor is the closed road that the route goes around`() {
        val closed = ahead("9", 4_000.0, closed = true)
        guide.take(route(told(avoided = closed)), fresh = true)
        guide.take(route(told(avoided = closed)), fresh = false)
        assertEquals("9", guide.news(0.0)!!.avoided!!.event.id)
        guide.take(route(told(avoided = closed)), fresh = false)
        assertFalse(guide.hasNews())
    }

    @Test fun `on screen at once, even if the voice has to wait`() {
        guide.take(route(told(ahead("1", 9_000.0))), fresh = true)
        assertEquals(1, guide.toShow(0.0)!!.events.size)
        assertNull(guide.toShow(0.0)); assertTrue(guide.hasNews())
        assertEquals(1, guide.news(0.0)!!.events.size)
        assertNull(guide.toShow(0.0))
    }

    @Test fun `the list is looked at again every few minutes, and at once when the route has none`() {
        guide.take(route(told()), fresh = true)
        assertFalse(guide.timeToLook())
        now += RoadGuide.LOOK_MS
        assertTrue(guide.timeToLook()); assertFalse(guide.timeToLook())
        guide.take(route(null), fresh = true)
        assertTrue(guide.timeToLook())
        // The first look of a loop or a GPX is its start: everything is told, and nobody is sent another way.
        assertFalse(guide.looked(listOf(ahead("1", 5_000.0, closed = true), ahead("2", 6_000.0, kind = RoadEvent.Kind.WORKS)), 0.0))
        assertEquals(2, guide.news(0.0)!!.events.size)
        guide.clear(); now += RoadGuide.LOOK_MS
        assertFalse(guide.timeToLook())
    }

    @Test fun `closed while riding, time for another way`() {
        guide.take(route(told(ahead("1", 15_000.0), ahead("2", 16_000.0, kind = RoadEvent.Kind.WORKS))), fresh = true)
        guide.news(0.0)
        assertFalse(guide.looked(listOf(ahead("2", 16_000.0, kind = RoadEvent.Kind.WORKS), ahead("3", 9_000.0, kind = RoadEvent.Kind.WORKS)), 2_000.0))
        assertFalse(guide.hasNews())
        assertEquals(2, guide.events.size)   // what has ended is not there any more
        assertTrue(guide.looked(listOf(ahead("4", 9_000.0, 11_000.0, closed = true)), 2_000.0))
        assertEquals(listOf("4"), guide.news(2_000.0)!!.events.map { it.event.id })
        // Behind the rider, it is no news.
        assertFalse(guide.looked(listOf(ahead("5", 1_000.0, closed = true)), 2_000.0)); assertFalse(guide.hasNews())
    }

    @Test fun `setting off in the middle of the works, they are not announced`() {
        guide.take(route(told(ahead("1", 0.0, 8_000.0, kind = RoadEvent.Kind.WORKS))), fresh = true)
        guide.near(3_000.0, 20.0)
        guide.news(3_000.0)
        assertFalse(guide.near(3_100.0, 20.0)!!.isNew)
        assertEquals(0.0, guide.near(3_100.0, 20.0)!!.metres, 0.0)
    }
}
