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

class RoadFollowTest {
    private val start = SafetyPoint(41.37, 2.13)
    private fun way(id: Long, vararg pts: SafetyPoint, oneway: Boolean = false) =
        RoadWay.make(id, pts.toList(), if (oneway) mapOf("highway" to "primary", "oneway" to "yes") else mapOf("highway" to "primary"))!!

    // A road north for 300 m that then bends east (a tunnel that curves), continued by a second way.
    private val bend = RoadFollow.straight(start, 0.0, 300.0)
    private val joint = RoadFollow.straight(bend, 90.0, 300.0)
    private val far = RoadFollow.straight(joint, 90.0, 400.0)
    private val roads = listOf(way(1, start, bend, joint), way(2, joint, far))

    @Test fun followsTheRoadRoundTheBendAndOntoTheOneThatContinuesIt() {
        val (p, course) = RoadFollow.advance(RoadFollow.straight(start, 0.0, 200.0), 0.0, 250.0, null, roads)
        assertEquals(150.0, PlanarGeo.distance(bend, p), 2.0)
        assertEquals(90.0, course, 1.5)
        val (q, _) = RoadFollow.advance(RoadFollow.straight(start, 0.0, 200.0), 0.0, 600.0, null, roads)
        assertEquals(200.0, PlanarGeo.distance(joint, q), 3.0)
        assertTrue(q.longitude > joint.longitude)
    }

    @Test fun ridesTheRoadBackwardsButNotAOneWay() {
        val (p, course) = RoadFollow.advance(bend, 180.0, 100.0, null, roads)
        assertEquals(200.0, PlanarGeo.distance(start, p), 2.0)
        assertEquals(180.0, course, 1.5)
        val oneWay = listOf(way(1, start, bend, oneway = true))
        assertNull(RoadFollow.alongRoads(bend, 180.0, 100.0, oneWay))
    }

    @Test fun goesStraightWhenNoRoadIsNearOrTheRoadEnds() {
        val off = RoadFollow.straight(start, 90.0, 200.0)
        assertNull(RoadFollow.alongRoads(off, 0.0, 50.0, roads))
        val (p, course) = RoadFollow.advance(RoadFollow.straight(joint, 90.0, 350.0), 90.0, 150.0, null, roads)
        assertEquals(100.0, PlanarGeo.distance(far, p), 2.0)
        assertEquals(90.0, course, 1.5)
    }
}

class SectionExitTest {
    private val start = SafetyPoint(41.36, 2.13)
    private val end = RoadFollow.straight(start, 0.0, 2600.0)
    private val section = SpeedSection(1, 60.0, start.latitude, start.longitude, end.latitude, end.longitude)

    private fun ride(points: List<SafetyPoint>): Pair<SpeedSectionTracker, SectionProgress?> {
        val t = SpeedSectionTracker()
        var p: SectionProgress? = t.update(start, 0.0, 54.0, listOf(section), 0.0)
        points.forEachIndexed { i, pt -> p = t.update(pt, 0.0, 54.0, listOf(section), (i + 1) * 5.0) }
        return t to p
    }

    @Test fun endsWhenPassingTheEndOffToOneSide() {
        // Straight up the road, but 120 m to the east at the end (a fix coming out of a tunnel): no gate touched.
        val pts = (1..28).map { RoadFollow.straight(RoadFollow.straight(start, 0.0, it * 100.0), 90.0, 120.0) }
        val (t, p) = ride(pts)
        assertNull(p)
        assertFalse(t.isActive)
    }

    @Test fun endsWhenLeavingByASideExitBeforeTheEnd() {
        // 1500 m in, then west away from the road.
        val inside = (1..15).map { RoadFollow.straight(start, 0.0, it * 100.0) }
        val exit = RoadFollow.straight(start, 0.0, 1500.0)
        val away = (1..12).map { RoadFollow.straight(RoadFollow.straight(exit, 270.0, it * 100.0), 180.0, it * 60.0) }
        val (t, _) = ride(inside + away)
        assertFalse(t.isActive)
    }

