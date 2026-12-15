// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.SpeedCameraLogic.ParsedDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/**
 * Port of SpeedCameraTests.swift (the parts that need no network, tile or catalogue layer).
 *
 * The data-layer tests (parsing, policies, backoff, catalogue, stored tile) are in SafetyDataTests.kt.
 * Not ported (HERE: Android has no incidents): testIncidentPolicy. Out of scope: testDeadReckoningWaitsThenMovesWithTheObdSpeed, testDeadReckoningTrustsOnlyGoodFixes,
 * testRoadFollowKeepsToTheRoadAndTheRoute, testIncidentKeysAreStableAndDistinctWithoutIds,
 * testIncidentAlertUsesDistanceToTheGeometryNotTheFirstPoint, testIncidentAlertOnlyForTheRoute,
 * testIncidentsWithEmptyIdsDoNotSilenceEachOther.
 */
class SpeedCameraTests {
    private val base = SafetyPoint(41.0, 2.0)

    /** A point `north` / `east` metres from `c`. */
    private fun offset(c: SafetyPoint, north: Double = 0.0, east: Double = 0.0) = SafetyPoint(
        c.latitude + north / PlanarGeo.metersPerDegree,
        c.longitude + east / (PlanarGeo.metersPerDegree * cos(c.latitude * Math.PI / 180)),
    )

    private fun camera(
        north: Double = 0.0,
        east: Double = 0.0,
        limit: Double? = 50.0,
        bearing: Double? = null,
        kind: SpeedCamera.Kind = SpeedCamera.Kind.FIXED,
    ): SpeedCamera {
        val p = offset(base, north, east)
        return SpeedCamera(kind, p.latitude, p.longitude, limit, bearing)
    }

    // OSM parsing

    @Test
    fun testImplicitAndMphSpeedLimits() {
        assertEquals(50.0, OsmSpeedLimit.kmh("ES:urban"))
        assertEquals(90.0, OsmSpeedLimit.kmh("es:RURAL"))
        assertEquals(100.0, OsmSpeedLimit.kmh("ES:trunk"))
        assertEquals(120.0, OsmSpeedLimit.kmh("ES:motorway"))
        assertEquals(20.0, OsmSpeedLimit.kmh("ES:living_street"))
        assertEquals(30.0, OsmSpeedLimit.kmh("ES:zone30"))
        assertEquals(130.0, OsmSpeedLimit.kmh("FR:motorway"))
        assertEquals(30.0, OsmSpeedLimit.kmh("XX:zone30"))
        // Unlimited, variable or unknown implicit values stay unknown: no sign beats a wrong sign.
        assertNull(OsmSpeedLimit.kmh("DE:motorway"))
        assertNull(OsmSpeedLimit.kmh("XX:urban"))
        assertNull(OsmSpeedLimit.kmh("signals"))
        assertNull(OsmSpeedLimit.kmh("walk"))
        assertEquals(48.28, OsmSpeedLimit.kmh("30 mph")!!, 0.1)
        assertEquals(48.28, OsmSpeedLimit.kmh("30mph")!!, 0.1)
        assertNull(OsmSpeedLimit.kmh("0"))
    }

    @Test
    fun testDirectionalSpeedLimits() {
        val tags = mapOf("maxspeed" to "50", "maxspeed:backward" to "30")
        assertEquals(50.0, OsmSpeedLimit.kmh(tags, true))
        assertEquals(30.0, OsmSpeedLimit.kmh(tags, false))
        val forwardOnly = mapOf("maxspeed:forward" to "70", "maxspeed:backward" to "none")
        assertEquals(70.0, OsmSpeedLimit.kmh(forwardOnly, true))
        assertNull(OsmSpeedLimit.kmh(forwardOnly, false))
        assertEquals(50.0, OsmSpeedLimit.kmh(mapOf("maxspeed" to "ES:urban"), false))
    }

