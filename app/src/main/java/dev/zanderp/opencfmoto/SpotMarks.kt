// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Places marked from the watch during a ride (3.2, "markSpot", same as the Apple Watch): a nice bend, a pothole, a
 * photo to take another day. Kept in their own file (filesDir/spot-marks.json), so the trip format does not change;
 * a trip shows the marks whose time falls inside it.
 */
object SpotMarks {
    private const val FILE = "spot-marks.json"
    private const val MAX = 2000

    data class Mark(val t: Long, val lat: Double, val lon: Double)

    @Synchronized
    fun add(ctx: Context, m: Mark) {
        val all = (load(ctx) + m).takeLast(MAX)
        val arr = JSONArray()
        for (x in all) arr.put(JSONObject().put("t", x.t).put("lat", x.lat).put("lon", x.lon))
        val f = File(ctx.filesDir, FILE)
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    @Synchronized
    fun load(ctx: Context): List<Mark> = try {
        SpotMarkRules.parse(File(ctx.filesDir, FILE).takeIf { it.exists() }?.readText().orEmpty())
    } catch (_: Exception) { emptyList() }

    /** The marks made while this trip was being recorded. */
    fun forTrip(ctx: Context, startMs: Long, endMs: Long): List<Mark> = SpotMarkRules.within(load(ctx), startMs, endMs)
}

/** Pure parts (JVM tests). */
object SpotMarkRules {
    fun parse(text: String): List<SpotMarks.Mark> {
        if (text.isBlank()) return emptyList()
        val arr = JSONArray(text)
        val out = ArrayList<SpotMarks.Mark>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val lat = o.optDouble("lat", Double.NaN)
            val lon = o.optDouble("lon", Double.NaN)
            val t = o.optLong("t", 0L)
            if (t <= 0L || lat.isNaN() || lon.isNaN() || kotlin.math.abs(lat) > 90 || kotlin.math.abs(lon) > 180) continue
            out += SpotMarks.Mark(t, lat, lon)
        }
        return out
    }

    /** Marks from [startMs] to [endMs], with a minute of margin at the end (the last mark before stopping). */
    fun within(all: List<SpotMarks.Mark>, startMs: Long, endMs: Long): List<SpotMarks.Mark> =
        all.filter { it.t >= startMs && it.t <= endMs + 60_000L }
}