    /**
     * The exit to the stadium (rc8 ride, 11 Dec 2026): 1,900 m into a 2,600 m section the rider turns off to a place
     * 600 m to one side and about as far from the end camera as the exit itself. No rule of distance closes it.
     */
    @Test fun endsAtAnExitWhenTheRouteInUseDoesNotGoByTheEndCamera() {
        val t = SpeedSectionTracker()
        val inside = (1..19).map { RoadFollow.straight(start, 0.0, it * 100.0) }
        val exit = inside.last()
        // West, and a little north so that the distance to the end camera hardly changes.
        val away = (1..6).map { RoadFollow.straight(RoadFollow.straight(exit, 270.0, it * 100.0), 0.0, it * 20.0) }
        val routeEnd = away.last()
        val reaches: (SafetyPoint) -> Boolean = { p -> PlanarGeo.distance(p, routeEnd) < 150 }
        var time = 0.0
        t.update(start, 0.0, 54.0, listOf(section), time, reaches)
        for (p in inside) { time += 5; assertNotNull("inside at $time", t.update(p, 0.0, 54.0, listOf(section), time, reaches)) }
        // Still on the section's line at the exit: the route alone does not end it.
        assertTrue(t.isActive)
        var closedAt = -1
        away.forEachIndexed { i, p ->
            time += 5
            if (t.update(p, 270.0, 54.0, listOf(section), time, reaches) == null && closedAt < 0) closedAt = i
        }
        // 200 m to one side of the line: out.
        assertEquals(1, closedAt)
        assertFalse(t.isActive)

        // The same ride with a route that does go by the end camera (or with none) stays in the section.
        for (r in listOf<((SafetyPoint) -> Boolean)?>({ _ -> true }, null)) {
            val u = SpeedSectionTracker()
            var at = 0.0
            u.update(start, 0.0, 54.0, listOf(section), at, r)
            for (p in inside + away.take(3)) { at += 5; u.update(p, 0.0, 54.0, listOf(section), at, r) }
            assertTrue(u.isActive)
        }
    }

    @Test fun aSectionDoesNotGoOnForEver() {
        // Round and round near the middle of the section, never touching a gate nor leaving its line.
        val t = SpeedSectionTracker()
        var time = 0.0
        t.update(start, 0.0, 54.0, listOf(section), time)
        var ridden = 0.0
        var last: SectionProgress? = null
        var i = 0
        while (ridden < 9000.0) {
            time += 5; i++
            val p = RoadFollow.straight(start, 0.0, 1000.0 + (if (i % 2 == 0) 0.0 else 200.0))
            last = t.update(p, 0.0, 54.0, listOf(section), time)
            ridden += 200.0
            if (last == null) break
        }
        assertNull(last)
        assertTrue("ended after about ${ridden.toInt()} m", ridden in 6500.0..8000.0)
    }