    @Test
    fun testSpeedLimitToleranceIsPercentWithAMinimum() {
        assertEquals(3.0, SpeedLimitTolerance.allowance(50.0, 5.0, 3.0), 1e-9)
        assertEquals(6.0, SpeedLimitTolerance.allowance(120.0, 5.0, 3.0), 1e-9)
        assertFalse(SpeedLimitTolerance.isOver(53.0, 50.0, 5.0, 3.0))
        assertTrue(SpeedLimitTolerance.isOver(53.5, 50.0, 5.0, 3.0))
        assertFalse(SpeedLimitTolerance.isOver(126.0, 120.0, 5.0, 3.0))
        assertTrue(SpeedLimitTolerance.isOver(127.0, 120.0, 5.0, 3.0))
        // Defaults come back when nothing is stored.
        val value = SpeedLimitTolerance.current()
        assertEquals(5.0, value.percent, 0.0)
        assertEquals(3.0, value.minimumKmh, 0.0)
    }

    @Test
    fun testToleranceIsClampedToTheSettingsRangeAndSwitchesDefaultOn() {
        val value = SpeedLimitTolerance.current(40.0, -2.0)
        assertEquals(15.0, value.percent, 0.0)
        assertEquals(0.0, value.minimumKmh, 0.0)
        // Nothing stored: every switch is on.
        assertTrue(SafetySettings.isOn(null))
        assertTrue(SafetySettings.isOn(null))
        assertTrue(SafetySettings.isOn(null))
        assertFalse(SafetySettings.isOn(false))
    }

    // Camera direction

    @Test
    fun testParseDirection() {
        assertEquals(ParsedDirection.Bearings(listOf(90.0)), SpeedCameraLogic.parseDirection("90"))
        assertEquals(ParsedDirection.Bearings(listOf(45.0)), SpeedCameraLogic.parseDirection("NE"))
        assertEquals(ParsedDirection.Bearings(listOf(202.5)), SpeedCameraLogic.parseDirection("ssw"))
        assertEquals(ParsedDirection.Bearings(listOf(90.0, 270.0)), SpeedCameraLogic.parseDirection("90;270"))
        assertEquals(ParsedDirection.Bearings(listOf(0.0)), SpeedCameraLogic.parseDirection("360"))
        assertEquals(ParsedDirection.Relative(1), SpeedCameraLogic.parseDirection("forward"))
        assertEquals(ParsedDirection.Relative(-1), SpeedCameraLogic.parseDirection("Backward"))
        assertEquals(ParsedDirection.Unknown, SpeedCameraLogic.parseDirection("both"))
        assertEquals(ParsedDirection.Unknown, SpeedCameraLogic.parseDirection("forward;backward"))
        assertEquals(ParsedDirection.Unknown, SpeedCameraLogic.parseDirection("N;forward"))
        assertEquals(ParsedDirection.Unknown, SpeedCameraLogic.parseDirection("banana"))
        assertEquals(ParsedDirection.Unknown, SpeedCameraLogic.parseDirection(null))
    }

    @Test
    fun testCameraOnTheOppositeCarriagewayIsIgnored() {
        val rider = base
        val northbound = camera(north = 200.0, bearing = 0.0)
        val southbound = camera(north = 200.0, bearing = 180.0)
        assertNotNull(SpeedCameraLogic.nextAhead(listOf(northbound), rider, 0.0, 60.0))
        assertNull(SpeedCameraLogic.nextAhead(listOf(southbound), rider, 0.0, 60.0))
        // Both directions listed, or none: warns.
        val both = camera(north = 200.0, bearing = 180.0).copy(extraBearings = listOf(0.0))
        assertNotNull(SpeedCameraLogic.nextAhead(listOf(both), rider, 0.0, 60.0))
        assertNotNull(SpeedCameraLogic.nextAhead(listOf(camera(north = 200.0)), rider, 0.0, 60.0))
        // Slight curve (within 60 degrees) still counts as the same direction.
        assertNotNull(SpeedCameraLogic.nextAhead(listOf(camera(north = 200.0, bearing = 40.0)), rider, 0.0, 60.0))
    }

