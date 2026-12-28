// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Revs and speed heard instead of asked for: a pretend bike and adapter, on a pretend clock. */
class BikeFastTest {
    /** The bike: [rpm], [kmh] and [gas] at a moment, and how its 0x101 puts them. */
    private class Bike(
        val rpm: (Long) -> Double, val kmh: (Long) -> Double, val gas: (Long) -> Int = { 0 },
        val divide: Int = 4, val speaks: (Long) -> Boolean = { true }, val speedByte: (Double) -> Int = { it.toInt() },
    ) : BikeEar.Port {
        var t = 10_000L
        var mask = 0x7F8; var filter = 0x7E8
        var busy = false
        val told = ArrayList<String>()
        val log = ArrayList<String>()
        var box = BikeBox()
        val got = ArrayList<BikeFast.Heard>()
        val fast = BikeFast(this, { t }, { busy }, { log += it }, { box }, { box = it }, { got += it })

        override fun at(c: String): String {
            assertTrue(c, BikeEar.ALLOWED.matches(c)); told += c; t += 38
            if (c.startsWith("ATCM")) mask = c.drop(4).toInt(16)
            if (c.startsWith("ATCF")) filter = c.drop(4).toInt(16)
            return "OK"
        }

        override fun monitor(ms: Long, busy: () -> Boolean, onLine: (String) -> Boolean): Boolean {
            val until = t + ms
            while (t < until && !busy()) {
                t++
                // More than one of the fast ones at a time, and the adapter chokes without a word.
                val now = said().filter { (id, _) -> id and mask == filter and mask }
                if (now.count { it.first < 0x200 } < 2) for ((id, d) in now) if (id and mask == filter and mask && onLine("%03X%s".format(id, d))) { t += 40; return true }
            }
            t += 40
            return true
        }

        private fun said(): List<Pair<Int, String>> {
            val r = ArrayList<Pair<Int, String>>()
            if (speaks(t) && t % 10 == 1L) {
                val n = (rpm(t) * divide).toInt()
                r += 0x101 to "%04X%02X%02X0E1C0091".format(n, speedByte(kmh(t)), gas(t))
                r += 0x12C to "%04X%04X00000099".format((kmh(t) * 18).toInt(), (kmh(t) * 18).toInt())
                r += 0x12A to "0000000900000099"
            }
            if (t % 10_000 == 500L) r += 0x461 to "076206510C691057"
            if (t % 10_000 == 1_500L) r += 0x461 to "0762010900690C00"
            return r
        }

        /** A stretch and the questions after it, as the live reader does them. */
        fun round() { fast.listen(); t += 38; val r = rpm(t); t += 38; val v = kmh(t); t += 38; fast.compare(Math.floor(r), Math.floor(v), 8.0 + gas(t) * 0.7) }
    }

    @Test fun onlyTheEngineAndTheTyresPass() {
        val known = listOf(0x100, 0x101, 0x110, 0x111, 0x113, 0x115, 0x118, 0x12A, 0x12C, 0x202, 0x212, 0x213, 0x222, 0x22A, 0x232, 0x240, 0x460, 0x461, 0x466, 0x7E8)
        assertEquals(listOf(0x101, 0x461), known.filter(BikeFast::passes))
    }

    @Test fun theMessageAsTheBikeSaysIt() {
        val f = BikeFast.frame("1B8B321D0CC00B91", 7)!!
        assertEquals(1762.75, f.rpm, 0.0); assertEquals(50.0, f.kmh, 0.0); assertEquals(29, f.gas)
        assertNull(BikeFast.frame("1B8B32", 7)); assertNull(BikeFast.frame("1B8B321D0CC00BZZ", 7))
    }

    private fun upAndDown(t: Long, top: Int): Long = (t % (2 * top)).let { if (it < top) it else 2 * top - it }

    @Test fun aRide() {
        val b = Bike({ 1_800 + 40.0 * upAndDown(it / 100, 60) }, { 20.0 + upAndDown(it / 300, 30) }, { upAndDown(it / 200, 30).toInt() })
        repeat(3) { b.round() }
        assertTrue("nothing given before it is proven", b.got.isEmpty()); assertTrue(b.fast.trusted); assertTrue(b.fast.speedTrusted)
        val from = b.t
        while (b.t - from < 60_000) b.round()
        val secs = (b.t - from) / 1000.0
        assertTrue("${b.got.size / secs} a second", b.got.size / secs > 12)
        assertTrue("never more than a second without news", b.got.zipWithNext().all { (x, y) -> y.atMs - x.atMs < 1_000 })
        assertTrue("the speed with it", b.got.all { it.kmh != null }); assertTrue(b.fast.alive)
        assertNotNull("the throttle worked out", b.got.last().throttleRaw)
        assertEquals("the tyres are heard on the way", 1.62, b.box.values(b.t).frontBar!!, 0.0); assertNotNull(b.box.values(b.t).tripKm)
        assertNotNull(b.box.values(b.t).wheelA)
        assertEquals("the adapter is always left as the questions need it", BikeEar.CLOSE, b.told.takeLast(4))
    }

