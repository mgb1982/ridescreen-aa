// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.min

/** A camera warning to speak: the first announcement of an approach, or the one reminder close to it. */
data class SpeedCameraWarning(
    val camera: SpeedCamera,
    val distance: Double,
    val phase: Phase,
    /** The rider is above the camera's limit (plus the tolerance) right now. */
    val overLimit: Boolean,
) {
    enum class Phase {
        /** First time the camera is inside the announce distance. */
        ANNOUNCE,
        /** Close to it and still over its limit. */
        CLOSER,
    }
}

/**
 * Decides when to speak a speed-camera warning: the next camera inside the (speed-dependent) range, once
 * per approach, plus one reminder close to it only when the rider is still over its limit.
 * Times are seconds (see [SafetyClock]).
 */
class SpeedCameraAlertLogic {
    private var lastCameraID: String? = null
    private var lastDistance: Double? = null
    private var lastSeen = Double.NEGATIVE_INFINITY
    private var closerGiven = false
    /** When each camera was last announced: a GPS gap or a stop must not announce it again. */
    private val announcedAt = HashMap<String, Double>()

    /** The camera to warn about now, or null. */
    fun nextWarning(
        here: SafetyPoint,
        headingDegrees: Double,
        speedKmh: Double? = null,
        route: RoutePath? = null,
        cameras: List<SpeedCamera>,
        now: Double = SafetyClock.nowSeconds(),
        tolerance: SpeedLimitTolerance.Value = SpeedLimitTolerance.default,
    ): SpeedCameraWarning? {
        // A camera the rider has since got well away from is a new approach if he comes back to it.
        if (announcedAt.isNotEmpty()) {
            for (camera in cameras) {
                if (camera.id in announcedAt &&
                    PlanarGeo.distance(here, SafetyPoint(camera.latitude, camera.longitude)) > leftBehindMeters
                ) announcedAt.remove(camera.id)
            }
        }
        val next = SpeedCameraLogic.nextAhead(cameras, here, headingDegrees, speedKmh, route)
        if (next == null) {
            if (now - lastSeen > forgetAfterSeconds) reset()
            return null
        }
        lastSeen = now
        var over = false
        val limit = next.camera.speedLimitKmh
        if (limit != null && speedKmh != null) {
            over = SpeedLimitTolerance.isOver(speedKmh, limit, tolerance.percent, tolerance.minimumKmh)
        }
        if (lastCameraID != next.camera.id) {
            lastCameraID = next.camera.id
            lastDistance = next.distanceMeters
            val before = announcedAt[next.camera.id]
            if (before != null && now - before < repeatAfterSeconds) return null   // the same approach, seen again
            closerGiven = false
            announcedAt.entries.removeAll { now - it.value >= repeatAfterSeconds }
            announcedAt[next.camera.id] = now
            return SpeedCameraWarning(next.camera, next.distanceMeters, SpeedCameraWarning.Phase.ANNOUNCE, over)
        }
        if (!closerGiven && over && next.distanceMeters <= closerMeters &&
            (lastDistance ?: 0.0) >= next.distanceMeters + closerGapMeters
        ) {
            closerGiven = true
            lastDistance = next.distanceMeters
            return SpeedCameraWarning(next.camera, next.distanceMeters, SpeedCameraWarning.Phase.CLOSER, true)
        }
        lastDistance = min(lastDistance ?: next.distanceMeters, next.distanceMeters)
        return null
    }

    fun reset() {
        lastCameraID = null
        lastDistance = null
        closerGiven = false
    }

    companion object {
        /** Forget the camera after this long without it being ahead (a one-frame heading wobble must not repeat). */
        const val forgetAfterSeconds: Double = 15.0
        /** The same camera is not announced again inside this long (ride of 13 Dec 2026: twice in 21 s). */
        const val repeatAfterSeconds: Double = 180.0
        /** ...unless the rider has been this far from it in between (m): he left and came back. */
        const val leftBehindMeters: Double = 1_000.0
        /** The reminder comes inside this distance (m)... */
        const val closerMeters: Double = 120.0
        /** ...and only if the announcement was at least this much farther away. */
        const val closerGapMeters: Double = 80.0
    }
}

/**
 * Fires once when the speed crosses the road limit (plus the tolerance), then re-arms once the rider is
 * back at or under the limit. It needs the excess to last a couple of seconds and waits between beeps, so
 * a GPS blip or a short overtake does not nag.
 */
class SpeedLimitAlertLogic {
    private var armed = true
    private var overSince: Double? = null
    private var lastFired = Double.NEGATIVE_INFINITY
    private var lastLimit: Double? = null

    fun exceeded(
        speedKmh: Double,
        limitKmh: Double?,
        tolerancePercent: Double = SpeedLimitTolerance.defaultPercent,
        toleranceMinimumKmh: Double = SpeedLimitTolerance.defaultMinimumKmh,
        now: Double = SafetyClock.nowSeconds(),
    ): Boolean {
        if (limitKmh == null || limitKmh <= 0) {
            armed = true
            overSince = null
            lastLimit = null
            return false
        }
        // A new limit (another road) is a new chance to warn.
        if (lastLimit != limitKmh) {
            lastLimit = limitKmh
            armed = true
        }
        if (SpeedLimitTolerance.isOver(speedKmh, limitKmh, tolerancePercent, toleranceMinimumKmh)) {
            if (overSince == null) overSince = now
            val since = overSince
            if (armed && since != null && now - since >= sustainSeconds && now - lastFired >= cooldownSeconds) {
                armed = false
                lastFired = now
                return true
            }
        } else {
            overSince = null
            if (speedKmh <= limitKmh) armed = true   // back under the limit: ready for the next crossing
        }
        return false
    }

    companion object {
        const val sustainSeconds: Double = 2.0
        const val cooldownSeconds: Double = 45.0
    }
}

/** Announces a critical traffic incident (road closure) ahead, once per incident. */
class TrafficIncidentAlertLogic {
    /** Incident key -> when it was announced. An incident is announced again only after this long. */
    private var announced = HashMap<String, Double>()

    fun nextWarning(
        here: SafetyPoint,
        headingDegrees: Double,
        speedKmh: Double? = null,
        route: RoutePath? = null,
        incidents: List<TrafficIncident>,
        now: Double = SafetyClock.nowSeconds(),
    ): Pair<TrafficIncident, Double>? {
        announced = HashMap(announced.filter { now - it.value < repeatAfterSeconds })
        val found = TrafficIncidentLogic.nextAhead(incidents, here, headingDegrees, speedKmh, route) ?: return null
        if (announced[found.incident.key] != null) return null
        announced[found.incident.key] = now
        return Pair(found.incident, found.distance)
    }

    companion object {
        const val repeatAfterSeconds: Double = 600.0
    }
}
