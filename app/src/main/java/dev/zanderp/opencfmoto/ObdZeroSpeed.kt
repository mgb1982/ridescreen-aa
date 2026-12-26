// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Some bikes answer the OBD speed with a 0 that never moves (a Zontes 368G, 26 Dec 2026: `410D00` for a whole ride). It
 * was taken for a good reading: 0 km/h on the dash all the way and in the trip's video, and a bike on the move that the
 * lock's guard took for a stopped one. Once the GPS has seen the bike moving while the OBD said 0, that 0 is no speed at
 * all, and everybody goes to the phone's, as with any bike that does not give it.
 *
 * What the bike answers decides, never its model: others with the same dash do give a speed. Same rule as on the iPhone.
 * Pure (unit tested); every time is [android.os.SystemClock.elapsedRealtime], the fixes' too.
 */
internal class ObdZeroSpeed(stuckBefore: Boolean = false) {
    /** The bike's 0 is false: it gives no speed. */
    var stuck = stuckBefore
        private set
    /** It has given some speed since the reader started: a 0 may be a real stop, and takes far more to be doubted. */
    private var everMoved = false
    private var zeroAt = 0L
    private var movingSince = 0L
    private var fixAt = 0L

    /** What the bike answered this round (null: nothing). Any speed above 0 makes its readings good again at once. */
    fun onObd(kmh: Double?, now: Long) {
        if (kmh != null && kmh > 0.0) {
            everMoved = true
            stuck = false
            zeroAt = 0L
            movingSince = 0L
            return
        }
        if (now - zeroAt > OBD_FRESH_MS) movingSince = 0L   // it was silent meanwhile, and silence is not a 0
        if (kmh != null) zeroAt = now
    }

    /** Only a 0 still to be believed needs the GPS: on the move, or once decided, nobody asks for it. */
    fun wantsFix(now: Long): Boolean = !stuck && zeroAt > 0L && now - zeroAt <= OBD_FRESH_MS

    /** The phone's speed, measured at [atMs]. The same fix seen again counts once. */
    fun onGps(kmh: Double, atMs: Long, now: Long) {
        if (atMs <= fixAt) return
        val follows = movingSince > 0L && atMs - fixAt <= FIX_GAP_MS
        fixAt = atMs
        if (!wantsFix(now) || now - atMs > FIX_GAP_MS || kmh < MOVING_KMH) {
            movingSince = 0L
        } else if (!follows) {
            movingSince = atMs
        } else if (atMs - movingSince >= (if (everMoved) LONG_PROOF_MS else PROOF_MS)) {
            stuck = true
        }
    }

    companion object {
        const val MOVING_KMH = 10.0
        /** The GPS has to see the bike moving this long without a break… */
        const val PROOF_MS = 4_000L
        /** …or this long, if the bike has been giving speeds. */
        const val LONG_PROOF_MS = 20_000L
        private const val FIX_GAP_MS = 3_000L
        private const val OBD_FRESH_MS = 2_500L
        /** Points of a recorded route on the move: fewer may be a jump of the GPS. */
        private const val MOVING_POINTS = 5

        /** What a fix's speed proves, in km/h: nothing when its own error is over half of it, as with a poor GPS on a bike standing still. */
        fun provenKmh(speedMs: Float, errorMs: Float?): Double =
            if (errorMs != null && speedMs < 2 * errorMs) 0.0 else speedMs * 3.6

        /** A recorded trip whose OBD speed was 0 from end to end while the route moved: its speed is the route's. */
        fun wholeTrip(obd: List<ObdTripSample>, route: List<TrackPoint>): Boolean {
            val said = obd.mapNotNull { it.speedKmh }
            return said.isNotEmpty() && said.all { it <= 0.0 } &&
                route.count { it.speedMs * 3.6 >= MOVING_KMH } >= MOVING_POINTS
        }
    }
}
