// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Pure rules of [CrashDetector] (JVM-testable). */
internal object CrashRules {
    /** Since when the rider has been moving at ≥ [minKmh] without a break (0 = not moving or no speed). */
    fun movingSince(since: Long, kmh: Float?, minKmh: Float, now: Long): Long = when {
        kmh == null || kmh < minKmh -> 0L
        since == 0L -> now
        else -> since
    }

    /** Riding on for [keepMs] after an impact: it was a bump, not a crash. */
    fun rodeOn(since: Long, now: Long, keepMs: Long): Boolean = since > 0L && now - since >= keepMs

    /** After an impact only a position taken since then, and this recent, says anything about the speed (ms). */
    const val FRESH_FIX_MS = 3_000L

    /**
     * The speed to judge an impact with. The last position before the blow still carries the riding speed: with the
     * GPS lost for a few seconds it looked like "riding on" and a real crash was dismissed. Null = not known.
     */
    fun speedSince(impactAt: Long, fixAt: Long?, kmh: Float?, now: Long): Float? =
        if (fixAt == null || fixAt <= impactAt || now - fixAt > FRESH_FIX_MS) null else kmh
}

/**
 * States of one alarm (v3.1): [Phase.COUNTDOWN] while the 60 s run, then either cancelled or sent.
 * Pure (time is passed in) so the order "count → cancel / send → call the first contact once" is
 * JVM-testable; [CrashDetector] owns the sensors, sounds and SMS and asks this what is allowed.
 */
internal class CrashFlow(private val countdownS: Int) {
    enum class Phase { IDLE, COUNTDOWN, CANCELLED, SENT }

    var phase = Phase.IDLE
        private set
    private var endsAt = 0L
    private var test = false
    private var called = false

    /** Starts a countdown; false if one is already running. */
    fun start(now: Long, test: Boolean): Boolean {
        if (phase == Phase.COUNTDOWN) return false
        phase = Phase.COUNTDOWN
        endsAt = now + countdownS * 1000L
        this.test = test
        called = false
        return true
    }

    val counting: Boolean get() = phase == Phase.COUNTDOWN

    fun secondsLeft(now: Long): Int =
        if (!counting) 0 else ((endsAt - now) / 1000L).toInt().coerceIn(0, countdownS)

    /** "I'm OK" (phone, watch or any bike button). False if nothing was running. */
    fun cancel(): Boolean {
        if (!counting) return false
        phase = Phase.CANCELLED
        return true
    }

    /** The count ended or "send now". False if it was already cancelled or sent. */
    fun send(): Boolean {
        if (!counting) return false
        phase = Phase.SENT
        return true
    }

    /**
     * True exactly once per real alarm, after it was sent: whether to call the first contact.
     * [hasContact] and [canCall] come from the contact list and the CALL_PHONE permission; a
     * simulation never calls.
     */
    fun takeCall(hasContact: Boolean, canCall: Boolean): Boolean {
        if (phase != Phase.SENT || test || called || !hasContact || !canCall) return false
        called = true
        return true
    }
}
