// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.max
import kotlin.math.min

/**
 * Names of downloaded areas are the key of the registry, of the MapLibre regions and of the road graph: two
 * different areas with the same name would overwrite each other. The same area again is an update (same name).
 */
internal object OfflineAreaNames {
    /** Sides of a box: north, south, east, west. */
    data class Box(val north: Double, val south: Double, val east: Double, val west: Double)

    /** Same area = the boxes overlap on at least 80 % of the larger one. */
    fun sameArea(a: Box, b: Box): Boolean {
        val h = min(a.north, b.north) - max(a.south, b.south)
        val w = min(a.east, b.east) - max(a.west, b.west)
        if (h <= 0.0 || w <= 0.0) return false
        val inter = h * w
        val areaA = (a.north - a.south) * (a.east - a.west)
        val areaB = (b.north - b.south) * (b.east - b.west)
        val larger = max(areaA, areaB)
        return larger > 0.0 && inter / larger >= 0.8
    }

    /**
     * [wanted] when it is free or already used by the same area (update); otherwise "wanted (2)", "(3)"…
     * [existing] are the registered areas (name, box).
     */
    fun unique(wanted: String, box: Box, existing: List<Pair<String, Box>>): String {
        fun free(n: String): Boolean = existing.none { it.first == n && !sameArea(it.second, box) }
        if (free(wanted)) return wanted
        var i = 2
        while (i < 1000) {
            val n = "$wanted ($i)"
            if (free(n)) return n
            i++
        }
        return wanted
    }
}
