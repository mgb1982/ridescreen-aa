// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.SpeedCameraLogic.ParsedDirection
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

// Port of OsmSpeedCameraProvider.swift: the Overpass query, its parsing, and the pure helpers around them.
// The network call itself lives in SafetyNetwork (SafetyDataAndroid.kt); nothing here uses android.*.

/** Why an Overpass request did not give usable data (Swift `OsmError`). */
sealed class OsmError(message: String) : Exception(message) {
    /** HTTP error; [retryAfter] is the server's `Retry-After` (seconds) when it sent one. */
    class Http(val code: Int, val retryAfter: Double? = null) : OsmError("HTTP $code")

    /** HTTP 200 whose body carries a runtime error ("remark": query timed out / out of memory). */
    class Runtime(val remark: String) : OsmError(remark)

    /** Not the JSON we asked for. */
    class Invalid : OsmError("invalid response")
}

/**
 * What one Overpass request around the rider returns: cameras, average-speed sections and the roads
 * (with their speed limits) of the area. [fetchedAt]: seconds since the epoch.
 */
data class OsmSafetyTile(
    val box: OsmSpeedCameraProvider.BBox,
    val cameras: List<SpeedCamera>,
    val sections: List<SpeedSection>,
    val ways: List<RoadWay>,
    val fetchedAt: Double,
    /**
     * The roads are from our own cells ([LimitCells]), which carry no cameras: those are the country's catalogue or,
     * where there is none, they have still to be asked for.
     */
    val camerasMissing: Boolean = false,
)

/**
 * Speed-camera source backed by OpenStreetMap (Overpass API): free, international. Fixed, average (tramo)
 * and red-light cameras wherever the community mapped them; no live/mobile radii.
 */
object OsmSpeedCameraProvider {
    /** Same endpoint as OverpassClient. */
    const val overpassURL = "https://overpass-api.de/api/interpreter"
    /**
     * The public servers, asked one after another in each attempt until one gives a good answer, the main one
     * always first (as the iPhone app does). On 15 Dec 2026 the mirrors answered 200 with an error page, their
     * database gone: that counts as a failure and costs a fraction of a second.
     */
    val overpassURLs = listOf(
        overpassURL,
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )

    data class BBox(val south: Double, val west: Double, val north: Double, val east: Double)

    /** Bounding box around the path, padded by `paddingMeters` on every side. Null for an empty path. */
    fun boundingBox(along: List<SafetyPoint>, paddingMeters: Double): BBox? {
        val first = along.firstOrNull() ?: return null
        var minLat = first.latitude
        var maxLat = first.latitude
        var minLon = first.longitude
        var maxLon = first.longitude
        for (p in along) {
            minLat = min(minLat, p.latitude); maxLat = max(maxLat, p.latitude)
            minLon = min(minLon, p.longitude); maxLon = max(maxLon, p.longitude)
        }
        val dLat = paddingMeters / 111_320.0
        val dLon = paddingMeters / (111_320.0 * max(0.1, cos(minLat * Math.PI / 180)))
        return BBox(minLat - dLat, minLon - dLon, maxLat + dLat, maxLon + dLon)
    }

    /** A coordinate as Overpass wants it: plain decimal, never "1.0E-5", whatever the system language. */
    private fun plain(v: Double): String = BigDecimal(java.lang.Double.toString(v)).toPlainString()

    /**
     * One query for everything the dash needs in an area: cameras (nodes tagged `highway=speed_camera` or with
     * an `enforcement` tag), enforcement relations (average-speed sections and their devices), and the roads
     * with a `maxspeed` (plus the roads that carry a camera, to tell which way "forward" is), with geometry.
     * Without [roadLimits], only the cameras and the roads that carry them.
     */
    fun tileQuery(box: BBox, roadLimits: Boolean = true): String {
        val bbox = "(${plain(box.south)},${plain(box.west)},${plain(box.north)},${plain(box.east)})"
        val enforcement = "[\"enforcement\"~\"^(maxspeed|average_speed|traffic_signals)$\"]"
        // Driveable roads only: footpaths and tracks would make the answer several times bigger for nothing.
        val roads = "[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|" +
            "living_street|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$\"]"
        val limits = if (!roadLimits) emptyList() else listOf(
            "way", roads, "[\"maxspeed\"]", bbox, ";",
            "way", roads, "[\"maxspeed:forward\"]", bbox, ";",
            "way", roads, "[\"maxspeed:backward\"]", bbox, ";",
        )
        val parts = listOf(
            "[out:json][timeout:40];",
            "(node[\"highway\"=\"speed_camera\"]", bbox, ";node", enforcement, bbox, ";)->.cams;",
            "relation[\"type\"=\"enforcement\"]", enforcement, bbox, "->.rels;",
            "(", *limits.toTypedArray(),
            "way(bn.cams)[\"highway\"];)->.roads;",
            ".cams out body;.rels out geom;.roads out geom;",
        )
        return parts.joinToString("")
    }

