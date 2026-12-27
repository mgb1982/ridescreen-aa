// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tyres, km and fuel a Zontes 125X says on its bus: what Manel's said on 27 Dec 2026, on a pretend clock. */
class BikeEarTest {
    private val said = mapOf(
        5 to "0762051C643FA501", 6 to "076206510C691057", 1 to "0762010900690C00", 2 to "0662025D0B0000", 3 to "0762030800000018", 4 to "066204721D0000",
    )

    private fun box() = said.entries.fold(BikeBox()) { b, (_, d) -> b.with(1_000, 0x461, d) }

    @Test fun readAsTheDashShowedThem() {
        val v = box().values(2_000)
        assertEquals(BikeBox.Values(1.62, 12.0, 2.10, 16.0, 2909.0, 0.9, 100.0, 421.0), v)
        assertEquals("162,210,12,16,2909,9,100,421", v.signature())
        assertEquals(1807.6, v.inMiles().odoKm!!, 0.1)
        assertEquals("the tyres stay in bar", 1.62, v.inMiles().frontBar!!, 0.0)
    }

    @Test fun oldValuesAreNotShown() {
        assertNotNull(box().values(1_000 + BikeBox.FRESH_MS).frontBar)
        val old = box().values(1_001 + BikeBox.FRESH_MS)
        assertTrue(listOf(old.frontBar, old.rearC, old.odoKm, old.fuelPct, old.rangeKm, old.tripKm).all { it == null })
    }

    @Test fun silentSensorsAndImpossibleValuesAreNotShown() {
        fun v(d: String) = BikeBox().with(0, 0x461, d).values(1)
        assertNull(v("076206000069FD57").frontBar); assertNull(v("076206000069FD57").frontC)
        assertEquals(-3.0, v("076206000069FD57").rearC!!, 0.0)
        assertNull(v("076206FFFFFFFFFF").rearBar)
        assertNull(v("0762051CFF3FFFFF").fuelPct); assertNull(v("0762051CFF3FFFFF").rangeKm)
        assertNull(v("066202FFFFFFFF").odoKm)
    }

    @Test fun questionsCutLinesAndOtherModulesSayNothing() {
        for ((id, d) in listOf(0x461 to "022301", 0x461 to "0762065", 0x461 to "076206510C69", 0x461 to "076207510C691057", 0x460 to "076206510C691057", 0x461 to "", 0x461 to "0762GG510C691057"))
            assertTrue(d, BikeBox().with(0, id, d).isEmpty)
    }

    /** The bike and the adapter: each command takes [atMs], and the clock only moves while something is being done. */
    private inner class Bike(
        val period: Long = 9_977, val phase: Long = 4_321, val module: Boolean = true, val answers: Boolean = true,
        val filters: Boolean = true, val monitors: Boolean = true, val atMs: Long = 25,
    ) : BikeEar.Port {
        var t = 100_000L
        var shift = 0L
        var pressure = 0x51
        val told = ArrayList<String>()
        val logs = ArrayList<String>()
        val monitored = ArrayList<Long>()
        var last = BikeBox()
        override fun at(c: String): String { assertTrue(c, BikeEar.ALLOWED.matches(c)); told += c; t += atMs; return "OK" }
        override fun monitor(ms: Long, busy: () -> Boolean, onLine: (String) -> Boolean): Boolean {
            if (!monitors) return false
            val from = t
            val until = t + ms
            while (t < until && !busy()) {
                t++
                if (!filters && t % 20 == 0L && onLine("1011B8B00000E1C0B91")) break
                if (!module) continue
                val at = Math.floorMod(t - phase - shift, period)
                if (at % 1_000 == 700L && onLine("461022301")) break
                val n = listOf(5, 6, 1, 2, 3, 4).getOrNull((at / 1_000).toInt())
                if (!answers || n == null || at % 1_000 != 0L) continue
                if (onLine("461" + if (n == 6) "076206%02X0C691057".format(pressure) else said[n]!!)) break
            }
            t += 30
            monitored += t - from
            return true
        }
        val ear = BikeEar(this, { t }, { false }, { logs += it }) { last = it }
        /** The live reader's loop: a round of the engine's values takes [round]. */
        fun ride(ms: Long, round: Long = 180) { val end = t + ms; while (t < end) { if (ear.msToWindow(round) == 0L) ear.listen(); t += round } }
        val now get() = last.values(t)
    }