    @Test
    fun testForwardBackwardResolvesAgainstTheRoad() {
        val way = RoadWay.of(
            1, listOf(offset(base, north = -100.0), offset(base, north = 100.0)), 50.0, 50.0,
        )!!
        val forward = camera().copy(wayRelativeDirection = 1)
        val backward = camera().copy(wayRelativeDirection = -1)
        val lost = camera(east = 500.0).copy(wayRelativeDirection = 1)   // not on any known road
        val resolved = SpeedCameraLogic.resolveRelativeDirections(listOf(forward, backward, lost), listOf(way))
        assertEquals(0.0, resolved[0].bearingDegrees ?: -1.0, 1.0)
        assertEquals(180.0, resolved[1].bearingDegrees ?: -1.0, 1.0)
        assertNull(resolved[2].bearingDegrees)
        assertNull(resolved[2].wayRelativeDirection)
    }

    // Alert logic

    @Test
    fun testDistanceAndBearing() {
        val a = SafetyPoint(41.0, 2.0)
        val north = SafetyPoint(41.001, 2.0)
        val east = SafetyPoint(41.0, 2.001)
        assertEquals(111.2, SpeedCameraLogic.distanceMeters(a, north), 2.0)
        assertEquals(0.0, SpeedCameraLogic.bearingDegrees(a, north), 1.0)
        assertEquals(90.0, SpeedCameraLogic.bearingDegrees(a, east), 1.0)
    }

    @Test
    fun testNextAheadIgnoresCamerasBehind() {
        val here = SafetyPoint(41.0, 2.0)
        val ahead = SpeedCamera(SpeedCamera.Kind.FIXED, 41.001, 2.0, 50.0, null)
        val behind = SpeedCamera(SpeedCamera.Kind.FIXED, 40.999, 2.0, 50.0, null)
        val next = SpeedCameraLogic.nextAhead(listOf(behind, ahead), here, 0.0)
        assertEquals(ahead, next?.camera)
        assertEquals(111.2, next!!.distanceMeters, 2.0)
        assertNull(SpeedCameraLogic.nextAhead(listOf(behind), here, 0.0))
    }

    @Test
    fun testHeadingIsNotTrustedWhenCrawling() {
        // The heading starts at 0 (north) before the first real course: a camera to the north must not warn at 3 km/h.
        val cam = camera(north = 150.0)
        assertNull(SpeedCameraLogic.nextAhead(listOf(cam), base, 0.0, 3.0))
        assertNotNull(SpeedCameraLogic.nextAhead(listOf(cam), base, 0.0, 30.0))
    }

    @Test
    fun testAnnounceDistanceGrowsWithSpeed() {
        assertEquals(300.0, SpeedCameraLogic.announceDistance(null), 0.0)
        assertEquals(300.0, SpeedCameraLogic.announceDistance(0.0), 0.0)
        assertEquals(300.0, SpeedCameraLogic.announceDistance(50.0), 0.0)
        assertEquals(130 / 3.6 * 11, SpeedCameraLogic.announceDistance(130.0), 0.5)
        assertEquals(800.0, SpeedCameraLogic.announceDistance(300.0), 0.0)
        assertTrue(SpeedCameraLogic.announceDistance(120.0) > SpeedCameraLogic.announceDistance(90.0))
        // A camera 380 m ahead is out of range at 60 km/h but announced at 130.
        val cam = camera(north = 380.0)
        assertNull(SpeedCameraLogic.nextAhead(listOf(cam), base, 0.0, 60.0))
        assertNotNull(SpeedCameraLogic.nextAhead(listOf(cam), base, 0.0, 130.0))
    }

