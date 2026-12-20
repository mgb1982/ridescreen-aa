// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale

/**
 * The road route the rider is following to a destination, as the map (phone or dash) last calculated it: its
 * name, length, time and line. The Routes tab reads it to show "X km · Y min" and to look the weather up along
 * it. Written by [GpxDashUi] whenever it draws a road route, cleared when the navigation ends.
 */
object ActiveRoute {
    class Snapshot(
        val name: String,
        val points: List<RouteWeatherLogic.LatLon>,
        val distanceM: Double,
        val durationSec: Double,
        /** Grows with every route, so a screen can tell a recalculated one from the same. */
        val revision: Int,
    )

    @Volatile var current: Snapshot? = null
        private set
    private var counter = 0

    @Synchronized fun set(name: String, route: OsrmRouter.Route) {
        // The straight line shown when no router answered is not a road: no summary, no weather along it.
        if (route.straight || route.points.size < 2) { current = null; return }
        current = Snapshot(name, route.points.map { RouteWeatherLogic.LatLon(it.lat, it.lon) }, route.distanceM, route.durationSec, ++counter)
    }

    @Synchronized fun clear() { current = null }

    /** "12,3 km · 25 min" (miles when [imperial]); the distance with one decimal, the time rounded to minutes. */
    fun summaryText(distanceM: Double, durationSec: Double, imperial: Boolean, locale: Locale = Locale.getDefault()): String {
        val dist = if (imperial) distanceM / 1609.344 else distanceM / 1000.0
        val unit = if (imperial) "mi" else "km"
        val min = if (durationSec.isFinite() && durationSec > 0) Math.round(durationSec / 60.0).toInt() else 0
        return String.format(locale, "%.1f %s · %d min", dist, unit, min)
    }
}
