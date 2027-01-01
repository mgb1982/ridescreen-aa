// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs

/**
 * When a turn is said. The same rules as in the iPhone app: once ahead, 25 s before it, and once at the turn, 4 s before,
 * so that it is over in time; with less than 5 s between the two, only the second. And at motorway speed one more, 2 km
 * before an exit or a fork, in time to change lanes. No Android here (unit-tested).
 */
class TurnCalls {
    enum class Call { FAR, AHEAD, NOW }

    private var route = Int.MIN_VALUE
    private var index = -1
    private var along = 0.0
    /** The last thing said about the turn that comes next. */
    var said: Call? = null
        private set
    /** At the turn itself: it was told ahead, and with it the one that follows. */
    var told = false
        private set

    /**
     * One fix on the route: what to say now, if anything. [exact]: [index] names the turn. In a plain GPX the bends are found
     * again from wherever the rider is and their point moves some metres each time: there the same turn is the one about there.
     */
    fun update(route: Int, index: Int, along: Double, distance: Double, speedMps: Float, major: Boolean, exact: Boolean, once: Boolean = false): Call? {
        val same = route == this.route && (index == this.index || (!exact && abs(along - this.along) < SAME_BEND_M))
        if (!same) { this.route = route; said = null }
        this.index = index
        this.along = along
        if (said == Call.NOW || once && said == Call.AHEAD || !distance.isFinite()) return null
        val speed = speedMps.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        val now = nowM(speed)
        if (distance <= now) return Call.NOW.also { told = said == Call.AHEAD; said = it }
        if (said == Call.AHEAD) return null
        val ahead = aheadM(speed)
        if (distance <= ahead) return if (distance - now >= maxOf(speed * GAP_S, 25.0)) Call.AHEAD.also { said = it } else null
        if (said == null && major && speed >= FAST_MPS && distance in FAR_MIN_M..FAR_M) return Call.FAR.also { said = it }
        return null
    }

    companion object {
        /** From here on (m/s: 80 km/h) exits and forks are also said 2 km ahead... */
        const val FAST_MPS = 22.2f
        const val FAR_M = 2_000.0
        /** ...unless they are nearer than this when first seen: "in 2 kilometres" would not be true. */
        const val FAR_MIN_M = 1_600.0
        const val GAP_S = 5.0
        private const val SAME_BEND_M = 80.0

        fun aheadM(speedMps: Float): Double = (speedMps * 25.0).coerceIn(250.0, 1_200.0)
        fun nowM(speedMps: Float): Double = (speedMps * 4.0).coerceIn(30.0, 140.0)

        /** What is said. At the turn itself it is short: no street and no places, only the number of an exit. */
        fun phrase(call: Call, turn: GpxNav.TurnCue, units: MapUnits, words: MapPhrases, told: Boolean = false): String {
            // The one that follows is said once: with the turn ahead, or at the turn if there was no time before.
            val next = turn.then?.takeIf { call == Call.AHEAD || (call == Call.NOW && !told) }?.let { words.andThen(it.instr) }.orEmpty()
            val m = turn.distanceFromRiderM.let { if (call == Call.FAR) Math.round(it / 500) * 500.0 else it }   // "2 kilometres", not "1.9"
            return if (call == Call.NOW) (turn.instrNow.ifBlank { words.dirPhrase(turn.dir) } + next).replaceFirstChar { it.uppercase() }
            else words.inDistance(GpxNav.roundedSpokenDistance(m, units), turn.instr.ifBlank { words.dirPhrase(turn.dir) } + next)
        }

        /** Whether one of the two calls of a turn [distance] metres away comes within [seconds]. */
        fun due(distance: Double, speedMps: Float, seconds: Double): Boolean {
            val soon = maxOf(0f, speedMps) * seconds
            return listOf(aheadM(speedMps), nowM(speedMps)).any { distance > it - 1 && distance - it <= soon }
        }
    }
}
