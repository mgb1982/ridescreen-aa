package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadReckoningTest {
    private val start = SafetyPoint(41.37, 2.13)
    private val north: (SafetyPoint, Double, Double) -> Pair<SafetyPoint, Double> =
        { p, c, m -> RoadFollow.advance(p, c, m, null) }

    @Test fun waitsThenMovesWithTheObdSpeed() {
        val dr = DeadReckoning()
        assertNull(dr.step(15.0, 0.0, north))
        dr.trust(start, 0.0, 0.0)
        assertNull(dr.step(15.0, 1.0, north))
        val e = dr.step(15.0, 2.0, north)!!
        assertEquals(30.0, e.meters, 0.01)
        assertEquals(30.0, PlanarGeo.distance(start, e.position), 0.5)
        var last = e
        for (t in 3..12) last = dr.step(15.0, t.toDouble(), north)!!
        assertEquals(180.0, last.meters, 0.01)
        assertEquals(19.0, last.accuracyMeters, 0.01)
        assertNull(dr.step(null, 13.0, north))
        assertFalse(dr.isEstimating)
        dr.trust(start, null, 14.0)
        assertEquals(0.0, dr.meters, 0.0)
        assertTrue("the course is kept when the new fix has none", dr.canEstimate(15.0))
        assertFalse(dr.canEstimate(14.0 + DeadReckoning.maxSeconds + 1))
    }

    @Test fun trustsOnlyGoodFixes() {
        assertTrue(DeadReckoning.isGood(8.0, 0.5))
        assertFalse(DeadReckoning.isGood(61.0, 0.5))
        assertFalse(DeadReckoning.isGood(null, 0.5))
        assertFalse(DeadReckoning.isGood(8.0, 5.0))
    }

    @Test fun obdSpeedMustBeFreshAndPlausible() {
        assertEquals(10.0, DeadReckoning.obdSpeedMs(36.0, 1.0)!!, 0.001)
        assertNull(DeadReckoning.obdSpeedMs(36.0, 3.0))
        assertNull(DeadReckoning.obdSpeedMs(300.0, 1.0))
        assertNull(DeadReckoning.obdSpeedMs(null, 1.0))
    }

    @Test fun followsTheRouteRoundABendAndGoesStraightWithoutOne() {
        // North 200 m, then east.
        val corner = RoadFollow.straight(start, 0.0, 200.0)
        val end = RoadFollow.straight(corner, 90.0, 500.0)
        val route = RoutePath.of(listOf(start, corner, end))!!
        val (p, course) = RoadFollow.advance(RoadFollow.straight(start, 0.0, 150.0), 0.0, 150.0, route)
        assertEquals(100.0, PlanarGeo.distance(corner, p), 1.0)
        assertEquals(90.0, course, 1.0)
        assertTrue(p.longitude > corner.longitude)
        // Riding the other way: not the route's direction, straight on.
        val (q, c2) = RoadFollow.advance(corner, 180.0, 50.0, route)
        assertEquals(180.0, c2, 0.0)
        assertTrue(q.latitude < corner.latitude)
        // Past the end of the route: straight on.
        assertNotNull(RoadFollow.advance(end, 90.0, 30.0, route))
        assertNull(RoadFollow.pointAlong(route, 800.0))
    }

    @Test fun aSectionAverageGoesOnThroughATunnel() {
        val end = RoadFollow.straight(start, 0.0, 2000.0)
        val section = SpeedSection(1, 60.0, start.latitude, start.longitude, end.latitude, end.longitude)
        val tracker = SpeedSectionTracker()
        val dr = DeadReckoning()
        var t = 0.0
        var pos = start
        // 10 s of GPS at 15 m/s, then the tunnel.
        repeat(10) {
            tracker.update(pos, 0.0, 54.0, listOf(section), t); dr.trust(pos, 0.0, t)
            t += 1; pos = RoadFollow.straight(pos, 0.0, 15.0)
        }
        var progress: SectionProgress? = null
        t += 1
        repeat(60) {
            val e = dr.step(15.0, t, north)!!
            progress = tracker.update(e.position, e.courseDegrees, e.speedMs * 3.6, listOf(section), t)
            t += 1
        }
        assertEquals(54.0, progress!!.averageKmh!!, 2.0)
    }
}

class SectionEntriesTest {
    private fun at(north: Double) = RoadFollow.straight(SafetyPoint(41.36, 2.13), 0.0, north)
    private fun cam(p: SafetyPoint, kind: SpeedCamera.Kind = SpeedCamera.Kind.AVERAGE) =
        SpeedCamera(kind = kind, latitude = p.latitude, longitude = p.longitude, speedLimitKmh = 60.0, bearingDegrees = null)
    private fun section(id: Long, from: SafetyPoint, to: SafetyPoint) =
        SpeedSection(id, 60.0, from.latitude, from.longitude, to.latitude, to.longitude)

    // One camera mapped with three entries and one exit, like Ronda del Mig.
    private val exit = at(2600.0)
    private val sections = listOf(section(1, at(0.0), exit), section(101, at(500.0), exit), section(102, at(1100.0), exit))
    private val cameras = listOf(cam(at(0.0)), cam(at(500.0)), cam(at(1100.0)), cam(exit), cam(at(5000.0)), cam(at(700.0), SpeedCamera.Kind.FIXED))

    @Test fun outsideEveryCameraIsAnnounced() {
        assertEquals(cameras, SpeedSectionTracker.warnable(cameras, null, sections))
    }

    @Test fun insideOnlyTheExitAndOtherKinds() {
        val w = SpeedSectionTracker.warnable(cameras, 1, sections)
        assertEquals(2, w.size)   // the exit and the fixed one
    }

    @Test fun afterTheSectionItsOtherEntriesAreNotNewRadars() {
        val w = SpeedSectionTracker.warnable(cameras, null, sections, finished = sections[1])
        assertEquals(2, w.size)   // the far average camera and the fixed one
        val other = sections + section(7, at(8000.0), at(9500.0))
        val w2 = SpeedSectionTracker.warnable(cameras + cam(at(8000.0)), null, other, finished = sections[1])
        assertTrue("another section's entry is still announced", w2.any { PlanarGeo.distance(it.coordinate, at(8000.0)) < 1 })
    }
}
