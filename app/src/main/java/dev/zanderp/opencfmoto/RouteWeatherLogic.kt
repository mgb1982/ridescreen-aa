// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "The weather on the route": which points of a route are looked up, when the rider passes each, what counts as rain
 * and which point heads the card. Pure maths (epoch milliseconds, no Android types) so it is unit tested; the same
 * rules as the iPhone app's WeatherLogic.swift. [RouteWeather] fetches, the Routes tab draws.
 */
object RouteWeatherLogic {
    /** An hour is rainy from this amount (mm)... */
    const val RAIN_MM = 0.3
    /** ...or from this chance (0..1). */
    const val RAIN_CHANCE = 0.6
    /** One point of the route for every this many km (+1), between the two limits. */
    const val KM_PER_POINT = 30.0
    const val MIN_POINTS = 2
    const val MAX_POINTS = 8
    private const val HOUR_MS = 3_600_000L

    /** One hour of forecast at a place. [chance] is 0..1 (NaN when the provider gave none). */
    data class Hour(val startMs: Long, val temperatureC: Double, val chance: Double, val amountMm: Double, val code: Int)

    data class LatLon(val lat: Double, val lon: Double)

    /** A place of the route and when the rider is expected there. */
    data class Sample(
        val index: Int, val alongM: Double, val lat: Double, val lon: Double, val timeMs: Long,
        val isFirst: Boolean, val isLast: Boolean,
    )

    /** A sampled place with the forecast of its hour (null when none could be had). */
    data class Point(val sample: Sample, val hour: Hour?)

    sealed class Headline {
        /** Rain at [timeMs], [km] km from the start ([atStart]: at the start itself), with this chance (%). */
        data class Rain(val timeMs: Long, val km: Int, val chancePercent: Int, val atStart: Boolean) : Headline()
        object Dry : Headline()
        /** No rain at the points that have data, but some have none. */
        object DryPartial : Headline()
    }

    /** Points of a route of this length: one every 30 km plus one, between 2 and 8. */
    fun sampleCount(lengthM: Double): Int {
        if (!lengthM.isFinite() || lengthM <= 0) return MIN_POINTS
        // The hair taken off keeps a route of exactly 30 km (60, 90...) from gaining a point on rounding noise.
        val wanted = ceil(lengthM / 1000.0 / KM_PER_POINT - 1e-6).toInt() + 1
        return min(max(wanted, MIN_POINTS), MAX_POINTS)
    }

    /** Distances along the route of [count] points evenly spaced, the first at 0 and the last at the full length. */
    fun alongs(lengthM: Double, count: Int): List<Double> {
        if (count < 2 || !lengthM.isFinite() || lengthM <= 0) return if (count >= 1) listOf(0.0) else emptyList()
        return List(count) { i -> if (i == count - 1) lengthM else lengthM * i / (count - 1) }
    }

    /** When the rider passes a point [alongM] from the start: departure plus the same share of the total time. */
    fun passageTimeMs(alongM: Double, totalM: Double, departureMs: Long, durationSec: Double): Long {
        if (!(totalM > 0) || !totalM.isFinite() || !durationSec.isFinite() || durationSec <= 0) return departureMs
        val share = (alongM / totalM).coerceIn(0.0, 1.0)
        return departureMs + (durationSec * 1000.0 * share).toLong()
    }

    /** Farther than this from the route (m), the rider is not on it: the whole route counts. */
    private const val ON_ROUTE_M = 2_000.0

    /** What is left of [path] from its point nearest to [here], and which share of its length that is. */
    fun remaining(path: List<LatLon>, here: LatLon?): Pair<List<LatLon>, Double> {
        if (here == null || path.size < 3) return path to 1.0
        var best = 0
        var bestM = Double.MAX_VALUE
        path.forEachIndexed { i, p -> val d = haversineM(p, here); if (d < bestM) { bestM = d; best = i } }
        if (bestM > ON_ROUTE_M || best == 0) return path to 1.0
        val from = best.coerceAtMost(path.size - 2)
        fun length(l: List<LatLon>) = l.zipWithNext { a, b -> haversineM(a, b) }.sum()
        val total = length(path)
        val left = path.subList(from, path.size)
        return left to if (total > 0) length(left) / total else 1.0
    }

