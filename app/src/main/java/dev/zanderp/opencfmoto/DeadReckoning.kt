// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The rider's position without GPS (a tunnel), from the speed the OBD adapter gives: from the last good fix it
 * moves on by speed × time along the route, or straight on. Same rules as the iOS app (`DeadReckoning`), so the
 * map, the camera warnings and the average of a speed section go on inside a tunnel. Times are seconds.
 */
class DeadReckoning {
    data class Estimate(val position: SafetyPoint, val courseDegrees: Double, val speedMs: Double, val meters: Double) {
        val accuracyMeters: Double get() = min(100.0, 10 + meters * 0.05)
    }

    private class Anchor(val position: SafetyPoint, val course: Double?, val at: Double)

    private var anchor: Anchor? = null
    private var current: Pair<SafetyPoint, Double>? = null
    private var lastStep: Double? = null
    var meters = 0.0
        private set
    var isEstimating = false
        private set

    fun canEstimate(now: Double): Boolean {
        val a = anchor ?: return false
        if (a.course == null) return false
        return now - a.at <= maxSeconds && meters <= maxMeters
    }

    /** A good GPS fix: the estimate starts again from it. Without a course (stopped) the last one is kept. */
    fun trust(position: SafetyPoint, courseDegrees: Double?, at: Double) {
        val course = courseDegrees ?: current?.second ?: anchor?.course
        anchor = Anchor(position, course, at)
        current = null; lastStep = null; meters = 0.0; isEstimating = false
    }

    /** Once a second. Null while GPS is good, without OBD speed, or after too long / too far without GPS. */
    fun step(obdSpeedMs: Double?, now: Double, advance: (SafetyPoint, Double, Double) -> Pair<SafetyPoint, Double>): Estimate? {
        val a = anchor
        val course = a?.course
        if (a == null || course == null || !canEstimate(now) || now - a.at < startAfterSeconds) {
            isEstimating = false
            return null
        }
        if (obdSpeedMs == null || obdSpeedMs < 0 || !obdSpeedMs.isFinite()) { isEstimating = false; return null }
        // Standing still, GPS just has nothing new to say: no estimate starts then (at every red light the log of
        // 15 Dec 2026 went "no GPS" / "GPS back after 0 m"). The clock runs on, so moving off does not jump.
        if (!isEstimating && obdSpeedMs < standingMs) { lastStep = now; return null }
        val from = current ?: (a.position to course)
        // The first step also covers the seconds since the trusted fix.
        val since = lastStep ?: a.at
        val cap = if (lastStep == null) startAfterSeconds + maxStepSeconds else maxStepSeconds
        val dt = (now - since).coerceIn(0.0, cap)
        lastStep = now
        val d = obdSpeedMs * dt
        val next = if (d > 0.01) advance(from.first, from.second, d) else from
        current = next
        meters += d
        isEstimating = true
        return Estimate(next.first, next.second, obdSpeedMs, meters)
    }

    companion object {
        const val goodAccuracyMeters = 50.0
        const val maxFixAgeSeconds = 3.0
        const val startAfterSeconds = 2.0
        const val maxSeconds = 600.0
        const val maxMeters = 8_000.0
        const val maxStepSeconds = 5.0
        /** An OBD speed older than this is not used (s). */
        const val obdMaxAgeSeconds = 2.5
        const val obdMaxKmh = 250.0
        /** Under this the bike is standing (m/s). */
        const val standingMs = 0.5

        /** A tunnel is told apart by its accuracy; an unknown speed alone does not make a fix bad. */
        fun isGood(accuracyMeters: Double?, ageSeconds: Double): Boolean =
            accuracyMeters != null && accuracyMeters > 0 && accuracyMeters <= goodAccuracyMeters && ageSeconds <= maxFixAgeSeconds

        fun obdSpeedMs(kmh: Double?, ageSeconds: Double): Double? =
            kmh?.takeIf { ageSeconds in 0.0..obdMaxAgeSeconds && it >= 0 && it <= obdMaxKmh }?.let { it / 3.6 }
    }
}

/**
 * Where [meters] more take the rider without GPS: along the route when on it and going its way, else along the mapped
 * road the rider was on (and the one that continues it), else straight on. Same rules as the iPhone app.
 */
object RoadFollow {
    const val onRouteMeters = 40.0
    const val routeTurnDegrees = 60.0
    /** The rider is on a road when this close to it (m)... */
    const val snapMeters = 25.0
    /** ...and its direction differs from the rider's by no more than this (degrees). */
    const val maxTurnDegrees = 50.0
    /**
     * At the end of a road, the next one must start this close (m) and turn no more than this (degrees); the one that
     * turns least wins, so a road that bends is followed and a junction goes straight on.
     */
    const val joinMeters = 12.0
    const val maxJoinTurnDegrees = 100.0
    const val maxHops = 6

    private class Leg(val wayId: Long, val points: List<SafetyPoint>)

