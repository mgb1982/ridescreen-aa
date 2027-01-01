// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight Overpass helpers: nearby maxspeed (road restriction lite) and corridor POIs.
 * Phone internet required; results can be cached for the ride.
 */
object OverpassClient {
    private const val ENDPOINT = "https://overpass-api.de/api/interpreter"

    data class SpeedLimit(val kmh: Int?, val label: String)


    fun maxspeedAsync(
        lat: Double,
        lon: Double,
        onResult: (SpeedLimit) -> Unit,
    ) {
        thread(name = "overpass-speed") {
            onResult(runCatching { maxspeedNear(lat, lon) }.getOrElse { SpeedLimit(null, "—") })
        }
    }

    fun corridorPoisAsync(
        points: List<GpxPoint>,
        onResult: (List<MapPlace>) -> Unit,
        onError: (String) -> Unit,
    ) {
        thread(name = "overpass-poi") {
            try {
                onResult(corridorPois(points))
            } catch (e: Exception) {
                onError(e.message ?: "POI fetch failed")
            }
        }
    }

    /**
     * Real "what's near me" category search: finds OSM features carrying a tag (e.g. amenity=fuel)
     * within a radius of the rider, nearest first. This is what the category chips need — actual
     * fuel stations / cafes around you, not a text search for the word "fuel".
     */
    fun nearbyByTagAsync(
        tag: String,
        lat: Double,
        lon: Double,
        radiusM: Int = 6_000,
        maxResults: Int = 30,
        onResult: (List<MapPlace>) -> Unit,
        onError: (String) -> Unit,
    ) {
        thread(name = "overpass-nearby") {
            try {
                onResult(nearbyByTag(tag, lat, lon, radiusM, maxResults))
            } catch (e: Exception) {
                onError(e.message ?: "Nearby search failed")
            }
        }
    }

    fun nearbyByTag(
        tag: String,
        lat: Double,
        lon: Double,
        radiusM: Int = 6_000,
        maxResults: Int = 30,
        enough: Int = 1,
    ): List<MapPlace> {
        val key = tag.substringBefore('=').trim()
        val value = tag.substringAfter('=', "").trim()
        if (key.isEmpty() || value.isEmpty()) return emptyList()
        // Widen the search if the immediate area comes up empty (e.g. fuel out on the open road).
        var found = emptyList<MapPlace>()
        for (r in intArrayOf(radiusM, radiusM * 3, radiusM * 8)) {
            found = queryNearby(key, value, lat, lon, r, maxResults)
            if (found.size >= enough) break
        }
        return found
    }