    @Test
    fun testWithARouteOnlyCamerasOnTheRouteAheadCount() {
        val route = RoutePath.of(listOf(offset(base, north = -100.0), offset(base, north = 1_000.0)))!!
        val onRoute = camera(north = 250.0)
        val crossing = camera(north = 200.0, east = 100.0)           // inside the 45 degree cone, but on another road
        val behind = camera(north = -60.0)
        val result = SpeedCameraLogic.nextAhead(listOf(crossing, behind, onRoute), base, 0.0, 60.0, route)
        assertEquals(onRoute, result?.camera)
        assertEquals(250.0, result?.distanceMeters ?: 0.0, 3.0)
        assertNull(SpeedCameraLogic.nextAhead(listOf(crossing, behind), base, 0.0, 60.0, route))
        // The route's own direction tells the carriageways apart.
        val oppositeSide = camera(north = 250.0, bearing = 180.0)
        assertNull(SpeedCameraLogic.nextAhead(listOf(oppositeSide), base, 0.0, 60.0, route))
        // Off the route (a detour): back to the heading cone.
        val detour = offset(base, north = 0.0, east = 300.0)
        assertNotNull(
            SpeedCameraLogic.nextAhead(listOf(camera(north = 200.0, east = 300.0)), detour, 0.0, 60.0, route),
        )
    }

    @Test
    fun testRoutePathProjection() {
        val route = RoutePath.of(listOf(base, offset(base, north = 500.0), offset(base, north = 500.0, east = 500.0)))!!
        assertEquals(1_000.0, route.lengthMeters, 2.0)
        val p = route.project(offset(base, north = 100.0, east = 20.0))
        assertEquals(100.0, p.alongMeters, 1.0)
        assertEquals(20.0, p.offsetMeters, 1.0)
        assertEquals(0.0, p.bearingDegrees, 1.0)
        val q = route.project(offset(base, north = 520.0, east = 300.0))
        assertEquals(800.0, q.alongMeters, 2.0)
        assertEquals(90.0, q.bearingDegrees, 1.0)
        assertNull(RoutePath.of(listOf(base)))
    }

    @Test
    fun testShouldAnnounceOnlyWhenCloser() {
        assertTrue(SpeedCameraLogic.shouldAnnounce(280.0, null))
        assertFalse(SpeedCameraLogic.shouldAnnounce(250.0, 280.0))
        assertTrue(SpeedCameraLogic.shouldAnnounce(150.0, 280.0))
        assertFalse(SpeedCameraLogic.shouldAnnounce(400.0, null))
        assertTrue(SpeedCameraLogic.shouldAnnounce(400.0, null, range = 500.0))
    }

    @Test
    fun testAlertLogicWarnsOnceAndAgainWhenCloser() {
        // The camera is 280 m ahead. First warning at 280 m, none for a few metres or tens of metres closer, and
        // one reminder at ~100 m, only because the rider is still well over the camera's 50 km/h.
        val cam = camera(north = 280.0)
        val t = 1_000.0
        val logic = SpeedCameraAlertLogic()
        val first = logic.nextWarning(base, 0.0, 80.0, cameras = listOf(cam), now = t)
        assertEquals(SpeedCameraWarning.Phase.ANNOUNCE, first?.phase)
        assertEquals(280.0, first?.distance ?: 0.0, 2.0)
        assertEquals(true, first?.overLimit)
        // Same distance, and 30 m closer: not repeated.
        assertNull(logic.nextWarning(base, 0.0, 80.0, cameras = listOf(cam), now = t + 0.1))
        assertNull(logic.nextWarning(offset(base, north = 30.0), 0.0, 80.0, cameras = listOf(cam), now = t + 1))
        // 180 m closer (100 m from the camera) and still at 80: the reminder, once.
        val close = offset(base, north = 180.0)
        val again = logic.nextWarning(close, 0.0, 80.0, cameras = listOf(cam), now = t + 8)
        assertEquals(SpeedCameraWarning.Phase.CLOSER, again?.phase)
        assertNull(logic.nextWarning(offset(base, north = 200.0), 0.0, 80.0, cameras = listOf(cam), now = t + 9))
        // No cameras: nothing.
        assertNull(logic.nextWarning(base, 0.0, 80.0, cameras = emptyList(), now = t + 10))
    }