    /** Along the mapped roads; null when the rider is on none of them. */
    fun alongRoads(from: SafetyPoint, courseDegrees: Double, meters: Double, ways: List<RoadWay>): Pair<SafetyPoint, Double>? {
        var leg = directedPath(from, courseDegrees, ways, snapMeters, maxTurnDegrees, null) ?: return null
        var remaining = meters
        var heading = courseDegrees
        for (hop in 0..maxHops) {
            val path = leg.points
            for (i in 0 until path.size - 1) {
                val a = path[i]; val b = path[i + 1]
                val length = PlanarGeo.distance(a, b)
                if (length <= 0.01) continue
                heading = SpeedCameraLogic.bearingDegrees(a, b)
                if (length >= remaining) {
                    val t = remaining / length
                    return SafetyPoint(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t) to heading
                }
                remaining -= length
            }
            val end = path.lastOrNull() ?: break
            leg = directedPath(end, heading, ways, joinMeters, maxJoinTurnDegrees, leg.wayId)
                ?: return straight(end, heading, remaining) to heading   // the road ends: straight on
        }
        return straight(leg.points.lastOrNull() ?: from, heading, remaining) to heading
    }

    /** The road the rider is on, from the point nearest to them onwards in their direction of travel. */
    private fun directedPath(p: SafetyPoint, course: Double, ways: List<RoadWay>, snap: Double, maxTurn: Double, excluding: Long?): Leg? {
        val dLat = (snap + 5) / PlanarGeo.metersPerDegree
        val dLon = (snap + 5) / (PlanarGeo.metersPerDegree * maxOf(0.1, cos(p.latitude * Math.PI / 180)))
        val plane = LocalPlane(p)
        var bestScore = Double.MAX_VALUE
        var bestWay: RoadWay? = null
        var bestSegment = 0; var bestT = 0.0; var bestForward = true
        for (way in ways) {
            if (way.id == excluding) continue
            if (p.latitude < way.minLat - dLat || p.latitude > way.maxLat + dLat ||
                p.longitude < way.minLon - dLon || p.longitude > way.maxLon + dLon) continue
            for (i in 0 until way.coordinates.size - 1) {
                val a = plane.xy(way.coordinates[i]); val b = plane.xy(way.coordinates[i + 1])
                val hit = PlanarGeo.pointToSegment(0.0, 0.0, a.x, a.y, b.x, b.y)
                if (hit.distance > snap || kotlin.math.hypot(b.x - a.x, b.y - a.y) <= 0.5) continue
                val bearing = PlanarGeo.bearing(b.x - a.x, b.y - a.y)
                for (forward in booleanArrayOf(true, false)) {
                    if (!(if (forward) way.allowsForward else way.allowsBackward)) continue
                    val turn = PlanarGeo.angleDifference(if (forward) bearing else (bearing + 180) % 360, course)
                    if (turn > maxTurn) continue
                    val score = hit.distance + turn * 0.3      // closest road, then the one that turns least
                    if (score < bestScore) { bestScore = score; bestWay = way; bestSegment = i; bestT = hit.t; bestForward = forward }
                }
            }
        }
        val way = bestWay ?: return null
        val c = way.coordinates
        val a = c[bestSegment]; val b = c[bestSegment + 1]
        val start = SafetyPoint(a.latitude + (b.latitude - a.latitude) * bestT, a.longitude + (b.longitude - a.longitude) * bestT)
        val rest = if (bestForward) c.subList(bestSegment + 1, c.size) else c.subList(0, bestSegment + 1).reversed()
        return Leg(way.id, listOf(start) + rest)
    }

    fun advance(
        from: SafetyPoint, courseDegrees: Double, meters: Double, route: RoutePath?, ways: List<RoadWay> = emptyList(),
    ): Pair<SafetyPoint, Double> {
        if (route != null) {
            val p = route.project(from)
            if (p.offsetMeters <= onRouteMeters && PlanarGeo.angleDifference(p.bearingDegrees, courseDegrees) <= routeTurnDegrees) {
                pointAlong(route, p.alongMeters + meters)?.let { return it }
            }
        }
        alongRoads(from, courseDegrees, meters, ways)?.let { return it }
        return straight(from, courseDegrees, meters) to courseDegrees
    }

    /** The point of the route at [along] metres from its start with the bearing there; null past its end. */
    fun pointAlong(route: RoutePath, along: Double): Pair<SafetyPoint, Double>? {
        if (along < 0 || along > route.lengthMeters) return null
        val pts = route.coordinates
        for (i in 0 until pts.size - 1) {
            val a0 = route.cumulativeMeters(i)
            val a1 = route.cumulativeMeters(i + 1)
            if (along > a1 || a1 <= a0) continue
            val t = (along - a0) / (a1 - a0)
            val a = pts[i]; val b = pts[i + 1]
            val c = cos((a.latitude + b.latitude) / 2 * Math.PI / 180)
            val bearing = PlanarGeo.bearing((b.longitude - a.longitude) * c, b.latitude - a.latitude)
            return SafetyPoint(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t) to bearing
        }
        return null
    }

    fun straight(from: SafetyPoint, courseDegrees: Double, meters: Double): SafetyPoint {
        val r = courseDegrees * Math.PI / 180
        val dLat = meters * cos(r) / PlanarGeo.metersPerDegree
        val dLon = meters * sin(r) / (PlanarGeo.metersPerDegree * cos(from.latitude * Math.PI / 180))
        return SafetyPoint(from.latitude + dLat, from.longitude + dLon)
    }
}
