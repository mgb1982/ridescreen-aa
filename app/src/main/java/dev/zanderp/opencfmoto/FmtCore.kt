// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pure (no Android) number formatting for text the rider sees: decimal comma vs point, thousands
 * grouping and km/mi, km/h/mph follow the locale and the units setting. File names, GPX/XML/JSON,
 * logs and preference keys must keep using Locale.US and do not go through here.
 */
internal object FmtCore {
    const val METERS_PER_MILE = 1609.344
    private const val MPH_PER_KMH = 0.621371

    fun decimal(v: Double, digits: Int, locale: Locale): String =
        String.format(locale, "%.${digits}f", v)

    fun grouped(n: Int, locale: Locale): String = String.format(locale, "%,d", n)

    fun grouped(n: Long, locale: Locale): String = String.format(locale, "%,d", n)

    fun distanceUnit(imperial: Boolean, lang: String): String = when {
        imperial -> if (lang == "ru" || lang == "uk") "миль" else "mi"
        else -> Units.km(lang)
    }

    /** Distance in km (or miles when [imperial]). */
    fun distanceValue(meters: Double, imperial: Boolean): Double =
        if (imperial) meters / METERS_PER_MILE else meters / 1000.0

    /** "12,34 km" (es/de) or "7,70 mi"; [digits] decimals. */
    fun distance(meters: Double, imperial: Boolean, locale: Locale, digits: Int = 2): String =
        decimal(distanceValue(meters, imperial), digits, locale) + " " + distanceUnit(imperial, locale.language)

    fun speedValue(kmh: Double, imperial: Boolean): Int =
        if (imperial) (kmh * MPH_PER_KMH).roundToInt() else kmh.toInt()

    /** The same, not rounded: for needles and bars. */
    fun speedOf(kmh: Double, imperial: Boolean): Double = if (imperial) kmh * MPH_PER_KMH else kmh

    /** Where a gauge set to [kmhMax] ends: 120, 140, 160, 200 and 240 km/h are 80, 90, 100, 140 and 160 mph. */
    fun speedScale(kmhMax: Int, imperial: Boolean): Int {
        if (!imperial) return kmhMax
        val tens = ceil(kmhMax * MPH_PER_KMH / 10).toInt() * 10
        return if (tens <= 120 || tens % 20 == 0) tens else tens + 10
    }

    fun speedUnit(imperial: Boolean): String = if (imperial) "mph" else "km/h"

    fun speed(kmh: Double, imperial: Boolean): String =
        "${speedValue(kmh, imperial)} ${speedUnit(imperial)}"

    /** "850 m", "1,2 km"; "300 ft", "0.8 mi". */
    fun short(meters: Int, imperial: Boolean, locale: Locale): String = when {
        !imperial -> if (meters < 1000) "$meters m" else decimal(meters / 1000.0, 1, locale) + " " + distanceUnit(false, locale.language)
        meters < 161 -> "${(meters * 3.28084 / 10).roundToInt() * 10} ft"
        else -> decimal(meters / METERS_PER_MILE, 1, locale) + " mi"
    }

    /** A translated label with its unit inside ("km today", "max km/h", "maks. km/sa", "км/ч") for a rider on miles. */
    fun relabel(text: String, imperial: Boolean): String =
        if (!imperial) text
        else WORDS.fold(text.replace(SPEED, "mph").replace(DISTANCE) {
            when (it.value) { "Km", "Км" -> "Mi"; "KM" -> "MI"; else -> "mi" }
        }) { s, (km, miles) -> s.replace(km, miles) }

    private val SPEED = Regex("км/ч|км/год|km/h|km/sa|km/u")
    /** Followed by a letter of another script it is still the unit ("km를"). */
    private val DISTANCE = Regex("(?<!\\p{L})(km|Km|KM|км|Км|χλμ)(?![a-zA-ZÀ-ɏͰ-ϿЀ-ӿ])")
    /** The languages that write the unit out; the longer ones first. */
    private val WORDS = listOf(
        "Kilometerstand" to "Meilenstand", "Kilometer" to "Meilen",
        "quantos quilómetros" to "quantas milhas", "os quilómetros indicados" to "as milhas indicadas", "quilómetros" to "milhas",
        "χιλιομέτρων" to "μιλίων", "χιλιόμετρα" to "μίλια", "Χιλιόμετρα" to "Μίλια",
        "Километри" to "Мили", "километров" to "миль",
    )

    fun rpm(n: Int, locale: Locale): String = grouped(n, locale) + " rpm"
}
