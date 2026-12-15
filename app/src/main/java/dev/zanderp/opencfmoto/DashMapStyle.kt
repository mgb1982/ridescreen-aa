// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject

/**
 * Our own look for the vector map on the bike's dash, day and night, over OpenFreeMap's tiles (OpenStreetMap data). The
 * styles made for a phone or a desk do not work there: seen on the dash on 15 Dec 2026, the dark one hid the streets
 * under grey buildings and its names could not be read. Here: streets with contrast, wider the more they matter, big
 * names, parks and water for orientation, no shops, no house numbers and nothing standing on the streets.
 * Sizes are in dash pixels (800 wide, density 1).
 */
internal object DashMapStyle {
    private const val TILES = "https://tiles.openfreemap.org/planet"
    private const val GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"
    private const val SRC = "openmaptiles"

    class Look(
        val ground: String, val green: String, val water: String, val block: String,
        val walk: String, val edge: String, val minor: String, val middle: String, val main: String, val motorway: String, val rail: String,
        val name: String, val halo: String, val ref: String, val place: String,
    )

    val DAY = Look(
        ground = "#eeece6", green = "#cbe3bb", water = "#a3cdea", block = "#e0dcd3",
        walk = "#d5cfc2", edge = "#b9b3a6", minor = "#ffffff", middle = "#fff0b8", main = "#ffd76e", motorway = "#f59b3d", rail = "#b3aea4",
        name = "#1d2127", halo = "#ffffff", ref = "#7a3d00", place = "#5d636d",
    )
    val NIGHT = Look(
        ground = "#0d1015", green = "#12241a", water = "#10304a", block = "#151a22",
        walk = "#242b35", edge = "#05070a", minor = "#48525f", middle = "#66717f", main = "#8f866a", motorway = "#b9792a", rail = "#2b323c",
        name = "#eef1f5", halo = "#0a0d11", ref = "#ffc46b", place = "#9aa4b2",
    )

    fun json(night: Boolean): String {
        val k = if (night) NIGHT else DAY
        val layers = JSONArray()
        layers.put(JSONObject().put("id", "ground").put("type", "background").put("paint", JSONObject().put("background-color", k.ground)))
        fill(layers, "wood", "landcover", k.green, isOneOf("class", "wood", "grass"))
        fill(layers, "park", "park", k.green, null)
        fill(layers, "green-land", "landuse", k.green, isOneOf("class", "cemetery", "pitch", "stadium"))
        fill(layers, "water", "water", k.water, null)
        line(layers, "river", "waterway", k.water, isOneOf("class", "river", "canal"), 2.0, 5.0, null)
        fill(layers, "block", "building", k.block, null, minZoom = 14.5)
        line(layers, "rail", "transportation", k.rail, isOneOf("class", "rail"), 1.0, 2.5, null)
        // Where bikes do not go, only a hint: without it an old town was a black hole with streets around it.
        line(layers, "walk", "transportation", k.walk, isOneOf("class", "path", "pedestrian"), 0.4, 3.0, 14.0)
        // Every edge first and every surface after, so that streets join without a seam.
        val roads = listOf(
            Road("minor", k.minor, listOf("minor", "service"), 0.6, 8.0, 13.0),
            Road("middle", k.middle, listOf("tertiary", "secondary"), 2.0, 11.0, 10.0),
            Road("main", k.main, listOf("primary", "trunk"), 2.8, 13.0, 7.0),
            Road("motorway", k.motorway, listOf("motorway"), 3.2, 14.0, 5.0),
        )
        for (r in roads) line(layers, "edge-${r.id}", "transportation", k.edge, isOneOf("class", *r.classes.toTypedArray()), r.thin + 1.6, r.wide + 3.0, r.from)
        for (r in roads) line(layers, "road-${r.id}", "transportation", r.color, isOneOf("class", *r.classes.toTypedArray()), r.thin, r.wide, r.from)
        names(layers, "name-minor", k, isOneOf("class", "minor", "service", "tertiary"), 15.0, 14.0)
        names(layers, "name-main", k, isOneOf("class", "secondary", "primary", "trunk", "motorway"), 17.0, 11.0)
        layers.put(
            symbol("ref", "transportation_name", JSONArray("""["all",["has","ref"],["in",["get","class"],["literal",["motorway","trunk","primary","secondary"]]]]"""))
                .put("minzoom", 8.0)
                .put("layout", JSONObject().put("text-field", JSONArray("""["get","ref"]""")).put("text-font", JSONArray(listOf("Noto Sans Bold")))
                    .put("text-size", 17).put("symbol-placement", "line").put("symbol-spacing", 320).put("text-rotation-alignment", "viewport").put("text-pitch-alignment", "viewport").put("text-padding", 12))
                .put("paint", text(k.ref, k.halo, 3.0)),
        )
        place(layers, "place-small", k, listOf("suburb", "quarter", "village", "neighbourhood"), 17, 11.0, 15.2)
        place(layers, "place-town", k, listOf("town", "city"), 22, 5.0, 14.0)
        return JSONObject().put("version", 8).put("name", if (night) "RideScreen dash night" else "RideScreen dash day")
            .put("glyphs", GLYPHS)
            .put("sources", JSONObject().put(SRC, JSONObject().put("type", "vector").put("url", TILES)))
            .put("layers", layers).toString()
    }

