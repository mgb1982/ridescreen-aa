// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.floor

/**
 * The roads with a speed limit, published by RideScreen in cells (0.05 degrees in Spain, 0.25 elsewhere; `data/limits/` of the site, made from
 * OpenStreetMap, ODbL). The public Overpass servers fail too often to ride with: on 15 Dec 2026 none of three gave an
 * answer in two rides. Where there are no cells yet, Overpass is still asked. No android.* here: it runs in JVM tests.
 */
object LimitCells {
    const val baseURL = "https://ridescreen.app/data/limits/"
    const val format = 1

    /**
     * Spain's files are at the top; every other country has the same ones in a folder of its own ("IT" → limits/IT/).
     * Null for Spain, for an unknown country and for anything that is not a two-letter code.
     */
    fun folder(country: String?): String? =
        country?.uppercase(Locale.ROOT)?.takeIf { it != "ES" && it.length == 2 && it.all { c -> c in 'A'..'Z' } }

    /** index.json: the size of a cell and the cells there are. */
    class Index(val cell: Double, val cells: Set<String>) {
        fun name(lat: Double, lon: Double): String = "${floor(lat / cell).toInt()}_${floor(lon / cell).toInt()}"

        /** The published cells an area touches; empty when its centre is in none (that area is not covered). */
        fun covering(box: OsmSpeedCameraProvider.BBox): List<String> {
            if (name((box.south + box.north) / 2, (box.west + box.east) / 2) !in cells) return emptyList()
            val out = ArrayList<String>()
            for (i in floor(box.south / cell).toInt()..floor(box.north / cell).toInt()) {
                for (j in floor(box.west / cell).toInt()..floor(box.east / cell).toInt()) {
                    val n = "${i}_$j"
                    if (n in cells) out.add(n)
                }
            }
            return out
        }
    }

    fun index(json: String): Index {
        val o = JSONObject(json)
        if (o.optInt("format") != format) throw OsmError.Invalid()
        val cell = o.optDouble("cell")
        if (!(cell > 0.0 && cell <= 1.0)) throw OsmError.Invalid()
        val a = o.optJSONArray("cells") ?: throw OsmError.Invalid()
        return Index(cell, HashSet<String>(a.length() * 2).apply { for (i in 0 until a.length()) add(a.getString(i)) })
    }

    /** The roads of one cell: `[id, highway, maxspeed, forward, backward, oneway, junction, line]`. */
    fun ways(json: String): List<RoadWay> {
        val o = JSONObject(json)
        if (o.optInt("format") != format) throw OsmError.Invalid()
        val a = o.optJSONArray("ways") ?: throw OsmError.Invalid()
        val out = ArrayList<RoadWay>(a.length())
        for (i in 0 until a.length()) {
            val r = a.optJSONArray(i) ?: continue
            val tags = HashMap<String, String>()
            for ((k, at) in KEYS) text(r, at)?.let { tags[k] = it }
            RoadWay.make(r.optLong(0), OsmSpeedCameraProvider.sectionPath(text(r, 7)), tags)?.let { out.add(it) }
        }
        return out
    }

    private val KEYS = listOf("highway" to 1, "maxspeed" to 2, "maxspeed:forward" to 3, "maxspeed:backward" to 4, "oneway" to 5, "junction" to 6)
    private fun text(r: JSONArray, at: Int): String? = r.opt(at) as? String

    /** The area's tile out of its cells: each road once, and only those that come into it. Without cameras: see [OsmSafetyTile.camerasMissing]. */
    fun tile(box: OsmSpeedCameraProvider.BBox, cells: List<List<RoadWay>>, now: Double): OsmSafetyTile {
        val seen = HashSet<Long>()
        val ways = cells.flatten().filter {
            it.maxLat >= box.south && it.minLat <= box.north && it.maxLon >= box.west && it.minLon <= box.east && seen.add(it.id)
        }
        return OsmSafetyTile(box, emptyList(), emptyList(), ways, now, camerasMissing = true)
    }
}

/**
 * The cells of every country: those of the one the rider is in and, where they say nothing, Spain's (the other side of
 * the border, or a country that has none yet). Each country keeps its own index. Same rules as the iPhone app.
 * [get]: a file under [LimitCells.baseURL], or null when it is not there; it throws when it can't be had. One thread only.
 */
class LimitCountries(private val get: (String) -> String?, private val log: (String) -> Unit = {}) {
    private class Country { var index: LimitCells.Index? = null; var next = Double.NEGATIVE_INFINITY }

    private val countries = HashMap<String, Country>()
    /** The cells last used, newest at the end. By what they weigh: one of a big city has the roads of fifty in the country. */
    private val cells = LinkedHashMap<String, List<RoadWay>>(16, 0.75f, true)

    private fun keep(path: String, ways: List<RoadWay>) {
        cells[path] = ways
        var points = cells.values.sumOf { it.sumOf { w -> w.coordinates.size } }
        val old = cells.entries.iterator()
        while (cells.size > 1 && (points > MAX_POINTS || cells.size > MAX_CELLS) && old.hasNext()) {
            points -= old.next().value.sumOf { it.coordinates.size }
            old.remove()
        }
    }

    internal val kept: Set<String> get() = cells.keys

    /** The area from our own cells, or null where we publish none. */
    fun tile(box: OsmSpeedCameraProvider.BBox, country: String?, now: Double): OsmSafetyTile? {
        val folder = LimitCells.folder(country)
        var failure: Exception? = null
        if (folder != null) {
            try { from("$folder/", box, now)?.let { return it } } catch (e: Exception) { failure = e }
        }
        from("", box, now)?.let { return it }
        failure?.let { throw it }
        return null
    }

    private fun from(folder: String, box: OsmSpeedCameraProvider.BBox, now: Double): OsmSafetyTile? {
        val c = countries.getOrPut(folder) { Country() }
        if (now >= c.next) {
            c.next = now + RETRY_SECONDS
            val name = folder.removeSuffix("/")
            try {
                c.index = get(folder + "index.json")?.let { LimitCells.index(it) }
                // A country without files is not asked about again on the same day.
                if (c.index != null || folder.isNotEmpty()) c.next = now + DAY_SECONDS
                cells.keys.removeAll { it.substringBeforeLast('/', "") == name }
                log("our own limits $name: ${c.index?.cells?.size ?: 0} cells published")
            } catch (e: Exception) {
                if (c.index == null) throw e   // the one we had is still good
            }
        }
        val names = c.index?.covering(box).orEmpty()
        if (names.isEmpty()) return null
        return LimitCells.tile(box, names.map { n ->
            val path = folder + n
            cells[path] ?: LimitCells.ways(get("$path.json") ?: throw OsmError.Invalid()).also { keep(path, it) }
        }, now)
    }

    companion object {
        const val RETRY_SECONDS = 600.0
        const val DAY_SECONDS = 86_400.0
        private const val MAX_CELLS = 8
        /** Some 10 MB. */
        const val MAX_POINTS = 250_000
    }
}