    @Test
    fun testNoReminderWhenAlreadyUnderTheLimit() {
        val cam = camera(north = 280.0)
        val t = 1_000.0
        val logic = SpeedCameraAlertLogic()
        assertEquals(
            SpeedCameraWarning.Phase.ANNOUNCE,
            logic.nextWarning(base, 0.0, 48.0, cameras = listOf(cam), now = t)?.phase,
        )
        assertNull(logic.nextWarning(offset(base, north = 190.0), 0.0, 48.0, cameras = listOf(cam), now = t + 8))
    }

    @Test
    fun testAHeadingWobbleDoesNotRepeatTheAnnouncement() {
        val cam = camera(north = 250.0)
        val t = 1_000.0
        val logic = SpeedCameraAlertLogic()
        assertNotNull(logic.nextWarning(base, 0.0, 60.0, cameras = listOf(cam), now = t))
        // One frame with the heading far off (camera not ahead), then back: still the same approach.
        assertNull(logic.nextWarning(offset(base, north = 10.0), 120.0, 60.0, cameras = listOf(cam), now = t + 0.1))
        assertNull(logic.nextWarning(offset(base, north = 12.0), 0.0, 60.0, cameras = listOf(cam), now = t + 0.2))
        // After a long while without it (rode past, came back), it is announced again.
        assertNull(logic.nextWarning(offset(base, north = 2_000.0), 0.0, 60.0, cameras = listOf(cam), now = t + 30))
        assertNotNull(logic.nextWarning(base, 0.0, 60.0, cameras = listOf(cam), now = t + 60))
    }

    @Test
    fun testAGpsGapDoesNotRepeatTheAnnouncement() {
        // Ride of 14 Dec 2026: announced at 250 m, then 21 s of stops and estimated fixes with the camera
        // out of the cone (more than the 15 s after which it is forgotten), and it was announced again.
        val cam = camera(north = 250.0)
        val t = 1_000.0
        val logic = SpeedCameraAlertLogic()
        assertNotNull(logic.nextWarning(base, 0.0, 60.0, cameras = listOf(cam), now = t))
        assertNull(logic.nextWarning(offset(base, north = 5.0), 120.0, 60.0, cameras = listOf(cam), now = t + 1))
        assertNull(logic.nextWarning(offset(base, north = 8.0), 120.0, 60.0, cameras = listOf(cam), now = t + 20))
        assertNull(logic.nextWarning(offset(base, north = 10.0), 0.0, 60.0, cameras = listOf(cam), now = t + 21))
    }

    // Speed-limit beep

    @Test
    fun testSpeedLimitBeepOncePerCrossingWithCooldown() {
        val t = 100.0
        val logic = SpeedLimitAlertLogic()
        assertFalse(logic.exceeded(60.0, 50.0, now = t))                       // not sustained yet
        assertTrue(logic.exceeded(60.0, 50.0, now = t + 3))                    // fires once
        assertFalse(logic.exceeded(62.0, 50.0, now = t + 6))                   // still over: silent
        assertFalse(logic.exceeded(45.0, 50.0, now = t + 8))                   // back under: re-armed
        assertFalse(logic.exceeded(60.0, 50.0, now = t + 10))
        assertFalse(logic.exceeded(60.0, 50.0, now = t + 14))                  // cooldown (45 s)
        assertTrue(logic.exceeded(60.0, 50.0, now = t + 50))
    }

    @Test
    fun testSpeedLimitBeepIgnoresToleranceAndUnknownLimit() {
        val t = 100.0
        val within = SpeedLimitAlertLogic()
        for (i in 0 until 10) assertFalse(within.exceeded(53.0, 50.0, now = t + i * 3.0))
        val unknown = SpeedLimitAlertLogic()
        for (i in 0 until 10) assertFalse(unknown.exceeded(200.0, null, now = t + i * 3.0))
    }

