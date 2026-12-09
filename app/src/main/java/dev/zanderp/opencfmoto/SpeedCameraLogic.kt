// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The camera the rider is about to pass and how far it is (m). */
data class NextCamera(val camera: SpeedCamera, val distanceMeters: Double)

/** Pure logic for speed-camera alerts: which camera is next, how far, and when to speak. */
object SpeedCameraLogic {
    /** Warn at least this far ahead (metres): the announce distance at walking pace. */
    const val announceMeters: Double = 300.0
    /** ...and never earlier than this (the dash would warn about a camera the rider cannot even see). */
    const val maxAnnounceMeters: Double = 800.0
    /** The warning should come this many seconds before the camera, so there is time to brake. */
    const val announceSeconds: Double = 11.0
    /** "Very close" threshold (metres). */
    const val nearMeters: Double = 100.0
    /** The GPS heading is only trusted above this speed (km/h): it starts at 0 and wanders when crawling. */
    const val minHeadingSpeedKmh: Double = 10.0
    /** With a route, only cameras this close to the route line count (metres). */
    const val routeCorridorMeters: Double = 30.0
    /** The rider must be on the route (within this many metres) for the route to decide. */
    const val onRouteMeters: Double = 60.0
    /** A camera that enforces one direction ignores a rider whose heading is further than this from it. */
    const val directionToleranceDegrees: Double = 60.0

    fun distanceMeters(a: SafetyPoint, b: SafetyPoint): Double = PlanarGeo.distance(a, b)

    /** How far ahead to announce at this speed: ~11 s of travel, between 300 and 800 m. */
    fun announceDistance(speedKmh: Double?): Double {
        if (speedKmh == null || speedKmh <= 0) return announceMeters
        return min(maxAnnounceMeters, max(announceMeters, speedKmh / 3.6 * announceSeconds))
    }

    /** True when the camera is roughly ahead (its bearing from me is within `tolerance` of my heading). */
    fun isAhead(camera: SpeedCamera, here: SafetyPoint, headingDegrees: Double, tolerance: Double = 45.0): Boolean {
        if (distanceMeters(here, camera.coordinate) < 5) return true
        val bearing = bearingDegrees(here, camera.coordinate)
        return PlanarGeo.angleDifference(bearing, headingDegrees) <= tolerance
    }

    /**
     * The closest camera the rider is about to pass, or null. With a route, only cameras within 30 m of the
     * route line and ahead along it (a camera on a crossing road or the opposite carriageway never matches);
     * without one, a 45 degree cone around the heading, and only above 10 km/h.
     * Cameras that enforce one direction are ignored when the rider travels the other way.
     */
    fun nextAhead(
        cameras: List<SpeedCamera>,
        here: SafetyPoint,
        headingDegrees: Double,
        speedKmh: Double? = null,
        route: RoutePath? = null,
        withinMeters: Double? = null,
    ): NextCamera? {
        val range = withinMeters ?: announceDistance(speedKmh)
        // The road is never shorter than the straight line, so this cheap test drops almost every camera.
        val near = ArrayList<NextCamera>()
        for (cam in cameras) {
            val d = distanceMeters(here, cam.coordinate)
            if (d <= range) near.add(NextCamera(cam, d))
        }
        if (near.isEmpty()) return null

        if (route != null) {
            val me = route.project(here)
            if (me.offsetMeters <= onRouteMeters) {
                var best: NextCamera? = null
                for (n in near) {
                    val cam = n.camera
                    val p = route.project(cam.coordinate)
                    if (p.offsetMeters > routeCorridorMeters) continue
                    val ahead = p.alongMeters - me.alongMeters
                    if (ahead < -5 || ahead > range) continue
                    if (!cam.enforces(p.bearingDegrees, directionToleranceDegrees)) continue
                    if (best == null || ahead < best.distanceMeters) best = NextCamera(cam, max(0.0, ahead))
                }
                return best
            }
            // Off the route (a detour before the recalculation): fall back to the heading below.
        }

        if (speedKmh != null && speedKmh < minHeadingSpeedKmh) return null
        return near
            .filter {
                isAhead(it.camera, here, headingDegrees) &&
                    it.camera.enforces(headingDegrees, directionToleranceDegrees)
            }
            .minByOrNull { it.distanceMeters }
    }

