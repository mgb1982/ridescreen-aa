// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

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

    /** Angle between two "down" directions of the phone, in degrees (180 when one of them says nothing). */
    fun angleDeg(a: FloatArray, b: FloatArray): Double {
        val na = length(a[0], a[1], a[2])
        val nb = length(b[0], b[1], b[2])
        if (na < 1e-3f || nb < 1e-3f) return 180.0
        val dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        return Math.toDegrees(acos((dot / (na * nb)).coerceIn(-1f, 1f).toDouble()))
    }

    fun length(x: Float, y: Float, z: Float): Float = sqrt(x * x + y * y + z * z)

    /**
     * How slowly the riding attitude follows the phone. It used to be a copy of the last 0.6 s before the blow: in a
     * slide that began before it (the bike goes down, slides, then hits something) that copy was already the fallen
     * attitude, and the resting one looked upright. Averaged over about this long, a few seconds of falling count little.
     */
    const val ATTITUDE_MS = 10_000L

    /** One step of [ref] towards [value]; [dtMs] is capped, so a stop between two samples is not a jump. */
    fun follow(ref: FloatArray, value: FloatArray, dtMs: Long) {
        val dt = dtMs.coerceIn(0L, 100L).toFloat()
        val k = dt / (ATTITUDE_MS + dt)
        for (i in 0..2) ref[i] += (value[i] - ref[i]) * k
    }
}

/**
 * Did the rider just ride on after a blow (a bump), or is it a bike sliding? Until 3.2 five seconds at ≥ [minKmh] were
 * enough, and a long slide passed for riding. Now the speed alone is not:
 *  - the phone sits as it did while riding (under [nearDeg], the same limit that tells a fall from a red light) for
 *    [keepMs] without a break, and the speed has not dropped as in a slide; or
 *  - the phone sits differently (it turned in its mount, or the bike is down), and the speed holds for [HELD_MS]: a
 *    bike on its side cannot keep its speed.
 * Not dismissing raises no alarm by itself: that still needs stillness, no speed and the tilt.
 *
 * Where the numbers come from: things sliding on tarmac lose at least about 0.2 g (2 m/s²), so [SLIDE_DROP_KMH] = 35 km/h
 * in 5 s; the biggest drop in the bumps of the logs of Nov-Dec 2026 is 19 km/h (48 → 29). [HELD_DROP_KMH] in
 * [HELD_MS] is under 0.03 g, less than ice. Calculated, not measured in a fall.
 */
internal class RideOnWatch(private val minKmh: Float, private val keepMs: Long, private val nearDeg: Double) {
    private var fastSince = 0L
    private var nearSince = 0L
    private val speeds = ArrayDeque<Pair<Long, Float>>()

    fun reset() { fastSince = 0L; nearSince = 0L; speeds.clear() }

    /** [kmh]: speed measured after the blow, null if not known. [tilt]: against the riding attitude. True = it was a bump. */
    fun add(now: Long, kmh: Float?, tilt: Double?): Boolean {
        fastSince = CrashRules.movingSince(fastSince, kmh, minKmh, now)
        if (fastSince == 0L || kmh == null) { reset(); return false }
        nearSince = if (tilt == null || tilt >= nearDeg) 0L else if (nearSince == 0L) now else nearSince
        if (speeds.isEmpty() || speeds.last().second != kmh) speeds.addLast(now to kmh)
        while (speeds.size > 1 && now - speeds[1].first >= HELD_MS) speeds.removeFirst()
        if (CrashRules.rodeOn(nearSince, now, keepMs) && drop(now, kmh, keepMs) < SLIDE_DROP_KMH) return true
        return CrashRules.rodeOn(fastSince, now, HELD_MS) && drop(now, kmh, HELD_MS) < HELD_DROP_KMH
    }

    /** From the highest speed of the last [ms] to the current one. */
    private fun drop(now: Long, kmh: Float, ms: Long): Float {
        var top = kmh
        for (i in speeds.indices) {
            val until = if (i + 1 < speeds.size) speeds[i + 1].first else now   // each value holds until the next one
            if (until >= now - ms && speeds[i].second > top) top = speeds[i].second
        }
        return top - kmh
    }

    companion object {
        const val SLIDE_DROP_KMH = 35f
        const val HELD_MS = 10_000L
        const val HELD_DROP_KMH = 10f
    }
}

/**
 * Is the phone lying still, also on a fallen bike with the engine running? The detector asks for [needMs] in a row
 * within 0.6 m/s² of 1 g, sample by sample; the engine's shaking can break that several times a second. This is a second
 * way to the same answer, over the last [needMs]: the shaking (above ~8 Hz even at idle) is averaged out in pieces of
 * [BIN_MS], and what is left has to be gravity, always in the same direction. A person moving (steps at ~2 Hz, a hand
 * picking the phone up) is slower than that, so it stays in the averages and is not taken for stillness.
 *
 * [TOLERANCE] is the detector's own. The rest is reasoned, not measured on a bike: [MAX_TURN_DEG] is about three times
 * what a leftover of [TOLERANCE] can turn gravity (3.5°), and [MAX_RMS] (half a g) only keeps real knocks out. The log
 * gets the measured shaking ([text]) so they can be set with facts.
 */