    private class Road(val id: String, val color: String, val classes: List<String>, val thin: Double, val wide: Double, val from: Double)

    private fun isOneOf(key: String, vararg values: String): JSONArray =
        JSONArray().put("in").put(JSONArray().put("get").put(key)).put(JSONArray().put("literal").put(JSONArray(values.toList())))

    private fun layer(id: String, type: String, from: String, filter: JSONArray?): JSONObject =
        JSONObject().put("id", id).put("type", type).put("source", SRC).put("source-layer", from).apply { if (filter != null) put("filter", filter) }

    private fun fill(out: JSONArray, id: String, from: String, color: String, filter: JSONArray?, minZoom: Double? = null) {
        out.put(layer(id, "fill", from, filter).apply { if (minZoom != null) put("minzoom", minZoom) }
            .put("paint", JSONObject().put("fill-color", color).put("fill-antialias", true)))
    }

    /** [thin] wide at zoom 11 and [wide] at 16, growing as the ground does. */
    private fun line(out: JSONArray, id: String, from: String, color: String, filter: JSONArray?, thin: Double, wide: Double, minZoom: Double?) {
        val width = JSONArray().put("interpolate").put(JSONArray().put("exponential").put(1.5)).put(JSONArray().put("zoom"))
            .put(11).put(thin).put(16).put(wide).put(18).put(wide * 2)
        out.put(layer(id, "line", from, filter).apply { if (minZoom != null) put("minzoom", minZoom) }
            .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
            .put("paint", JSONObject().put("line-color", color).put("line-width", width)))
    }

    private fun symbol(id: String, from: String, filter: JSONArray?): JSONObject = layer(id, "symbol", from, filter)
    private fun text(color: String, halo: String, width: Double): JSONObject =
        JSONObject().put("text-color", color).put("text-halo-color", halo).put("text-halo-width", width)

    private fun names(out: JSONArray, id: String, k: Look, filter: JSONArray, size: Double, minZoom: Double) {
        out.put(symbol(id, "transportation_name", filter).put("minzoom", minZoom)
            .put("layout", JSONObject().put("text-field", JSONArray("""["get","name"]""")).put("text-font", JSONArray(listOf("Noto Sans Bold")))
                .put("text-size", size).put("symbol-placement", "line").put("symbol-spacing", 260).put("text-max-angle", 30).put("text-padding", 6))
            .put("paint", text(k.name, k.halo, 2.2)))
    }

    private fun place(out: JSONArray, id: String, k: Look, classes: List<String>, size: Int, minZoom: Double, maxZoom: Double) {
        out.put(symbol(id, "place", isOneOf("class", *classes.toTypedArray())).put("minzoom", minZoom).put("maxzoom", maxZoom)
            .put("layout", JSONObject().put("text-field", JSONArray("""["get","name"]""")).put("text-font", JSONArray(listOf("Noto Sans Bold")))
                .put("text-size", size).put("text-max-width", 8).put("text-padding", 14))
            .put("paint", text(k.place, k.halo, 2.5)))
    }
}