    private fun queryNearby(
        key: String,
        value: String,
        lat: Double,
        lon: Double,
        radiusM: Int,
        maxResults: Int,
    ): List<MapPlace> {
        val q = """
            [out:json][timeout:25];
            (
              node["$key"="$value"](around:$radiusM,$lat,$lon);
              way["$key"="$value"](around:$radiusM,$lat,$lon);
            );
            out center ${maxResults * 2};
        """.trimIndent()
        val els = postToAny(q).optJSONArray("elements") ?: return emptyList()
        val scored = ArrayList<Pair<MapPlace, Double>>(els.length())
        for (i in 0 until els.length()) {
            val o = els.getJSONObject(i)
            val plat: Double
            val plon: Double
            when {
                o.has("lat") && o.has("lon") -> {
                    plat = o.getDouble("lat"); plon = o.getDouble("lon")
                }
                o.has("center") -> {
                    val c = o.getJSONObject("center")
                    plat = c.getDouble("lat"); plon = c.getDouble("lon")
                }
                else -> continue
            }
            val tags = o.optJSONObject("tags")
            val brand = tags?.optString("brand")?.takeIf { it.isNotBlank() }
                ?: tags?.optString("operator")?.takeIf { it.isNotBlank() }
            val name = tags?.optString("name")?.takeIf { it.isNotBlank() }
                ?: brand
                ?: value.replace('_', ' ').replaceFirstChar { it.uppercase() }
            val street = listOfNotNull(
                tags?.optString("addr:street")?.takeIf { it.isNotBlank() },
                tags?.optString("addr:housenumber")?.takeIf { it.isNotBlank() },
            ).joinToString(" ")
            val subtitle = listOfNotNull(
                brand?.takeIf { it != name },
                street.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            scored.add(
                MapPlace(
                    name = name,
                    lat = plat,
                    lon = plon,
                    category = value,
                    subtitle = subtitle,
                ) to approxMetres(lat, lon, plat, plon),
            )
        }
        return scored
            .sortedBy { it.second }
            .map { it.first }
            .distinctBy { "${"%.5f".format(it.lat)},${"%.5f".format(it.lon)}" }
            .take(maxResults)
    }

    /** One way with a maxspeed tag inside a cached grid cell (geometry kept so the match runs on the phone). */
    internal class SpeedWay(val raw: String, val lats: DoubleArray, val lons: DoubleArray)

    private const val SPEED_GRID_DEG = 0.005
    // Cell centre to corner is ~0.0035° (≈ 390 m); the radius also leaves room for the match radius.
    private const val SPEED_CELL_RADIUS_M = 460
    private const val SPEED_CELL_TTL_MS = 5 * 60 * 1000L
    private val speedCells = HashMap<String, Pair<Long, List<SpeedWay>>>()

    /** Grid index of a coordinate: every position in the same ~550 m cell shares the same Overpass query. */
    internal fun cellIndex(v: Double): Long = Math.floor(v / SPEED_GRID_DEG).toLong()

    internal fun cellCentre(idx: Long): Double = (idx + 0.5) * SPEED_GRID_DEG

    /**
     * The way closest to the exact position, within [radiusM]; its maxspeed, or "no limit" when none is that close.
     * Runs on the phone: Overpass never sees the exact position.
     */
    internal fun nearestLimit(ways: List<SpeedWay>, lat: Double, lon: Double, radiusM: Int): SpeedLimit {
        var best: SpeedWay? = null
        var bestD = Double.MAX_VALUE
        for (w in ways) {
            val d = distToPolylineM(w.lats, w.lons, lat, lon)
            if (d <= radiusM && d < bestD) { bestD = d; best = w }
        }
        val raw = best?.raw?.trim().orEmpty()
        return if (raw.isEmpty()) SpeedLimit(null, "—") else SpeedLimit(parseMaxspeedKmh(raw), raw)
    }

    /** Metres from a point to a polyline (local flat projection: fine at these distances). */
    internal fun distToPolylineM(lats: DoubleArray, lons: DoubleArray, lat: Double, lon: Double): Double {
        if (lats.isEmpty()) return Double.MAX_VALUE
        val kx = 111_320.0 * cos(Math.toRadians(lat))
        val ky = 111_320.0
        fun x(i: Int) = (lons[i] - lon) * kx
        fun y(i: Int) = (lats[i] - lat) * ky
        if (lats.size == 1) return kotlin.math.hypot(x(0), y(0))
        var best = Double.MAX_VALUE
        for (i in 0 until lats.size - 1) {
            val ax = x(i); val ay = y(i); val bx = x(i + 1); val by = y(i + 1)
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 0.0) 0.0 else ((-ax) * dx + (-ay) * dy).div(len2).coerceIn(0.0, 1.0)
            best = min(best, kotlin.math.hypot(ax + t * dx, ay + t * dy))
        }
        return best
    }

