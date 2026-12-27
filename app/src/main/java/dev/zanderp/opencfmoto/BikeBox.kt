// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.os.SystemClock

/**
 * What one module of a Zontes 125X (0x461) tells another (0x460), which asks it for six values in turn, all of them every
 * ten seconds: "02 22 NN", answered "0L 62 NN data...". Found on Manel's bike on 27 Dec 2026 against a photo of its dash,
 * with air let out of the front tyre. The app only listens ([BikeEar]): it never asks. Not known on any other bike.
 *
 * 6: front (2 kPa a unit), front degrees C, rear (2 kPa a unit), rear degrees C, one byte not read yet. 2: total km.
 * 1: trip in tenths of a km, three bytes not read yet. 5, a guess from one sample with the tank just filled (28, 100, 63,
 * 421): its second byte would be the fuel in % and its last two the range in km. 3 and 4: not read yet. Low byte first.
 */
data class BikeBox(private val raw: Map<Int, Pair<Long, List<Int>>> = emptyMap()) {

    /** With one more message in, or the same object if it says nothing of this. [data] in hex, two digits a byte. */
    fun with(atMs: Long, id: Int, data: String): BikeBox {
        val n = valueIn(id, data) ?: return this
        val d = bytes(data)
        return BikeBox(raw + (n to (atMs to d.subList(3, d[0] + 1))))
    }

    /** What the dash can show, leaving out what was last said more than [FRESH_MS] ago. */
    fun values(nowMs: Long): Values {
        fun of(n: Int, size: Int) = raw[n]?.takeIf { nowMs - it.first in 0..FRESH_MS }?.second?.takeIf { it.size >= size }
        fun word(d: List<Int>, i: Int) = d[i] or (d[i + 1] shl 8)
        val tyres = of(TYRES, 4)
        // 0 and 255: a wheel sensor that says nothing, most likely.
        fun bar(i: Int) = tyres?.get(i)?.takeIf { it in 1..254 }?.let { it * 2 / 100.0 }
        fun degrees(i: Int) = tyres?.takeIf { it[i - 1] in 1..254 }?.get(i)?.toByte()?.toDouble()
        val fuel = of(5, 5)
        return Values(
            frontBar = bar(0), frontC = degrees(1), rearBar = bar(2), rearC = degrees(3),
            odoKm = of(2, 4)?.let { word(it, 0) or (word(it, 2) shl 16) }?.takeIf { it in 0..999_999 }?.toDouble(),
            tripKm = of(1, 2)?.let { word(it, 0) }?.takeIf { it != 0xFFFF }?.let { it / 10.0 },
            fuelPct = fuel?.get(1)?.takeIf { it <= 100 }?.toDouble(),
            rangeKm = fuel?.let { word(it, 3) }?.takeIf { it <= 2_000 }?.toDouble(),
        )
    }

    /** Everything as it came, for the log and the test screen: "6: 81 12 105 16 87". */
    fun rawText(): String = raw.toSortedMap().entries.joinToString("  ·  ") { (n, v) -> "$n: ${v.second.joinToString(" ")}" }
    fun rawOf(n: Int): List<Int>? = raw[n]?.second
    fun atMs(n: Int): Long? = raw[n]?.first
    val isEmpty: Boolean get() = raw.isEmpty()

    data class Values(
        val frontBar: Double?, val frontC: Double?, val rearBar: Double?, val rearC: Double?,
        val odoKm: Double?, val tripKm: Double?, val fuelPct: Double?, val rangeKm: Double?,
    ) {
        fun inMiles(): Values = copy(
            odoKm = odoKm?.let(::miles), tripKm = tripKm?.let(::miles), rangeKm = rangeKm?.let(::miles),
        )
        private fun miles(km: Double) = FmtCore.distanceValue(km * 1000.0, true)
        /** Rounded as it is drawn: the dash is painted again only when this changes. */
        fun signature(): String = listOf(frontBar to 100, rearBar to 100, frontC to 1, rearC to 1, odoKm to 1, tripKm to 10, fuelPct to 1, rangeKm to 1)
            .joinToString(",") { (v, k) -> v?.let { Math.round(it * k).toString() } ?: "-" }
    }

    companion object {
        const val ANSWERS = 0x461
        const val TYRES = 6
        val NUMBERS = 1..6
        /** Some twenty rounds: a tyre changes slowly, and the sensors of a parked bike go to sleep. */
        const val FRESH_MS = 200_000L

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
        fun now(): Values? = latest.takeIf { !it.isEmpty }?.values(SystemClock.elapsedRealtime())
    }
}
