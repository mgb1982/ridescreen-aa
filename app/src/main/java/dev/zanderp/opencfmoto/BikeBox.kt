// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.os.SystemClock

/**
 * What one module of a Zontes 125X (0x461) tells another (0x460), which asks it for six values in turn, all of them every
 * ten seconds: "02 22 NN", answered "0L 62 NN data...". Found on Manel's bike on 27 Dec 2026 against a photo of its dash,
 * with air let out of the front tyre. The app only listens ([BikeEar]): it never asks. Not known on any other bike.
 *
 * Sure, checked against something else: 6 = front (2 kPa a unit), front degrees C, rear, rear degrees C. 2 = total km. 1 =
 * trip in tenths of a km. 3 = minutes since the engine started. Low byte first.
 * Guesses from one or two samples, shown only because this is a test: 5 = average use in tenths of l/100 km, fuel in %,
 * another average, range in km (28, 100, 63, 421 with the tank just filled). 1, last three bytes = a second trip. 3, last
 * byte = air. 4 = minutes the engine has run in its life. 6, last byte = engine temperature.
 *
 * And what the engine and the brakes say to everyone all the time ([with] keeps the last of each, [BUS]): 101 = rpm / 4 and
 * coolant in tenths of a kelvin, sure; 212 = volts in tenths and 118 = intake pressure, guesses; the rest, not known yet.
 */
data class BikeBox(
    private val raw: Map<Int, Pair<Long, List<Int>>> = emptyMap(),
    private val bus: Map<Int, Pair<Long, List<Int>>> = emptyMap(),
) {

    /** With one more message in, or the same object if it says nothing of this. [data] in hex, two digits a byte. */
    fun with(atMs: Long, id: Int, data: String): BikeBox {
        if (id in BUS) return if (isBus(id, data)) copy(bus = bus + (id to (atMs to bytes(data)))) else this
        val n = valueIn(id, data) ?: return this
        val d = bytes(data)
        return copy(raw = raw + (n to (atMs to d.subList(3, d[0] + 1))))
    }

    /** What the dash can show, leaving out what was last said more than [FRESH_MS] ago. */
    fun values(nowMs: Long): Values {
        fun of(n: Int, size: Int) = raw[n]?.takeIf { nowMs - it.first in 0..FRESH_MS }?.second?.takeIf { it.size >= size }
        fun word(d: List<Int>, i: Int) = d[i] or (d[i + 1] shl 8)
        val tyres = of(TYRES, 4)
        // 0 and 255: a wheel sensor that says nothing, most likely.
        fun bar(i: Int) = tyres?.get(i)?.takeIf { it in 1..254 }?.let { it * 2 / 100.0 }
        fun degrees(i: Int) = tyres?.takeIf { it[i - 1] in 1..254 }?.get(i)?.toByte()?.toDouble()
        fun long(d: List<Int>, i: Int) = word(d, i) or (word(d, i + 2) shl 16)
        fun frame(id: Int) = bus[id]?.takeIf { nowMs - it.first in 0..FRESH_MS }?.second
        fun high(d: List<Int>, i: Int) = (d[i] shl 8) or d[i + 1]
        val fuel = of(5, 5)
        val trip = of(1, 5)
        val since = of(3, 5)
        return Values(
            frontBar = bar(0), frontC = degrees(1), rearBar = bar(2), rearC = degrees(3),
            odoKm = of(2, 4)?.let { long(it, 0) }?.takeIf { it in 0..999_999 }?.toDouble(),
            tripKm = of(1, 2)?.let { word(it, 0) }?.takeIf { it != 0xFFFF }?.let { it / 10.0 },
            fuelPct = fuel?.get(1)?.takeIf { it <= 100 }?.toDouble(),
            rangeKm = fuel?.let { word(it, 3) }?.takeIf { it <= 2_000 }?.toDouble(),
            trip2Km = trip?.let { word(it, 2) or (it[4] shl 16) }?.takeIf { it != 0xFFFFFF }?.let { it / 10.0 },
            engineMin = since?.let { long(it, 0) }?.takeIf { it in 0..100_000 }?.toDouble(),
            engineHours = of(4, 4)?.let { long(it, 0) }?.takeIf { it in 0..6_000_000 }?.let { it / 60.0 },
            avgL100 = fuel?.get(0)?.takeIf { it in 1..254 }?.let { it / 10.0 },
            avg2L100 = fuel?.get(2)?.takeIf { it in 1..254 }?.let { it / 10.0 },
            airC = since?.get(4)?.takeIf { it != 0xFF }?.toByte()?.toDouble(),
            engineC = of(TYRES, 5)?.get(4)?.takeIf { it in 1..254 }?.toDouble(),
            coolantC = frame(0x101)?.let { high(it, 4) / 10.0 - 273.15 }?.takeIf { it in -50.0..200.0 },
            volt = frame(0x212)?.get(2)?.takeIf { it in 1..254 }?.let { it / 10.0 },
            mapKpa = frame(0x118)?.let { high(it, 1) / 5.0 }?.takeIf { it in 1.0..400.0 },
        )
    }

    /** Everything as it came, for the log and the test screen: "6: 81 12 105 16 87". */
    fun rawText(): String = raw.toSortedMap().entries.joinToString("  ·  ") { (n, v) -> "$n: ${v.second.joinToString(" ")}" }
    fun rawOf(n: Int): List<Int>? = raw[n]?.second
    fun atMs(n: Int): Long? = raw[n]?.first
    val isEmpty: Boolean get() = raw.isEmpty()
    fun hasBus(id: Int): Boolean = id in bus
    /** The frames not worked out yet, bytes as they are: "110=000000000000B066 12A=...". Without the counter and the check, nor the half of 0x222 that never changes: it could tell a bike from another. */
    fun busText(): String = bus.toSortedMap().entries.joinToString(" ") { (id, v) -> "%03X=".format(id) + v.second.take(if (id in COUNTED) 6 else 8).drop(if (id == 0x222) 4 else 0).joinToString("") { "%02X".format(it) } }

    data class Values(
        val frontBar: Double?, val frontC: Double?, val rearBar: Double?, val rearC: Double?,
        val odoKm: Double?, val tripKm: Double?, val fuelPct: Double?, val rangeKm: Double?,
        val trip2Km: Double? = null, val engineMin: Double? = null, val engineHours: Double? = null,
        val avgL100: Double? = null, val avg2L100: Double? = null, val airC: Double? = null, val engineC: Double? = null,
        val coolantC: Double? = null, val volt: Double? = null, val mapKpa: Double? = null,
        /** Not said by the bike: worked out by the app ([FuelUse]). */
        val liveL100: Double? = null, val rideL100: Double? = null,
    ) {
        fun inMiles(): Values = copy(
            odoKm = odoKm?.let(::miles), tripKm = tripKm?.let(::miles), rangeKm = rangeKm?.let(::miles), trip2Km = trip2Km?.let(::miles),
        )
        private fun miles(km: Double) = FmtCore.distanceValue(km * 1000.0, true)
        /** Rounded as it is drawn: the dash is painted again only when this changes. */
        fun signature(): String = listOf(frontBar to 100, rearBar to 100, frontC to 1, rearC to 1, odoKm to 1, tripKm to 10, fuelPct to 1, rangeKm to 1,
            trip2Km to 10, engineMin to 1, engineHours to 10, avgL100 to 10, avg2L100 to 10, airC to 1, engineC to 1, coolantC to 10, volt to 10, mapKpa to 1,
            liveL100 to 10, rideL100 to 10)
            .joinToString(",") { (v, k) -> v?.let { Math.round(it * k).toString() } ?: "-" }
    }

    companion object {
        const val ANSWERS = 0x461
        const val TYRES = 6
        val NUMBERS = 1..6
        /** Some twenty rounds: a tyre changes slowly, and the sensors of a parked bike go to sleep. */
        const val FRESH_MS = 200_000L
        /** What is said to everyone ten or more times a second, and worth a look. Never 0x115: it is always the same and may tell a bike from another. */
        val BUS = setOf(0x101, 0x110, 0x111, 0x118, 0x12A, 0x12C, 0x212, 0x222)
        /** Their last two bytes only count and check. */
        private val COUNTED = setOf(0x101, 0x110, 0x111, 0x12A, 0x12C, 0x212)

        private fun isBus(id: Int, data: String) = id in BUS && data.length == 16 && -1 !in bytes(data)

        private fun bytes(data: String) = data.chunked(2).map { it.toIntOrNull(16) ?: -1 }

        /** Which of the six this message brings; null if it is something else or is cut short. */
        fun valueIn(id: Int, data: String): Int? {
            if (id != ANSWERS || data.length % 2 != 0) return null
            val d = bytes(data)
            if (d.size < 4 || -1 in d || d[0] !in 3 until d.size || d[1] != 0x62 || d[2] !in NUMBERS) return null
            return d[2]
        }

        /** The last thing the bike said, for the dash and the screen; kept while the adapter reconnects. */
        @Volatile var latest: BikeBox = BikeBox()
        fun now(): Values? = latest.takeIf { !it.isEmpty }?.let { box ->
            val t = SystemClock.elapsedRealtime()
            box.values(t).copy(liveL100 = FuelUse.latest.live(t), rideL100 = FuelUse.latest.ride())
        }
    }
}

