// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.exp

/**
 * How this ride compares with the times of the router, to put the arrival time right. The router knows what each stretch takes
 * with the road empty; in traffic, or behind a slow group, every minute of its own takes more. What was shown before was the
 * distance left at the speed of that instant: it jumped at every bend and promised the motorway's pace for the whole way home
 * (ride of 31 Dec 2026).
 *
 * One for the whole ride: a new route after a wrong turn goes on with what was learnt. Plain arithmetic (unit-tested).
 */
class RidePace {
    private var real = 0.0
    private var planned = 0.0

    /** Real seconds for each one of the router. */
    val factor: Double get() = (real + PRIOR_S * PRIOR) / (planned + PRIOR_S)

    /** [tookS] real seconds went by while the route got [plannedS] of its seconds shorter. */
    @Synchronized fun add(tookS: Double, plannedS: Double) {
        if (tookS <= 0) return
        val keep = exp(-tookS / MEMORY_S)
        real = real * keep + tookS
        planned = planned * keep + plannedS.coerceAtLeast(0.0)
    }

    /**
     * The seconds really left when the router says [plannedS]. What holds for the traffic of now holds for the next while; of
     * the road beyond, only half of the difference.
     */
    fun real(plannedS: Double): Double {
        val f = factor.coerceIn(MIN, MAX)
        val far = PRIOR + (f - PRIOR) / 2
        return minOf(plannedS, NEAR_S) * f + maxOf(0.0, plannedS - NEAR_S) * far
    }

    /** Where one route stands: the time and its seconds left at the last fix. Two screens with the same ride keep one each. */
    class Mark {
        internal var atMs = 0L
        internal var left = 0.0
        internal var stillMs = 0L
    }

    /** A fix on the route, at [nowMs], with [plannedLeft] of the router's seconds to go. Off the route nothing is learnt. */
    fun fix(mark: Mark, nowMs: Long, plannedLeft: Double, speedMps: Float, onRoute: Boolean) {
        val gap = nowMs - mark.atMs
        if (!onRoute || mark.atMs == 0L || gap > GAP_MS || gap < 0) {
            mark.atMs = nowMs; mark.left = plannedLeft; mark.stillMs = 0L
            return
        }
        if (gap < STEP_MS) return
        // A red light is part of the ride; a coffee is not.
        mark.stillMs = if (speedMps < 1f) mark.stillMs + gap else 0L
        if (mark.stillMs <= STOP_MS) add(gap / 1000.0, mark.left - plannedLeft)
        mark.atMs = nowMs
        mark.left = plannedLeft
    }

    companion object {
        /** The ride of this phone. */
        val ride = RidePace()

        /** Before anything is known: the routers count no traffic, so a little over their time. */
        const val PRIOR = 1.08
        /** ...as if it had been seen for this long (router's seconds). */
        private const val PRIOR_S = 480.0
        private const val MEMORY_S = 1_200.0
        private const val NEAR_S = 1_200.0
        private const val MIN = 0.75
        private const val MAX = 2.5
        private const val STEP_MS = 4_000L
        private const val GAP_MS = 60_000L
        private const val STOP_MS = 150_000L
    }
}
