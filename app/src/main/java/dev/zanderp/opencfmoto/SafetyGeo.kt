// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Pure geometry shared by the speed-camera / speed-limit logic. Port of the iOS RoutePath.swift
// (PlanarGeo, LocalPlane, RoutePath). DeadReckoning and RoadFollow are not ported.

/** A WGS84 coordinate (the iOS CLLocationCoordinate2D). Pure, no android.* types. */
data class SafetyPoint(val latitude: Double, val longitude: Double)

/** Swift `Double.rounded()`: halves round away from zero (Kotlin's `round` rounds halves to even). */
internal fun roundHalfAway(x: Double): Double = if (x < 0) -floor(-x + 0.5) else floor(x + 0.5)

/** Clock for the safety logic: seconds since the epoch (the iOS code uses `Date`). */
object SafetyClock {
    fun nowSeconds(): Double = System.currentTimeMillis() / 1000.0
}

/** Small flat-earth geometry in metres. Cheap enough to run for every camera on every frame. */
object PlanarGeo {
    const val metersPerDegree = 111_194.93   // 6 371 km Earth

    data class Nearest(val distance: Double, val point: SafetyPoint)
    data class SegmentHit(val distance: Double, val t: Double)

    /** Metres from `a` to `b` (haversine). */
    fun distance(a: SafetyPoint, b: SafetyPoint): Double {
        val lat1 = a.latitude * Math.PI / 180
        val lat2 = b.latitude * Math.PI / 180
        val dLat = lat2 - lat1
        val dLon = (b.longitude - a.longitude) * Math.PI / 180
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * 6_371_000 * asin(min(1.0, sqrt(h)))
    }

    /** Angle between two bearings, 0...180. */
    fun angleDifference(a: Double, b: Double): Double {
        var d = abs(a - b) % 360
        if (d > 180) d = 360 - d
        return d
    }

    /** Compass bearing of a vector (east `dx`, north `dy`), 0 until 360. */
    fun bearing(dx: Double, dy: Double): Double {
        var deg = atan2(dx, dy) * 180 / Math.PI
        if (deg < 0) deg += 360
        return deg
    }

    /** Nearest point of a polyline to `p`: its distance in metres and the point itself. */
    fun nearest(line: List<SafetyPoint>, p: SafetyPoint): Nearest? {
        val first = line.firstOrNull() ?: return null
        if (line.size <= 1) return Nearest(distance(p, first), first)
        val cosLat = cos(p.latitude * Math.PI / 180)
        var best = Nearest(Double.POSITIVE_INFINITY, first)
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            val ax = (a.longitude - p.longitude) * cosLat * metersPerDegree
            val ay = (a.latitude - p.latitude) * metersPerDegree
            val bx = (b.longitude - p.longitude) * cosLat * metersPerDegree
            val by = (b.latitude - p.latitude) * metersPerDegree
            val hit = pointToSegment(0.0, 0.0, ax, ay, bx, by)
            if (hit.distance < best.distance) {
                best = Nearest(
                    hit.distance,
                    SafetyPoint(
                        a.latitude + (b.latitude - a.latitude) * hit.t,
                        a.longitude + (b.longitude - a.longitude) * hit.t,
                    ),
                )
            }
        }
        return best
    }

    /** Distance from a point to a segment and where along it (0...1) the closest point lies. */
    fun pointToSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): SegmentHit {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        var t = if (len2 > 0) ((px - ax) * dx + (py - ay) * dy) / len2 else 0.0
        t = min(max(t, 0.0), 1.0)
        return SegmentHit(hypot(px - (ax + t * dx), py - (ay + t * dy)), t)
    }
}

/** Metres east/north of an origin, for geometry around one point. */
class LocalPlane(val origin: SafetyPoint) {
    data class XY(val x: Double, val y: Double)

    private val kx = cos(origin.latitude * Math.PI / 180) * PlanarGeo.metersPerDegree

    fun xy(c: SafetyPoint): XY =
        XY((c.longitude - origin.longitude) * kx, (c.latitude - origin.latitude) * PlanarGeo.metersPerDegree)
}

/**
 * A route as a polyline with cumulative length, to know where along it the rider and a camera are.
 * Lengths and projections use each segment's own latitude, so long routes stay accurate.
 */
