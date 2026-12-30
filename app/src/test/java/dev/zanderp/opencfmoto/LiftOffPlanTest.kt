// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.LiftOffPlan.Cam
import dev.zanderp.opencfmoto.LiftOffPlan.Part
import dev.zanderp.opencfmoto.LiftOffPlan.Spot
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiftOffPlanTest {
    private val home = Spot(41.39, 2.17)
    /** Some 60 km with bends, from the bike. */
    private val road = (0..400).map { Spot(41.39 + it * 0.0012, 2.17 + 0.04 * sin(it / 25.0) + it * 0.0004) }

    @Test fun theTimesGoOneAfterAnother() {
        val t = LiftOffPlan.Times(team = false, filmMs = 9_000)
        assertEquals(Part.BOOT, t.at(0).part)
        assertEquals(Part.CHECK, t.at(LiftOffPlan.BOOT_MS).part)
        assertEquals(LiftOffPlan.BOOT_MS + LiftOffPlan.CHECK_MS, t.start(Part.GLOBE))
        assertEquals(Part.FILM, t.at(t.start(Part.FILM)).part)
        assertEquals(Part.OUT, t.at(t.total - 1).part)
        assertEquals(Part.DONE, t.at(t.total).part)
        assertEquals(t.total + LiftOffPlan.TEAM_MS, LiftOffPlan.Times(true, 9_000).total)
    }

    @Test fun itIsOnlyForAStoppedBike() {
        assertFalse(LiftOffPlan.moving(null)); assertFalse(LiftOffPlan.moving(3.0)); assertTrue(LiftOffPlan.moving(5.0))
    }

    @Test fun theGlobeAndTheFilmHaveTheSameScaleWhereTheyMeet() {
        val r = LiftOffPlan.radiusAt(LiftOffPlan.FROM_ZOOM, 41.39)
        assertEquals(LiftOffPlan.EARTH_M / r, LiftOffPlan.metresPerPixel(LiftOffPlan.FROM_ZOOM, 41.39), 20.0)
    }

    @Test fun theSunIsWhereItShould() {
        val (lat, lon) = LiftOffPlan.sunAt(1_798_632_000_000)   // 30 Dec 2026, 12:00 UTC
        assertEquals(-23.2, lat, 0.6); assertEquals(0.6, lon, 1.5)
        val (june, _) = LiftOffPlan.sunAt(1_781_956_800_000)    // 20 Jun 2026
        assertEquals(23.4, june, 0.3)
    }

    private fun turn(a: Cam, b: Cam) = abs(LiftOffPlan.short(b.bearing - a.bearing))
    /** How far the ground goes from one picture to the next, in pixels. */
    private fun slide(a: Cam, b: Cam): Double {
        val m = LiftOffPlan.metresPerPixel(minOf(a.zoom, b.zoom), a.lat)
        return hypot((b.lat - a.lat) * 111_195, (b.lon - a.lon) * 111_195 * cos(Math.toRadians(a.lat))) / m
    }

    @Test fun withoutARouteItFallsOnTheBikeAndEndsLookingWhereItLooks() {
        val c = LiftOffPlan.cameras(home, 73.0, null)
        assertEquals(LiftOffPlan.filmMs(false) * LiftOffPlan.FPS / 1000, c.size.toLong())
        assertEquals(LiftOffPlan.FROM_ZOOM, c.first().zoom, 1e-6)
        assertEquals(0.0, c.first().tilt, 1e-6)
        assertTrue(c.all { it.onRider && it.lat == home.lat })
        assertEquals(73.0, c.last().bearing, 0.5)
        for ((a, b) in c.zipWithNext()) { assertTrue(turn(a, b) < 8); assertTrue(abs(b.zoom - a.zoom) < 0.3); assertTrue(b.bearing in 0.0..360.0) }
    }

    @Test fun withARouteItFliesItBackToTheBikeWithoutJumps() {
        assertTrue(LiftOffPlan.flyable(home, road))
        val c = LiftOffPlan.cameras(home, 0.0, road)
        assertEquals(LiftOffPlan.filmMs(true) * LiftOffPlan.FPS / 1000, c.size.toLong())
        val atEnd = c[(LiftOffPlan.DIVE_MS * LiftOffPlan.FPS / 1000).toInt()]
        assertTrue(LiftOffPlan.metres(Spot(atEnd.lat, atEnd.lon), road.last()) < 500)
        assertTrue(LiftOffPlan.metres(Spot(c.last().lat, c.last().lon), home) < 1)
        c.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue("turn at $i: ${turn(a, b)}", turn(a, b) < 9)
            assertTrue("slide at $i: ${slide(a, b)}", slide(a, b) < 60)
            assertTrue("zoom at $i", abs(b.zoom - a.zoom) < 0.3)
        }
    }

    @Test fun theWelcomeGreetsFirstAndItsGreetingCanGrow() {
        val t = LiftOffPlan.Times(team = true, filmMs = 7_000, hello = true)
        assertEquals(Part.HELLO, t.at(0).part)
        assertEquals(Part.GLOBE, t.at(LiftOffPlan.HELLO_MS).part)
        assertEquals(LiftOffPlan.HELLO_MS + LiftOffPlan.GLOBE_MS, t.start(Part.FILM))
        val before = t.total
        t.helloMs += 1_000
        assertEquals(Part.HELLO, t.at(LiftOffPlan.HELLO_MS).part)
        assertEquals(before + 1_000, t.total)
        assertEquals(Part.DONE, t.at(t.total).part)
    }

    @Test fun theWelcomeFallsOnTheBikeWithoutJumps() {
        val c = LiftOffPlan.cameras(home, 250.0, null, hello = true)
        assertEquals((LiftOffPlan.HELLO_DIVE_MS * LiftOffPlan.HELLO_FPS / 1000).toInt() + (LiftOffPlan.HELLO_ORBIT_MS * LiftOffPlan.HELLO_FPS / 1000).toInt(), c.size)
        assertEquals(250.0, c.last().bearing, 0.5)
        for ((a, b) in c.zipWithNext()) { assertTrue("${turn(a, b)}", turn(a, b) < 8); assertTrue("${b.zoom - a.zoom}", abs(b.zoom - a.zoom) < 0.45) }
    }

    @Test fun theWelcomeIsForSettingOffAndNotForACutOnTheWay() {
        assertTrue(LiftOffPlan.greets(null, null, null)); assertTrue(LiftOffPlan.greets(0.0, 40.0, null))
        assertFalse(LiftOffPlan.greets(30.0, 40.0, null)); assertFalse(LiftOffPlan.greets(0.0, 5_000.0, null))
        assertFalse(LiftOffPlan.greets(0.0, 0.0, 60_000)); assertTrue(LiftOffPlan.greets(0.0, 0.0, 3_600_000))
    }

    @Test fun theWelcomesPicturesAreMadeEveryOtherOneFirst() {
        assertEquals(listOf(0, 2, 4, 1, 3), LiftOffPlan.order(5, true).toList())
        assertEquals(listOf(0, 1, 2), LiftOffPlan.order(3, false).toList())
    }

    @Test fun theFilmsOfTheLastPlacesAreKept() {
        val dir = java.nio.file.Files.createTempDirectory("films").toFile()
        try {
            fun shots(b: Int) = Array<ByteArray?>(3) { byteArrayOf(b.toByte(), it.toByte()) }
            val now = 1_800_000_000_000
            LiftOffStore(dir, home, now).save(800, 416, 14, shots(1))
            val near = Spot(home.lat + 0.0004, home.lon)
            assertEquals(1, LiftOffStore(dir, near, now + 1_000).load(800, 416, 14, 3)!![2][0].toInt())
            assertEquals(null, LiftOffStore(dir, Spot(home.lat + 0.002, home.lon), now).load(800, 416, 14, 3))
            assertEquals(null, LiftOffStore(dir, home, now).load(1024, 464, 14, 3))
            assertEquals(null, LiftOffStore(dir, home, now + 100L * 86_400_000).load(800, 416, 14, 3))
            for (i in 1..6) LiftOffStore(dir, Spot(40.0 + i, 0.0), now + i * 10_000).save(800, 416, 14, shots(i))
            assertEquals(4, dir.listFiles()!!.size)
            assertEquals(6, LiftOffStore(dir, Spot(46.0, 0.0), now + 70_000).load(800, 416, 14, 3)!![0][0].toInt())
        } finally { dir.deleteRecursively() }
    }

    @Test fun shortOrFarRoutesAreNotFlown() {
        assertFalse(LiftOffPlan.flyable(home, null))
        assertFalse(LiftOffPlan.flyable(home, road.take(8)))
        assertFalse(LiftOffPlan.flyable(Spot(43.0, -3.0), road))
    }

    @Test fun itStartsWhenTheRestWillBeReadyInTime() {
        assertFalse(LiftOffPlan.ready(5, 180, 10.0, 12_000))
        assertTrue(LiftOffPlan.ready(20, 180, 60.0, 12_000))
        assertFalse(LiftOffPlan.ready(20, 180, 300.0, 12_000))
        assertTrue(LiftOffPlan.ready(180, 180, 900.0, 0))
    }

    @Test fun theSoundLastsAsTheFilmAndIsNeverCut() {
        val t = LiftOffPlan.Times(true, 9_000)
        val s = LiftOffSound.make(t, 6, 4)
        assertEquals(t.total * LiftOffSound.RATE / 1000, s.size.toLong())
        val top = s.maxOf { abs(it.toInt()) }
        assertTrue("$top", top in 12_000..28_000)
        assertEquals(0, s.last().toInt())
    }
}
