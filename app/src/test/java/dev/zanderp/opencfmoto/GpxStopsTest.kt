package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxStopsTest {
    private val origin = SafetyPoint(41.40, 2.10)
    private fun at(north: Double, east: Double = 0.0): GpxPoint {
        val p = RoadFollow.straight(RoadFollow.straight(origin, 0.0, north), 90.0, east)
        return GpxPoint(p.latitude, p.longitude)
    }
    private fun named(name: String?, north: Double, east: Double = 0.0) = at(north, east).copy(name = name)
    private fun cum(points: List<GpxPoint>) = DoubleArray(points.size).also { c ->
        for (i in 1 until points.size) c[i] = c[i - 1] + GpxNav.haversineM(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon)
    }
    // 10 km north in 100 m steps.
    private val line = (0..100).map { at(it * 100.0) }

    @Test fun stopsComeInRouteOrderWhateverTheFileOrder() {
        val stops = GpxStops.build(line, cum(line), listOf(named("C", 8000.0), named("A", 1000.0), named("B", 4000.0, 300.0)))
        assertEquals(listOf("A", "B", "C"), stops.map { it.name })
        assertEquals(1000.0, stops[0].alongM, 15.0)
        assertEquals(300.0, stops[1].offsetM, 10.0)
        assertTrue(stops[1].onRoute)
    }

    @Test fun aPointFarFromTheTrackIsOffRouteOrNotAStopAtAll() {
        val stops = GpxStops.build(line, cum(line), listOf(named("near", 2000.0, 450.0), named("off", 3000.0, 1500.0), named("else", 5000.0, 2500.0)))
        assertEquals(listOf("near", "off"), stops.map { it.name })
        assertTrue(stops[0].onRoute)
        assertFalse(stops[1].onRoute)
    }

    @Test fun aStopBesideARoadRiddenBothWaysBelongsToTheWayOut() {
        // Out north 5 km and back down the same road, 10 m to the east.
        val out = (0..50).map { at(it * 100.0) }
        val back = (50 downTo 0).map { at(it * 100.0, 10.0) }
        val track = out + back
        // The stop is nearer the way back (15 m) than the way out (25 m), yet it is met on the way out.
        val stops = GpxStops.build(track, cum(track), listOf(named("bar", 2000.0, 25.0)))
        assertEquals(2000.0, stops[0].alongM, 20.0)
    }

    @Test fun idsAreStableAndTellTwinsApart() {
        val a = GpxStops.build(line, cum(line), listOf(named("A", 1000.0), named("B", 4000.0)))
        val b = GpxStops.build(line, cum(line), listOf(named("B", 4000.0), named("A", 1000.0)))
        assertEquals(a.map { it.id }, b.map { it.id })
        assertEquals(8, a[0].id.length)
        // The same name at the same place is the same stop: the first of the file stays.
        assertEquals(1, GpxStops.build(line, cum(line), listOf(named("A", 1000.0), named("A", 1000.0))).size)
        // "-2" is only for two different stops that share a hash.
        val seen = HashMap<String, Int>()
        val first = GpxStops.id("A", 1.0, 2.0, seen)
        assertEquals("$first-2", GpxStops.id("A", 1.0, 2.0, seen))
    }

    @Test fun theNextStopIsTheNextAlongTheRouteAndIsNeverBroughtBack() {
        val stops = GpxStops.build(line, cum(line), listOf(named("A", 1000.0), named("B", 4000.0, 300.0), named("C", 8000.0)))
        val f = GpxStops.Follow(stops)
        fun fix(north: Double, east: Double = 0.0): List<GpxStops.Event> {
            val me = at(north, east)
            return f.update(north) { s -> GpxNav.haversineM(me.lat, me.lon, s.lat, s.lon) }
        }
        assertTrue(fix(0.0).isEmpty())
        assertEquals("A", f.next!!.name)
        assertEquals(700.0, f.distanceToNext(300.0)!!, 15.0)
        // At A: one notice, and B is next without anybody confirming anything.
        assertEquals(listOf("A"), fix(990.0).filterIsInstance<GpxStops.Event.Reached>().map { it.stop.name })
        assertEquals("B", f.next!!.name)
        assertEquals(3000.0 + 300.0, f.distanceToNext(1000.0)!!, 20.0)
        // B is 300 m off the road and the rider does not go: behind, in silence, once 20 m beyond its point.
        assertTrue(fix(4010.0).isEmpty())
        assertEquals(listOf("B"), fix(4030.0).filterIsInstance<GpxStops.Event.Passed>().map { it.stop.name })
        assertEquals("C", f.next!!.name)
        assertEquals(listOf("C"), fix(8000.0).filterIsInstance<GpxStops.Event.Reached>().map { it.stop.name })
        assertNull(f.next)
        assertNull(f.distanceToNext(9000.0))
        assertTrue(fix(9000.0).isEmpty())
    }

    @Test fun startingHalfWayLeavesTheEarlierStopsBehindInSilence() {
        val stops = GpxStops.build(line, cum(line), listOf(named("A", 1000.0), named("B", 4000.0), named("C", 8000.0)))
        val f = GpxStops.Follow(stops)
        val me = at(6000.0)
        val events = f.update(6000.0) { s -> GpxNav.haversineM(me.lat, me.lon, s.lat, s.lon) }
        assertEquals(2, events.size)
        assertTrue(events.all { it is GpxStops.Event.Passed })
        assertEquals("C", f.next!!.name)
        assertEquals(1, f.remaining)
    }

    @Test fun theIdIsTheOneAgreedWithTheIphoneApp() {
        // FNV-1a 32 of the UTF-8 bytes of "Mirador|42.12345|1.98765".
        var h = 0x811C9DC5.toInt()
        for (b in "Mirador|42.12345|1.98765".toByteArray()) { h = h xor (b.toInt() and 0xFF); h *= 0x01000193 }
        val expected = String.format(java.util.Locale.ROOT, "%08x", h)
        assertEquals(expected, GpxStops.id("  Mirador ", 42.123449, 1.987651, HashMap()))
        assertEquals("Coll de la Creueta", GpxStops.cleanName("  Coll   de la	Creueta "))
        assertEquals("", GpxStops.cleanName(null))
        // A comma-decimal phone gives the same id.
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("es", "ES"))
            assertEquals(expected, GpxStops.id("Mirador", 42.12345, 1.98765, HashMap()))
        } finally { java.util.Locale.setDefault(before) }
        assertEquals(GpxStops.id(null, -1.5, 0.0, HashMap()), GpxStops.id("", -1.50000, 0.0, HashMap()))
        assertEquals("Cero|0.00000|0.00000", GpxStops.key("Cero", -0.000002, 0.000003))
    }

    @Test fun atMostTwoHundredStopsTheNearestToTheTrack() {
        // 250 stops along the road: the first 60 are 300 m off it, the rest on it.
        val many = (0 until 250).map { named("s$it", 20.0 + it * 39.0, if (it < 60) 300.0 else 0.0) }
        val stops = GpxStops.build(line, cum(line), many)
        assertEquals(200, stops.size)
        assertEquals(10, stops.count { it.offsetM > 100 })
        // Of those apart, the ones kept are the first along the route.
        assertEquals((0 until 10).map { "s$it" }, stops.filter { it.offsetM > 100 }.map { it.name })
        assertEquals(stops.sortedBy { it.alongM }, stops)
        assertEquals(50, GpxStops.leftOut(line, cum(line), many))
        assertEquals(0, GpxStops.leftOut(line, cum(line), many.take(100)))
    }
}