    @Test fun staysInsideOnTheWayToTheEnd() {
        val (t, p) = ride((1..20).map { RoadFollow.straight(start, 0.0, it * 100.0) })
        assertTrue(t.isActive)
        assertNotNull(p)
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

    @Test fun aSectionWithItsLineEndsOffIt() {
        // A section that bends: straight north for 1 km, then east for 1 km. Its line is in the catalogue.
        val north = SafetyPoint(41.009, 2.0)
        val end = SafetyPoint(41.009, 2.0119)
        val section = SpeedSection(7, 80.0, 41.0, 2.0, end.latitude, end.longitude, listOf(SafetyPoint(41.0, 2.0), north, end))
        val t = SpeedSectionTracker()
        var now = 0.0
        fun at(lat: Double, lon: Double, heading: Double, estimated: Boolean = false) =
            t.update(SafetyPoint(lat, lon), heading, 72.0, listOf(section), now.also { now += 1.0 }, null, estimated)
        at(41.0, 2.0, 0.0)
        // Up the line and round its bend: far from the straight between the ends, still inside.
        var lat = 41.0
        while (lat < 41.009) { lat += 0.00018; assertTrue(at(lat, 2.0, 0.0) != null) }
        assertTrue(at(41.009, 2.002, 90.0) != null)
        // Straight on north instead of the bend, estimated without GPS: proves nothing, the section stays.
        var out = 41.009
        repeat(20) { out += 0.00018; assertTrue(at(out, 2.002, 0.0, estimated = true) != null) }
        // The same with real fixes: 100 m off the line, and 150 m ridden there, and it is over.
        var closed = false
        repeat(20) { out += 0.00018; if (at(out, 2.002, 0.0) == null) closed = true }
        assertTrue(closed)
    }

    @Test fun aSectionLineIsReadFromTheCatalogue() {
        val line = listOf(41.0 to 2.0, 41.001 to 2.0005, 41.002 to 2.002)
        val text = RouteCodec.encodeLine(line)
        val s = OsmSpeedCameraProvider.sections(5, 80.0, listOf(SafetyPoint(41.0, 2.0), SafetyPoint(41.0, 2.01)),
            listOf(SafetyPoint(41.02, 2.02)), emptyList(), listOf(null, text))
        assertEquals(2, s.size)
        assertTrue(s[0].path.isEmpty())
        assertEquals(3, s[1].path.size)
        assertEquals(41.002, s[1].path.last().latitude, 1e-9)
        assertTrue(OsmSpeedCameraProvider.sectionPath("???").isEmpty())
    }

    @Test fun turningRoundOnTheWatchedRoadEndsTheSection() {
        val section = SpeedSection(8, 80.0, 41.0, 2.0, 41.027, 2.0, listOf(SafetyPoint(41.0, 2.0), SafetyPoint(41.027, 2.0)))
        val t = SpeedSectionTracker()
        var now = 0.0
        fun at(lat: Double, heading: Double) = t.update(SafetyPoint(lat, 2.0), heading, 72.0, listOf(section), now.also { now += 1.0 }, null, false)
        var lat = 41.0
        at(lat, 0.0)
        while (lat < 41.012) { lat += 0.00018; assertTrue(at(lat, 0.0) != null) }
        var closed = false
        repeat(20) { lat -= 0.00018; if (at(lat, 180.0) == null) closed = true }   // 400 m back along the line
        assertTrue(closed)
    }

    @Test fun theRondaExitOfTheRc8RideClosesTheSection() {
        // The real line of the section (catalogue of 12 Dec 2026, first entry) and the exit the rc8 ride took.
        val path = OsmSpeedCameraProvider.sectionPath("}en{Fq_`L_ThL{a@pLk`@fJkg@hJmEM}I_B")
        val section = SpeedSection(18345478, 60.0, 41.365594, 2.1351254, 41.3891146, 2.1277738, path)
        fun closesAt(estimatedExit: Boolean): Int {
            val t = SpeedSectionTracker()
            var now = 0.0
            fun at(p: SafetyPoint, heading: Double, est: Boolean) = t.update(p, heading, 60.0, listOf(section), now.also { now += 1.0 }, null, est)
            // Along the line to 1,890 m, a fix every 10 m.
            var here = path.first()
            var done = 0.0
            assertTrue(at(here, SpeedCameraLogic.bearingDegrees(path[0], path[1]), false) != null)
            var seg = 0
            while (done < 1890.0 && seg < path.size - 1) {
                val to = path[seg + 1]
                val left = PlanarGeo.distance(here, to)
                if (left <= 10.0) { seg++; continue }
                val f = 10.0 / left
                here = SafetyPoint(here.latitude + (to.latitude - here.latitude) * f, here.longitude + (to.longitude - here.longitude) * f)
                done += 10.0
                assertTrue("inside at ${done.toInt()} m", at(here, SpeedCameraLogic.bearingDegrees(here, to), false) != null)
            }
            // Straight for the exit, a fix every 12 m.
            val exit = SafetyPoint(41.3809, 2.1228)
            for (n in 1..40) {
                val left = PlanarGeo.distance(here, exit)
                val f = 12.0 / left
                here = SafetyPoint(here.latitude + (exit.latitude - here.latitude) * f, here.longitude + (exit.longitude - here.longitude) * f)
                if (at(here, SpeedCameraLogic.bearingDegrees(here, exit), estimatedExit) == null) return n
            }
            return -1
        }
        assertEquals(21, closesAt(false))
        assertEquals(-1, closesAt(true))      // every fix of the exit estimated: it proves nothing
    }
}
