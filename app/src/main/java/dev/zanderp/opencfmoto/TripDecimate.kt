// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Thinning of GPS tracks for screens that draw MANY rides at once (the all-rides map and its share image):
 * every ride keeps a few hundred points, and the total over all rides stays inside [TOTAL_BUDGET] however many
 * rides there are. Only for drawing; aggregates (km, time, speeds) are never taken from thinned tracks.
 */
object TripDecimate {
    /** Points kept over all rides together (≈ 5 MB of objects). */
    const val TOTAL_BUDGET = 120_000
    /** What one ride may keep; the map always used about this many. */
    const val PER_TRIP_MAX = 500
    const val PER_TRIP_MIN = 24

    /** Points each ride may keep when there are [tripCount] rides. */
    fun perTrip(tripCount: Int): Int =
        if (tripCount <= 0) PER_TRIP_MAX else (TOTAL_BUDGET / tripCount).coerceIn(PER_TRIP_MIN, PER_TRIP_MAX)

    /** Every n-th point plus the last one, so the line still ends where the ride ended; about [cap] points (at most 2×). */
    fun decimate(points: List<TrackPoint>, cap: Int): List<TrackPoint> {
        if (points.size <= 2) return points
        val step = maxOf(1, points.size / maxOf(cap, 2))
        if (step == 1) return points
        val out = ArrayList<TrackPoint>(points.size / step + 2)
        for (i in points.indices) if (i % step == 0 || i == points.lastIndex) out.add(points[i])
        return out
    }
}
