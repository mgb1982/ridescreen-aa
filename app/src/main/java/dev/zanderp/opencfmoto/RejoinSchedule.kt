// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Pause between bike Wi-Fi re-requests after the link was lost (pure, unit-tested).
 *
 * First [FAST_WINDOW_MS] after the loss: same pace as before (near-instant first retry, then
 * 2.5 s steps up to 15 s; with the 12 s request that is one request every ~27 s), which covers a
 * traffic light or a fuel stop. After that the bike is probably off: one request start every
 * [SLOW_PERIOD_MS] (12 s request + the pause returned here) to save battery.
 */
object RejoinSchedule {
    const val FAST_MS = 300L
    const val BASE_MS = 2_500L
    const val MAX_FAST_PAUSE_MS = 15_000L
    const val FAST_WINDOW_MS = 3 * 60_000L
    const val SLOW_PERIOD_MS = 75_000L
    const val REQUEST_MS = 12_000L

    /** @param attempt 1-based number of the upcoming re-request (already incremented). */
    fun pauseAfterAttempt(elapsedSinceLossMs: Long, attempt: Int): Long {
        val fast = when {
            attempt <= 1 -> FAST_MS
            else -> minOf(BASE_MS * (attempt - 1), MAX_FAST_PAUSE_MS)
        }
        return if (elapsedSinceLossMs < FAST_WINDOW_MS) fast else maxOf(fast, SLOW_PERIOD_MS - REQUEST_MS)
    }

    /**
     * The first request of a connect is repeated once at this point. Asked with the ignition just switched on, the phone
     * looks before the bike's Wi-Fi exists and then takes its time to look again: 19 of 58 joins needed 22 to 46 s, and
     * none came in between 14 and 22 s, so nothing under way is cut here (25 Dec 2026).
     */
    const val FIRST_JOIN_REPEAT_MS = 14_000L

    /**
     * Whether to repeat it. Only for a bike this phone has joined before ([knownBike]): for a new one Android is asking the
     * rider, and a second request would close that window. If our screen was in front and no longer is, that window may
     * be what covers it, so no either.
     */
    fun repeatFirstJoin(knownBike: Boolean, wasInFront: Boolean, inFrontNow: Boolean): Boolean =
        knownBike && (!wasInFront || inFrontNow)

    /** A request the phone answered in less than this was refused, not timed out. */
    const val REFUSED_UNDER_MS = 5_000L
    const val FIRST_JOIN_RETRY_MS = 4_000L
    const val MAX_REFUSED_PAUSE_MS = 60_000L

    /**
     * Pause before asking again when the bike was never joined. A request that ran its time keeps the
     * 4 s pause; one the phone refused at once (app in the background, picker not allowed) doubles it
     * each time up to a minute, so a bike that is not there does not get a request every 4 s.
     * @param refusedInARow requests in a row answered in under [REFUSED_UNDER_MS], this one included.
     */
    fun pauseBeforeFirstJoinRetry(refusedInARow: Int): Long {
        if (refusedInARow <= 1) return FIRST_JOIN_RETRY_MS
        val shift = minOf(refusedInARow - 1, 5)
        return minOf(FIRST_JOIN_RETRY_MS shl shift, MAX_REFUSED_PAUSE_MS)
    }
}
