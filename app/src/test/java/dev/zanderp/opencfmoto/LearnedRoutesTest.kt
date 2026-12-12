package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedRoutesTest {
    private val lat0 = 41.38
    private val lon0 = 2.12
    private val dLat = 10.0 / 111_195.0            // ten metres north

    /** A trip going north at 10 m/s for [seconds], optionally bowing east by [bow] degrees, with a stop of [pause] s. */
    private fun trip(id: String, start: Long, seconds: Int, bow: Double = 0.0, pause: Int = 0, metresPerSecond: Double = 10.0): Trip {
        val pts = ArrayList<TrackPoint>()
        var t = start
        val total = 3000.0
        var done = 0.0
        while (done <= total) {
            val f = done / total
            val lon = lon0 + bow * 4 * f * (1 - f)
            pts += TrackPoint(lat0 + done / 10.0 * dLat, lon, t, metresPerSecond.toFloat())
            if (pause > 0 && done == 1500.0) { t += pause * 1000L; pts += TrackPoint(lat0 + done / 10.0 * dLat, lon, t, 0f) }
            done += metresPerSecond
            t += 1000L
        }
        // Stretch the clock so that the trip lasts what is asked.
        val scale = seconds * 1000.0 / (pts.last().time - start - pause * 1000L)
        val out = pts.map { p ->
            val dt = p.time - start
            TrackPoint(p.lat, p.lon, start + if (pause > 0 && dt > 150_000L) ((dt - pause * 1000L) * scale).toLong() + pause * 1000L else (dt * scale).toLong(), p.speedMs)
        }
        return Trip(id, start, out.last().time, total, seconds * 1000L, metresPerSecond.toFloat(), out)
    }

    private val now = 30L * 86_400_000L
    private val endLat get() = lat0 + 300 * dLat

    @Test fun aTripFromHereToThereCounts() {
        val s = LearnedRoutes.section(trip("a", 0, 600), lat0, lon0, endLat, lon0)!!
        assertEquals(600L, s.seconds)
    }

    @Test fun theWayBackDoesNotCount() {
        assertNull(LearnedRoutes.section(trip("a", 0, 600), endLat, lon0, lat0, lon0))
    }

    @Test fun aTripJoinedHalfWayCountsFromThere() {
        val s = LearnedRoutes.section(trip("a", 0, 600), lat0 + 150 * dLat, lon0, endLat, lon0)!!
        assertEquals(300L, s.seconds)
    }

    @Test fun anErrandOnTheWayIsLeftOut() {
        assertNull(LearnedRoutes.section(trip("a", 0, 600, pause = 300), lat0, lon0, endLat, lon0))
        assertTrue(LearnedRoutes.section(trip("a", 0, 600, pause = 60), lat0, lon0, endLat, lon0) != null)
    }

    @Test fun tripsFarFromHereOrThereDoNotCount() {
        assertNull(LearnedRoutes.section(trip("a", 0, 600), lat0, lon0 + 0.003, endLat, lon0))
        assertNull(LearnedRoutes.section(trip("a", 0, 600), lat0, lon0, endLat + 0.004, lon0))
    }

    @Test fun theFastestVariantWinsWithItsMedian() {
        val day = 86_400_000L
        val trips = listOf(
            trip("s1", 1 * day, 700), trip("s2", 2 * day, 660), trip("s3", 3 * day, 900),
            trip("b1", 4 * day, 600, bow = 0.012), trip("b2", 5 * day, 620, bow = 0.012), trip("b3", 6 * day, 610, bow = 0.012),
        )
        val v = LearnedRoutes.variants(trips, lat0, lon0, endLat, lon0, now)
        assertEquals(2, v.size)
        assertEquals(3, v[0].count)
        assertEquals(610L, v[0].seconds)
        assertEquals(10, v[0].minutes)
        assertEquals("b3", v[0].latest.tripId)
        assertEquals(700L, v[1].seconds)
    }

    @Test fun oneOrTwoTripsShowTheBest() {
        val v = LearnedRoutes.variants(listOf(trip("a", 0, 700), trip("b", 86_400_000L, 640)), lat0, lon0, endLat, lon0, now)
        assertEquals(640L, v.single().seconds)
    }

    @Test fun whereTheUsualWayGoes() {
        val day = 86_400_000L
        val one = LearnedRoutes.variants(listOf(trip("a", 0, 700)), lat0, lon0, endLat, lon0, now).first()
        val three = LearnedRoutes.variants(listOf(trip("a", 0, 900), trip("b", day, 900), trip("c", 2 * day, 900)), lat0, lon0, endLat, lon0, now).first()
        val other = setOf(1L, 2L, 3L)
        assertEquals(LearnedRoutes.Place.IS_FIRST_ROUTE, LearnedRoutes.place(one, one.cells, 500))
        assertEquals(LearnedRoutes.Place.FIRST, LearnedRoutes.place(one, other, 650))      // 700 < 650 × 1.15
        assertEquals(LearnedRoutes.Place.SECOND, LearnedRoutes.place(one, other, 600))
        assertEquals(LearnedRoutes.Place.FIRST, LearnedRoutes.place(three, other, 600))    // ridden three times, 900 <= 600 x 1.5
        assertEquals(LearnedRoutes.Place.SECOND, LearnedRoutes.place(three, other, 500))   // the scenic way is not today's way
    }

    @Test fun anUnknownRoadDoesNotWinForLackOfData() {
        val first = LearnedRoutes.Scored(0, 600, 90, 1.0)
        val unknown = LearnedRoutes.Scored(1, 620, 0, 0.2)
        val known = LearnedRoutes.Scored(2, 640, 10, 0.8)
        assertEquals(listOf(2, 0, 1), LearnedRoutes.order(listOf(first, unknown, known)))
        assertEquals(listOf(0, 1), LearnedRoutes.order(listOf(LearnedRoutes.Scored(0, 600, 0, 0.0), unknown)))
        // No light known on any of them: the engine's order stands, even for a shorter road the rider knows.
        assertEquals(listOf(0, 1), LearnedRoutes.order(listOf(LearnedRoutes.Scored(0, 600, 0, 1.0), LearnedRoutes.Scored(1, 590, 0, 1.0))))
        assertEquals(600L, LearnedRoutes.wholeSeconds(599.5))
        assertEquals(599L, LearnedRoutes.wholeSeconds(599.49))
    }

    @Test fun aJamIsNotAnErrand() {
        // Five minutes crawling at 1.25 m/s gets somewhere: the trip counts, and keeps the median honest.
        val pts = ArrayList<TrackPoint>()
        var t = 0L; var m = 0.0
        while (m <= 3000.0) {
            pts += TrackPoint(lat0 + m / 10.0 * dLat, lon0, t, 10f)
            val crawl = m in 1000.0..1375.0
            m += if (crawl) 5.0 else 10.0
            t += if (crawl) 4000L else 1000L
        }
        val trip = Trip("jam", 0, pts.last().time, 3000.0, pts.last().time, 10f, pts)
        assertTrue(LearnedRoutes.section(trip, lat0, lon0, endLat, lon0) != null)
    }

    @Test fun aTunnelGapSignsTheSameRoad() {
        val whole = trip("a", 0, 600)
        val holed = whole.copy(id = "b", start = 86_400_000L, points = whole.points.filterIndexed { i, _ -> i < 60 || i > 200 })
        val v = LearnedRoutes.variants(listOf(whole, holed), lat0, lon0, endLat, lon0, now)
        assertEquals(1, v.size)
        assertEquals(2, v[0].count)
    }

    @Test fun anOldTripIsForgotten() {
        val v = LearnedRoutes.variants(listOf(trip("a", 0, 600)), lat0, lon0, endLat, lon0, 731L * 86_400_000L)
        assertTrue(v.isEmpty())
    }

    @Test fun thePassByHereIsTheFirstOne() {
        // Out and back past the same spot, then on to the destination: the section starts at the first pass.
        val out = trip("a", 0, 600).points
        val loop = out.take(100) + out.take(100).reversed().mapIndexed { i, p -> p.copy(time = out[99].time + (i + 1) * 1000L) }
        val rest = out.map { it.copy(time = it.time + 200_000L) }
        val t = Trip("loop", 0, rest.last().time, 5000.0, rest.last().time, 10f, loop + rest)
        val s = LearnedRoutes.section(t, lat0 + 50 * dLat, lon0, endLat, lon0)!!
        assertEquals(t.points[50].time, s.points.first().time)
    }

    @Test fun theLightsOfAPlannedLine() {
        // A line going north past a junction 20 m to its east, then turning east past another.
        val line = listOf(lat0 to lon0, lat0 + 100 * dLat to lon0, lat0 + 100 * dLat to lon0 + 0.01)
        val dLon = 20.0 / (111_320.0 * Math.cos(Math.toRadians(lat0)))
        val first = lat0 + 50 * dLat to lon0 + dLon
        val second = lat0 + 100 * dLat + 2 * dLat to lon0 + 0.005
        val lights = listOf(
            LearnedRoutes.Light(first.first, first.second, 0, 20.0),      // going north: counts
            LearnedRoutes.Light(first.first, first.second, 2, 90.0),      // going south: not this line
            LearnedRoutes.Light(second.first, second.second, 1, 12.4),    // going east: counts
            LearnedRoutes.Light(lat0 + 50 * dLat, lon0 + 5 * dLon, 0, 60.0), // 100 m aside: not passed
        )
        assertEquals(32L, LearnedRoutes.waitOn(line, lights))
        assertEquals(0L, LearnedRoutes.waitOn(line, emptyList()))
        assertEquals(0, LearnedRoutes.quadrant(0.0, 0.0, 1.0, -1.0))   // 315: north, lower bound included
        assertEquals(1, LearnedRoutes.quadrant(0.0, 0.0, 1.0, 1.0))    // 45: east
    }

    @Test fun aLightCountsFromThreePasses() {
        assertEquals(0.0, LearnedRoutes.expectedWait(2, 2, 60), 1e-9)
        assertEquals(20.0, LearnedRoutes.expectedWait(6, 3, 120), 1e-9)
        assertEquals(0.0, LearnedRoutes.expectedWait(5, 0, 0), 1e-9)
    }
}
