// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs

/**
 * Puts each manoeuvre of a route on its point of the line, in the order of the ride. The nearest point of the whole
 * line is not enough: a there-and-back route passes twice by the same junction, and the way back got its turns on
 * the way out (and none when really coming back).
 */
internal object StepPlacer {
    /** As good as the best one: the two passes by one junction, on either side of the road. */
    private const val SAME_PLACE_M = 30.0
    private const val LOST_M = 60.0

    /** [legsM]: metres from each manoeuvre to the next. [away]: metres from manoeuvre s to point i. */
    fun place(points: Int, steps: Int, legsM: List<Double>, cumM: DoubleArray, away: (s: Int, i: Int) -> Double): IntArray {
        val out = IntArray(steps)
        if (points == 0) return out
        val legs = legsM.sum()
        val scale = if (legs > 0) cumM[points - 1] / legs else 0.0
        var from = 0
        var along = 0.0
        for (s in 0 until steps) {
            val d = DoubleArray(points) { away(s, it) }
            val any = d.indices.minByOrNull { d[it] } ?: 0
            var best = from
            for (i in from until points) if (d[i] < d[best]) best = i
            if (d[best] > LOST_M && d[any] < d[best] - SAME_PLACE_M) {
                out[s] = any   // does not follow the line in order: the old way, without moving the rest
            } else {
                val want = along * scale
                var pick = best
                for (i in from until points) {
                    if (d[i] <= d[best] + SAME_PLACE_M && abs(cumM[i] - want) < abs(cumM[pick] - want)) pick = i
                }
                // The exact point of that pass.
                var exact = pick
                for (i in from until points) {
                    if (abs(cumM[i] - cumM[pick]) <= 2 * SAME_PLACE_M && d[i] < d[exact]) exact = i
                }
                out[s] = exact
                from = exact
            }
            along += legsM[s]
        }
        return out
    }
}