    @Test fun everythingIsThereSoonWhereverTheRoundIs() {
        for (phase in 0L..9_900L step 300) {
            val b = Bike(phase = phase)
            b.ride(45_000)
            assertEquals("phase $phase: ${b.logs}", BikeBox.Values(1.62, 12.0, 2.10, 16.0, 2909.0, 0.9, 100.0, 421.0), b.now)
        }
    }

    @Test fun theNeedlesHardlyStopAndTheTyresComeEveryTwentySeconds() {
        val b = Bike()
        b.ride(60_000); b.monitored.clear()
        val told = b.told.size
        b.ride(600_000)
        assertTrue("goes: ${b.monitored.size}", b.monitored.size in 50..61)
        assertTrue("longest: ${b.monitored.max()}", b.monitored.max() < 800)
        assertTrue("listening ${b.monitored.sum()} ms of 600 000", b.monitored.sum() < 36_000)
        assertEquals("the same few commands each time", b.monitored.size * 9, b.told.size - told)
        b.pressure = 0x69
        b.ride(22_000)
        assertEquals(2.10, b.now.frontBar!!, 0.0)
    }

    @Test fun theEngineReadingsNeverGetOld() {
        for (phase in 0L..9_900L step 700) { val b = Bike(phase = phase); b.ride(300_000); assertTrue("${b.monitored.max()}", b.monitored.max() < 4_600) }
    }

    @Test fun foundAgainWhenTheRoundMoves() {
        val b = Bike(); b.ride(60_000)
        b.shift = 4_000; b.pressure = 0x69
        b.ride(110_000)
        assertEquals(b.logs.toString(), 2.10, b.now.frontBar!!, 0.0)
    }

    @Test fun aBikeWithoutThemLosesOneShortGo() {
        val b = Bike(module = false); b.ride(600_000)
        assertFalse(b.ear.alive); assertEquals(1, b.monitored.size); assertTrue(b.last.isEmpty)
        assertEquals(Long.MAX_VALUE, b.ear.msToWindow(100))
        assertEquals("the adapter is left as it was", BikeEar.CLOSE, b.told.takeLast(4))
    }

    @Test fun aModuleThatDoesNotSayThemIsAskedLittle() {
        val b = Bike(answers = false); b.ride(600_000)
        assertTrue(b.ear.alive); assertTrue("${b.monitored.size}", b.monitored.size <= 20)
    }

    @Test fun adaptersThatCannotAreLeftAlone() {
        val deaf = Bike(monitors = false); deaf.ride(60_000)
        assertFalse(deaf.ear.alive); assertEquals(BikeEar.CLOSE, deaf.told.takeLast(4))
        val all = Bike(filters = false); all.ride(60_000)
        assertFalse(all.ear.alive); assertTrue("${all.monitored}", all.monitored.sum() < 1_000)
    }

    @Test fun packsThatShowThem() {
        val p = DashPack.parse("""{"format":3,"id":"t","name":"T","night":{"layers":[{"type":"text","bind":"tyre_front_bar","decimals":2,"x":1,"y":20,"size":19,"color":"#ffffff"}]}}""")
        assertEquals(1, p.night.size)
        val d = DashboardMode.sampleNoObd().copy(bike = box().values(2_000))
        assertEquals(listOf(1.62, 2.1, 12.0, 16.0, 2909.0, 0.9, 100.0, 421.0),
            listOf("tyre_front_bar", "tyre_rear_bar", "tyre_front_c", "tyre_rear_c", "odo_km", "bike_trip_km", "fuel_pct", "range_km").map { DashPackRenderer.value(d, it) })
        assertTrue(DashPack.BIKE_BINDS.all { DashPackRenderer.value(d.copy(bike = null), it) == null })
    }
}
