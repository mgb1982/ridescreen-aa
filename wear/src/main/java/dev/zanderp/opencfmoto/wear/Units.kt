// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import java.util.Locale

/** Unit labels for numbers formatted outside string resources (functions with no Context). */
object Units {
    private const val PREFS = "units"
    /** The rider's choice on the phone, from its snapshots; kept for the tile and the complication. */
    @Volatile var imperial = false
        private set

    fun load(ctx: android.content.Context) {
        imperial = ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getBoolean("imp", false)
    }

    /** From a phone snapshot; an older phone app does not send it. */
    fun take(ctx: android.content.Context, o: org.json.JSONObject) {
        if (!o.has("imp")) return
        val v = o.optBoolean("imp")
        if (v == imperial) return
        imperial = v
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putBoolean("imp", v).apply()
    }

    /** Kilometres or miles, just the number. */
    fun dist(m: Double, imp: Boolean = imperial): Double = if (imp) m / 1609.344 else m / 1000.0
    fun unit(imp: Boolean = imperial): String = if (imp) "mi" else km()
    /** "12.4 km" / "7.7 mi". */
    fun long(m: Double, imp: Boolean = imperial): String =
        String.format(Locale.getDefault(), if (dist(m, imp) < 100) "%.1f %s" else "%.0f %s", dist(m, imp), unit(imp))
    /** "350 m", "1.2 km"; "300 ft", "0.8 mi". */
    fun short(m: Int, imp: Boolean = imperial): String = when {
        !imp -> if (m < 1000) "$m m" else String.format(Locale.getDefault(), "%.1f %s", m / 1000.0, km())
        m < 161 -> "${Math.round(m * 3.28084 / 10.0) * 10} ft"
        else -> String.format(Locale.getDefault(), "%.1f mi", m / 1609.344)
    }
    fun speed(kmh: Double, imp: Boolean = imperial): Int = if (imp) Math.round(kmh * 0.621371).toInt() else kmh.toInt()

    fun km(lang: String = Locale.getDefault().language): String = if (lang == "ru" || lang == "uk") "км" else "km"
    fun min(lang: String = Locale.getDefault().language): String = when (lang) { "ru" -> "мин"; "uk" -> "хв"; "el" -> "λεπ."; else -> "min" }
}
