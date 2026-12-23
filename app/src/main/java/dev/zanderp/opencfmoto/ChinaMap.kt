// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The map in mainland China (3.1, not tried in China yet): OpenStreetMap is thin there, so with the rider's own key the
 * map uses Tianditu (天地图, the national map service) as picture tiles: roads plus names, two layers. Tianditu works in
 * CGCS2000, which matches the GPS (WGS-84) to well under a metre, so the route, GPX tracks and cameras need no shift
 * (Gaode/Tencent would need GCJ-02). Tianditu refuses requests from outside China, and a personal key has a daily tile
 * quota, so each rider brings their own key; outside mainland China (Hong Kong, Macao and Taiwan included), or with no
 * key, the usual map is used.
 */
object ChinaMap {
    private const val PREFS = "china_map"
    private const val KEY_TK = "tianditu_key"

    fun key(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TK, "").orEmpty().trim()

    fun setKey(ctx: Context, key: String) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TK, key.trim()).apply()
    }

    /** The Tianditu style when a key is set and the rider is in mainland China; null for the usual map. */
    fun styleJsonIfActive(ctx: Context, night: Boolean): String? {
        val tk = key(ctx)
        if (!ChinaRegion.validKey(tk)) return null
        val cached = RideExtras.lastLocation(ctx, 6 * 60 * 60_000L)
        if (cached != null) firstFix = null
        val hint = firstFix
        val lat = cached?.latitude ?: hint?.first
        val lon = cached?.longitude ?: hint?.second
        if (lat == null || lon == null) {
            // No position yet (just started): the usual map is drawn; [noteFirstFix] asks for a second look at the first fix.
            decidedWithoutFix = true
            return null
        }
        decidedWithoutFix = false
        if (!ChinaRegion.inMainland(lat, lon)) return null
        LogBus.log("[MAP] mainland China: Tianditu map${if (night) " (night)" else ""}")
        return styleJson(tk, night)
    }

    /** The last [styleJsonIfActive] answered "usual map" only because there was no position at all. */
    @Volatile private var decidedWithoutFix = false
    @Volatile private var firstFix: Pair<Double, Double>? = null

    /**
     * Call with the first fix of a map screen: true when the map was drawn without a position and the rider is in
     * mainland China with a key, so the style must be applied again (once).
     */
    fun noteFirstFix(ctx: Context, lat: Double, lon: Double): Boolean {
        if (!decidedWithoutFix) return false
        decidedWithoutFix = false
        firstFix = lat to lon   // the position cache may not have it yet when the style is asked for again
        return ChinaRegion.validKey(key(ctx)) && ChinaRegion.inMainland(lat, lon)
    }

    fun styleJson(tk: String, night: Boolean): String {
        fun source(layer: String) = JSONObject()
            .put("type", "raster")
            .put("tileSize", 256)
            .put("maxzoom", 18)
            .put("attribution", "© 天地图 Tianditu")
            .put("tiles", JSONArray().apply { for (s in 0..7) put(ChinaRegion.tileUrl(s, layer, tk)) })
        fun raster(id: String, src: String) = JSONObject().put("id", id).put("type", "raster").put("source", src).apply {
            // Tianditu has no dark map: at night the same picture, dimmed and with less colour.
            if (night) put("paint", JSONObject().put("raster-brightness-max", 0.55).put("raster-saturation", -0.6).put("raster-contrast", 0.15))
        }
        return JSONObject()
            .put("version", 8)
            .put("name", "Tianditu")
            // Glyphs only for our own overlays (names of group riders, pins); the map itself is pictures.
            .put("glyphs", "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf")
            .put("sources", JSONObject().put("tdt_vec", source("vec")).put("tdt_cva", source("cva")))
            .put("layers", JSONArray()
                .put(JSONObject().put("id", "ground").put("type", "background")
                    .put("paint", JSONObject().put("background-color", if (night) "#0d1015" else "#eeece6")))
                .put(raster("tdt-roads", "tdt_vec"))
                .put(raster("tdt-names", "tdt_cva")))
            .toString()
    }
}

