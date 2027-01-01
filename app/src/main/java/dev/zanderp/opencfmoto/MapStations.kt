// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONObject

/**
 * The petrol stations of a country without their price, made from OpenStreetMap (ODbL) and published in cells of half a
 * degree, a folder per country: `data/stations/IT/index.json` and `data/stations/IT/83_24.json`. They save asking the
 * public Overpass servers, which fail often. No android.* here: it runs in JVM tests.
 * [get]: a file under [BASE], or null when it is not there; it throws when it can't be had.
 */
class MapStations(private val get: (String) -> String?) {
    class Row(val lat: Double, val lon: Double, val name: String, val address: String, val town: String, val hours: String)

    private class Country(val index: LimitCells.Index?, val until: Long)

    private val countries = HashMap<String, Country>()
    private val cells = object : LinkedHashMap<String, List<Row>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Row>>?) = size > 8
    }

    /** The stations of the cells within [radiusKm] of a point, or null where the country has none published. */
    @Synchronized
    fun around(lat: Double, lon: Double, radiusKm: Double, country: String?, nowMs: Long): List<Row>? {
        val code = country?.uppercase(java.util.Locale.ROOT)?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } } ?: return null
        val known = countries[code]?.takeIf { nowMs < it.until }
            ?: Country(get("$code/index.json")?.let { LimitCells.index(it) }, nowMs + DAY_MS).also { countries[code] = it }
        val index = known.index ?: return null
        return FuelStations.tilesAround(lat, lon, radiusKm, index.cell).filter { it in index.cells }.flatMap { key ->
            val path = "$code/$key"
            cells[path] ?: rows(get("$path.json") ?: throw java.io.IOException("$path is missing")).also { cells[path] = it }
        }
    }

    companion object {
        const val BASE = "https://ridescreen.app/data/stations/"
        private const val DAY_MS = 86_400_000L

        /** One cell: `[lat, lon, name, address, town, hours]`, the texts empty when they are not known. */
        fun rows(json: String): List<Row> {
            val o = JSONObject(json)
            if (o.optInt("format") != 1) throw java.io.IOException("format ${o.optInt("format")}")
            val a = o.getJSONArray("s")
            return (0 until a.length()).mapNotNull { i ->
                val r = a.optJSONArray(i) ?: return@mapNotNull null
                val lat = r.optDouble(0); val lon = r.optDouble(1)
                if (lat.isNaN() || lon.isNaN()) null
                else Row(lat, lon, r.optString(2), r.optString(3), r.optString(4), r.optString(5))
            }
        }
    }
}