internal class StillWindow(private val needMs: Long) {
    private class Bin(val from: Long, val x: Float, val y: Float, val z: Float, val rms: Float, val samples: Int)

    private val bins = ArrayDeque<Bin>()
    private var from = 0L
    private var last = 0L
    private var n = 0
    private var sx = 0.0
    private var sy = 0.0
    private var sz = 0.0
    private var sq = 0.0
    private var calmest = Float.MAX_VALUE

    /** True once the last [needMs] were still. */
    var still = false
        private set

    fun reset() { bins.clear(); clearSums(); still = false; calmest = Float.MAX_VALUE }

    private fun clearSums() { n = 0; sx = 0.0; sy = 0.0; sz = 0.0; sq = 0.0 }

    /** [t]: the sample's own time in ms (not when it was delivered: a busy phone hands them over in lumps). */
    fun add(t: Long, x: Float, y: Float, z: Float) {
        if (n > 0 && (t < last || t - last > GAP_MS)) { bins.clear(); clearSums(); still = false }   // nothing seen: nothing known
        if (n > 0 && t - from >= BIN_MS) { close(); judge(t) }
        if (n == 0) from = t
        last = t
        n++
        sx += x; sy += y; sz += z
        sq += (x * x + y * y + z * z).toDouble()
    }

    private fun close() {
        val x = sx / n
        val y = sy / n
        val z = sz / n
        val rms = sqrt((sq / n - (x * x + y * y + z * z)).coerceAtLeast(0.0)).toFloat()
        bins.addLast(Bin(from, x.toFloat(), y.toFloat(), z.toFloat(), rms, n))
        clearSums()
    }

    private fun judge(now: Long) {
        while (bins.size > 1 && now - bins[1].from >= needMs) bins.removeFirst()
        if (now - bins.first().from < needMs) { still = false; return }
        val mean = FloatArray(3)
        for (b in bins) { mean[0] += b.x; mean[1] += b.y; mean[2] += b.z }
        still = good(bins.last(), mean) && bins.count { good(it, mean) } >= bins.size * GOOD_PART
        calmest = minOf(calmest, bins.map { it.rms }.average().toFloat())
    }

    private fun good(b: Bin, mean: FloatArray): Boolean =
        b.samples >= MIN_SAMPLES && b.rms <= MAX_RMS &&
            abs(CrashRules.length(b.x, b.y, b.z) - G) < TOLERANCE &&
            CrashRules.angleDeg(floatArrayOf(b.x, b.y, b.z), mean) <= MAX_TURN_DEG

    /** The calmest [needMs] seen: how much it shook, on average. */
    fun text(): String =
        if (calmest == Float.MAX_VALUE) "shaking ?" else "shaking " + String.format(java.util.Locale.ROOT, "%.1f", calmest) + " m/s² rms"

    companion object {
        const val G = 9.80665f
        const val BIN_MS = 250L
        const val GAP_MS = 1_000L
        const val TOLERANCE = 0.6f
        const val MAX_TURN_DEG = 10.0
        const val MAX_RMS = 5f
        /** Fewer in a quarter of a second (under 20 Hz) and the average is not one. */
        const val MIN_SAMPLES = 5
        /** One piece in ten may fail (a twitch); steps fail in more than a third of them. */
        const val GOOD_PART = 0.9
    }
}

/**
 * "I'm OK" with a button of the bike: [NEEDED] presses of the same one, each within [MAX_GAP_MS] of the last.
 *
 * One press is not enough because nothing says it was the bike: every Bluetooth media key arrives as device "Virtual",
 * id -1 (logs of Nov-Dec 2026 with helmet intercoms), and a volume change carries no source at all. In those same logs
 * intercoms send a lone PLAY, and one sent PAUSE twice 1.25 s apart: hence three. Faster than [MIN_GAP_MS] is one press
 * told twice, or a volume key held down (one press, a pause, then a burst: it never gets to three).
 */
internal class CancelPresses {
    private var button = ""
    private var count = 0
    private var last = 0L

    fun reset() { button = ""; count = 0; last = 0L }

    /** True when this press completes the gesture. */
    fun press(button: String, now: Long): Boolean {
        val gap = now - last
        val same = count > 0 && button == this.button
        last = now
        if (same && gap < MIN_GAP_MS) return false
        count = if (same && gap <= MAX_GAP_MS) count + 1 else 1
        this.button = button
        return count >= NEEDED
    }

    companion object {
        const val NEEDED = 3
        const val MIN_GAP_MS = 150L
        /** Some bikes only send the key when it is held for a moment: pressing again takes longer than a double tap. */
        const val MAX_GAP_MS = 2_000L
    }
}

/** Only for the log: did Android keep handing over the accelerometer once the ride was over? */
internal class SensorGaps(private val from: Long) {
    private var last = from
    private var longest = 0L
    private var samples = 0

    fun add(now: Long) { samples++; longest = maxOf(longest, now - last); last = now }

    fun text(now: Long): String =
        "$samples samples in ${(now - from) / 1000} s, longest silence ${maxOf(longest, now - last)} ms"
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

    /** "I'm OK" (phone, watch or a bike button, see [CancelPresses]). False if nothing was running. */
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