class RoutePath private constructor(
    val coordinates: List<SafetyPoint>,
    private val cumulative: DoubleArray,
    private val cosines: DoubleArray,
) {
    data class Projection(
        /** Index of the segment (vertex `segment` to `segment + 1`) the point is closest to. */
        val segment: Int,
        /** Metres from the start of the route to the closest point. */
        val alongMeters: Double,
        /** Metres from the point to the route. */
        val offsetMeters: Double,
        /** Direction of travel of the route at that point (0 = north, clockwise). */
        val bearingDegrees: Double,
    )

    val lengthMeters: Double get() = cumulative.last()

    /** Metres from the start of the route to vertex `index`. */
    fun cumulativeMeters(index: Int): Double = cumulative[index]

    /** Closest point of the route to `p`. */
    fun project(p: SafetyPoint): Projection = project(p, 0..coordinates.size - 2)

    /** The same, looking only at the line from `fromMeters` to `toMeters` from its start (to the ends of the segments they fall on). */
    fun project(p: SafetyPoint, fromMeters: Double, toMeters: Double): Projection = segmentAt(fromMeters).let { project(p, it..max(it, segmentAt(toMeters))) }

    /** The segment with the point `along` metres from the start (the first or the last one outside the line). */
    private fun segmentAt(along: Double): Int {
        var lo = 0
        var hi = coordinates.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (cumulative[mid] <= along) lo = mid else hi = mid
        }
        return lo
    }

    /** The point `along` metres from the start; null outside the line. */
    fun pointAt(along: Double): SafetyPoint? {
        if (along < 0 || along > lengthMeters) return null
        val i = segmentAt(along)
        val length = cumulative[i + 1] - cumulative[i]
        val t = if (length > 0) (along - cumulative[i]) / length else 0.0
        val a = coordinates[i]
        val b = coordinates[i + 1]
        return SafetyPoint(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t)
    }

    private fun project(p: SafetyPoint, segments: IntRange): Projection {
        var bestSegment = segments.first
        var bestT = 0.0
        var bestDist = Double.POSITIVE_INFINITY
        for (i in segments) {
            val a = coordinates[i]
            val b = coordinates[i + 1]
            val c = cosines[i]
            val px = (p.longitude - a.longitude) * c * PlanarGeo.metersPerDegree
            val py = (p.latitude - a.latitude) * PlanarGeo.metersPerDegree
            val bx = (b.longitude - a.longitude) * c * PlanarGeo.metersPerDegree
            val by = (b.latitude - a.latitude) * PlanarGeo.metersPerDegree
            val hit = PlanarGeo.pointToSegment(px, py, 0.0, 0.0, bx, by)
            if (hit.distance < bestDist) {
                bestSegment = i
                bestT = hit.t
                bestDist = hit.distance
            }
        }
        val a = coordinates[bestSegment]
        val b = coordinates[bestSegment + 1]
        val c = cosines[bestSegment]
        val segLength = cumulative[bestSegment + 1] - cumulative[bestSegment]
        val bearing = PlanarGeo.bearing((b.longitude - a.longitude) * c, b.latitude - a.latitude)
        return Projection(bestSegment, cumulative[bestSegment] + bestT * segLength, bestDist, bearing)
    }

    companion object {
        /** Null for fewer than two points (Swift `RoutePath.init?`). */
        fun of(coordinates: List<SafetyPoint>): RoutePath? {
            if (coordinates.size < 2) return null
            val cumulative = DoubleArray(coordinates.size)
            val cosines = DoubleArray(coordinates.size - 1) { 1.0 }
            for (i in 0 until coordinates.size - 1) {
                val a = coordinates[i]
                val b = coordinates[i + 1]
                val c = cos((a.latitude + b.latitude) / 2 * Math.PI / 180)
                cosines[i] = c
                val dx = (b.longitude - a.longitude) * c * PlanarGeo.metersPerDegree
                val dy = (b.latitude - a.latitude) * PlanarGeo.metersPerDegree
                cumulative[i + 1] = cumulative[i] + hypot(dx, dy)
            }
            return RoutePath(coordinates, cumulative, cosines)
        }
    }
}
