// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Where the rider stands inside an average-speed ("tramo") section. */
data class SectionProgress(
    val sectionID: Long,
    val limitKmh: Double?,
    /** Average speed since the section start; null in the first seconds (too noisy to show). */
    val averageKmh: Double?,
    val distanceMeters: Double,
    val elapsedSeconds: Double,
) {
    /** The average is above the section's limit: what the camera at the end would fine. */
    val overLimit: Boolean
        get() {
            val avg = averageKmh ?: return false
            val limit = limitKmh ?: return false
            return avg > limit
        }
}

/**
 * Follows the rider through an average-speed section: starts when passing the start gate in the section's
 * direction, adds up the distance between fixes, and stops at the end gate or when the rider leaves the corridor.
 * Times are seconds (see [SafetyClock]).
 */
class SpeedSectionTracker {
    private class Active(
        val section: SpeedSection,
        val startedAt: Double,
        var distance: Double,
        var last: SafetyPoint,
        var lastAt: Double,
        /** The closest the rider has been to the section's end (m). */
        var nearestEnd: Double = Double.MAX_VALUE,
        /** Metres ridden in a row away from the section's line, with real fixes. */
        var offLine: Double = 0.0,
        /** The farthest along the line the rider has been, with real fixes (m). */
        var farthestAlong: Double = 0.0,
        var lastEstimated: Boolean = false,
    ) {
        val line: RoutePath? = RoutePath.of(section.path)
    }

    private var active: Active? = null

    val isActive: Boolean get() = active != null

    /** The line of the section the rider is in, when the catalogue has it: the road to follow without GPS. */
    val activePath: List<SafetyPoint> get() = active?.section?.path.orEmpty()

    /** Why the last section ended, for the report (null: it was reset, not ended by the ride). */
    var lastEndReason: String? = null
        private set

    fun reset() {
        lastEndReason = null
        active = null
    }

