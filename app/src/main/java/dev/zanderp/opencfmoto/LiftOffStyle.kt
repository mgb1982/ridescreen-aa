// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject

/** The look of the map in the "Lift-off" film: the Earth at night, with its roads lit and the route as a wire of light. */
internal object LiftOffStyle {
    private const val SRC = "openmaptiles"
    private const val TILES = "https://tiles.openfreemap.org/planet"

    fun json(route: List<LiftOffPlan.Spot>?): String {
        val layers = JSONArray()
        layers.put(JSONObject().put("id", "ground").put("type", "background").put("paint", JSONObject().put("background-color", "#070b14")))
        fill(layers, "wood", "landcover", "#0a1a18", isOneOf("class", "wood", "grass"))
        fill(layers, "park", "park", "#0a1c18", null)
        fill(layers, "water", "water", "#0a2747", null)
        // The coast shines a little: it is what tells one country from another from up there.
        line(layers, "coast-glow", "water", "#2b8fd6", null, stops(0 to 2.5, 8 to 5.0, 14 to 3.0), blur = 4.0, alpha = 0.55)
        line(layers, "coast", "water", "#64c8ff", null, stops(0 to 0.7, 8 to 1.0, 14 to 0.8), alpha = 0.7)
        line(layers, "river", "waterway", "#164a78", isOneOf("class", "river", "canal"), stops(8 to 0.6, 14 to 3.0))
        val minor = isOneOf("class", "minor", "service", "tertiary")
        val main = isOneOf("class", "secondary", "primary", "trunk")
        val fast = isOneOf("class", "motorway")
        line(layers, "minor", "transportation", "#2d6d8c", minor, stops(12 to 0.5, 14 to 1.2, 17 to 5.0), from = 12.0, alpha = fade(0.9, 12.0))
        line(layers, "main-glow", "transportation", "#e08a2c", main, stops(6 to 1.5, 12 to 5.0, 17 to 20.0), blur = 6.0, alpha = byRoad(0.35), from = 6.0)
        line(layers, "main", "transportation", "#ffc06a", main, stops(6 to 0.4, 12 to 1.4, 17 to 6.0), alpha = byRoad(1.0), from = 6.0)
        line(layers, "fast-glow", "transportation", "#ff8a1f", fast, stops(3 to 2.5, 10 to 7.0, 17 to 30.0), blur = 8.0, alpha = fade(0.55, 4.0), from = 3.0)
        line(layers, "fast", "transportation", "#ffe0a8", fast, stops(3 to 0.5, 10 to 1.8, 17 to 8.0), alpha = fade(1.0, 4.0), from = 3.0)
        // Where people live, seen from far away.
        layers.put(circle("city", isOneOf("class", "city"), stops(2 to 3.0, 6 to 14.0, 9 to 46.0), "#ffb45e", fade(0.55, 3.0), 2.0, 11.0))
        layers.put(circle("town", isOneOf("class", "town"), stops(5 to 2.0, 9 to 16.0), "#ffb45e", 0.4, 5.0, 11.5))
        if (route != null) {
            line(layers, "route-halo", null, "#00d2ff", null, stops(3 to 7.0, 10 to 18.0, 17 to 46.0), blur = 14.0, alpha = 0.55)
            line(layers, "route-mid", null, "#38e8ff", null, stops(3 to 3.0, 10 to 7.0, 17 to 18.0), blur = 3.0, alpha = 0.95)
            line(layers, "route-core", null, "#ffffff", null, stops(3 to 1.0, 10 to 2.4, 17 to 6.0))
        }
        layers.put(
            JSONObject().put("id", "buildings").put("type", "fill-extrusion").put("source", SRC).put("source-layer", "building").put("minzoom", 13.0)
                .put("paint", JSONObject()
                    .put("fill-extrusion-color", JSONArray("""["interpolate",["linear"],$HEIGHT,0,"#0c2436",12,"#11405c",30,"#1c6888",80,"#6fd8f6"]"""))
                    .put("fill-extrusion-height", JSONArray(HEIGHT))
                    .put("fill-extrusion-base", JSONArray("""["coalesce",["get","render_min_height"],0]"""))
                    .put("fill-extrusion-vertical-gradient", true)
                    .put("fill-extrusion-opacity", fade(0.86, 13.0))),
        )
        val sources = JSONObject().put(SRC, JSONObject().put("type", "vector").put("url", TILES))
        if (route != null) {
            val line = JSONArray()
            for (p in route) line.put(JSONArray().put(p.lon).put(p.lat))
            sources.put("route", JSONObject().put("type", "geojson").put("data",
                JSONObject().put("type", "Feature").put("properties", JSONObject()).put("geometry", JSONObject().put("type", "LineString").put("coordinates", line))))
        }
        return JSONObject().put("version", 8).put("name", "RideScreen lift-off")
            .put("light", JSONObject().put("anchor", "viewport").put("color", "#bfefff").put("intensity", 0.45))
            .put("sources", sources).put("layers", layers).toString()
    }

