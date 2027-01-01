// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs

/**
 * When the map asks for a new route: the rules of the iPhone app. It used to take more than 80 m away for 8 s, and the
 * answer comes in less than half a second: the wait was all ours (ride of 31 Dec 2026). No Android here (unit-tested).
 */
class OffRoute {
    enum class Why { AWAY, WRONG_WAY }

    /** Fixes in a row away from the route, and on it but riding the other way. */
    var away = 0
        private set
    var wrongWay = 0
        private set

    /** The rider has left the route, or is riding it backwards, and the new one is on its way. */
    val leaving: Boolean get() = away > 0 || wrongWay >= 2

    fun reset() { away = 0; wrongWay = 0 }

    /**
     * One good fix, [offM] away from the route. [course]: where the rider goes, null when it is not known or nearly still.
     * The counters run while the time between two requests has not passed, so the next one goes out at once.
     */
    fun update(offM: Double, routeBearing: Float, course: Float?, speedMps: Float, accuracyM: Float): Why? {
        if (offM > limitM(accuracyM)) {
            away++
            wrongWay = 0
            return if (away >= if (offM > FAR_M) 2 else 3) Why.AWAY else null
        }
        if (course != null && speedMps > 5f && abs(GpxNav.normalizeDelta(course - routeBearing)) > 120f) {
            wrongWay++
            away = 0
            return if (wrongWay >= 5) Why.WRONG_WAY else null
        }
        reset()
        return null
    }

    companion object {
        private const val FAR_M = 100.0
        /** At least this long between two requests, and longer when they come one after another: the server is a shared one. */
        const val WAIT_MS = 8_000L

        /** 40 m with a good fix, up to 70 m with a poor one. */
        fun limitM(accuracyM: Float): Double = 40.0 + (accuracyM - 15.0).coerceIn(0.0, 30.0)

        /** [inARow]: requests made in the last minute, each soon after the one before. */
        fun waitMs(inARow: Int): Long = (WAIT_MS shl (inARow - 1).coerceIn(0, 3)).coerceAtMost(45_000L)
    }
}
