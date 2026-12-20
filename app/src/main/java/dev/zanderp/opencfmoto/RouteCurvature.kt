// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * "Ruta con curvas": a curviness score from the shape of the polyline, and the rule that picks a route with it.
 * Port of the iPhone 1.4 `RouteCurviness` (RouteOptionsLogic.swift). Pure Kotlin, no Android types.
 *
 * Score = sum of absolute heading changes (degrees) per km after resampling the line every [STEP_M] metres, so
 * it does not depend on how densely the router placed its vertices. About 0 on a straight motorway, a few
 * hundred on a mountain road. Like on iOS there is no noise threshold and roundabouts count as turns.
 */
object RouteCurvature {
    const val STEP_M = 50.0
    /** Routes shorter than this have no meaningful score (0). */
    const val MIN_METERS = 500.0
    /** The most extra time a curvier route may take over the quickest one (+30 %). */
    const val MAX_EXTRA_TIME = 0.30

    private const val M_PER_DEG = 111_320.0

    private fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val c = cos(Math.toRadians((aLat + bLat) / 2))
        val dx = (bLon - aLon) * c * M_PER_DEG
        val dy = (bLat - aLat) * M_PER_DEG
        return sqrt(dx * dx + dy * dy)
    }

    /** Points every [step] metres along the line (first included, last added). Returns lat/lon pairs. */
    fun resample(lat: DoubleArray, lon: DoubleArray, step: Double = STEP_M): List<Pair<Double, Double>> {
        val n = minOf(lat.size, lon.size)
        if (n == 0) return emptyList()
        val out = ArrayList<Pair<Double, Double>>()
        out.add(lat[0] to lon[0])
        if (n < 2 || step <= 0) return if (n < 2) out else (0 until n).map { lat[it] to lon[it] }
        var carried = 0.0
        for (i in 1 until n) {
            val length = dist(lat[i - 1], lon[i - 1], lat[i], lon[i])
            if (length <= 0.0) continue
            var at = step - carried
            while (at <= length) {
                val t = at / length
                out.add((lat[i - 1] + (lat[i] - lat[i - 1]) * t) to (lon[i - 1] + (lon[i] - lon[i - 1]) * t))
                at += step
            }
            carried = length - (at - step)
        }
        val last = lat[n - 1] to lon[n - 1]
        if (out.last() != last) out.add(last)
        return out
    }

    fun lengthMeters(lat: DoubleArray, lon: DoubleArray): Double {
        val n = minOf(lat.size, lon.size)
        var total = 0.0
        for (i in 1 until n) total += dist(lat[i - 1], lon[i - 1], lat[i], lon[i])
        return total
    }

    private fun angleDiff(a: Double, b: Double): Double {
        var d = abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }

    /** Degrees of heading change per km; 0 for lines shorter than [MIN_METERS]. */
    fun score(lat: DoubleArray, lon: DoubleArray): Double {
        val length = lengthMeters(lat, lon)
        if (length < MIN_METERS) return 0.0
        val pts = resample(lat, lon)
        if (pts.size < 3) return 0.0
        val headings = DoubleArray(pts.size - 1)
        for (i in 1 until pts.size) {
            val (aLat, aLon) = pts[i - 1]
            val (bLat, bLon) = pts[i]
            val c = cos(Math.toRadians((aLat + bLat) / 2))
            headings[i - 1] = Math.toDegrees(atan2((bLon - aLon) * c, bLat - aLat))
        }
        var turned = 0.0
        for (i in 1 until headings.size) turned += angleDiff(headings[i - 1], headings[i])
        return turned / (length / 1000.0)
    }

    fun score(points: List<GpxPoint>): Double =
        score(DoubleArray(points.size) { points[it].lat }, DoubleArray(points.size) { points[it].lon })

    fun score(route: OsrmRouter.Route): Double = score(route.points)

    /**
     * Index of the curviest route among those taking at most [maxExtraFraction] more than the fastest;
     * null without routes. Scores within 1 % of each other go to the quicker route.
     */
    fun pickIndex(durations: List<Double>, scores: List<Double>, maxExtraFraction: Double = MAX_EXTRA_TIME): Int? {
        if (durations.isEmpty() || durations.size != scores.size) return null
        val fastest = durations.min()
        val limit = fastest * (1 + maxOf(0.0, maxExtraFraction))
        var best: Int? = null
        for (i in durations.indices) {
            if (durations[i] > limit) continue
            val b = best
            if (b == null) { best = i; continue }
            val bigger = scores[i] > scores[b] * 1.01
            val same = abs(scores[i] - scores[b]) <= scores[b] * 0.01
            if (bigger || (same && durations[i] < durations[b])) best = i
        }
        return best
    }

    /** The curviest of [routes] within the time cap, or null when empty. */
    fun pickCurviest(routes: List<OsrmRouter.Route>): OsrmRouter.Route? {
        val i = pickIndex(routes.map { it.durationSec }, routes.map { score(it) }) ?: return null
        return routes[i]
    }
}