    /**
     * Whether to speak now, given the last distance it warned at (so it does not repeat every frame):
     * first time inside the range, or when a new `step` metres closer is crossed.
     */
    fun shouldAnnounce(
        distanceMeters: Double,
        lastAnnouncedDistance: Double?,
        step: Double = 100.0,
        range: Double = announceMeters,
    ): Boolean {
        if (distanceMeters > range) return false
        if (lastAnnouncedDistance == null) return true
        return distanceMeters <= lastAnnouncedDistance - step
    }

    /** Compass bearing from `a` to `b` in degrees (0 = north, clockwise). */
    fun bearingDegrees(a: SafetyPoint, b: SafetyPoint): Double {
        val lat1 = a.latitude * Math.PI / 180
        val lat2 = b.latitude * Math.PI / 180
        val dLon = (b.longitude - a.longitude) * Math.PI / 180
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        var deg = atan2(y, x) * 180 / Math.PI
        if (deg < 0) deg += 360
        return deg
    }

    // Camera direction (OSM tags)

    /** What an OSM direction tag says. */
    sealed class ParsedDirection {
        /** Compass degrees of the traffic that is enforced. */
        data class Bearings(val degrees: List<Double>) : ParsedDirection()
        /** +1 forward / -1 backward along the way. */
        data class Relative(val sign: Int) : ParsedDirection()
        /** None, "both", garbage: every direction. */
        object Unknown : ParsedDirection()
    }

    private val compass: Map<String, Double> = mapOf(
        "n" to 0.0, "nne" to 22.5, "ne" to 45.0, "ene" to 67.5, "e" to 90.0, "ese" to 112.5, "se" to 135.0,
        "sse" to 157.5, "s" to 180.0, "ssw" to 202.5, "sw" to 225.0, "wsw" to 247.5, "w" to 270.0,
        "wnw" to 292.5, "nw" to 315.0, "nnw" to 337.5,
        "north" to 0.0, "east" to 90.0, "south" to 180.0, "west" to 270.0,
    )

    // Swift Double(String) only takes plain decimals; Kotlin would also take "90f", "0x1p3" and so on.
    private val plainNumber = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$")

    /** "90", "NE", "forward", "backward", "90;270", "both". */
    fun parseDirection(text: String?): ParsedDirection {
        val raw = text?.trim()?.lowercase(Locale.ROOT)
        if (raw.isNullOrEmpty()) return ParsedDirection.Unknown
        val bearings = ArrayList<Double>()
        val relative = LinkedHashSet<Int>()
        for (piece in raw.split(';').filter { it.isNotEmpty() }) {
            val token = piece.trim()
            val degrees = compass[token]
            val number = if (plainNumber.matches(token)) token.toDoubleOrNull() else null
            if (token == "forward") relative.add(1)
            else if (token == "backward") relative.add(-1)
            else if (degrees != null) bearings.add(degrees)
            else if (number != null && number >= 0 && number <= 360) bearings.add(number % 360)
            else return ParsedDirection.Unknown   // "both", "all", anything we do not understand: do not guess
        }
        if (bearings.isNotEmpty() && relative.isEmpty()) return ParsedDirection.Bearings(bearings)
        if (bearings.isEmpty() && relative.size == 1) return ParsedDirection.Relative(relative.first())
        return ParsedDirection.Unknown
    }