    @Test
    fun testBlipAboveTheLimitDoesNotBeep() {
        val t = 100.0
        val logic = SpeedLimitAlertLogic()
        assertFalse(logic.exceeded(70.0, 50.0, now = t))
        assertFalse(logic.exceeded(48.0, 50.0, now = t + 1))   // dropped after 1 s
        assertFalse(logic.exceeded(70.0, 50.0, now = t + 1.5))
        assertFalse(logic.exceeded(70.0, 50.0, now = t + 2.5))
        assertTrue(logic.exceeded(70.0, 50.0, now = t + 3.6))
    }

    // Map matching

    private fun way(id: Long, from: SafetyPoint, to: SafetyPoint, tags: Map<String, String>): RoadWay {
        val all = tags.toMutableMap()
        if (all["highway"] == null) all["highway"] = "primary"
        return RoadWay.make(id, listOf(from, to), all)!!
    }

    @Test
    fun testMatcherChoosesTheRoadWithTheRidersHeadingAtAJunction() {
        val ns = way(1, offset(base, north = -300.0), offset(base, north = 300.0), mapOf("maxspeed" to "50"))
        val ew = way(2, offset(base, east = -300.0), offset(base, east = 300.0), mapOf("maxspeed" to "90"))
        val matcher = SpeedLimitMatcher()
        matcher.setWays(listOf(ns, ew))
        val t = 0.0
        assertEquals(50.0, matcher.match(offset(base, north = -8.0), 0.0, 40.0, now = t)?.limitKmh)
        // Right at the junction, heading east: the crossing road, not the first way in the list.
        assertEquals(90.0, matcher.match(base, 90.0, 40.0, now = t + 1)?.limitKmh)
        val other = SpeedLimitMatcher()
        other.setWays(listOf(ew, ns))
        assertEquals(50.0, other.match(base, 0.0, 40.0, now = t)?.limitKmh)
    }

    @Test
    fun testMatcherDoesNotFlickerBetweenParallelRoads() {
        // Two roads 30 m apart (a dual carriageway): A at east 0 (50 km/h), B at east 30 (70 km/h).
        val a = way(1, offset(base, north = -300.0), offset(base, north = 300.0), mapOf("maxspeed" to "50"))
        val b = way(
            2, offset(base, north = -300.0, east = 30.0), offset(base, north = 300.0, east = 30.0),
            mapOf("maxspeed" to "70"),
        )
        val matcher = SpeedLimitMatcher()
        matcher.setWays(listOf(a, b))
        val t = 0.0
        fun fix(east: Double, seconds: Double): Long? =
            matcher.match(offset(base, north = seconds * 10, east = east), 0.0, 50.0, now = t + seconds)?.wayID
        assertEquals(1L, fix(3.0, 0.0))
        // GPS drift towards the other road, but it is not clearly better: stays on A.
        assertEquals(1L, fix(14.0, 1.0))
        assertEquals(1L, fix(18.0, 2.0))
        // Clearly closer to B (22 m from A, 8 m from B) once: still A; the second time in a row: B.
        assertEquals(1L, fix(22.0, 3.0))
        assertEquals(2L, fix(23.0, 4.0))
    }

    @Test
    fun testMatcherUsesTheLimitOfTheTravelDirection() {
        val road = way(
            1, offset(base, north = -300.0), offset(base, north = 300.0),
            mapOf("maxspeed:forward" to "50", "maxspeed:backward" to "30"),
        )
        val north = SpeedLimitMatcher()
        north.setWays(listOf(road))
        val south = SpeedLimitMatcher()
        south.setWays(listOf(road))
        val t = 0.0
        assertEquals(50.0, north.match(base, 5.0, 40.0, now = t)?.limitKmh)
        assertEquals(30.0, south.match(base, 185.0, 40.0, now = t)?.limitKmh)
    }

    @Test
    fun testMatcherRespectsOneWayAndRefusesFarRoads() {
        val oneWay = way(
            1, offset(base, north = -300.0), offset(base, north = 300.0),
            mapOf("maxspeed" to "30", "oneway" to "yes"),
        )
        val matcher = SpeedLimitMatcher()
        matcher.setWays(listOf(oneWay))
        val t = 0.0
        assertEquals(30.0, matcher.match(base, 0.0, 30.0, now = t)?.limitKmh)
        val wrongWay = SpeedLimitMatcher()
        wrongWay.setWays(listOf(oneWay))
        assertNull(wrongWay.match(base, 180.0, 30.0, now = t))
        val far = SpeedLimitMatcher()
        far.setWays(listOf(oneWay))
        assertNull(far.match(offset(base, east = 120.0), 0.0, 30.0, now = t))
    }

