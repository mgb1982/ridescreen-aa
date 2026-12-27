package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** The speed that counts in a ride: no false maximum after a GPS cut, and nothing lost of a normal ride. */
class TripSpeedRuleTest {

    /** Feeds the rule like the recorder: [at] seconds, the receiver's [speed] (negative: none) and the [metres] since the last fix. */
    private class Ride {
        val rule = TripSpeedRule()
        var max = 0.0
        private var last = Double.NaN
        fun fix(at: Double, speed: Double, metres: Double = 0.0): Double {
            val dt = if (last.isNaN()) 0.0 else at - last
            last = at
            return rule.next(speed.takeIf { it >= 0 }, if (dt > 0) metres / dt else 0.0, dt).also { if (it > max) max = it }
        }
    }

    /** One fix a second at 10, 20 and 30 m/s, all measured; ends at t = 103. */
    private fun atThirty() = Ride().apply { fix(100.0, 0.0); for (i in 1..3) fix(100.0 + i, i * 10.0, i * 10.0) }

    // ── The iPhone's cases

    @Test fun workedOutSpeedsAfterACutNeverMakeTheMaximum() {
        val r = atThirty()
        assertEquals(30.0, r.max, 0.001)
        assertEquals(30.0, r.fix(123.0, -1.0, 1_190.0), 0.001)
        for (t in 124..130) assertEquals(30.0, r.fix(t.toDouble(), -1.0, 59.5), 0.001)
        assertEquals(30.0, r.max, 0.001)
    }

    @Test fun oneWildReadingAfterACutIsNotTheMaximum() {
        val r = atThirty()
        assertEquals(30.0, r.fix(123.0, 59.5, 1_000.0), 0.001)
        assertEquals(28.0, r.fix(124.0, 28.0, 28.0), 0.001)
        assertEquals(30.0, r.max, 0.001)
    }

    @Test fun threeWildReadingsAfterACutAreNotTheMaximum() {
        // 60 km/h, a cut, and 214, 212 and 210 km/h before the receiver settles.
        for (cut in listOf(5.0, 11.0, 20.0)) {
            val r = Ride(); r.fix(100.0, 0.0)
            listOf(8.0, 16.7, 16.7).forEachIndexed { i, v -> r.fix(101.0 + i, v, v) }
            listOf(59.4, 58.9, 58.3).forEachIndexed { i, v -> r.fix(103 + cut + i, v, if (i == 0) v * cut else v) }
            assertEquals(16.7, r.fix(106 + cut, 16.7, 16.7), 0.001)
            assertEquals("cut of $cut s", 16.7, r.max, 0.001)
        }
    }

    @Test fun aRealSpeedAfterATunnelCounts() {
        val r = atThirty()
        assertEquals("at once: near the last one", 35.0, r.fix(133.0, 35.0, 1_000.0), 0.001)
        assertEquals("slower is always possible", 4.0, r.fix(163.0, 4.0, 120.0), 0.001)
        assertEquals(4.0, r.fix(193.0, 33.0, 950.0), 0.001)
        assertEquals(4.0, r.fix(194.0, 33.0, 33.0), 0.001)
        assertEquals("measured three times in a row", 33.0, r.fix(195.0, 33.0, 33.0), 0.001)
        assertEquals(4.0, r.fix(225.0, 4.0, 120.0), 0.001)
        for (t in 255..258) assertEquals(4.0, r.fix(t.toDouble(), 38.0, if (t == 255) 1_100.0 else 38.0), 0.001)
        assertEquals("the fastest of the ride: five times", 38.0, r.fix(259.0, 38.0, 38.0), 0.001)
    }

    @Test fun workedOutSpeedsDoNotVouchForAWildOne() {
        val r = atThirty()
        assertEquals(5.0, r.fix(113.0, 5.0, 50.0), 0.001)
        for (t in 114..115) assertEquals(5.0, r.fix(t.toDouble(), -1.0, 60.0), 0.001)
        assertEquals(5.0, r.fix(116.0, 59.5, 59.5), 0.001)
        assertEquals(30.0, r.max, 0.001)
    }

    @Test fun aRideWithNoMeasuredSpeedStillHasOne() {
        val r = Ride(); r.fix(100.0, -1.0)
        for (i in 1..3) r.fix(100.0 + i, -1.0, 25.0)
        assertEquals(25.0, r.max, 0.001)
    }

    // ── Android: a fix every second, also standing still

    @Test fun itGoesDownToZeroAtARedLight() {
        val r = atThirty()
        r.fix(104.0, 22.0, 26.0); r.fix(105.0, 14.0, 18.0); r.fix(106.0, 6.0, 10.0); r.fix(107.0, 1.0, 3.0)
        for (t in 108..120) assertEquals(0.0, r.fix(t.toDouble(), 0.0, 0.0), 0.001)
    }

    /**
     * A 20 minute ride with traffic lights: true speeds, and the fixes a phone would give of it ([noise] metres of wander;
     * [repeats]: the receiver gives each position twice and then jumps two steps).
     */
    private fun simulated(seed: Long, noise: Double, repeats: Boolean, cruise: Double): Triple<Double, Double, Int> {
        val rnd = Random(seed)
        val rule = TripSpeedRule()
        var v = 0.0; var target = cruise; var x = 0.0; var wander = 0.0
        val px = ArrayList<Double>(); var trueMax = 0.0; var max = 0.0; var late = 0
        for (t in 0 until 1200) {
            if (t % 90 == 0) target = cruise * (0.6 + 0.4 * rnd.nextDouble())
            if (t % 90 == 70) target = 0.0
            v = if (v < target) minOf(target, v + 3.5) else maxOf(target, v - 5.0)
            x += v
            wander = 0.95 * wander + noise * 0.31 * rnd.nextGaussian()
            trueMax = maxOf(trueMax, v)
            val pos = if (repeats && t % 2 == 1) px.last() else x + wander
            px += pos
            val implied = if (t > 0) Math.abs(px[t] - px[t - 1]) else 0.0
            val longer = if (t >= 2) Math.abs(px[t] - px[t - 2]) / 2 else null
            val got = rule.next(maxOf(0.0, v + 0.3 * rnd.nextGaussian()), implied, if (t > 0) 1.0 else 0.0, longer)
            max = maxOf(max, got)
            if (Math.abs(got - v) > 5.0) late++
        }
        return Triple(trueMax, max, late)
    }

    @Test fun aNormalRideKeepsItsTopSpeed() {
        for (cruise in listOf(14.0, 25.0, 33.0, 55.0)) for (repeats in listOf(false, true)) for (noise in listOf(1.0, 4.0, 8.0)) for (seed in 1L..20L) {
            val (real, got, late) = simulated(seed, noise, repeats, cruise)
            val what = "cruise $cruise, repeats $repeats, noise $noise, seed $seed: real $real, got $got, late $late s"
            assertEquals(what, real, got, 1.5)
            assertTrue(what, late <= 1200 * 0.06)
        }
    }
}
