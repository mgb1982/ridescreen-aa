// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor

/**
 * The roads with a speed limit, published by RideScreen in cells of 0.05 degrees (`data/limits/` of the site, made from
 * OpenStreetMap, ODbL). The public Overpass servers fail too often to ride with: on 15 Dec 2026 none of three gave an
 * answer in two rides. Where there are no cells yet, Overpass is still asked. No android.* here: it runs in JVM tests.
 */
object LimitCells {
    const val baseURL = "https://ridescreen.app/data/limits/"
    const val format = 1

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

    /** The area's tile out of its cells: each road once, and only those that come into it. Cameras are the catalogue's. */
    fun tile(box: OsmSpeedCameraProvider.BBox, cells: List<List<RoadWay>>, now: Double): OsmSafetyTile {
        val seen = HashSet<Long>()
        val ways = cells.flatten().filter {
            it.maxLat >= box.south && it.minLat <= box.north && it.maxLon >= box.west && it.minLon <= box.east && seen.add(it.id)
        }
        return OsmSafetyTile(box, emptyList(), emptyList(), ways, now)
    }
}
