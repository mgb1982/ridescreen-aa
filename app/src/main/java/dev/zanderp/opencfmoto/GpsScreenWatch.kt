// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Some phones cut the GPS when their screen goes off (a battery saver that does so, or the maker's own): the map on the
 * dash stood still with the last speed on it, the link as good as ever and nothing said (28 Dec 2026, reported on a
 * Galaxy S25; the same on the virtual phone with such a saver). When the own map is on the dash, the screen is off and
 * the GPS stops, the screen is turned on, and held on if that brings the GPS back.
 *
 * With no saver to blame it may just be a tunnel, and the GPS comes back at the end of it. So the first time the screen is
 * let go again; it is held only when the GPS stops once more soon after the screen goes off.
 *
 * Pure state: [AndroidAutoService] calls [tick] with what it sees and does what it says. Times are elapsedRealtime.
 */
internal class GpsScreenWatch {
    enum class Step {
        NONE,
        /** Turn the screen on and hold it. */
        LIGHT,
        /** The GPS is back with the screen on: it stays on. */
        CONFIRMED,
        /** Let the screen go: not sure it was that, the cause is gone, the map ended or the rider keeps turning it off. */
        LET_GO,
    }

    private enum class State { IDLE, TRYING, HELD, QUIET }

    private var state = State.IDLE
    private var mapOnAt = 0L
    private var seenOnAt = 0L
    private var litAt = 0L
    private var quietAt = 0L
    private var bySaver = false
    /** It came back with the screen on, once and with no saver to blame: a tunnel or the phone itself. */
    private var suspect = false
    private var again = false
    private var turnedOff = 0

    /** The screen is wanted on because of the GPS. */
    val holds: Boolean get() = state == State.TRYING || state == State.HELD

    /**
     * @param fixAt when the GPS last gave a position; 0 = never.
     * @param saverCuts the battery saver is on and, by its settings, cuts the GPS with the screen off.
     */
    fun tick(now: Long, mapOn: Boolean, screenOn: Boolean, fixAt: Long, saverCuts: Boolean): Step {
        if (!mapOn) {
            val held = holds
            state = State.IDLE
            mapOnAt = 0L; seenOnAt = 0L; litAt = 0L; turnedOff = 0; suspect = false
            return if (held) Step.LET_GO else Step.NONE
        }
        if (mapOnAt == 0L) mapOnAt = now
        val step = when (state) {
            State.IDLE -> if (!screenOn && lost(now, fixAt, saverCuts)) light(now, fixAt, saverCuts) else Step.NONE
            State.TRYING, State.HELD -> when {
                bySaver && !saverCuts -> letGo(now, State.IDLE)
                !screenOn -> if (lost(now, fixAt, saverCuts)) light(now, fixAt, saverCuts) else Step.NONE
                state == State.TRYING && fixAt > litAt ->
                    if (bySaver || again) { state = State.HELD; Step.CONFIRMED }
                    else { suspect = true; letGo(now, State.IDLE) }
                // Without a saver to blame it was a tunnel or a garage. With one, letting go would only cut it again.
                state == State.TRYING && !bySaver && now - litAt >= TRY_MS -> letGo(now, State.QUIET)
                else -> Step.NONE
            }
            State.QUIET -> {
                if (screenOn || fixAt > quietAt) { state = State.IDLE; turnedOff = 0 }
                Step.NONE
            }
        }
        if (screenOn) seenOnAt = now
        return step
    }

    private fun lost(now: Long, fixAt: Long, saverCuts: Boolean): Boolean = when {
        // The phone may have connected from the pocket: with this saver it never gets a first position.
        saverCuts -> now - maxOf(fixAt, mapOnAt) >= KNOWN_CAUSE_MS
        fixAt == 0L -> false
        // Already without GPS when the screen went off: the screen has nothing to do with it.
        fixAt < seenOnAt - ALIVE_MS -> false
        else -> now - fixAt >= if (state == State.HELD || stoppedAgain(fixAt)) KNOWN_CAUSE_MS else UNKNOWN_CAUSE_MS
    }

    private fun stoppedAgain(fixAt: Long) = suspect && fixAt - seenOnAt <= SOON_MS

    private fun light(now: Long, fixAt: Long, saverCuts: Boolean): Step {
        again = stoppedAgain(fixAt)
        turnedOff = if (litAt != 0L && now - litAt < INSISTS_MS) turnedOff + 1 else 0
        if (turnedOff >= MAX_TURNED_OFF) return letGo(now, State.QUIET)
        if (state != State.HELD) state = State.TRYING
        bySaver = saverCuts
        litAt = now
        return Step.LIGHT
    }

    private fun letGo(now: Long, next: State): Step {
        state = next
        quietAt = now
        return Step.LET_GO
    }

    companion object {
        /** Without GPS this long with a known cause (ms). */
        const val KNOWN_CAUSE_MS = 4_000L
        /** And with none: longer, or every short tunnel would light the phone in the pocket. */
        const val UNKNOWN_CAUSE_MS = 20_000L
        /** With the screen on, the GPS has this long to come back. */
        const val TRY_MS = 20_000L
        /** The GPS was alive when the screen went off if its last position was not older than this then. */
        const val ALIVE_MS = 6_000L
        /** The screen goes off again this soon after being lit, [MAX_TURNED_OFF] times: the rider wants it off. */
        const val INSISTS_MS = 30_000L
        const val MAX_TURNED_OFF = 3
        /** A second stop this soon after the screen goes off is the phone's doing, not another tunnel. */
        const val SOON_MS = 60_000L

        /**
         * Whether a battery saver with this [android.os.PowerManager.getLocationPowerSaveMode] cuts the GPS when the screen
         * goes off: 1 GPS off, 2 all off, 4 requests held back. 3 (foreground only) spares the app: its service is in front.
         */
        fun saverCuts(saverOn: Boolean, locationMode: Int): Boolean = saverOn && locationMode in setOf(1, 2, 4)
    }
}
