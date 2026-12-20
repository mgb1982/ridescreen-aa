// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 3.1 · what the dashboard's "Lean" card shows: smoothed lean angle, the trip's maximum to each side and the
 * current G. Pure Kotlin (no Android types), unit tested on the JVM. [RideMotion] already filters the raw
 * gyro (about 300 ms); this adds a light second smoothing for the picture and keeps the peaks.
 */
class LeanTracker {
    /**
     * One state of the card. [calibrated] false: the card asks for a calibration and shows no numbers.
     * [leanDeg] positive = right (null: nothing fresh). [maxLeftDeg] / [maxRightDeg]: positive degrees, 0 = none yet. [g]: combined G.
     */
    data class Reading(
        val calibrated: Boolean,
        val leanDeg: Double?,
        val maxLeftDeg: Double,
        val maxRightDeg: Double,
        val g: Double?,
    )

    private var tripId = Long.MIN_VALUE
    private var lean: Double? = null
    private var g: Double? = null
    private var leanAt = 0L
    private var gAt = 0L
    private var maxLeft = 0.0
    private var maxRight = 0.0

    /** Forget everything (trip over). */
    fun reset() {
        tripId = Long.MIN_VALUE; lean = null; g = null; leanAt = 0L; gAt = 0L; maxLeft = 0.0; maxRight = 0.0
    }

    /**
     * Feeds one sample. A new [trip] id starts the maxima again. Null readings do not erase the last one
     * until it is older than [LeanDashMath.STALE_MS].
     */
    fun update(trip: Long, atMs: Long, leanDeg: Double?, gLat: Double?, gLon: Double?) {
        if (trip != tripId) { reset(); tripId = trip }
        if (leanDeg != null && leanDeg.isFinite()) {
            val dt = if (leanAt > 0 && atMs > leanAt) atMs - leanAt else 0L
            val prev = if (dt in 1..LeanDashMath.STALE_MS) lean else null
            val s = RideMotionMath.ema(prev, leanDeg, dt, LeanDashMath.TAU_MS)
            lean = s; leanAt = atMs
            if (s <= -LeanDashMath.PEAK_MIN_DEG) maxLeft = maxOf(maxLeft, -s)
            if (s >= LeanDashMath.PEAK_MIN_DEG) maxRight = maxOf(maxRight, s)
        }
        val combined = LeanDashMath.combinedG(gLat, gLon)
        if (combined != null) {
            val dt = if (gAt > 0 && atMs > gAt) atMs - gAt else 0L
            val prev = if (dt in 1..LeanDashMath.STALE_MS) g else null
            g = RideMotionMath.ema(prev, combined, dt, LeanDashMath.TAU_MS); gAt = atMs
        }
    }

    /** The card's data at [nowMs]; [calibrated] comes from [RideMotion.isCalibrated]. */
    fun reading(calibrated: Boolean, nowMs: Long): Reading {
        if (!calibrated) return Reading(false, null, 0.0, 0.0, null)
        val l = lean?.takeIf { nowMs - leanAt <= LeanDashMath.STALE_MS }
        val gg = g?.takeIf { nowMs - gAt <= LeanDashMath.STALE_MS }
        return Reading(true, l, maxLeft, maxRight, gg)
    }
}

/** Process-wide tracker fed by [TripRecorder]'s motion ticker and read by the dashboard. */
object LeanLive {
    private val tracker = LeanTracker()

    @Synchronized fun onTick(tripId: Long, m: Motion?, nowMs: Long = System.currentTimeMillis()) {
        // A null motion still advances the trip id, so the maxima restart with the trip.
        tracker.update(tripId, m?.atMs ?: nowMs, m?.leanDeg, m?.gLat, m?.gLon)
    }

    @Synchronized fun endTrip() = tracker.reset()

    @Synchronized fun reading(calibrated: Boolean, nowMs: Long = System.currentTimeMillis()): LeanTracker.Reading =
        tracker.reading(calibrated, nowMs)
}

/** Numbers and text of the Lean card. */
object LeanDashMath {
    /** Time constant of the card's own smoothing. */
    const val TAU_MS = 250.0
    /** A reading older than this is "nothing". */
    const val STALE_MS = 2_000L
    /** Under this a lean is not a peak (upright riding noise). */
    const val PEAK_MIN_DEG = 5.0
    /** Under this the card says 0 and no side. */
    const val DEADBAND_DEG = 1.0

    fun combinedG(gLat: Double?, gLon: Double?): Double? =
        if (gLat == null && gLon == null) null else sqrt((gLat ?: 0.0).let { it * it } + (gLon ?: 0.0).let { it * it })

    /** Whole degrees shown for [deg] (always >= 0). */
    fun shownDeg(deg: Double): Int = if (abs(deg) < DEADBAND_DEG) 0 else Math.round(abs(deg)).toInt()

    /** "L", "R" or "" (upright) for [deg]. */
    fun side(deg: Double): String = when {
        shownDeg(deg) == 0 -> ""
        deg < 0 -> "L"
        else -> "R"
    }

    /** "L32", "R18", "0" or "—": the card's compact text (also what the other designs show). */
    fun compact(deg: Double?): String = when {
        deg == null -> "—"
        shownDeg(deg) == 0 -> "0"
        else -> side(deg) + shownDeg(deg)
    }

    /** "L45 R38"; a side without a peak yet shows "–". */
    fun maxText(maxLeft: Double, maxRight: Double): String =
        "L" + (if (maxLeft >= PEAK_MIN_DEG) Math.round(maxLeft).toString() else "–") +
            " R" + (if (maxRight >= PEAK_MIN_DEG) Math.round(maxRight).toString() else "–")

    /** "G 0.4" with the locale's decimal separator not needed: always a dot, like the other dash numbers. */
    fun gText(g: Double): String = "G " + String.format(java.util.Locale.US, "%.1f", g)

    /** Bucket used by the dash's repaint signature: lean to 2 degrees, maxima to 1, G to 0.1; "-" when not calibrated. */
    fun signature(r: LeanTracker.Reading?): String {
        if (r == null || !r.calibrated) return "nc"
        fun b(v: Double?, step: Double) = v?.let { Math.round(it / step).toString() } ?: "-"
        return listOf(b(r.leanDeg, 2.0), b(r.maxLeftDeg, 1.0), b(r.maxRightDeg, 1.0), b(r.g, 0.1)).joinToString(",")
    }
}