    /** The whole Earth in one picture, for the globe: land in red, lights in green, coasts in blue ([LiftOffGlobe]). Made once, at home. */
    fun worldJson(): String {
        val layers = JSONArray()
        layers.put(JSONObject().put("id", "ground").put("type", "background").put("paint", JSONObject().put("background-color", "#ff0000")))
        fill(layers, "water", "water", "#000000", null)
        line(layers, "coast", "water", "#0000ff", null, stops(0 to 1.2, 6 to 2.0), blur = 1.0)
        line(layers, "fast", "transportation", "#ffff00", isOneOf("class", "motorway", "trunk"), stops(3 to 0.8, 6 to 1.4), blur = 1.0, alpha = 0.6)
        layers.put(circle("city", isOneOf("class", "city", "town"), stops(2 to 1.2, 4 to 2.6, 6 to 5.0), "#ffff00", 0.95, 1.0, 12.0))
        return JSONObject().put("version", 8).put("name", "RideScreen world")
            .put("sources", JSONObject().put(SRC, JSONObject().put("type", "vector").put("url", TILES))).put("layers", layers).toString()
    }

    private const val HEIGHT = """["coalesce",["get","render_height"],["get","height"],6]"""

    private fun stops(vararg at: Pair<Int, Double>): JSONArray =
        JSONArray().put("interpolate").put(JSONArray().put("exponential").put(1.4)).put(JSONArray().put("zoom")).apply { for ((z, v) in at) put(z).put(v) }

    /** What the map has from zoom [from] on comes in little by little, not all of it in one picture. */
    private fun fade(alpha: Double, from: Double): JSONArray =
        JSONArray("""["interpolate",["linear"],["zoom"],$from,0,${from + 0.9},$alpha]""")

    /** The same for the roads, which are not all in the map from the same zoom: trunk 5, primary 7, secondary 9. */
    private fun byRoad(alpha: Double): JSONArray {
        fun of(primary: Double, secondary: Double) = """["match",["get","class"],"trunk",$alpha,"primary",$primary,$secondary]"""
        return JSONArray("""["interpolate",["linear"],["zoom"],6,0,6.9,${of(0.0, 0.0)},7,${of(0.0, 0.0)},7.9,${of(alpha, 0.0)},9,${of(alpha, 0.0)},9.9,$alpha]""")
    }

    private fun isOneOf(key: String, vararg values: String): JSONArray =
        JSONArray().put("in").put(JSONArray().put("get").put(key)).put(JSONArray().put("literal").put(JSONArray(values.toList())))

    private fun fill(out: JSONArray, id: String, from: String, color: String, filter: JSONArray?) {
        out.put(JSONObject().put("id", id).put("type", "fill").put("source", SRC).put("source-layer", from)
            .apply { if (filter != null) put("filter", filter) }.put("paint", JSONObject().put("fill-color", color)))
    }

    /** [layer] null: the route. */
    private fun line(out: JSONArray, id: String, layer: String?, color: String, filter: JSONArray?, width: JSONArray, blur: Double = 0.0, alpha: Any = 1.0, from: Double? = null) {
        out.put(JSONObject().put("id", id).put("type", "line").put("source", if (layer == null) "route" else SRC)
            .apply { if (layer != null) put("source-layer", layer); if (filter != null) put("filter", filter); if (from != null) put("minzoom", from) }
            .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
            .put("paint", JSONObject().put("line-color", color).put("line-width", width).put("line-blur", blur).put("line-opacity", alpha)))
    }

    private fun circle(id: String, filter: JSONArray, radius: JSONArray, color: String, alpha: Any, from: Double, to: Double): JSONObject =
        JSONObject().put("id", id).put("type", "circle").put("source", SRC).put("source-layer", "place").put("filter", filter).put("minzoom", from).put("maxzoom", to)
            .put("paint", JSONObject().put("circle-color", color).put("circle-radius", radius).put("circle-blur", 1.0).put("circle-opacity", alpha))
}