    /** The points to look up along [path], the first at its start and the last at its destination. Empty for no path. */
    fun samples(path: List<LatLon>, departureMs: Long, durationSec: Double): List<Sample> {
        if (path.isEmpty()) return emptyList()
        val cum = DoubleArray(path.size)
        for (i in 1 until path.size) cum[i] = cum[i - 1] + haversineM(path[i - 1], path[i])
        val total = cum.last()
        val distances = alongs(total, sampleCount(total))
        return distances.mapIndexed { i, along ->
            val p = when (i) {
                0 -> path.first()
                distances.size - 1 -> path.last()
                else -> pointAt(path, cum, along)
            }
            Sample(i, along, p.lat, p.lon, passageTimeMs(along, total, departureMs, durationSec), i == 0, i == distances.size - 1)
        }
    }

    private fun pointAt(path: List<LatLon>, cum: DoubleArray, along: Double): LatLon {
        var i = 1
        while (i < path.size - 1 && cum[i] < along) i++
        val seg = cum[i] - cum[i - 1]
        val f = if (seg > 0) ((along - cum[i - 1]) / seg).coerceIn(0.0, 1.0) else 0.0
        return LatLon(path[i - 1].lat + (path[i].lat - path[i - 1].lat) * f, path[i - 1].lon + (path[i].lon - path[i - 1].lon) * f)
    }

    /** Rain from 0.3 mm in the hour or a 60 % chance. NaN says nothing. */
    fun isRainy(chance: Double, amountMm: Double): Boolean {
        if (amountMm.isFinite() && amountMm + 1e-6 >= RAIN_MM) return true
        if (chance.isFinite() && chance + 1e-9 >= RAIN_CHANCE) return true
        return false
    }

    fun isRainy(h: Hour) = isRainy(h.chance, h.amountMm)

    /** The hour that holds [timeMs], else the one that starts closest to it if that is within an hour, else null. */
    fun hourAt(hours: List<Hour>, timeMs: Long): Hour? {
        hours.firstOrNull { it.startMs <= timeMs && timeMs < it.startMs + HOUR_MS }?.let { return it }
        val nearest = hours.minByOrNull { abs(it.startMs - timeMs) } ?: return null
        return if (abs(nearest.startMs - timeMs) <= HOUR_MS) nearest else null
    }

    /** The first point of the route (in route order) where rain is expected. */
    fun firstRain(points: List<Point>): Point? = points.firstOrNull { p -> p.hour?.let { isRainy(it) } == true }

    fun percent(chance: Double): Int = if (!chance.isFinite()) 0 else (chance * 100).roundToInt().coerceIn(0, 100)

    fun kilometers(alongM: Double): Int = if (!alongM.isFinite()) 0 else max((alongM / 1000.0).roundToInt(), 0)

    /** The headline of the card, or null when no point has data (the card then says the weather is not available). */
    fun headline(points: List<Point>): Headline? {
        if (points.none { it.hour != null }) return null
        val hit = firstRain(points)
        val hour = hit?.hour
        if (hit != null && hour != null) {
            return Headline.Rain(hit.sample.timeMs, kilometers(hit.sample.alongM), percent(hour.chance), hit.sample.isFirst)
        }
        return if (points.any { it.hour == null }) Headline.DryPartial else Headline.Dry
    }

    /** Pairs each sample with the hour of its own place's forecast. [hoursPerSample] is parallel to [samples]. */
    fun points(samples: List<Sample>, hoursPerSample: List<List<Hour>>): List<Point> =
        samples.mapIndexed { i, s -> Point(s, hoursPerSample.getOrNull(i)?.let { hourAt(it, s.timeMs) }) }

    /** Emoji for a WMO weather code (Open-Meteo `weather_code`). */
    fun emoji(code: Int): String = when (code) {
        0 -> "☀️"
        1, 2 -> "🌤️"
        3 -> "☁️"
        45, 48 -> "🌫️"
        in 51..57 -> "🌦️"
        in 61..67, in 80..82 -> "🌧️"
        in 71..77, 85, 86 -> "❄️"
        95, 96, 99 -> "⛈️"
        else -> "☁️"
    }

    fun haversineM(a: LatLon, b: LatLon): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat)
        val dp = p2 - p1; val dl = Math.toRadians(b.lon - a.lon)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }
}
