// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * The grid index and the simplification of the roads used for the speed limit.
 * testStoredTileRoundTrips and testCorruptStoredTileIsDeletedAndIgnored are in SafetyDataTests.kt; testHereLanguageTag is not ported (no HERE).
 */
class SpeedLimitIndexTests {
    private val base = SafetyPoint(41.0, 2.0)

    private fun offset(north: Double, east: Double) = SafetyPoint(
        base.latitude + north / PlanarGeo.metersPerDegree,
        base.longitude + east / (PlanarGeo.metersPerDegree * cos(base.latitude * Math.PI / 180)),
    )

    /**
     * 30 north-south and 30 east-west streets 80 m apart (each with a middle vertex) plus a few long diagonals.
     * Way ids are 1...; the limit of way n is 30 + n % 60, so a match can be told apart by its limit.
     */
    private fun syntheticGrid(): List<RoadWay> {
        val ways = ArrayList<RoadWay>()
        fun add(points: List<SafetyPoint>) {
            val id = (ways.size + 1).toLong()
            val tags = mapOf("highway" to "residential", "maxspeed" to "${30 + id.toInt() % 60}")
            RoadWay.make(id, points, tags)?.let { ways.add(it) }
        }
        for (i in 0 until 30) {
            val east = i * 80.0 - 1_200
            add(listOf(offset(-1_200.0, east), offset(0.0, east + 3), offset(1_200.0, east)))
        }
        for (j in 0 until 30) {
            val north = j * 80.0 - 1_200
            add(listOf(offset(north, -1_200.0), offset(north + 3, 0.0), offset(north, 1_200.0)))
        }
        add(listOf(offset(-1_500.0, -1_500.0), offset(1_500.0, 1_500.0)))
        add(listOf(offset(1_500.0, -1_500.0), offset(-1_500.0, 1_500.0)))
        return ways
    }

    /** Small deterministic generator (no randomness between runs). */
    private class Lcg(var state: ULong) {
        fun next(): Double {
            state = state * 6_364_136_223_846_793_005uL + 1_442_695_040_888_963_407uL
            return (state shr 11).toDouble() / (1L shl 53).toDouble()
        }
    }

    @Test
    fun testIndexFindsTheSameNearestWayAsBruteForce() {
        val ways = syntheticGrid()
        val index = RoadWayIndex(ways)
        val rng = Lcg(42uL)
        var checked = 0
        var candidateTotal = 0
        for (n in 0 until 600) {
            val p = offset(rng.next() * 2_600 - 1_300, rng.next() * 2_600 - 1_300)
            val candidates = index.candidateIndices(p)
            assertEquals(candidates.sorted(), candidates)
            assertEquals(candidates.size, candidates.toSet().size)
            candidateTotal += candidates.size

            var bruteIndex = -1
            var bruteDistance = Double.POSITIVE_INFINITY
            for ((i, way) in ways.withIndex()) {
                val d = PlanarGeo.nearest(way.coordinates, p)?.distance ?: continue
                if (bruteIndex < 0 || d < bruteDistance) {
                    bruteIndex = i
                    bruteDistance = d
                }
            }
            if (bruteIndex < 0 || bruteDistance > SpeedLimitMatcher.maxReachMeters) continue
            checked += 1
            assertTrue("the nearest way must be a candidate", candidates.contains(bruteIndex))
            var indexBest = -1
            var indexDistance = Double.POSITIVE_INFINITY
            for (i in candidates) {
                val d = PlanarGeo.nearest(ways[i].coordinates, p)?.distance ?: continue
                if (indexBest < 0 || d < indexDistance) {
                    indexBest = i
                    indexDistance = d
                }
            }
            assertEquals(bruteIndex, indexBest)
        }
        assertTrue(checked > 100)
        // The index is worth having: far fewer ways than the whole tile on average.
        assertTrue(candidateTotal / 600 < ways.size / 2)
    }

    @Test
    fun testIndexKeepsEveryWayWithinReachEvenForLongDiagonals() {
        val ways = syntheticGrid()
        val index = RoadWayIndex(ways)
        val diagonal = ways.size - 2   // index of the first long diagonal
        // Points about 20 m (inside the reach) from the long diagonal, along its whole length.
        for (k in -14..14) {
            val t = k * 100.0
            val p = offset(t, t + 40 * 0.7071)   // about 20 m off the line
            val d = PlanarGeo.nearest(ways[diagonal].coordinates, p)!!.distance
            assertTrue(d <= SpeedLimitMatcher.maxReachMeters)
            assertTrue("missing at t=$t", index.candidateIndices(p).contains(diagonal))
        }
    }

