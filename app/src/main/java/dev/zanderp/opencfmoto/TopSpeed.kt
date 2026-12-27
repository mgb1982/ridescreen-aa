// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.concurrent.ConcurrentHashMap

/**
 * Which top speed of a ride may count for records, trophies and the year review.
 *
 * Before 3.2 anything above 150 km/h was thrown away, which also hid real top speeds (a 300 cc, a
 * downhill, a fast road abroad). A single GPS fix can spike, so instead of a low fixed cap a speed
 * counts when it is SUSTAINED: [WINDOW] consecutive fixes at least that fast, with no jump in speed
 * between two fixes above [MAX_ACCEL_MS2] (a bike does not gain 15 m/s in a second) and fixes close
 * in time. A jump UP is a glitch that can last a few fixes, so the [SETTLE_MS] after one do not count either; after a GPS cut a
 * rise gets no more than [LONGEST_RISE_S] to be possible, or a wild speed right after a tunnel would pass. The absolute ceiling is [CEILING_KMH]. TripRecorder already drops position jumps over
 * 75 m/s; this is the matching check for the speed value itself.
 *
 * Rides at or under [TRUSTED_KMH] keep the stored value untouched, so existing records do not move.
 */
object TopSpeed {
    const val TRUSTED_KMH = 150
    const val CEILING_KMH = 300
    internal const val WINDOW = 3
    internal const val MAX_ACCEL_MS2 = 12.0
    internal const val MAX_FIX_GAP_MS = 10_000L
    internal const val SETTLE_MS = 10_000L
    internal const val LONGEST_RISE_S = 2.0

    /**
     * Summaries carry no GPS points; for the rare ride over [TRUSTED_KMH] this fetches them by id.
     * Set by [TripStore]; null in plain JVM tests (then such a ride without points does not count).
     */
    @Volatile var pointsLoader: ((String) -> List<TrackPoint>?)? = null

    private val verified = ConcurrentHashMap<String, Int>()

    /** Top speed in km/h this ride may count for, 0 when it has none that can be trusted. */
    fun kmh(trip: Trip): Int {
        val raw = trip.maxKmh
        if (raw <= TRUSTED_KMH) return raw
        val key = "${trip.id}:${trip.maxSpeedMs}:${trip.points.size}"
        verified[key]?.let { return it }
        val pts = trip.points.ifEmpty {
            try { pointsLoader?.invoke(trip.id) } catch (_: Throwable) { null }
        } ?: return 0
        val v = sustainedKmh(pts).coerceAtMost(minOf(raw, CEILING_KMH))
        if (verified.size > 500) verified.clear()
        verified[key] = v
        return v
    }

    /** The highest speed (km/h) held over [WINDOW] consecutive plausible fixes; 0 if there is none. */
    fun sustainedKmh(points: List<TrackPoint>): Int {
        if (points.size < WINDOW) return 0
        var best = 0f
        var settledAt = Long.MIN_VALUE
        for (i in 0..points.size - WINDOW) {
            if (i > 0) {
                if (jumpsUp(points[i - 1], points[i])) settledAt = points[i].time + SETTLE_MS
            }
            if (points[i].time < settledAt) continue
            var ok = true
            var low = Float.MAX_VALUE
            for (j in i until i + WINDOW) {
                val p = points[j]
                if (!p.speedMs.isFinite() || p.speedMs < 0f) { ok = false; break }
                if (p.speedMs < low) low = p.speedMs
                if (j > i) {
                    val prev = points[j - 1]
                    val dt = p.time - prev.time
                    if (dt <= 0L || dt > MAX_FIX_GAP_MS) { ok = false; break }
                    if (kotlin.math.abs(p.speedMs - prev.speedMs) / (dt / 1000.0) > MAX_ACCEL_MS2 || jumpsUp(prev, p)) { ok = false; break }
                }
            }
            if (ok && low > best) best = low
        }
        return minOf((best * 3.6f).toInt(), CEILING_KMH)
    }

    private fun jumpsUp(a: TrackPoint, b: TrackPoint): Boolean {
        val dt = b.time - a.time
        return dt > 0 && b.speedMs - a.speedMs > MAX_ACCEL_MS2 * minOf(dt / 1000.0, LONGEST_RISE_S)
    }
}
