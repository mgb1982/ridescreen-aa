// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** A speed camera (radar) that can be drawn on the dash and announced by voice. */
data class SpeedCamera(
    val kind: Kind,
    val latitude: Double,
    val longitude: Double,
    /** Speed limit this camera enforces (km/h), when the source provides it. */
    val speedLimitKmh: Double?,
    /** Direction of travel the camera enforces in degrees (0 = north, clockwise); null means both directions. */
    val bearingDegrees: Double? = null,
    /** More enforced directions when the tag lists several ("90;270"). */
    val extraBearings: List<Double> = emptyList(),
    /** OSM `forward` / `backward` (+1 / -1) still to be turned into degrees once the way's geometry is known. */
    val wayRelativeDirection: Int? = null,
    /** OSM node id, to merge a camera that also appears as a member of an enforcement relation. */
    val osmID: Long? = null,
) {
    /** [tag] is the Swift case name, used in [id]. */
    enum class Kind(val tag: String) {
        FIXED("fixed"),          // fijo
        AVERAGE("average"),      // de tramo (velocidad media entre dos puntos)
        MOBILE("mobile"),        // movil (requiere una fuente en vivo)
        RED_LIGHT("redLight"),   // semaforo con camara
    }

    /** Same place with another direction is another camera (two gantries on a dual carriageway). */
    val id: String
        get() = "${kind.tag}-$latitude,$longitude" +
            (bearingDegrees?.let { "@${roundHalfAway(it).toInt()}" } ?: "")

    val coordinate: SafetyPoint get() = SafetyPoint(latitude, longitude)

    /** Every direction the camera enforces; empty = unknown or both. */
    val bearings: List<Double> get() = (bearingDegrees?.let { listOf(it) } ?: emptyList()) + extraBearings

    /** True when a vehicle travelling at `heading` is one the camera enforces (unknown direction counts as yes). */
    fun enforces(heading: Double, tolerance: Double = 60.0): Boolean {
        val list = bearings
        if (list.isEmpty()) return true
        return list.any { PlanarGeo.angleDifference(it, heading) <= tolerance }
    }

    fun withBearing(degrees: Double?): SpeedCamera = copy(bearingDegrees = degrees, wayRelativeDirection = null)
}

/** An average-speed ("tramo") section: the speed is measured between its two ends. */
data class SpeedSection(
    val id: Long,
    val limitKmh: Double?,
    val startLatitude: Double,
    val startLongitude: Double,
    val endLatitude: Double,
    val endLongitude: Double,
    /** The road the section watches, from its start to its end, when the catalogue carries it; empty otherwise. */
    val path: List<SafetyPoint> = emptyList(),
) {
    val start: SafetyPoint get() = SafetyPoint(startLatitude, startLongitude)
    val end: SafetyPoint get() = SafetyPoint(endLatitude, endLongitude)
}