    /**
     * Turns "forward" / "backward" into degrees using the road the camera is on (nearest segment within 5 m of
     * the camera). A camera whose road is not known keeps no direction: it warns both ways rather than none.
     */
    fun resolveRelativeDirections(cameras: List<SpeedCamera>, ways: List<RoadWay>): List<SpeedCamera> =
        cameras.map { cam ->
            val sign = cam.wayRelativeDirection ?: return@map cam
            val plane = LocalPlane(cam.coordinate)
            var bestDistance = Double.NaN
            var bestBearing = 0.0
            var found = false
            for (way in ways) {
                if (cam.latitude < way.minLat - 0.0001 || cam.latitude > way.maxLat + 0.0001 ||
                    cam.longitude < way.minLon - 0.0002 || cam.longitude > way.maxLon + 0.0002
                ) continue
                for (i in 0 until way.coordinates.size - 1) {
                    val a = plane.xy(way.coordinates[i])
                    val b = plane.xy(way.coordinates[i + 1])
                    val d = PlanarGeo.pointToSegment(0.0, 0.0, a.x, a.y, b.x, b.y).distance
                    if (d <= 5 && (!found || d < bestDistance)) {
                        found = true
                        bestDistance = d
                        bestBearing = PlanarGeo.bearing(b.x - a.x, b.y - a.y)
                    }
                }
            }
            if (!found) return@map cam.withBearing(null)
            cam.withBearing(if (sign > 0) bestBearing else (bestBearing + 180) % 360)
        }
}

/** The nearest critical incident ahead and the distance to it (m). */
data class NextIncident(val incident: TrafficIncident, val distance: Double)

/** Critical traffic incidents (closures) as the rider approaches them. */
object TrafficIncidentLogic {
    const val minRangeMeters: Double = 600.0
    const val maxRangeMeters: Double = 1_500.0
    const val rangeSeconds: Double = 14.0
    /** With a route, the incident must be this close to it (m). */
    const val routeCorridorMeters: Double = 40.0

    fun range(speedKmh: Double?): Double {
        if (speedKmh == null || speedKmh <= 0) return minRangeMeters
        return min(maxRangeMeters, max(minRangeMeters, speedKmh / 3.6 * rangeSeconds))
    }

    fun isCritical(incident: TrafficIncident): Boolean = incident.roadClosed || incident.criticality == "critical"

    /**
     * The nearest critical incident the rider is heading into, with the distance to it. On a route: its
     * geometry on/near the route line, ahead along it. Off route: the nearest point of its geometry inside a
     * 45 degree cone of the heading, above 10 km/h. Duplicates (same key) count once.
     */
    fun nextAhead(
        incidents: List<TrafficIncident>,
        here: SafetyPoint,
        headingDegrees: Double,
        speedKmh: Double?,
        route: RoutePath?,
    ): NextIncident? {
        val reach = range(speedKmh)
        val seen = HashSet<String>()
        var best: NextIncident? = null
        val routeMe = route?.project(here)
        val useRoute = (routeMe?.offsetMeters ?: Double.POSITIVE_INFINITY) <= SpeedCameraLogic.onRouteMeters
        for (incident in incidents) {
            if (!isCritical(incident)) continue
            if (incident.points.isEmpty() || !seen.add(incident.key)) continue
            val nearest = PlanarGeo.nearest(incident.points, here) ?: continue
            if (nearest.distance > reach) continue
            if (useRoute && route != null && routeMe != null) {
                var ahead = Double.POSITIVE_INFINITY
                for (point in incident.points) {
                    val p = route.project(point)
                    if (p.offsetMeters > routeCorridorMeters) continue
                    val along = p.alongMeters - routeMe.alongMeters
                    if (along >= -5 && along <= reach) ahead = min(ahead, max(0.0, along))
                }
                if (ahead.isFinite() && (best == null || ahead < best.distance)) best = NextIncident(incident, ahead)
            } else {
                if (speedKmh != null && speedKmh < SpeedCameraLogic.minHeadingSpeedKmh) continue
                val bearing = SpeedCameraLogic.bearingDegrees(here, nearest.point)
                if (!(nearest.distance < 5 || PlanarGeo.angleDifference(bearing, headingDegrees) <= 45)) continue
                if (best == null || nearest.distance < best.distance) best = NextIncident(incident, nearest.distance)
            }
        }
        return best
    }
}