/**
 * Fuel worked out from what the engine already answers (absolute load, revs and speed): the air each cylinder draws, and
 * 14.7 grams of air for each one of fuel. It does not know when the injection is cut or the mixture is rich, so it is an
 * estimate, to be compared with the dash and with the petrol pump. Only for one engine: [LITRES].
 */
internal class FuelUse {
    private var atMs = 0L
    private var litres = 0.0; private var km = 0.0
    private var lastLitres = 0.0; private var lastKm = 0.0     // of the last few seconds

    @Synchronized fun add(nowMs: Long, absLoadPct: Double?, rpm: Double?, kmh: Double?) {
        val dt = nowMs - atMs; atMs = nowMs
        if (absLoadPct == null || rpm == null || kmh == null || dt !in 1..MAX_GAP_MS) return
        val l = litresPerHour(absLoadPct, rpm) * dt / 3_600_000.0
        val d = kmh * dt / 3_600_000.0
        litres += l; km += d
        val keep = Math.exp(-dt / SMOOTH_MS)
        lastLitres = lastLitres * keep + l; lastKm = lastKm * keep + d
    }

    /** Null at walking pace: per 100 km it would be a silly number. */
    @Synchronized fun live(nowMs: Long): Double? =
        if (nowMs - atMs > MAX_GAP_MS || lastKm < SMOOTH_MS / 3_600_000.0 * 8) null else (lastLitres / lastKm * 100).coerceAtMost(99.0)
    @Synchronized fun ride(): Double? = if (km < 0.3) null else litres / km * 100
    @Synchronized fun line(): String = String.format(java.util.Locale.US, "fuel worked out: %.3f l in %.2f km", litres, km)

    companion object {
        const val LITRES = 0.125
        private const val MAX_GAP_MS = 3_000L
        private const val SMOOTH_MS = 3_000.0
        fun litresPerHour(absLoadPct: Double, rpm: Double): Double = absLoadPct / 100 * 1.184 * LITRES * rpm / 2 / 14.7 * 60 / 745
        /** Of this run of the app; the reader starts again with each connection, this doesn't. */
        val latest = FuelUse()
    }
}