    /**
     * Speed limit near the exact position. The query sent to Overpass is rounded to a ~550 m grid cell
     * (centre + radius that covers the cell) and cached by cell for a few minutes; the exact position never
     * leaves the phone. The match with the road happens here.
     */
    fun maxspeedNear(lat: Double, lon: Double, radiusM: Int = 25): SpeedLimit {
        val ci = cellIndex(lat)
        val cj = cellIndex(lon)
        val key = "$ci,$cj"
        val now = System.currentTimeMillis()
        val cached = synchronized(speedCells) {
            speedCells[key]?.takeIf { now - it.first < SPEED_CELL_TTL_MS }?.second
        }
        val ways = cached ?: run {
            val cLat = cellCentre(ci)
            val cLon = cellCentre(cj)
            val q = """
                [out:json][timeout:12];
                way(around:$SPEED_CELL_RADIUS_M,${"%.4f".format(java.util.Locale.US, cLat)},${"%.4f".format(java.util.Locale.US, cLon)})["maxspeed"];
                out tags geom 80;
            """.trimIndent()
            val els = post(q).optJSONArray("elements")
            val list = ArrayList<SpeedWay>()
            if (els != null) {
                for (i in 0 until els.length()) {
                    val o = els.optJSONObject(i) ?: continue
                    val raw = o.optJSONObject("tags")?.optString("maxspeed")?.trim().orEmpty()
                    val g = o.optJSONArray("geometry") ?: continue
                    if (raw.isEmpty() || g.length() == 0) continue
                    val la = DoubleArray(g.length())
                    val lo = DoubleArray(g.length())
                    for (k in 0 until g.length()) {
                        val p = g.optJSONObject(k)
                        la[k] = p?.optDouble("lat", Double.NaN) ?: Double.NaN
                        lo[k] = p?.optDouble("lon", Double.NaN) ?: Double.NaN
                    }
                    if (la.any { it.isNaN() } || lo.any { it.isNaN() }) continue
                    list.add(SpeedWay(raw, la, lo))
                }
            }
            synchronized(speedCells) {
                if (speedCells.size > 40) speedCells.clear()
                speedCells[key] = now to list
            }
            list
        }
        return nearestLimit(ways, lat, lon, radiusM)
    }

    /** Corridor half-width around the route (m). */
    private const val CORRIDOR_RADIUS_M = 300
    /** Points of the decimated polyline sent to Overpass (bounds the query size). */
    private const val CORRIDOR_MAX_POINTS = 120

    /**
     * Places along the route: an Overpass `around` query over a decimated polyline (a corridor, not the bounding
     * box, which on a diagonal route is mostly empty land and a long one returned any 40), sorted by position
     * along the route and spread over the whole length when there are more than [maxResults].
     */
    fun corridorPois(points: List<GpxPoint>, maxResults: Int = 40): List<MapPlace> {
        if (points.isEmpty()) return emptyList()
        val sample = decimateByDistance(points, CORRIDOR_MAX_POINTS)
        val line = sample.joinToString(",") { "${"%.5f".format(java.util.Locale.US, it.lat)},${"%.5f".format(java.util.Locale.US, it.lon)}" }
        val around = "(around:$CORRIDOR_RADIUS_M,$line)"
        val q = """
            [out:json][timeout:30];
            (
              node["amenity"~"fuel|parking|cafe|restaurant|hospital|atm"]$around;
              node["tourism"~"hotel|viewpoint"]$around;
            );
            out body ${maxResults * 10};
        """.trimIndent()
        val els = post(q).optJSONArray("elements") ?: return emptyList()
        val found = buildList {
            for (i in 0 until els.length()) {
                val o = els.getJSONObject(i)
                if (!o.has("lat") || !o.has("lon")) continue
                val tags = o.optJSONObject("tags") ?: continue
                val kind = tags.optString("amenity").ifBlank { tags.optString("tourism") }
                val name = tags.optString("name").ifBlank { kind.replaceFirstChar { it.uppercase() } }
                add(
                    MapPlace(
                        name = name,
                        lat = o.getDouble("lat"),
                        lon = o.getDouble("lon"),
                        category = kind,
                        subtitle = "OSM $kind",
                    ),
                )
            }
        }.distinctBy { "${"%.5f".format(it.lat)},${"%.5f".format(it.lon)}" }
        return spreadAlongRoute(sortAlongRoute(sample, found), maxResults)
    }