    /** Call on every GPS fix. Returns the progress while inside a section, null outside. */
    fun update(
        position: SafetyPoint,
        headingDegrees: Double?,
        speedKmh: Double?,
        sections: List<SpeedSection>,
        now: Double,
        /** With a route in use and the rider on it: whether the route still goes by a point. Null without one. */
        routeReaches: ((SafetyPoint) -> Boolean)? = null,
        /** The position is worked out without GPS (OBD speed along the road): it proves nothing about leaving. */
        estimated: Boolean = false,
    ): SectionProgress? {
        val current = active
        if (current != null) {
            // The section went away with a new area, or took too long: forget it.
            if (sections.none { it.id == current.section.id } ||
                now - current.startedAt > maxDurationSeconds ||
                now - current.lastAt > maxPauseSeconds
            ) {
                lastEndReason = "section gone, over an hour, or 10 min without a fix"
                active = null
                return null
            }
            val step = PlanarGeo.distance(current.last, position)
            val gap = now - current.lastAt
            // A long jump after a gap is the road ridden without fixes (a tunnel): count it in a straight line
            // rather than lose it, which made the average far too low after one.
            val plausible = step < maxStepMeters || (gap > 0 && step / gap <= maxGapSpeedMs)
            if (plausible && (speedKmh ?: 0.0) >= 1) current.distance += step
            current.last = position
            current.lastAt = now
            val straight = PlanarGeo.distance(current.section.start, current.section.end)
            val toEnd = PlanarGeo.distance(position, current.section.end)
            if (toEnd <= gateMeters && current.distance > straight * 0.3) {
                lastEndReason = "end reached"
                active = null      // reached the end: the camera there has measured it
                return null
            }
            // With the section's own line there is no guessing where the watched road goes: the rules below it (the
            // straight axis, riding away, the route, the corridor) give way to the line itself.
            val line = current.line
            if (line != null) {
                val hit = line.project(position)
                val wasEstimated = current.lastEstimated
                current.lastEstimated = estimated
                // Past the end: the nearest point of the line is its very end, and the rider is still by it.
                if (current.distance > straight * 0.3 && hit.alongMeters >= line.lengthMeters - 1.0 && toEnd <= passedAsideMeters) {
                    lastEndReason = "past the end of its line"
                    active = null
                    return null
                }
                // Off the watched road. Only real fixes say so: an estimate neither adds to the count nor clears it.
                if (hit.offsetMeters > offLineMeters) {
                    if (!estimated && !wasEstimated && plausible && (speedKmh ?: 0.0) >= 1) current.offLine += step
                    if (current.offLine > offLineRiddenMeters) {
                        lastEndReason = "off its line"
                        active = null
                        return null
                    }
                } else if (!estimated) current.offLine = 0.0
                // Turned round on the watched road itself: still on the line, going back along it.
                if (!estimated) {
                    current.farthestAlong = maxOf(current.farthestAlong, hit.alongMeters)
                    if (hit.alongMeters < current.farthestAlong - turnedBackMeters) {
                        lastEndReason = "turned back"
                        active = null
                        return null
                    }
                }
                if (current.distance > straight * 2 + maxExtraMeters) {
                    lastEndReason = "longer than the section"
                    active = null
                    return null
                }
                return progress(current, now)
            }
            // Past the end without touching its 60 m gate (a fix off to one side coming out of a tunnel), or off
            // by a side exit before it: the average went on for half an hour after the section (rc7 rides, 10 Dec).
            if (current.distance > straight * 0.3 && passedEnd(current.section, position, straight)) {
                lastEndReason = "past the end"
                active = null
                return null
            }
            // The route in use turns off before the end camera and the rider is off the section's line: out by
            // that exit. Without this the average went on to the destination, 600 m to one side and never 400 m
            // farther from the end than the closest point (rc8 ride, 11 Dec 2026: the exit to the stadium).
            if (routeReaches != null && !routeReaches(current.section.end) &&
                asideOf(current.section, position, straight) > leftByRouteMeters
            ) {
                lastEndReason = "the route leaves it"
                active = null
                return null
            }
            current.nearestEnd = minOf(current.nearestEnd, toEnd)
            if (toEnd > current.nearestEnd + leavingMeters) {
                lastEndReason = "riding away from the end"
                active = null      // riding away from the end: left by another road
                return null
            }
            // Whatever the rules above miss, a section does not go on for ever: nobody rides twice its length and
            // two kilometres more inside it.
            if (current.distance > straight * 2 + maxExtraMeters) {
                lastEndReason = "longer than the section"
                active = null
                return null
            }
            val corridor = PlanarGeo.nearest(listOf(current.section.start, current.section.end), position)?.distance
                ?: 0.0
            if (corridor > corridorMeters) {
                lastEndReason = "out of its corridor"
                active = null
                return null
            }
            active = current
            return progress(current, now)
        }
        if (headingDegrees == null || (speedKmh ?: 0.0) < minStartSpeedKmh) return null
        for (section in sections) {
            if (PlanarGeo.distance(position, section.start) > gateMeters) continue
            val bearing = SpeedCameraLogic.bearingDegrees(section.start, section.end)
            if (PlanarGeo.angleDifference(bearing, headingDegrees) > directionToleranceDegrees) continue
            val started = Active(section, now, 0.0, position, now)
            active = started
            return progress(started, now)
        }
        return null
    }

    /** Metres to one side of the straight line from the section's start to its end. */
    private fun asideOf(section: SpeedSection, position: SafetyPoint, straight: Double): Double {
        if (straight <= 0) return 0.0
        val axis = SpeedCameraLogic.bearingDegrees(section.start, section.end)
        val fromStart = PlanarGeo.distance(section.start, position)
        val angle = Math.toRadians(PlanarGeo.angleDifference(axis, SpeedCameraLogic.bearingDegrees(section.start, position)))
        return Math.abs(fromStart * Math.sin(angle))
    }

    /** Beyond the line across the road at the section's end, and still near that road. */
    private fun passedEnd(section: SpeedSection, position: SafetyPoint, straight: Double): Boolean {
        if (straight <= 0) return false
        val axis = SpeedCameraLogic.bearingDegrees(section.start, section.end)
        val fromStart = PlanarGeo.distance(section.start, position)
        val angle = Math.toRadians(PlanarGeo.angleDifference(axis, SpeedCameraLogic.bearingDegrees(section.start, position)))
        val along = fromStart * Math.cos(angle)
        val aside = Math.abs(fromStart * Math.sin(angle))
        return along >= straight && aside <= passedAsideMeters
    }

