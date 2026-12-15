// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The arithmetic of the dash map's movement between two GPS fixes. No android.* here, so it runs in JVM tests.
 * Each tick the last fix is carried on along its course at the speed between the last two fixes, and what is
 * drawn moves part of the way to that point.
 */
object Glide {
    data class Fix(val lat: Double, val lon: Double, val bearing: Float, val at: Long)

    const val TICK_MS = 100L
    /** A fix farther than this from what is drawn is a jump: it is placed at once. */
    const val JUMP_M = 150.0
    /** No fix for this long: stop moving the map on its own. */
    const val STALE_MS = 3_000L
    /** The last fix is carried on for this long at most. */
    const val AHEAD_MS = 1_500L
    /** Share of the way to the carried-on point covered in one tick, for the position and for the course. */
    const val POSITION_SHARE = 0.35
    const val COURSE_SHARE = 0.30
    /** Above this the speed between two fixes is a GPS jump, not a speed (250 km/h). */
    const val MAX_SPEED_MS = 70.0

    private const val M_PER_DEG = 111_320.0

    fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = (lat2 - lat1) * M_PER_DEG
        val dx = (lon2 - lon1) * M_PER_DEG * cos(Math.toRadians((lat1 + lat2) / 2))
        return sqrt(dx * dx + dy * dy)
    }

    /** Metres a second between two fixes; 0 when they are too close in time, too far apart, or absurd. */
    fun speed(from: Fix, to: Fix): Double {
        val ms = to.at - from.at
        if (ms < 200 || ms > 3_000) return 0.0
        val v = meters(from.lat, from.lon, to.lat, to.lon) / (ms / 1000.0)
        return if (v > MAX_SPEED_MS) 0.0 else v
    }

    /** Where the rider should be by [now]: the fix carried on along its course. */
    fun carried(fix: Fix, speedMs: Double, now: Long): Pair<Double, Double> {
        val seconds = (now - fix.at).coerceIn(0, AHEAD_MS) / 1000.0
        val m = speedMs * seconds
        val b = Math.toRadians(fix.bearing.toDouble())
        val lat = fix.lat + m * cos(b) / M_PER_DEG
        val lon = fix.lon + m * sin(b) / (M_PER_DEG * cos(Math.toRadians(fix.lat)))
        return Pair(lat, lon)
    }

    /**
     * How far down the picture the rider goes on the dash, in pixels: below the middle, so more road is seen ahead than
     * behind; or just above what covers the bottom of the map ([cover] pixels, the bar of a route), which otherwise
     * hid the rider himself (seen on 15 Dec 2026).
     */
    fun riderY(height: Int, cover: Int): Float =
        minOf(height * 0.65f, (height - cover) - height * 0.12f).coerceAtLeast(height * 0.35f)

    /** The shorter way round from one course to another, in degrees (-180..180). */
    fun turn(from: Float, to: Float): Float = ((to - from + 540f) % 360f) - 180f

    /** What to draw this tick, given what is drawn now. */
    fun step(shown: Fix, target: Fix, speedMs: Double, now: Long): Fix {
        val goal = carried(target, speedMs, now)
        val lat = shown.lat + (goal.first - shown.lat) * POSITION_SHARE
        val lon = shown.lon + (goal.second - shown.lon) * POSITION_SHARE
        var bearing = shown.bearing + turn(shown.bearing, target.bearing) * COURSE_SHARE.toFloat()
        bearing = ((bearing % 360f) + 360f) % 360f
        return Fix(lat, lon, bearing, now)
    }
}
