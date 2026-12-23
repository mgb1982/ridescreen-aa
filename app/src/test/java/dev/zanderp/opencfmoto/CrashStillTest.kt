// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** [StillWindow] with made-up traces (50 Hz): there is no accelerometer trace of a fallen bike to test with. */
class CrashStillTest {
    private val g = StillWindow.G

    private fun wave(t: Long, hz: Double, amp: Double) = (amp * sin(2 * PI * hz * t / 1000.0)).toFloat()

    /** Feeds [ms] of samples; true if it was still at any moment. */
    private fun StillWindow.feed(from: Long, ms: Long, stepMs: Long = 20, at: (Long) -> FloatArray): Boolean {
        var any = false
        for (t in from until from + ms step stepMs) { val v = at(t); add(t, v[0], v[1], v[2]); any = any || still }
        return any
    }

    @Test fun lyingQuietIsStillAfterTenSecondsNotBefore() {
        val w = StillWindow(10_000L)
        assertFalse(w.feed(1_000L, 9_900L) { floatArrayOf(g, 0f, 0f) })
        assertTrue(w.feed(10_900L, 1_000L) { floatArrayOf(g, 0f, 0f) })
    }

    @Test fun anEngineLeftRunningIsStill() {
        // Idle speeds from 1000 to 1800 rpm: 17-30 Hz, plus the half order of a single (8-15 Hz).
        for (hz in listOf(17.0, 20.0, 23.3, 27.0, 30.0)) {
            val w = StillWindow(10_000L)
            val shaken = { t: Long -> floatArrayOf(g + wave(t, hz, 4.0), wave(t, hz, 3.0), wave(t, hz / 2, 1.5)) }
            assertTrue("$hz Hz: sample by sample it would never be still", (0L until 500L step 20).any { kotlin.math.abs(shaken(it)[0] - g) > 0.6f })
            assertTrue("$hz Hz", w.feed(1_000L, 12_000L, at = shaken))
        }
    }

    @Test fun walkingWithThePhoneIsNotStill() {
        for (hz in listOf(1.6, 1.9, 2.1, 2.4)) {
            val w = StillWindow(10_000L)
            assertFalse("$hz steps/s", w.feed(1_000L, 30_000L) { t -> floatArrayOf(1f + wave(t, hz / 2, 1.5), g + wave(t, hz, 3.0), 1f) })
        }
    }

    @Test fun turningThePhoneInTheHandIsNotStill() {
        // Gravity stays 1 g all along: only its direction tells (30° there and back every 6 s).
        val w = StillWindow(10_000L)
        assertFalse(w.feed(1_000L, 30_000L) { t ->
            val a = Math.toRadians(30.0 * sin(2 * PI * t / 6_000.0))
            floatArrayOf((g * sin(a)).toFloat(), (g * cos(a)).toFloat(), 0f)
        })
    }

    @Test fun ridingIsNotStill() {
        // The engine as above plus the suspension's slow movement.
        val w = StillWindow(10_000L)
        assertFalse(w.feed(1_000L, 30_000L) { t -> floatArrayOf(wave(t, 23.0, 3.0), g + wave(t, 1.7, 2.0) + wave(t, 41.0, 3.0), 0f) })
    }

    @Test fun shakingBeyondTheLimitIsNotStill() {
        val w = StillWindow(10_000L)
        assertFalse(w.feed(1_000L, 20_000L) { t -> floatArrayOf(g + wave(t, 20.0, 9.0), 0f, 0f) })
    }

    @Test fun movingAgainEndsIt() {
        val w = StillWindow(10_000L)
        assertTrue(w.feed(1_000L, 11_000L) { floatArrayOf(g, 0f, 0f) })
        w.feed(12_000L, 600L) { floatArrayOf(g + 3f, 0f, 0f) }
        assertFalse(w.still)
    }

    @Test fun oneTwitchDoesNotEndIt() {
        val w = StillWindow(10_000L)
        assertTrue(w.feed(1_000L, 11_500L) { t -> if (t in 5_000L..5_300L) floatArrayOf(g + 4f, 0f, 0f) else floatArrayOf(g, 0f, 0f) })
    }

    @Test fun silenceFromTheSensorIsNotStillness() {
        val w = StillWindow(10_000L)
        w.feed(1_000L, 6_000L) { floatArrayOf(g, 0f, 0f) }
        assertFalse("a hole of 4 s", w.feed(11_000L, 5_000L) { floatArrayOf(g, 0f, 0f) })
        assertFalse("5 samples a second", StillWindow(10_000L).feed(1_000L, 30_000L, stepMs = 200) { floatArrayOf(g, 0f, 0f) })
    }

    @Test fun theLogSaysHowMuchItShook() {
        val w = StillWindow(10_000L)
        assertEquals("shaking ?", w.text())
        w.feed(1_000L, 12_000L) { t -> floatArrayOf(g + wave(t, 20.0, 2.0), 0f, 0f) }
        assertEquals("shaking 1.4 m/s² rms", w.text())
    }

    @Test fun aSlideBeforeTheBlowDoesNotBecomeTheRidingAttitude() {
        val ref = floatArrayOf(0f, g, 0f)
        val side = floatArrayOf(g, 0f, 0f)
        repeat(3_000 / 20) { CrashRules.follow(ref, side, 20L) }   // 3 s down and still at speed
        assertTrue("${CrashRules.angleDeg(ref, side)}°", CrashRules.angleDeg(ref, side) > 60.0)
        // A phone really moved in its mount is learnt in well under a minute, whatever the pause at the light.
        CrashRules.follow(ref, side, 120_000L)
        repeat(20_000 / 20) { CrashRules.follow(ref, side, 20L) }
        assertTrue(CrashRules.angleDeg(ref, side) < 10.0)
    }
}