    @Test
    fun testMatcherWithoutHeadingNeedsAnUnambiguousRoad() {
        val twoWay = way(
            1, offset(base, north = -300.0), offset(base, north = 300.0),
            mapOf("maxspeed:forward" to "50", "maxspeed:backward" to "30"),
        )
        val ambiguous = SpeedLimitMatcher()
        ambiguous.setWays(listOf(twoWay))
        val t = 0.0
        assertNull(ambiguous.match(base, null, 0.0, now = t))
        val same = way(2, offset(base, north = -300.0), offset(base, north = 300.0), mapOf("maxspeed" to "40"))
        val plain = SpeedLimitMatcher()
        plain.setWays(listOf(same))
        assertEquals(40.0, plain.match(base, null, 0.0, now = t)?.limitKmh)
        // Once matched, stopping at a light keeps it.
        assertEquals(40.0, plain.match(offset(base, north = 5.0), 90.0, 2.0, now = t + 30)?.limitKmh)
    }

    @Test
    fun testMatcherKeepsTheRoadForAShortGpsSlip() {
        val road = way(1, offset(base, north = -300.0), offset(base, north = 300.0), mapOf("maxspeed" to "50"))
        val matcher = SpeedLimitMatcher()
        matcher.setWays(listOf(road))
        val t = 0.0
        assertNotNull(matcher.match(base, 0.0, 40.0, now = t))
        assertNotNull(matcher.match(offset(base, east = 200.0), 0.0, 40.0, now = t + 2))
        assertNull(matcher.match(offset(base, east = 200.0), 0.0, 40.0, now = t + 8))
    }

    @Test
    fun testWayWithoutALimitGivesNoSignInsteadOfAParallelRoadsLimit() {
        val unknown = way(1, offset(base, north = -300.0), offset(base, north = 300.0), mapOf("maxspeed" to "none"))
        val parallel = way(
            2, offset(base, north = -300.0, east = 30.0), offset(base, north = 300.0, east = 30.0),
            mapOf("maxspeed" to "50"),
        )
        val matcher = SpeedLimitMatcher()
        matcher.setWays(listOf(unknown, parallel))
        val m = matcher.match(base, 0.0, 90.0, now = 0.0)
        assertEquals(1L, m?.wayID)
        assertNull(m?.limitKmh)
    }

    // Average-speed sections

    private fun section(limit: Double, endNorth: Double) = SpeedSection(
        1, limit, base.latitude, base.longitude, offset(base, north = endNorth).latitude, base.longitude,
    )

    @Test
    fun testSectionTrackerFollowsTheRiderAndComparesTheAverage() {
        val section = section(60.0, 2_000.0)
        val tracker = SpeedSectionTracker()
        val t = 0.0
        // Wrong way, or crawling, near the start: not in the section.
        assertNull(tracker.update(base, 180.0, 50.0, listOf(section), t))
        assertNull(tracker.update(base, 0.0, 8.0, listOf(section), t))
        // Passing the start northbound at 72 km/h (20 m/s).
        val start = tracker.update(base, 0.0, 72.0, listOf(section), t)
        assertNotNull(start)
        assertNull(start?.averageKmh)   // too early to show
        var progress: SectionProgress? = null
        for (i in 1..10) {
            progress = tracker.update(offset(base, north = i * 100.0), 0.0, 72.0, listOf(section), t + i * 5.0)
        }
        assertEquals(72.0, progress?.averageKmh ?: 0.0, 1.0)
        assertEquals(true, progress?.overLimit)     // 72 > 60
        assertEquals(60.0, progress?.limitKmh)
        // Reaching the end closes the section.
        for (i in 11..20) {
            progress = tracker.update(offset(base, north = i * 100.0), 0.0, 72.0, listOf(section), t + i * 5.0)
        }
        assertNull(progress)
        assertFalse(tracker.isActive)
    }

