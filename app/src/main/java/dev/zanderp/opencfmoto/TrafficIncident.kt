// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale

/**
 * One traffic incident (road closure, works, accident...). Minimal pure model of the iOS TrafficIncident,
 * needed by TrafficIncidentLogic and DashSafetyHUD. The HERE client and its parsing are not ported.
 */
data class TrafficIncident(
    val id: String,
    val type: String,          // "roadClosure", "construction", "accident", ...
    val roadClosed: Boolean,
    val criticality: String,   // "critical", "major", "minor"
    val summary: String,       // short localized text, e.g. "Cerrado"
    val points: List<SafetyPoint>,
) {
    /** What the dash icon shows. */
    enum class Category { CLOSURE, ACCIDENT, ROADWORKS, CONGESTION, HAZARD }

    val category: Category
        get() {
            if (roadClosed || type == "roadClosure") return Category.CLOSURE
            return when (type) {
                "accident" -> Category.ACCIDENT
                "construction", "laneRestriction", "plannedEvent" -> Category.ROADWORKS
                "congestion" -> Category.CONGESTION
                else -> Category.HAZARD
            }
        }

    /** A stable identity: the provider's id, or (when it is missing or empty) the type and where the geometry starts. */
    val key: String
        get() {
            if (id.isNotEmpty()) return id
            val first = points.firstOrNull() ?: return "$type@none"
            return String.format(Locale.ROOT, "%s@%.5f,%.5f", type, first.latitude, first.longitude)
        }
}
