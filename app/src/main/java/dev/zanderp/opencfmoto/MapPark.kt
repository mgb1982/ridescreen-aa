// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * What the own map does about the screen it keeps awake while the bike's link comes and goes. A short drop changes
 * nothing; with the bike gone longer than the grace the screen is let go (the phone locks as usual), and it is taken
 * again when the bike is back.
 */
object MapPark {
    enum class Step { UP, START_GRACE, WAIT, PARK, RESUME }

    fun next(parked: Boolean, bikeUp: Boolean, downSinceMs: Long, nowMs: Long, graceMs: Long): Step = when {
        bikeUp && parked -> Step.RESUME
        bikeUp -> Step.UP
        parked -> Step.WAIT
        downSinceMs == 0L -> Step.START_GRACE
        nowMs - downSinceMs > graceMs -> Step.PARK
        else -> Step.WAIT
    }
}