    /** At most [max] points, evenly spaced by distance along the line; first and last always kept. */
    internal fun decimateByDistance(points: List<GpxPoint>, max: Int): List<GpxPoint> {
        if (points.size <= max || max < 2) return points
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cum[i] = cum[i - 1] + approxMetres(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon)
        }
        val total = cum.last()
        if (total <= 0.0) return listOf(points.first(), points.last())
        val out = ArrayList<GpxPoint>(max)
        out.add(points.first())
        var next = 1
        for (i in 1 until points.size - 1) {
            if (cum[i] >= total * next / (max - 1) && out.size < max - 1) {
                out.add(points[i])
                next = (cum[i] / total * (max - 1)).toInt() + 1
            }
        }
        out.add(points.last())
        return out
    }

    /** Places ordered by where their nearest point of [line] falls along it (start → end). */
    internal fun sortAlongRoute(line: List<GpxPoint>, places: List<MapPlace>): List<MapPlace> {
        if (line.size < 2 || places.size < 2) return places
        val cum = DoubleArray(line.size)
        for (i in 1 until line.size) {
            cum[i] = cum[i - 1] + approxMetres(line[i - 1].lat, line[i - 1].lon, line[i].lat, line[i].lon)
        }
        fun along(p: MapPlace): Double {
            var bestD = Double.MAX_VALUE
            var bestAlong = 0.0
            for (i in 0 until line.size - 1) {
                val a = line[i]; val b = line[i + 1]
                val kx = 111_320.0 * cos(Math.toRadians(p.lat))
                val ax = (a.lon - p.lon) * kx; val ay = (a.lat - p.lat) * 111_320.0
                val bx = (b.lon - p.lon) * kx; val by = (b.lat - p.lat) * 111_320.0
                val dx = bx - ax; val dy = by - ay
                val len2 = dx * dx + dy * dy
                val t = if (len2 <= 0.0) 0.0 else ((-ax) * dx + (-ay) * dy).div(len2).coerceIn(0.0, 1.0)
                val d = kotlin.math.hypot(ax + t * dx, ay + t * dy)
                if (d < bestD) { bestD = d; bestAlong = cum[i] + t * (cum[i + 1] - cum[i]) }
            }
            return bestAlong
        }
        return places.sortedBy { along(it) }
    }

    /** [maxResults] items taken evenly from an ordered list (all of them when it is short). */
    internal fun <T> spreadAlongRoute(ordered: List<T>, maxResults: Int): List<T> {
        if (maxResults <= 0) return emptyList()
        if (ordered.size <= maxResults) return ordered
        if (maxResults == 1) return listOf(ordered.first())
        return (0 until maxResults).map { k -> ordered[(k.toLong() * (ordered.size - 1) / (maxResults - 1)).toInt()] }
    }

    fun parseMaxspeedKmh(raw: String): Int? {
        val s = raw.lowercase().trim()
        when (s) {
            "none", "signals", "variable", "walk" -> return null
        }
        if (s.endsWith("mph")) {
            val n = s.removeSuffix("mph").trim().toDoubleOrNull() ?: return null
            return Math.round(n * 1.609344).toInt()
        }
        val digits = s.takeWhile { it.isDigit() || it == '.' }
        return digits.toDoubleOrNull()?.toInt()
    }

    /** Pick the posted limit closest in bearing / distance for display (km/h). */
    fun formatLimit(limit: SpeedLimit, units: MapUnits): String {
        val kmh = limit.kmh ?: return "—"
        return when (units) {
            MapUnits.METRIC -> "$kmh"
            MapUnits.IMPERIAL -> "${Math.round(kmh * 0.621371)}"   // 30 mph is 48 km/h, and it must read 30 again
        }
    }


    private fun post(query: String): JSONObject {
        val body = "data=" + AppHttp.encode(query)
        // Overpass fair-use: keep the request rate modest from a single client.
        AppHttp.throttle("overpass-api.de", 1_000)
        return JSONObject(AppHttp.postForm(ENDPOINT, body))
    }

    /** [post], and the other public servers when the main one does not answer as it should. */
    private fun postToAny(query: String): JSONObject {
        var first: Exception? = null
        for (url in OsmSpeedCameraProvider.overpassURLs) {
            try {
                return if (url == ENDPOINT) post(query) else JSONObject(AppHttp.postForm(url, "data=" + AppHttp.encode(query)))
            } catch (e: Exception) { if (first == null) first = e }
        }
        throw first ?: java.io.IOException("no server")
    }

    /** Rough metres between two lat/lon — used by tests / callers. */
    fun approxMetres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = abs(lat1 - lat2) * 111_320.0
        val dLon = abs(lon1 - lon2) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) / 2))
        return kotlin.math.hypot(dLat, dLon)
    }
}
