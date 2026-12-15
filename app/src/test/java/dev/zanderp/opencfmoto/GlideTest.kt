package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideTest {
    @Test
    fun theSpeedBetweenTwoFixes() {
        val a = Glide.Fix(41.0, 2.0, 0f, 0)
        val b = Glide.Fix(41.0 + 16.0 / 111_320.0, 2.0, 0f, 800)   // 16 m north in 0.8 s
        assertEquals(20.0, Glide.speed(a, b), 0.01)
        assertEquals(0.0, Glide.speed(a, b.copy(at = 100)), 0.0)      // too close in time
        assertEquals(0.0, Glide.speed(a, b.copy(at = 5_000)), 0.0)    // a gap, not a speed
        assertEquals(0.0, Glide.speed(a, Glide.Fix(41.01, 2.0, 0f, 800)), 0.0)   // a jump
    }

    @Test
    fun theFixIsCarriedOnAlongItsCourseButNotForLong() {
        val fix = Glide.Fix(41.0, 2.0, 90f, 1_000)   // heading east
        val half = Glide.carried(fix, 20.0, 1_500)
        assertEquals(41.0, half.first, 1e-7)
        assertEquals(10.0, Glide.meters(41.0, 2.0, half.first, half.second), 0.05)
        val late = Glide.carried(fix, 20.0, 9_000)
        assertEquals(30.0, Glide.meters(41.0, 2.0, late.first, late.second), 0.1)   // 1.5 s at most
        val before = Glide.carried(fix, 20.0, 500)
        assertEquals(0.0, Glide.meters(41.0, 2.0, before.first, before.second), 1e-6)
    }

    @Test
    fun theCourseTurnsTheShortWayRound() {
        assertEquals(20f, Glide.turn(350f, 10f), 1e-4f)
        assertEquals(-20f, Glide.turn(10f, 350f), 1e-4f)
        assertEquals(90f, Glide.turn(0f, 90f), 1e-4f)
    }

    @Test
    fun eachTickCoversPartOfTheWayAndNeverOvershoots() {
        val target = Glide.Fix(41.0, 2.0, 10f, 0)
        var shown = Glide.Fix(41.0 - 20.0 / 111_320.0, 2.0, 350f, 0)   // 20 m behind, course 20° off
        var last = Glide.meters(shown.lat, shown.lon, target.lat, target.lon)
        for (i in 1..10) {
            shown = Glide.step(shown, target, 0.0, i * Glide.TICK_MS)
            val d = Glide.meters(shown.lat, shown.lon, target.lat, target.lon)
            assertTrue(d < last)
            last = d
        }
        assertTrue(last < 0.5)
        assertTrue(kotlin.math.abs(Glide.turn(shown.bearing, 10f)) < 1f)
        // Riding at a steady 20 m/s the drawn point keeps up: it ends near the carried-on fix.
        var ride = Glide.Fix(41.0, 2.0, 0f, 0)
        val fix = Glide.Fix(41.0, 2.0, 0f, 0)
        for (i in 1..8) ride = Glide.step(ride, fix, 20.0, i * Glide.TICK_MS)
        val goal = Glide.carried(fix, 20.0, 800)
        assertTrue(Glide.meters(ride.lat, ride.lon, goal.first, goal.second) < 6.0)
        assertTrue(ride.lat > fix.lat)
    }
}