    /** The body of the POST: `data=` plus the query, percent-encoded (unreserved: letters, digits and `-._~`). */
    fun postBody(query: String): ByteArray {
        val sb = StringBuilder("data=")
        for (b in query.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val unreserved = (c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (unreserved) sb.append(c.toChar()) else sb.append('%').append(String.format(Locale.ROOT, "%02X", c))
        }
        return sb.toString().toByteArray(Charsets.US_ASCII)
    }

    class Parsed(
        val cameras: List<SpeedCamera> = emptyList(),
        val sections: List<SpeedSection> = emptyList(),
        val ways: List<RoadWay> = emptyList(),
    )

    /**
     * Throws when an Overpass answer is a failure in disguise: HTTP 200 with a "remark" saying the query
     * timed out or ran out of memory (the elements are then empty or cut short).
     */
    fun validate(root: JSONObject) {
        val remark = root.opt("remark") as? String ?: return
        val text = remark.lowercase(Locale.ROOT)
        if (text.contains("runtime") || text.contains("timed out") || text.contains("out of memory")) {
            throw OsmError.Runtime(remark)
        }
    }

    // --- JSON helpers: Swift `as? Double` / `as? [[String: Any]]` semantics --------------------------------

    private fun number(o: JSONObject, key: String): Double? = (o.opt(key) as? Number)?.toDouble()

    private fun long(o: JSONObject, key: String): Long? = (o.opt(key) as? Number)?.toLong()

    private fun string(o: JSONObject, key: String): String? = o.opt(key) as? String

    /** `[String: String]`: Swift gives up on the whole dictionary when one value is not a string. */
    private fun tags(o: JSONObject): Map<String, String> {
        val t = o.opt("tags") as? JSONObject ?: return emptyMap()
        val out = HashMap<String, String>()
        val keys = t.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = t.opt(k) as? String ?: return emptyMap()
        }
        return out
    }