    @Test
    fun testMatcherPicksTheRoadUnderTheRiderOnTheGrid() {
        val matcher = SpeedLimitMatcher()
        matcher.setWays(syntheticGrid())
        val t = 0.0
        // North-south street number 10 (id 11) is at east -1200 + 800 = -400; the rider is 5 m east of it, heading north.
        val onStreet = matcher.match(offset(-251.0, -395.0), 0.0, 40.0, now = t)
        assertEquals(11L, onStreet?.wayID)
        assertEquals(41.0, onStreet?.limitKmh)
        // East-west street number 5 (id 36) is at north -1200 + 400 = -800; heading east, 4 m north of it.
        val other = SpeedLimitMatcher()
        other.setWays(syntheticGrid())
        val onAvenue = other.match(offset(-796.0, 303.0), 90.0, 40.0, now = t)
        assertEquals(36L, onAvenue?.wayID)
        assertEquals(66.0, onAvenue?.limitKmh)
        // Far from every road (the middle of a block): nothing.
        val none = SpeedLimitMatcher()
        none.setWays(syntheticGrid())
        assertNull(none.match(offset(-280.0, -360.0), 45.0, 40.0, accuracyMeters = 5.0, now = t))
    }

    @Test
    fun testSimplificationKeepsEndpointsAndStaysWithinTolerance() {
        // A gentle S-curve of 200 points over about 1 km.
        val points = ArrayList<SafetyPoint>()
        for (i in 0 until 200) {
            val along = i * 5.0
            points.add(offset(along, 60 * sin(along / 160)))
        }
        val tolerance = 4.0
        val simple = WayGeometry.simplify(points, tolerance)
        assertTrue(simple.size >= 2)
        assertTrue(simple.size < points.size / 2)
        assertEquals(points.first().latitude, simple.first().latitude, 0.0)
        assertEquals(points.first().longitude, simple.first().longitude, 0.0)
        assertEquals(points.last().latitude, simple.last().latitude, 0.0)
        assertEquals(points.last().longitude, simple.last().longitude, 0.0)
        for (p in points) {
            val d = PlanarGeo.nearest(simple, p)!!.distance
            assertTrue(d <= tolerance + 0.5)   // the half metre is the two projections' difference
        }
        // Collinear points collapse to the two ends; two points stay as they are.
        val line = (0 until 20).map { offset(it * 10.0, 0.0) }
        assertEquals(2, WayGeometry.simplify(line, tolerance).size)
        assertEquals(2, WayGeometry.simplify(listOf(line[0], line[1]), tolerance).size)
    }

    @Test
    fun testSimplifiedWayKeepsItsIdentityAndLimits() {
        val way = RoadWay.make(
            7, (0 until 50).map { offset(it * 4.0, 0.0) },
            mapOf("highway" to "primary", "maxspeed" to "70", "oneway" to "yes"),
        )!!
        val simple = way.simplified()
        assertEquals(7L, simple.id)
        assertEquals(70.0, simple.forwardKmh)
        assertTrue(simple.allowsForward)
        assertFalse(simple.allowsBackward)
        assertEquals(2, simple.coordinates.size)
        // A closed loop (a roundabout) keeps its ends and does not crash.
        val ring = (0..24).map { i ->
            val a = i * Math.PI / 12
            offset(20 * cos(a), 20 * sin(a))
        }
        val loop = WayGeometry.simplify(ring, 4.0)
        assertTrue(loop.size >= 3)
        assertEquals(loop.first().latitude, loop.last().latitude, 1e-9)
        assertNotNull(loop)
    }

    @Test
    fun testFirstWarningSpeedMatchesTheTolerance() {
        assertEquals(54, SpeedLimitTolerance.firstWarningSpeed(50.0, 5.0, 3.0))
        assertFalse(SpeedLimitTolerance.isOver(53.0, 50.0, 5.0, 3.0))
        assertTrue(SpeedLimitTolerance.isOver(54.0, 50.0, 5.0, 3.0))
        assertEquals(127, SpeedLimitTolerance.firstWarningSpeed(120.0, 5.0, 3.0))
        assertEquals(95, SpeedLimitTolerance.firstWarningSpeed(90.0, 5.0, 3.0))   // 94.5 -> 95
    }
}
