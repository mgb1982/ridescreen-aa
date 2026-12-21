// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto.wear

import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One saved ride as listed by the phone (WearTrips.sendList). */
data class TripSummary(
    val id: String,
    val start: Long,
    val end: Long,
    val distanceM: Double,
    val movingMs: Long,
    val maxKmh: Int,
    val avgKmh: Int,
    val name: String = "",
) {
    fun dateText(): String = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(start))
    fun timeRange(): String {
        val f = SimpleDateFormat("HH:mm", Locale.getDefault())
        return "${f.format(Date(start))}–${f.format(Date(end))}"
    }
    fun kmText(): String = String.format(Locale.getDefault(), "%.2f %s", Units.dist(distanceM), Units.unit())
    fun movingText(): String {
        val s = movingMs / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    companion object {
        fun parseList(json: String): List<TripSummary> = try {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                TripSummary(
                    id = o.optString("id"),
                    start = o.optLong("start"),
                    end = o.optLong("end"),
                    distanceM = o.optDouble("dist", 0.0),
                    movingMs = o.optLong("mov"),
                    maxKmh = o.optInt("max"),
                    avgKmh = o.optInt("avg"),
                    name = o.optString("name"),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