    /** At a traffic light two zeros prove nothing: once it moves, the engine is asked until the speed is proven. */
    @Test fun itsCoolantIsNotLost() {
        val b = Bike({ 3000.0 }, { 40.0 })
        repeat(12) { b.round(); assertEquals(88.05, b.box.values(b.t).coolantC!!, 0.01) }
        assertTrue(b.fast.trusted)
    }

    @Test fun theSpeedIsProvenMoving() {
        var moving = false
        val b = Bike({ 1_800.0 }, { if (moving) 30.0 else 0.0 })
        repeat(6) { b.round() }
        assertTrue(b.fast.trusted); assertFalse(b.fast.speedTrusted); assertTrue(b.got.isNotEmpty() && b.got.all { it.kmh == null })
        moving = true
        val from = b.t; b.fast.listen()
        assertTrue("it does not stay listening with an old speed: ${b.t - from}", b.t - from < 1_100)
        b.fast.compare(1_800.0, 30.0, null)
        repeat(3) { b.round() }
        assertTrue(b.fast.speedTrusted); assertEquals(30.0, b.got.last().kmh!!, 0.0)
    }

    /** A 368G counts the revs without the four. */
    @Test fun anotherBikeIsLeftAlone() {
        val b = Bike({ 1_700.0 }, { 40.0 }, divide = 1)
        repeat(8) { b.round() }
        assertFalse(b.fast.alive); assertTrue(b.got.isEmpty()); assertTrue(b.log.toString(), "not the same thing" in b.log.last())
        val v = Bike({ 3_000.0 }, { 40.0 }, speedByte = { 0x7F })
        repeat(30) { v.round() }
        assertFalse("nor one with something else where the speed is", v.fast.alive); assertTrue(v.got.all { it.kmh == null })
    }

    @Test fun whatStopsAgreeingIsNotBelieved() {
        var broken = false
        val b = Bike({ if (broken) 0.0 else 3_000.0 }, { 30.0 })
        repeat(5) { b.round() }
        assertTrue(b.fast.trusted)
        b.fast.listen(); b.fast.compare(6_000.0, 30.0, null)
        assertTrue("one may be a hard pull", b.fast.trusted)
        b.fast.listen(); b.fast.compare(6_000.0, 30.0, null)
        assertFalse("two in a row are not", b.fast.trusted)
        val n = b.got.size; b.round(); b.round(); assertEquals("and meanwhile it gives nothing", n, b.got.size)
        b.round(); b.round(); assertTrue(b.fast.trusted); assertTrue(b.got.size > n)
        broken = true; b.fast.listen(); b.fast.compare(3_000.0, 30.0, null)
        assertFalse("the engine is never taken for stopped on its word alone", b.fast.trusted)
    }

    @Test fun silenceAndTheEngineOff() {
        val b = Bike({ 1_800.0 }, { 0.0 }, speaks = { false })
        val from = b.t
        repeat(3) { b.round() }
        assertFalse(b.fast.alive); assertTrue("and it does not take long to see it", b.t - from < 6_000)
        val off = Bike({ 0.0 }, { 0.0 })
        repeat(60) { off.round() }
        assertTrue("with the engine off nothing is decided", off.fast.alive); assertFalse(off.fast.trusted)
    }

    @Test fun itGivesWayAtOnce() {
        val b = Bike({ 1_800.0 }, { 0.0 }); repeat(4) { b.round() }
        b.busy = true; val from = b.t; b.fast.listen()
        assertTrue(b.t - from < 600); assertEquals(BikeEar.CLOSE, b.told.takeLast(4))
    }

    @Test fun theThrottleOnlyWhenItFits() {
        val f = BikeFast.ThrottleFit()
        repeat(20) { f.add(3, 10.0) }; assertNull("always the same tells nothing", f.of(3))
        val g = BikeFast.ThrottleFit(); var first = 0
        for (i in 0..19) if (g.add(i, 8 + i * 0.7)) first++
        assertEquals(1, first); assertEquals(15.0, g.of(10)!!, 0.01)
        val bad = BikeFast.ThrottleFit(); for (i in 0..29) bad.add(i, if (i % 2 == 0) 5.0 else 60.0)
        assertNull(bad.of(10))
    }
}