    @Test
    fun testSectionTrackerGivesUpWhenTheRiderLeavesTheCorridor() {
        val section = section(60.0, 5_000.0)
        val tracker = SpeedSectionTracker()
        val t = 0.0
        assertNotNull(tracker.update(base, 0.0, 60.0, listOf(section), t))
        assertNull(tracker.update(offset(base, north = 100.0, east = 2_000.0), 90.0, 60.0, listOf(section), t + 10))
        assertFalse(tracker.isActive)
    }

    @Test
    fun testSectionTrackerCountsTheRoadRiddenThroughATunnel() {
        val section = section(60.0, 3_000.0)
        val tracker = SpeedSectionTracker()
        val t = 0.0
        tracker.update(base, 0.0, 54.0, listOf(section), t)
        tracker.update(offset(base, north = 150.0), 0.0, 54.0, listOf(section), t + 10)
        // 45 s without fixes, then 675 m further on (15 m/s): ridden, not a GPS jump.
        val after = tracker.update(offset(base, north = 825.0), 0.0, 54.0, listOf(section), t + 55)
        assertEquals(825.0, after?.distanceMeters ?: 0.0, 2.0)
        assertEquals(54.0, after?.averageKmh ?: 0.0, 1.0)
        // A jump no motorbike could make is still ignored.
        val wild = tracker.update(offset(base, north = 2_400.0), 0.0, 54.0, listOf(section), t + 56)
        assertEquals(825.0, wild?.distanceMeters ?: 0.0, 2.0)
    }

    @Test
    fun testSectionSurvivesAShortPauseAndHidesTheCamerasOnTheWay() {
        val section = section(60.0, 3_000.0)
        val tracker = SpeedSectionTracker()
        val t = 0.0
        tracker.update(base, 0.0, 54.0, listOf(section), t)
        assertNotNull(tracker.update(offset(base, north = 300.0), 0.0, 54.0, listOf(section), t + 20))
        assertNull(tracker.update(offset(base, north = 600.0), 0.0, 54.0, listOf(section), t + 700))
        fun camera(kind: SpeedCamera.Kind, north: Double): SpeedCamera {
            val p = offset(base, north = north)
            return SpeedCamera(kind, p.latitude, p.longitude, 60.0, null)
        }
        val cameras = listOf(
            camera(SpeedCamera.Kind.AVERAGE, 1_000.0),
            camera(SpeedCamera.Kind.FIXED, 1_500.0),
            camera(SpeedCamera.Kind.AVERAGE, 3_000.0),
        )
        assertEquals(listOf(cameras[1], cameras[2]), SpeedSectionTracker.warnable(cameras, 1L, listOf(section)))
        assertEquals(cameras, SpeedSectionTracker.warnable(cameras, null, listOf(section)))
    }

    // Warning cards

    @Test
    fun testHudShowsTheCameraAheadAndWhetherTheRiderIsOverItsLimit() {
        val rider = base
        val map = SafetyMapState(cameras = listOf(camera(north = 200.0, limit = 50.0)))
        val over = DashSafetyHUD.make(map, rider, 0.0, 80.0)
        assertEquals(50, over.camera?.limitKmh)
        assertEquals(true, over.camera?.over)
        assertEquals(200.0, over.camera?.distance ?: 0.0, 3.0)
        val calm = DashSafetyHUD.make(map, rider, 0.0, 45.0)
        assertEquals(false, calm.camera?.over)
        // Nothing ahead, nothing to show.
        assertTrue(DashSafetyHUD.make(SafetyMapState(), rider, 0.0, 45.0).isEmpty)
        // Stopped: the heading means nothing, so no camera card.
        assertNull(DashSafetyHUD.make(map, rider, 0.0, 0.0).camera)
    }
}
