// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * The part of the iOS DashMapState the warning cards need (no map image, no MapKit points). Build it from
 * whatever holds the cameras, sections, incidents and route on this side.
 */
data class SafetyMapState(
    val cameras: List<SpeedCamera> = emptyList(),
    val incidents: List<TrafficIncident> = emptyList(),
    val routePath: RoutePath? = null,
    val sections: List<SpeedSection> = emptyList(),
    /** The average-speed section the rider is inside (running average so far). */
    val section: SectionProgress? = null,
    /** The section the rider came out of a moment ago: its other entries are the same camera, not new ones. */
    val finished: SpeedSection? = null,
) {
    /** Cameras to warn about now (see [SpeedSectionTracker.warnable]); the map still draws them all. */
    val warnableCameras: List<SpeedCamera>
        get() = SpeedSectionTracker.warnable(cameras, section?.sectionID, sections, finished)
}

/**
 * What the dash shows as warning cards this frame: the camera ahead, the average-speed section the rider is
 * in, and a critical incident ahead. Built with no side effects. Only the model, not the drawing.
 */
data class DashSafetyHUD(
    val camera: CameraCard? = null,
    val section: SectionCard? = null,
    val incident: IncidentCard? = null,
) {
    data class CameraCard(
        val kind: SpeedCamera.Kind,
        val distance: Double,
        /** The announce distance at this speed: the progress bar is distance / range. */
        val range: Double,
        val limitKmh: Int?,
        /** The rider is above the camera's limit (plus the tolerance). */
        val over: Boolean,
    )

    data class SectionCard(val averageKmh: Int?, val limitKmh: Int?, val over: Boolean)

    data class IncidentCard(val category: TrafficIncident.Category, val distance: Double, val range: Double)

    val isEmpty: Boolean get() = camera == null && section == null && incident == null

    /** Cards in the order they are stacked (most urgent first). */
    val cardCount: Int get() = (if (camera != null) 1 else 0) + (if (section != null) 1 else 0) +
        (if (incident != null) 1 else 0)

    companion object {
        /**
         * `rider` null = no position yet: no cards. `tolerance` is [SpeedLimitTolerance.current] of the stored
         * settings (Swift reads UserDefaults here).
         */
        fun make(
            map: SafetyMapState,
            rider: SafetyPoint?,
            heading: Double,
            speedKmh: Double?,
            tolerance: SpeedLimitTolerance.Value = SpeedLimitTolerance.default,
        ): DashSafetyHUD {
            if (rider == null) return DashSafetyHUD()
            fun over(limit: Double?): Boolean {
                if (limit == null || speedKmh == null) return false
                return SpeedLimitTolerance.isOver(
                    roundHalfAway(speedKmh), limit, tolerance.percent, tolerance.minimumKmh,
                )
            }

            var camera: CameraCard? = null
            var section: SectionCard? = null
            var incident: IncidentCard? = null
            val next = SpeedCameraLogic.nextAhead(map.warnableCameras, rider, heading, speedKmh, map.routePath)
            if (next != null) {
                // Inside a section the limit that counts is the section's.
                val limit = next.camera.speedLimitKmh ?: map.section?.limitKmh
                camera = CameraCard(
                    next.camera.kind, next.distanceMeters, SpeedCameraLogic.announceDistance(speedKmh),
                    limit?.let { roundHalfAway(it).toInt() }, over(limit),
                )
            }
            map.section?.let { s ->
                section = SectionCard(
                    s.averageKmh?.let { roundHalfAway(it).toInt() },
                    s.limitKmh?.let { roundHalfAway(it).toInt() },
                    s.overLimit,
                )
            }
            val found = TrafficIncidentLogic.nextAhead(map.incidents, rider, heading, speedKmh, map.routePath)
            if (found != null) {
                incident = IncidentCard(found.incident.category, found.distance, TrafficIncidentLogic.range(speedKmh))
            }
            return DashSafetyHUD(camera, section, incident)
        }
    }
}