    private fun progress(a: Active, now: Double): SectionProgress {
        val elapsed = now - a.startedAt
        val average = if (elapsed >= minElapsedSeconds) a.distance / elapsed * 3.6 else null
        return SectionProgress(a.section.id, a.section.limitKmh, average, a.distance, elapsed)
    }

    companion object {
        /** Passing within this of the start / end point counts as passing the camera (m). */
        const val gateMeters = 60.0
        /** The section only starts when going faster than this (km/h): someone parked near the camera is not in it. */
        const val minStartSpeedKmh = 15.0
        /** Direction of the section and of the rider may differ by this much (degrees). */
        const val directionToleranceDegrees = 60.0
        /** The rider is out of the section when this far (m) from the straight line between its ends. */
        const val corridorMeters = 1_500.0
        const val maxDurationSeconds = 3_600.0
        /** After this long without a position (a long stop with the dash link down) the section is forgotten. */
        const val maxPauseSeconds = 600.0
        /** Riding this much farther from the end than the closest the rider got to it: out by another road (m). */
        const val leavingMeters = 400.0
        /** Past the end's line counts within this distance to either side of the section's axis (m). */
        const val passedAsideMeters = 400.0
        /** With a route that does not go by the end camera: this far to one side of the section's line, the rider is out (m). */
        const val leftByRouteMeters = 150.0
        /** With the section's line: farther than this from it is off it (m)... */
        const val offLineMeters = 100.0
        /** ...and off it for this many metres ridden with real fixes, the rider is out (m). */
        const val offLineRiddenMeters = 150.0
        /** With the section's line: this far back along it from the farthest point reached, the rider turned round (m). */
        const val turnedBackMeters = 300.0
        /** Ridden beyond twice the section's straight length plus this, the section is over (m). */
        const val maxExtraMeters = 2_000.0
        /** A route goes by a point when it passes this close to it, ahead of the rider (m). */
        const val routeReachMeters = 150.0
        /** An average camera this close to the section's end is the one that closes it (m). */
        const val endCameraMeters = 150.0
        /** Averages are only shown after this many seconds. */
        const val minElapsedSeconds = 8.0
        /** A jump between two fixes counts when it is shorter than this (m)... */
        const val maxStepMeters = 300.0
        /** ...or, after a gap (tunnel without GPS nor OBD estimate), when it needs no more than this speed (m/s). */
        const val maxGapSpeedMs = 70.0

        /**
         * The cameras to warn about: inside a section, the average cameras on the way are part of it (not new
         * sections), so only the one at its end is left, with every other kind of camera.
         */
        fun warnable(
            cameras: List<SpeedCamera>, inside: Long?, sections: List<SpeedSection>, finished: SpeedSection? = null,
        ): List<SpeedCamera> {
            val section = inside?.let { id -> sections.firstOrNull { it.id == id } }
                ?: return outside(cameras, sections, finished)
            return cameras.filter {
                it.kind != SpeedCamera.Kind.AVERAGE ||
                    PlanarGeo.distance(it.coordinate, section.end) <= endCameraMeters
            }
        }

        /** Two sections with their ends this close are entries of the same camera (m). */
        const val sameEndMeters = 30.0

        /**
         * Outside a section every camera is warned about, except, for a while after coming out of one, the cameras
         * of that same section: the one at its end and those at its other entries. One section mapped with three
         * entries was announced as radar after radar once it was over (Ronda del Mig, 9 Dec 2026).
         */
        private fun outside(cameras: List<SpeedCamera>, sections: List<SpeedSection>, finished: SpeedSection?): List<SpeedCamera> {
            if (finished == null) return cameras
            val same = sections.filter { PlanarGeo.distance(it.end, finished.end) <= sameEndMeters } + finished
            return cameras.filter { cam ->
                cam.kind != SpeedCamera.Kind.AVERAGE || same.none {
                    PlanarGeo.distance(cam.coordinate, it.start) <= endCameraMeters ||
                        PlanarGeo.distance(cam.coordinate, it.end) <= endCameraMeters
                }
            }
        }
    }
}
