// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The speed each point of a ride gets, and so its top speed. The same rule as on the iPhone, where a 12 km ride with GPS cuts
 * ended with a maximum of 214 km/h (27 Dec 2026): after a cut any rise used to pass. Distance and positions are not its business.
 *
 * Two things differ from the iPhone, because Android gives a fix every second also with the bike standing still, and phones
 * differ more: a speed that goes DOWN needs no movement to back it (or it would stay at the last one at every red light), and
 * the movement may also be the one of the last few seconds (some receivers repeat a position and then jump two steps).
 */
internal class TripSpeedRule {
    var current = 0.0
        private set
    /** The fastest speed the receiver itself has measured in this ride; null until there is one. */
    var fastestMeasured: Double? = null
        private set
    private var heldInRow = 0
    private var heldWasMeasured = false

    /**
     * [reported]: the receiver's speed (m/s), null when it gives none that can be used. [implied]: distance over time from the
     * fix before; [impliedLonger]: the same from about two seconds back, when there is one. [seconds]: since the fix before, 0 when
     * there is none.
     */
    fun next(reported: Double?, implied: Double, seconds: Double, impliedLonger: Double? = null): Double {
        var measured = false
        var speed = current
        if (reported != null) {
            // One speed of a receiver that has just woken up can be wildly wrong: it has to agree with the movement.
            measured = agrees(reported, implied) || (impliedLonger != null && agrees(reported, impliedLonger))
            if (measured) speed = reported
        } else {
            // Worked out from two positions, and after a tunnel the first ones may be hundreds of metres off: never above what
            // the receiver has measured in the ride (or above 40 km/h, while that is less).
            val limit = fastestMeasured?.let { max(it, MAX_ACCEL + SLACK) } ?: MAX_PLAUSIBLE
            speed = min(implied, limit)
        }
        // Nothing changes faster than a motorbike accelerates or brakes: the last speed stays, unless the new one insists.
        val change = speed - current
        val time = if (change > 0) min(seconds, LONGEST_RISE_S) else seconds
        if (seconds > 0 && abs(change) > MAX_ACCEL * time + SLACK) {
            heldInRow = if (heldWasMeasured == measured) heldInRow + 1 else 1
            heldWasMeasured = measured
            val fastest = fastestMeasured?.let { speed > it } ?: false
            if (heldInRow < (if (fastest) HOLD_FOR_THE_FASTEST else HOLD)) return current
        }
        heldInRow = 0
        if (measured) fastestMeasured = max(fastestMeasured ?: 0.0, speed)
        current = speed
        return speed
    }

    private fun agrees(reported: Double, implied: Double): Boolean =
        (implied >= MIN_MOVING || reported <= current) && abs(reported - implied) <= max(5.0, reported * 0.3)

    companion object {
        /** A motorbike gains or loses about 9 m/s in a second at the very most. */
        const val MAX_ACCEL = 9.0
        const val SLACK = 2.0
        /** A rise is never given more time than this to be possible, however long the cut was. */
        const val LONGEST_RISE_S = 2.0
        /** A jump refused this many times in a row is real. Measured and worked out ones are counted apart. */
        const val HOLD = 3
        /** The same for one that would be the fastest of the ride: after a cut the receiver may be wrong a few times in a row. */
        const val HOLD_FOR_THE_FASTEST = 5
        const val MIN_MOVING = 0.5
        /** ~270 km/h, like the recorder's limit between two fixes. */
        const val MAX_PLAUSIBLE = 75.0
        /** Above this (m/s) the receiver itself says it does not know the speed. */
        const val MAX_SPEED_ACCURACY = 8.0
    }
}