/** Pure parts (JVM-tested): where mainland China is, and the tile address. */
object ChinaRegion {
    /**
     * Mainland China's outline, coarse (about 20 km off at the borders, which is fine: near a border the usual map is
     * shown a little early or late). Longitude, latitude.
     */
    private val OUTLINE = arrayOf(
        doubleArrayOf(73.5, 39.4), doubleArrayOf(75.0, 37.0), doubleArrayOf(78.0, 35.5), doubleArrayOf(79.0, 32.5),
        doubleArrayOf(81.0, 30.2), doubleArrayOf(85.0, 28.3), doubleArrayOf(88.0, 27.9), doubleArrayOf(89.5, 28.1),
        doubleArrayOf(92.0, 26.9), doubleArrayOf(97.0, 28.2), doubleArrayOf(98.0, 24.1), doubleArrayOf(97.5, 23.9),
        doubleArrayOf(99.5, 22.1), doubleArrayOf(101.7, 21.2), doubleArrayOf(102.2, 22.4), doubleArrayOf(105.3, 23.3),
        doubleArrayOf(106.7, 22.0), doubleArrayOf(108.0, 21.5), doubleArrayOf(108.6, 18.2), doubleArrayOf(110.0, 18.0),
        doubleArrayOf(111.2, 19.6), doubleArrayOf(113.0, 21.8), doubleArrayOf(117.0, 23.5), doubleArrayOf(119.5, 25.5),
        doubleArrayOf(121.0, 28.0), doubleArrayOf(122.2, 30.0), doubleArrayOf(121.0, 32.5), doubleArrayOf(119.5, 35.0),
        doubleArrayOf(122.7, 37.4), doubleArrayOf(121.0, 38.6), doubleArrayOf(122.5, 39.3), doubleArrayOf(124.3, 39.9), doubleArrayOf(126.0, 41.4),
        doubleArrayOf(128.3, 41.9), doubleArrayOf(130.6, 42.4), doubleArrayOf(131.3, 44.9), doubleArrayOf(133.0, 45.1),
        doubleArrayOf(135.1, 48.4), doubleArrayOf(130.7, 48.9), doubleArrayOf(127.5, 49.8), doubleArrayOf(125.5, 53.1),
        doubleArrayOf(121.0, 53.3), doubleArrayOf(119.7, 50.0), doubleArrayOf(117.9, 49.5), doubleArrayOf(115.5, 47.6),
        doubleArrayOf(111.9, 45.1), doubleArrayOf(107.0, 42.4), doubleArrayOf(101.0, 42.6), doubleArrayOf(96.4, 42.7),
        doubleArrayOf(91.0, 45.4), doubleArrayOf(87.8, 49.2), doubleArrayOf(85.5, 47.1), doubleArrayOf(82.5, 45.3),
        doubleArrayOf(80.2, 42.2), doubleArrayOf(76.0, 40.4),
    )

    /** Hong Kong and Macao keep their own maps (and their own coordinates): lon/lat boxes. */
    private val OUTSIDE = arrayOf(
        doubleArrayOf(113.82, 22.13, 114.45, 22.57),   // Hong Kong (south of the Shenzhen river)
        doubleArrayOf(113.52, 22.10, 113.62, 22.22),   // Macao
    )

    fun inMainland(lat: Double, lon: Double): Boolean {
        if (OUTSIDE.any { b -> lon in b[0]..b[2] && lat in b[1]..b[3] }) return false
        var inside = false
        var j = OUTLINE.size - 1
        for (i in OUTLINE.indices) {
            val xi = OUTLINE[i][0]; val yi = OUTLINE[i][1]
            val xj = OUTLINE[j][0]; val yj = OUTLINE[j][1]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Tianditu keys are 32 hex characters. */
    fun validKey(tk: String): Boolean = tk.length == 32 && tk.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    /** One WMTS address of a Tianditu Web-Mercator layer ("vec" roads, "cva" names), server [s] 0..7. */
    fun tileUrl(s: Int, layer: String, tk: String): String =
        "https://t$s.tianditu.gov.cn/${layer}_w/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=$layer" +
            "&STYLE=default&TILEMATRIXSET=w&FORMAT=tiles&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&tk=$tk"
}
