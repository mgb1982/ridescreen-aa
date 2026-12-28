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

    /** What the engine and the brakes said, stopped and at idle; the last one, once a second. */
    private val bus = mapOf(
        0x101 to "1B8B00000E1C0B91", 0x110 to "000000000000B066", 0x111 to "7D001B8BB501B091", 0x118 to "02016A0000000000",
        0x12A to "0000000900004018", 0x12C to "0000000000004019", 0x212 to "1000930000009665", 0x222 to "1122334400081247",
    )
    private val values = BikeBox.Values(1.62, 12.0, 2.10, 16.0, 2909.0, 0.9, 100.0, 421.0, serviceKm = 3177.0, engineMin = 8.0, engineHours = 7538 / 60.0, avgL100 = 2.8, moduleC = 24.0, engineC = 87.0)

    private fun BikeBox.Values.engineOff() = copy(coolantC = null, volt = null, mapKpa = null, wheelA = null, wheelB = null)
    private fun box() = said.entries.fold(BikeBox()) { b, (_, d) -> b.with(1_000, 0x461, d) }

    @Test fun readAsTheDashShowedThem() {
        val v = box().values(2_000)
        assertEquals(values, v)
        assertEquals("162,210,12,16,2909,9,100,421,3177,8,1256,28,24,-,-,87,-,-,-,-,-", v.signature())
        assertEquals(1807.6, v.inMiles().odoKm!!, 0.1)
        assertEquals("the tyres stay in bar", 1.62, v.inMiles().frontBar!!, 0.0)
    }

    @Test fun whatTheEngineSaysToEveryone() {
        val b = bus.entries.fold(box()) { b, (id, d) -> b.with(1_000, id, d) }
        val v = b.values(2_000)
        assertEquals(88.05, v.coolantC!!, 0.01); assertEquals(14.7, v.volt!!, 0.0); assertEquals(72.4, v.mapKpa!!, 0.01)
        assertEquals("the rest stays as it was", values, v.engineOff())
        assertEquals(0.0, v.wheelA!!, 0.0)
        assertTrue(b.busText(), "12A=000000090000 " in b.busText() && b.busText().endsWith("222=00081247"))
        assertNull(b.values(1_001 + BikeBox.FRESH_MS).coolantC)
        assertTrue("0x115 is never kept", b.with(0, 0x115, "1122334455667788") === b)
        assertTrue("nor cut lines", b.with(0, 0x12A, "008D") === b)
    }

    /** Manel's ride of 27 Dec 2026, 23:52 to 00:01: checked against two photos of the dash. */
    @Test fun aWholeRide() {
        fun v(vararg d: String) = d.fold(BikeBox()) { b, x -> b.with(1_000, 0x461, x) }.values(1_001)
        for ((one, two) in listOf("0762012700660C00" to "066202600B0000", "0762013200650C00" to "066202610B0000", "0762013B00640C00" to "066202620B0000"))
            v(one, two).let { assertEquals("the next service stays where it is", 6086.0, it.odoKm!! + it.serviceKm!!, 0.0) }
        v("0762013B00640C00", "066202620B0000").let { assertEquals(5.9, it.tripKm!!, 0.0); assertEquals(2914.0, it.odoKm!!, 0.0) }
        for (d in listOf("0762051C643FA501", "0762051864 46EB01".replace(" ", ""), "0762051964 46D801".replace(" ", ""), "0762051A6446C501"))
            v(d).let { assertEquals("11.8 litres by the average", 11.8 / it.avgL100!! * 100, it.rangeKm!!, 1.0) }
        val moving = BikeBox().with(1_000, 0x12C, "0099009500001234")
        assertEquals(8.5, moving.values(1_001).wheelA!!, 0.01); assertEquals(8.28, moving.values(1_001).wheelB!!, 0.01)
        assertNull("the wheels are not kept for long", moving.values(17_000).wheelA)
        assertEquals("12C=009900950000", moving.busText(1_000)); assertEquals("only what has just been heard", "", moving.busText(1_001))
    }

    @Test fun theLineThatPutsTheWheelsBetweenTwoSpeeds() {
        assertEquals("bus · 8 km/h 150 ms before, 7 km/h 90 ms after · 2530, 2400 rpm · 12C=009900950000",
            ObdLive.Glance(8.0, 1_000, 2530.0, 1_150, "12C=009900950000").line(7.0, 1_240, 2400.0))
    }

    @Test fun fuelWorkedOutFromTheAirItDraws() {
        assertEquals("77.6 % at 6868 rpm", 2.16, FuelUse.litresPerHour(77.6, 6868.0), 0.02)
        val f = FuelUse(); var t = 1_000L
        repeat(1_000) { f.add(t, 77.6, 6868.0, 62.0); t += 200 }
        assertEquals(3.49, f.live(t)!!, 0.03); assertEquals(3.49, f.ride()!!, 0.03)
        repeat(100) { f.add(t, 25.0, 1500.0, 0.0); t += 200 }
        assertNull("stopped", f.live(t)); assertTrue(f.ride()!! > 3.49)
        assertNull("nothing read any more", f.live(t + 10_000))
        val g = FuelUse(); g.add(1_000, 50.0, 3000.0, 60.0); g.add(601_000, 50.0, 3000.0, 60.0)
        assertNull("a gap is not a ride", g.ride())
    }

    @Test fun theFuelIsOnlyWorkedOutForAnEngineOfKnownSize() {
        assertEquals(0.125, FuelUse.engineLitres(BikePicker.Model.Z125V, null)!!, 0.0)
        assertEquals(0.150, FuelUse.engineLitres(BikePicker.Model.Z150X, "21340")!!, 0.0)
        assertEquals(0.125, FuelUse.engineLitres(BikePicker.Model.OTHER, "21340")!!, 0.0)
        assertNull(FuelUse.engineLitres(BikePicker.Model.Z368G, "21334"))
        assertNull(FuelUse.engineLitres(null, "37504"))
        val f = FuelUse(); f.engine = null
        for (i in 1..200) f.add(i * 250L, 50.0, 6000.0, 60.0)
        assertNull(f.ride()); assertNull(f.live(50_000))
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
        val filters: Boolean = true, val monitors: Boolean = true, val atMs: Long = 25, val engine: Boolean = true, val glances: Boolean = true,
    ) : BikeEar.Port {
        var t = 100_000L
        var shift = 0L
        var pressure = 0x51
        val told = ArrayList<String>()
        val logs = ArrayList<String>()
        val monitored = ArrayList<Long>()
        var last = BikeBox()
        private var mask = 0x7F8; private var filter = 0x7E8
        private fun passes(id: Int) = id and mask == filter and mask
        override fun at(c: String): String {
            assertTrue(c, BikeEar.ALLOWED.matches(c)); told += c
            if (c.startsWith("ATCM")) mask = c.drop(4).toInt(16)
            if (c.startsWith("ATCF")) filter = c.drop(4).toInt(16)
            t += atMs; return "OK" }
        override fun monitor(ms: Long, busy: () -> Boolean, onLine: (String) -> Boolean): Boolean {
            if (!monitors) return false
            assertTrue("listening without the identifiers", told.lastIndexOf("ATH1") > told.lastIndexOf("ATH0") && told.lastIndexOf("ATCAF0") > told.lastIndexOf("ATCAF1"))
            val from = t
            val until = t + ms
            while (t < until && !busy()) {
                t++
                // one adapter chokes without a word when more than one of the fast ones is let through.
                val frame = if (bus.keys.count { it < 0x200 && passes(it) } > 1) null else bus.entries.firstOrNull { (id, _) -> passes(id) && t % (if (id > 0x200) 100 else 10) == (id % 10).toLong() }
                if (engine && frame != null && onLine("%03X".format(frame.key) + frame.value)) break
                if (!passes(0x461)) continue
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
        val ear = BikeEar(this, { t }, { false }, { logs += it }, glances = glances) { last = it }
        /** The live reader's loop: a round of the engine's values takes [round]. */
        fun ride(ms: Long, round: Long = 180) { val end = t + ms; while (t < end) { if (ear.msToWindow(round) == 0L) { ear.listen(); assertEquals("the adapter is left as the engine needs it", BikeEar.CLOSE, told.takeLast(4)) }; t += round } }
        val now get() = last.values(t)
    }

    @Test fun everythingIsThereSoonWhereverTheRoundIs() {
        for (phase in 0L..9_900L step 300) {
            val b = Bike(phase = phase)
            b.ride(45_000)
            val v = b.now
            assertEquals("phase $phase: ${b.logs}", BikeBox.Values(1.62, 12.0, 2.10, 16.0, 2909.0, 0.9, 100.0, 421.0),
                BikeBox.Values(v.frontBar, v.frontC, v.rearBar, v.rearC, v.odoKm, v.tripKm, v.fuelPct, v.rangeKm))
            b.ride(60_000)
            assertEquals("phase $phase: ${b.logs}", values, b.now.engineOff())
            assertEquals(88.05, b.now.coolantC!!, 0.01); assertEquals(14.7, b.now.volt!!, 0.0)
        }
    }

    @Test fun nothingIsEverMissingOnceHeard() {
        val b = Bike(); b.ride(120_000)
        repeat(600) { b.ride(1_000); assertEquals("${b.t}", values, b.now.engineOff()); assertNotNull(b.now.mapKpa); assertNotNull("the wheels are never blank", b.now.wheelA) }
    }

    @Test fun onlyTheTyresWhenToldSo() {
        val b = Bike(glances = false); b.ride(300_000)
        assertFalse(b.ear.isGlancing); assertEquals(values, b.now)
        assertTrue(b.told.none { it == "ATCF12C" || it == "ATCF212" })
    }

    @Test fun withoutTheEnginesFramesTheTyresGoOn() {
        val b = Bike(engine = false); b.ride(300_000)
        assertTrue(b.ear.alive); assertEquals(values, b.now)
        assertEquals("tried a few times", 6, b.told.count { it == "ATCF12C" })
    }

    @Test fun theNeedlesHardlyStopAndTheTyresComeEveryTwentySeconds() {
        val b = Bike()
        b.ride(60_000); b.monitored.clear()
        val told = b.told.size
        b.ride(600_000)
        assertTrue("goes: ${b.monitored.size}", b.monitored.size in 150..183)
        assertTrue("longest: ${b.monitored.max()}", b.monitored.max() < 800)
        assertTrue("listening ${b.monitored.sum()} ms of 600 000", b.monitored.sum() < 45_000)
        assertEquals("the same few commands each time", b.monitored.size / 3 * 13, b.told.size - told)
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
        val all = d.copy(bike = DashboardMode.sampleNoObd().bike ?: values.copy(coolantC = 88.0, volt = 14.7, mapKpa = 70.0, wheelA = 0.0, wheelB = 0.0, liveL100 = 3.4, rideL100 = 2.9))
        assertTrue(DashPack.BIKE_BINDS.all { DashPackRenderer.value(all, it) != null })
        assertTrue(DashPack.BIKE_BINDS.all { DashPackRenderer.value(d.copy(bike = null), it) == null })
    }
}
