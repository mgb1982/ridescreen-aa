// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** A sharp bend of the route being followed: metres of the route where it begins and ends, and metres of its tightest radius. */
data class SharpBend(val start: Double, val end: Double, val right: Boolean, val radius: Double)

/** Finds the sharp bends of a route from its line. The same numbers as the iPhone app. */
object SharpBends {
    const val STEP_M = 10.0
    /** A bend turns this much within [WINDOW_M]. */
    const val MIN_DEGREES = 60.0
    const val WINDOW_M = 120.0
    /** The radius comes from the tightest stretch of this length: shorter ones only see the corners of the line. */
    const val TIGHT_M = 60.0
    /** A turn or a roundabout this close is announced already. */
    const val TURN_M = 60.0

    /** [turns]: metres of the route of the turns the navigation announces. */
    fun find(line: List<GpxPoint>, turns: List<Double>): List<SharpBend> {
        val points = RouteCurvature.resample(DoubleArray(line.size) { line[it].lat }, DoubleArray(line.size) { line[it].lon }, STEP_M)
        if (points.size < 4) return emptyList()
        // sums[i]: degrees turned (right is positive) from the start to point i + 1.
        val sums = ArrayList<Double>(points.size)
        sums.add(0.0)
        var before = heading(points[0], points[1])
        for (i in 2 until points.size) {
            // The last piece can be a few centimetres long: its direction means nothing.
            if (PlanarGeo.distance(point(points[i - 1]), point(points[i])) <= STEP_M / 2) continue
            val now = heading(points[i - 1], points[i])
            var turn = (now - before) % 360.0
            if (turn > 180) turn -= 360 else if (turn < -180) turn += 360
            sums.add(sums.last() + turn)
            before = now
        }
        val window = (WINDOW_M / STEP_M).toInt()
        val tight = (TIGHT_M / STEP_M).toInt()
        val last = sums.size - 1
        fun turned(i: Int, width: Int) = sums[min(i + width, last)] - sums[i]

        val out = ArrayList<SharpBend>()
        var i = 0
        while (i < last) {
            val first = turned(i, window)
            if (abs(first) < MIN_DEGREES) { i++; continue }
            val sign = if (first > 0) 1.0 else -1.0
            var j = i
            while (j + 1 < last && turned(j + 1, window) * sign >= MIN_DEGREES) j++
            // The windows reach past the bend on both sides: only the part that turns.
            var from = i
            var to = min(j + window, last)
            while (from < to && (sums[from + 1] - sums[i]) * sign < 5) from++
            while (to > from + 1 && (sums[min(j + window, last)] - sums[to - 1]) * sign < 5) to--
            var most = 0.0
            for (k in from..max(from, to - 1)) most = max(most, turned(k, tight) * sign)
            val bend = SharpBend((from + 1) * STEP_M, to * STEP_M, sign > 0, TIGHT_M / max(Math.toRadians(most), 0.01))
            if (turns.none { it >= bend.start - TURN_M && it <= bend.end + TURN_M }) out.add(bend)
            i = max(j + 1, to)
        }
        return out
    }

    private fun point(p: Pair<Double, Double>) = SafetyPoint(p.first, p.second)

    private fun heading(a: Pair<Double, Double>, b: Pair<Double, Double>) =
        PlanarGeo.bearing((b.second - a.second) * cos(Math.toRadians((a.first + b.first) / 2)), b.first - a.first)
}

/**
 * When a sharp bend is worth a warning: only if at the speed of now it would push hard to the side, so a rider who already
 * slowed down hears nothing. It never says a speed.
 */
class SharpBendAlert(private val bends: List<SharpBend> = emptyList()) {
    /** [series]: more bends follow in this winding stretch, and this warning is for all of them. */
    data class Warning(val bend: SharpBend, val series: Boolean, val distance: Double)
    /** [isNew] is true once per warning; the warning stays until the bend begins. */
    data class Update(val warning: Warning, val isNew: Boolean)

    private var next = 0
    private var currentIndex = -1
    private var currentRange = 0.0
    /** The last bend of the stretch warned about, and the tightest radius so far. */
    private var warnedIndex = -1
    private var warnedRadius = 0.0

    private fun followed(i: Int) = i >= 0 && i + 1 < bends.size && bends[i + 1].start - bends[i].end < SERIES_GAP_M

    /** One good fix on the route. */
    fun update(along: Double, speed: Double): Update? {
        if (currentIndex >= 0) {
            val left = bends[currentIndex].start - along
            if (left > 0 && left <= currentRange + 50) return Update(Warning(bends[currentIndex], followed(currentIndex), left), false)
            currentIndex = -1
        }
        while (next < bends.size && bends[next].start - along < LATE_M) { pass(next); next++ }
        if (next >= bends.size || !speed.isFinite() || speed < MIN_SPEED) return null
        val bend = bends[next]
        val left = bend.start - along
        if (left > reach(speed) || speed * speed / bend.radius < HARD_MPS2) return null
        val inSeries = warnedIndex >= 0 && warnedIndex == next - 1 && followed(next - 1)
        if (inSeries && bend.radius > warnedRadius * STANDS_OUT) return null
        warnedRadius = if (inSeries) min(warnedRadius, bend.radius) else bend.radius
        warnedIndex = next
        currentIndex = next
        currentRange = max(left, 1.0)
        return Update(Warning(bend, followed(next), left), true).also { next++ }
    }

    /** The stretch goes on through a bend that was not warned about. */
    private fun pass(i: Int) {
        if (warnedIndex < 0 || warnedIndex != i - 1 || !followed(i - 1)) return
        warnedIndex = i
        warnedRadius = min(warnedRadius, bends[i].radius)
    }

    companion object {
        const val MIN_SPEED = 30 / 3.6
        const val SECONDS = 12.0
        const val NEAREST_M = 150.0
        const val FARTHEST_M = 400.0
        /** Metres per second squared to the side. */
        const val HARD_MPS2 = 3.0
        /** A winding stretch ends after this much road without a sharp bend: a mountain road has more than one per kilometre. */
        const val SERIES_GAP_M = 1_000.0
        /** Within it, only a bend this much tighter than the tightest one so far gets its own warning. */
        const val STANDS_OUT = 0.6
        /** Too late to say anything. */
        const val LATE_M = 40.0
        /** With a turn to be said within this long, the bend is only drawn. */
        const val TURN_GAP_S = 5.0

        fun reach(speed: Double) = (speed * SECONDS).coerceIn(NEAREST_M, FARTHEST_M)
    }
}