    /** `[[String: Any]]`: null when it is not an array or one item is not an object. */
    private fun objects(any: Any?): List<JSONObject>? {
        val arr = any as? JSONArray ?: return null
        val out = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) out.add(arr.opt(i) as? JSONObject ?: return null)
        return out
    }

    private fun coordinates(geometry: Any?): List<SafetyPoint> =
        (objects(geometry) ?: emptyList()).mapNotNull { p ->
            val lat = number(p, "lat") ?: return@mapNotNull null
            val lon = number(p, "lon") ?: return@mapNotNull null
            SafetyPoint(lat, lon)
        }

    /** Parses an Overpass answer; anything that is not JSON is [OsmError.Invalid]. */
    private fun root(json: String): JSONObject =
        try { JSONObject(json) } catch (_: JSONException) { throw OsmError.Invalid() }

    fun parseElements(json: ByteArray): Parsed = parseElements(String(json, Charsets.UTF_8))

    /**
     * Parses an Overpass response of the tile query. Throws on anything that is not a good answer, so the
     * caller keeps the data it already has.
     */
    fun parseElements(json: String): Parsed {
        val root = root(json)
        validate(root)
        val elements = objects(root.opt("elements")) ?: throw OsmError.Invalid()

        val cameras = ArrayList<SpeedCamera>()
        val allSections = ArrayList<SpeedSection>()
        val ways = ArrayList<RoadWay>()
        val cameraIndex = HashMap<Long, Int>()
        fun add(camera: SpeedCamera) {
            val id = camera.osmID
            val i = if (id != null) cameraIndex[id] else null
            if (i != null) {
                cameras[i] = camera
            } else {
                if (id != null) cameraIndex[id] = cameras.size
                cameras.add(camera)
            }
        }

        for (el in elements) {
            val type = string(el, "type")
            val id = long(el, "id") ?: 0L
            val tags = tags(el)
            if (type == "node" || (type == null && el.has("lat"))) {
                val lat = number(el, "lat") ?: continue
                val lon = number(el, "lon") ?: continue
                if (!isCameraNode(tags)) continue
                add(camera(tags, id, lat, lon))
            } else if (type == "way") {
                val wayCoordinates = coordinates(el.opt("geometry"))
                if (tags["highway"] == null) continue
                val way = RoadWay.make(id, wayCoordinates, tags) ?: continue
                ways.add(way)
            }
        }
        // Relations after the nodes, so a device that is also a tagged node is merged rather than doubled.
        for (el in elements) {
            if (string(el, "type") != "relation") continue
            val tags = tags(el)
            if (tags["type"] != "enforcement") continue
            val enforced = kind(fromEnforcement = tags["enforcement"]) ?: continue
            val relationID = long(el, "id") ?: 0L
            val limit = speedLimitKmh(tags["maxspeed"])
            val devices = ArrayList<Pair<Long, SafetyPoint>>()
            // A section may list several "from" (slip roads joining it) and several "to": every one counts.
            val froms = ArrayList<SafetyPoint>()
            val tos = ArrayList<SafetyPoint>()
            for (member in objects(el.opt("members")) ?: emptyList()) {
                if (string(member, "type") != "node") continue
                val lat = number(member, "lat") ?: continue
                val lon = number(member, "lon") ?: continue
                val coordinate = SafetyPoint(lat, lon)
                val ref = long(member, "ref") ?: 0L
                when (string(member, "role")) {
                    "device" -> devices.add(Pair(ref, coordinate))
                    "from" -> froms.add(coordinate)
                    "to" -> tos.add(coordinate)
                    else -> {}
                }
            }
            // Old-style relations have no device members: the section's ends are where the cameras are.
            if (devices.isEmpty() && enforced == SpeedCamera.Kind.AVERAGE && froms.isNotEmpty() && tos.isNotEmpty()) {
                devices.add(Pair(0L, froms.first()))
                devices.add(Pair(0L, tos.first()))
            }
            for ((deviceID, deviceCoordinate) in devices) {
                val i = if (deviceID != 0L) cameraIndex[deviceID] else null
                if (i != null) {
                    val old = cameras[i]
                    add(
                        SpeedCamera(
                            kind = enforced, latitude = old.latitude, longitude = old.longitude,
                            speedLimitKmh = old.speedLimitKmh ?: limit, bearingDegrees = old.bearingDegrees,
                            extraBearings = old.extraBearings, wayRelativeDirection = old.wayRelativeDirection,
                            osmID = old.osmID,
                        ),
                    )
                } else {
                    add(
                        SpeedCamera(
                            kind = enforced, latitude = deviceCoordinate.latitude, longitude = deviceCoordinate.longitude,
                            speedLimitKmh = limit, bearingDegrees = null, osmID = if (deviceID == 0L) null else deviceID,
                        ),
                    )
                }
            }
            if (enforced == SpeedCamera.Kind.AVERAGE) {
                // "paths": one line per entry ("from"), in their order; null where none could be worked out.
                val paths = (el.opt("paths") as? org.json.JSONArray)?.let { a -> (0 until a.length()).map { a.opt(it) as? String } }.orEmpty()
                allSections += sections(relationID, limit, froms, tos, devices.map { it.second }, paths)
            }
        }
        return Parsed(cameras, allSections, ways)
    }

    /**
     * The average-speed sections of one enforcement relation: one per entry ("from") to the farthest exit ("to"),
     * so riding in from any of its slip roads starts the average. Without from/to, the two devices farthest apart
     * are the ends. Ids are the relation's, then relation x 100 + n for the other entries.
     */
    fun sections(
        relationID: Long,
        limitKmh: Double?,
        froms: List<SafetyPoint>,
        tos: List<SafetyPoint>,
        devices: List<SafetyPoint>,
        paths: List<String?> = emptyList(),
    ): List<SpeedSection> {
        val pairs = ArrayList<Pair<SafetyPoint, SafetyPoint>>()
        if (froms.isNotEmpty() && tos.isNotEmpty()) {
            for (from in froms) {
                val end = tos.maxByOrNull { PlanarGeo.distance(from, it) } ?: continue
                pairs.add(Pair(from, end))
            }
        } else if (devices.size >= 2) {
            var a = devices[0]
            var b = devices[1]
            var farthest = -1.0
            for (i in devices.indices) {
                for (j in i + 1 until devices.size) {
                    val d = PlanarGeo.distance(devices[i], devices[j])
                    if (d > farthest) { a = devices[i]; b = devices[j]; farthest = d }
                }
            }
            pairs.add(Pair(a, b))
        }
        val out = ArrayList<SpeedSection>()
        for ((n, pair) in pairs.withIndex()) {
            if (PlanarGeo.distance(pair.first, pair.second) <= 200) continue
            val id = if (n == 0) relationID else relationID * 100 + n
            out.add(
                SpeedSection(
                    id, limitKmh, pair.first.latitude, pair.first.longitude,
                    pair.second.latitude, pair.second.longitude,
                    sectionPath(paths.getOrNull(n)),
                ),
            )
        }
        return out
    }

    /** A section's line from the catalogue (polyline, 1e5); empty when absent or malformed. */
    fun sectionPath(text: String?): List<SafetyPoint> {
        if (text.isNullOrEmpty()) return emptyList()
        val line = RouteCodec.decodeLine(text) ?: return emptyList()
        if (line.size < 2 || line.any { it.first !in -90.0..90.0 || it.second !in -180.0..180.0 }) return emptyList()
        return line.map { SafetyPoint(it.first, it.second) }
    }

    /** Parses an Overpass response into speed cameras (empty on anything unusable). */
    fun parse(json: String): List<SpeedCamera> =
        try { parseElements(json).cameras } catch (_: OsmError) { emptyList() }

    /**
     * A node that is a speed camera. `highway=traffic_signals` + `surveillance:type=camera` is not: that is
     * an ordinary CCTV camera at a junction, not an enforcement device.
     */
    fun isCameraNode(tags: Map<String, String>): Boolean {
        if (tags["highway"] == "speed_camera") return true
        return kind(fromEnforcement = tags["enforcement"]) != null
    }

    /** `enforcement=*` of a node or an enforcement relation. Null for values that are not about speed / red lights. */
    fun kind(fromEnforcement: String?): SpeedCamera.Kind? = when ((fromEnforcement ?: "").lowercase(Locale.ROOT)) {
        "maxspeed" -> SpeedCamera.Kind.FIXED
        "average_speed" -> SpeedCamera.Kind.AVERAGE
        "traffic_signals" -> SpeedCamera.Kind.RED_LIGHT
        else -> null
    }

    /** A camera from a tagged node, with its direction when the tags give one. */
    fun camera(tags: Map<String, String>, id: Long, latitude: Double, longitude: Double): SpeedCamera {
        var camera = SpeedCamera(
            kind = kind(tags), latitude = latitude, longitude = longitude,
            speedLimitKmh = speedLimitKmh(tags["maxspeed"]), bearingDegrees = null,
            osmID = if (id == 0L) null else id,
        )
        for (key in listOf("direction", "camera:direction", "speed_camera:direction")) {
            val text = tags[key] ?: continue
            when (val d = SpeedCameraLogic.parseDirection(text)) {
                is ParsedDirection.Bearings ->
                    camera = camera.copy(bearingDegrees = d.degrees.firstOrNull(), extraBearings = d.degrees.drop(1))
                is ParsedDirection.Relative -> camera = camera.copy(wayRelativeDirection = d.sign)
                ParsedDirection.Unknown -> {}
            }
            break
        }
        return camera
    }

    fun kind(tags: Map<String, String>): SpeedCamera.Kind {
        // The tag that says what the device enforces beats any guess from free text.
        kind(fromEnforcement = tags["enforcement"])?.let { return it }
        val note = (tags["note"] ?: "").lowercase(Locale.ROOT)
        tags["speed_camera:type"]?.lowercase(Locale.ROOT)?.let { type ->
            if (type.contains("average") || type.contains("distance")) return SpeedCamera.Kind.AVERAGE
            if (type.contains("red") || type.contains("traffic")) return SpeedCamera.Kind.RED_LIGHT
            if (type.contains("mobile")) return SpeedCamera.Kind.MOBILE
        }
        if (note.contains("tram") || note.contains("tramo") || note.contains("average")) return SpeedCamera.Kind.AVERAGE
        if (note.contains("rojo") || note.contains("red light")) return SpeedCamera.Kind.RED_LIGHT
        return SpeedCamera.Kind.FIXED
    }

    /** "50" -> 50 km/h, "50 mph" -> ~80.5 km/h, "ES:urban" -> 50, "none" / null -> null. */
    fun speedLimitKmh(text: String?): Double? = OsmSpeedLimit.kmh(text)

    /**
     * Builds the tile from an Overpass answer: parses it, resolves "forward" / "backward" camera directions on
     * the full geometry, then keeps the simplified roads (smaller to store and to match against).
     */
    fun tileFrom(response: ByteArray, box: BBox, now: Double): OsmSafetyTile {
        val parsed = parseElements(response)
        val cameras = SpeedCameraLogic.resolveRelativeDirections(parsed.cameras, parsed.ways)
        return OsmSafetyTile(box, cameras, parsed.sections, parsed.ways.map { it.simplified() }, now)
    }
}
