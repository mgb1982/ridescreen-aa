// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale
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
        else text.replace(Regex("км/ч|км/год|km/h|km/sa|km/u"), "mph").replace(Regex("(?<!\\p{L})(km|км|χλμ)(?!\\p{L})"), "mi")

    fun rpm(n: Int, locale: Locale): String = grouped(n, locale) + " rpm"
}
