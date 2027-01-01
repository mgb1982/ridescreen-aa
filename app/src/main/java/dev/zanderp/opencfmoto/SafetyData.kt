// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// Port of the pure parts of SafetyDataService.swift: the policies, the backoff, the merge, the tile store
// and the country catalogue. No android.* here: times are seconds since the epoch (see SafetyClock) and the
// disk functions take a java.io.File directory, so all of it runs in JVM tests with a temporary folder.
// Not ported: SafetyIncidentPolicy and the HERE incident code (Android does not use HERE).

/** Network timeouts for the safety data, in milliseconds (Swift `SafetyHTTP`; the URLSession itself is in SafetyNetwork). */
object SafetyHTTP {
    // The public Overpass server took 43 s for a 5 km square of Barcelona (3 Dec 2026): 12/25 s gave up on
    // every request of a ride. Cameras no longer depend on it (see CameraCatalog); the limits still do.
    /** Idle time allowed between two chunks of an answer (Swift `timeoutIntervalForRequest`). */
    const val requestTimeoutMs = 45_000
    /** Whole request, connection to last byte (Swift `timeoutIntervalForResource`). */
    const val resourceTimeoutMs = 60_000
}

/** Small key/value store for the rider's switches and the catalogue bookkeeping (UserDefaults in Swift). */
interface SafetyPrefs {
    fun getBoolean(key: String): Boolean?
    fun getDouble(key: String): Double?
    fun getString(key: String): String?
    fun putBoolean(key: String, value: Boolean)
    fun putDouble(key: String, value: Double)
    /** Null removes the key. */
    fun putString(key: String, value: String?)
}

/** In-memory [SafetyPrefs], for tests. */
class MemorySafetyPrefs : SafetyPrefs {
    val values = HashMap<String, Any>()
    override fun getBoolean(key: String): Boolean? = values[key] as? Boolean
    override fun getDouble(key: String): Double? = (values[key] as? Number)?.toDouble()
    override fun getString(key: String): String? = values[key] as? String
    override fun putBoolean(key: String, value: Boolean) { values[key] = value }
    override fun putDouble(key: String, value: Double) { values[key] = value }
    override fun putString(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

/** When and where to fetch the map tile (cameras, sections, roads with limits) around the rider. */
object SafetyTilePolicy {
    /** Half the side of the area fetched (m): a 4 km square (5 km was too slow for Overpass in a big city). */
    const val halfSideMeters = 2_000.0
    /** Fetch again when the rider is this close to an edge (m)... */
    const val edgeMarginMeters = 800.0
    /** ...or when the data is older than this (s) and the rider is on the move. */
    const val maxAgeSeconds = 12.0 * 60
    /** While moving fast the area is centred this far ahead of the rider (m), so it lasts longer. */
    const val aheadBiasMeters = 1_000.0

    fun box(center: SafetyPoint, headingDegrees: Double?, speedKmh: Double?): OsmSpeedCameraProvider.BBox {
        var c = center
        if (headingDegrees != null && (speedKmh ?: 0.0) > 30) {
            val rad = headingDegrees * Math.PI / 180
            c = SafetyPoint(
                center.latitude + cos(rad) * aheadBiasMeters / PlanarGeo.metersPerDegree,
                center.longitude + kotlin.math.sin(rad) * aheadBiasMeters /
                    (PlanarGeo.metersPerDegree * max(0.1, cos(center.latitude * Math.PI / 180))),
            )
        }
        val dLat = halfSideMeters / PlanarGeo.metersPerDegree
        val dLon = halfSideMeters / (PlanarGeo.metersPerDegree * max(0.1, cos(c.latitude * Math.PI / 180)))
        return OsmSpeedCameraProvider.BBox(c.latitude - dLat, c.longitude - dLon, c.latitude + dLat, c.longitude + dLon)
    }

    fun needsRefetch(
        box: OsmSpeedCameraProvider.BBox?,
        fetchedAt: Double?,
        position: SafetyPoint,
        now: Double,
        moving: Boolean,
    ): Boolean {
        if (box == null || fetchedAt == null) return true
        val marginLat = edgeMarginMeters / PlanarGeo.metersPerDegree
        val marginLon = edgeMarginMeters / (PlanarGeo.metersPerDegree * max(0.1, cos(position.latitude * Math.PI / 180)))
        if (position.latitude < box.south + marginLat || position.latitude > box.north - marginLat ||
            position.longitude < box.west + marginLon || position.longitude > box.east - marginLon
        ) return true
        return moving && now - fetchedAt > maxAgeSeconds
    }
}

/** Exponential backoff after a failed request, longer for 429 / 5xx (the server asked us to slow down). */
class SafetyBackoff {
    var failures = 0
        private set
    var nextAttempt = Double.NEGATIVE_INFINITY
        private set

    fun canAttempt(now: Double): Boolean = now >= nextAttempt

    fun success() {
        failures = 0
        nextAttempt = Double.NEGATIVE_INFINITY
    }

    fun failure(error: Throwable, now: Double) {
        failures += 1
        val info = status(error)
        nextAttempt = now + delay(failures, info.first, info.second)
    }

    companion object {
        /** Seconds to wait after the `failures`-th failure in a row (15 s doubling, 60 s for rate limits, 15 min cap). */
        fun delay(failures: Int, statusCode: Int?, retryAfter: Double?): Double {
            val exponent = max(0, failures - 1).toDouble()
            val slowDown = statusCode == 429 || statusCode == 503 || statusCode == 504
            val base = if (slowDown) 60.0 else 15.0
            // Only a server that says "slow down" (429, 503) earns the long wait. A bad gateway or a time-out
            // is that server's trouble and the next try goes to another one: 90 s at most (ride of 14 Dec
            // 2026: six failures in a row waited up to 480 s and the limits never came back).
            val cap = if (statusCode == 429 || statusCode == 503) 900.0 else 90.0
            val computed = min(cap, base * 2.0.pow(exponent))
            if (retryAfter != null && retryAfter > 0) return min(900.0, max(retryAfter, computed))
            return computed
        }

        /** (HTTP status, Retry-After seconds) of an error; nulls when it says neither. */
        fun status(error: Throwable): Pair<Int?, Double?> = when (error) {
            is OsmError.Http -> Pair(error.code, error.retryAfter)
            is OsmError.Runtime -> Pair(504, null)   // the server's own time-out: treat like a gateway time-out
            else -> Pair(null, null)
        }
    }
}

/** The outcome of [SafetyMerge.apply]: the data to keep and the error, if the fetch failed. */
data class SafetyMerged<T>(val value: T?, val error: Throwable?)

/**
 * New data replaces the old only when the fetch worked; on any failure (tunnel, 429, time-out, a "remark"
 * runtime error) what the rider already has stays.
 */
object SafetyMerge {
    fun <T> apply(previous: T?, result: Result<T>): SafetyMerged<T> {
        val fresh = result.getOrNull()
        val error = result.exceptionOrNull()
        return if (error == null) SafetyMerged(fresh, null) else SafetyMerged(previous, error)
    }
}

/** Writes a file so that a kill in the middle leaves the old one: temp file in the same folder, then a move. */
internal object SafetyFiles {
    fun writeAtomic(file: File, bytes: ByteArray): Boolean = try {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(bytes)
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (_: Exception) {
        false
    }
}

/**
 * The last downloaded tile (cameras, sections, roads with limits) as one JSON file in the cache folder, so a
 * cold start or a tunnel does not leave the rider without cameras and limits. A file that cannot be read is
 * deleted. The format is our own (see `fileVersion`), not shared with iOS.
 */
object SafetyTileStore {
    const val fileVersion = 1
    const val fileName = "safety-tile.json"
    /** A file older than this is of no use (cameras and roads change): it is dropped (s). */
    const val maxAgeSeconds = 30.0 * 24 * 3600

    fun file(directory: File): File = File(directory, fileName)

    private fun kindCode(kind: SpeedCamera.Kind): Int = when (kind) {
        SpeedCamera.Kind.FIXED -> 0
        SpeedCamera.Kind.AVERAGE -> 1
        SpeedCamera.Kind.MOBILE -> 2
        SpeedCamera.Kind.RED_LIGHT -> 3
    }

    private fun cameraKind(code: Int): SpeedCamera.Kind? = when (code) {
        0 -> SpeedCamera.Kind.FIXED
        1 -> SpeedCamera.Kind.AVERAGE
        2 -> SpeedCamera.Kind.MOBILE
        3 -> SpeedCamera.Kind.RED_LIGHT
        else -> null
    }

    private fun validLatitude(v: Double) = v.isFinite() && v >= -90 && v <= 90
    private fun validLongitude(v: Double) = v.isFinite() && v >= -180 && v <= 180

    private fun JSONObject.optNumber(key: String): Double? =
        if (has(key) && !isNull(key)) getDouble(key) else null

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key) && !isNull(key)) getLong(key) else null

    /** Writes the tile (atomically) as `safety-tile.json` in [directory]. False when it could not. */
    fun save(tile: OsmSafetyTile, directory: File): Boolean = try {
        val cameras = JSONArray()
        for (c in tile.cameras) {
            cameras.put(
                JSONObject().apply {
                    put("kind", kindCode(c.kind))
                    put("lat", c.latitude)
                    put("lon", c.longitude)
                    c.speedLimitKmh?.let { put("limit", it) }
                    c.bearingDegrees?.let { put("bearing", it) }
                    put("extraBearings", JSONArray().also { a -> c.extraBearings.forEach { a.put(it) } })
                    c.wayRelativeDirection?.let { put("relative", it) }
                    c.osmID?.let { put("osmID", it) }
                },
            )
        }
        val sections = JSONArray()
        for (s in tile.sections) {
            sections.put(
                JSONObject().apply {
                    put("id", s.id)
                    s.limitKmh?.let { put("limit", it) }
                    put("startLat", s.startLatitude)
                    put("startLon", s.startLongitude)
                    put("endLat", s.endLatitude)
                    put("endLon", s.endLongitude)
                    if (s.path.size >= 2) put("path", RouteCodec.encodeLine(s.path.map { it.latitude to it.longitude }))
                },
            )
        }
        val ways = JSONArray()
        for (way in tile.ways) {
            val points = JSONArray()
            for (c in way.coordinates) { points.put(c.latitude); points.put(c.longitude) }   // lat, lon, lat, lon...
            ways.put(
                JSONObject().apply {
                    put("id", way.id)
                    way.forwardKmh?.let { put("forward", it) }
                    way.backwardKmh?.let { put("backward", it) }
                    put("allowsForward", way.allowsForward)
                    put("allowsBackward", way.allowsBackward)
                    put("points", points)
                },
            )
        }
        val root = JSONObject().apply {
            put("version", fileVersion)
            put("south", tile.box.south)
            put("west", tile.box.west)
            put("north", tile.box.north)
            put("east", tile.box.east)
            put("fetchedAt", tile.fetchedAt)
            if (tile.camerasMissing) put("camerasMissing", true)
            put("cameras", cameras)
            put("sections", sections)
            put("ways", ways)
        }
        SafetyFiles.writeAtomic(file(directory), root.toString().toByteArray(Charsets.UTF_8))
    } catch (_: Exception) {
        false
    }

    /**
     * The stored tile, or null when there is none. A file that does not decode, does not make sense (bad
     * coordinates, a date in the future) or is too old is deleted and gives null; it never throws.
     */
    fun load(directory: File, now: Double = SafetyClock.nowSeconds()): OsmSafetyTile? {
        val file = file(directory)
        val text = try {
            if (!file.isFile) return null
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val tile = try { decode(text, now) } catch (_: Exception) { null }
        if (tile == null) {
            file.delete()
            return null
        }
        return tile
    }

    private fun decode(text: String, now: Double): OsmSafetyTile? {
        val dto = try { JSONObject(text) } catch (_: JSONException) { return null }
        val south = dto.getDouble("south")
        val west = dto.getDouble("west")
        val north = dto.getDouble("north")
        val east = dto.getDouble("east")
        val fetchedAt = dto.getDouble("fetchedAt")
        if (dto.getInt("version") != fileVersion ||
            !validLatitude(south) || !validLatitude(north) || !validLongitude(west) || !validLongitude(east) ||
            south >= north || west >= east ||
            !fetchedAt.isFinite() || fetchedAt > now + 86_400 || now - fetchedAt > maxAgeSeconds
        ) return null

        val cameras = ArrayList<SpeedCamera>()
        val camerasJson = dto.getJSONArray("cameras")
        for (i in 0 until camerasJson.length()) {
            val c = camerasJson.getJSONObject(i)
            val kind = cameraKind(c.getInt("kind"))
            val lat = c.getDouble("lat")
            val lon = c.getDouble("lon")
            val extra = c.getJSONArray("extraBearings")
            val extraBearings = List(extra.length()) { extra.getDouble(it) }
            val limit = c.optNumber("limit")
            val bearing = c.optNumber("bearing")
            val relative = if (c.has("relative") && !c.isNull("relative")) c.getInt("relative") else null
            val osmID = c.optLongOrNull("osmID")
            if (kind == null || !validLatitude(lat) || !validLongitude(lon)) continue
            cameras.add(SpeedCamera(kind, lat, lon, limit, bearing, extraBearings, relative, osmID))
        }
        val sections = ArrayList<SpeedSection>()
        val sectionsJson = dto.getJSONArray("sections")
        for (i in 0 until sectionsJson.length()) {
            val s = sectionsJson.getJSONObject(i)
            val id = s.getLong("id")
            val limit = s.optNumber("limit")
            val startLat = s.getDouble("startLat")
            val startLon = s.getDouble("startLon")
            val endLat = s.getDouble("endLat")
            val endLon = s.getDouble("endLon")
            if (!validLatitude(startLat) || !validLongitude(startLon) || !validLatitude(endLat) || !validLongitude(endLon)) continue
            sections.add(SpeedSection(id, limit, startLat, startLon, endLat, endLon, OsmSpeedCameraProvider.sectionPath(s.optString("path"))))
        }
        val ways = ArrayList<RoadWay>()
        val waysJson = dto.getJSONArray("ways")
        for (i in 0 until waysJson.length()) {
            val w = waysJson.getJSONObject(i)
            val id = w.getLong("id")
            val forward = w.optNumber("forward")
            val backward = w.optNumber("backward")
            val allowsForward = w.getBoolean("allowsForward")
            val allowsBackward = w.getBoolean("allowsBackward")
            val points = w.getJSONArray("points")
            if (points.length() < 4 || points.length() % 2 != 0) continue
            val coordinates = ArrayList<SafetyPoint>(points.length() / 2)
            var ok = true
            var k = 0
            while (k + 1 < points.length()) {
                val lat = points.getDouble(k)
                val lon = points.getDouble(k + 1)
                if (!validLatitude(lat) || !validLongitude(lon)) { ok = false; break }
                coordinates.add(SafetyPoint(lat, lon))
                k += 2
            }
            if (!ok) continue
            ways.add(RoadWay.of(id, coordinates, forward, backward, allowsForward, allowsBackward) ?: continue)
        }
        return OsmSafetyTile(OsmSpeedCameraProvider.BBox(south, west, north, east), cameras, sections, ways, fetchedAt, dto.optBoolean("camerasMissing"))
    }
}

/**
 * The speed cameras and average-speed sections of a whole country, downloaded from ridescreen.app (built from
 * OpenStreetMap by scripts/camera_catalog.py, in the shape of an Overpass answer) and kept on disk. Warnings no
 * longer depend on the busy public Overpass server answering during the ride.
 */
class CameraCatalog(
    val country: String,
    val cameras: List<SpeedCamera>,
    val sections: List<SpeedSection>,
    /** Seconds since the epoch, when the file says when it was built. */
    val generatedAt: Double?,
) {
    class Near(val cameras: List<SpeedCamera>, val sections: List<SpeedSection>)

    /** Cameras within `radiusMeters` of `p`, and sections with an end within it. */
    fun near(p: SafetyPoint, radiusMeters: Double): Near {
        // Cheap box test first: a country has thousands of cameras.
        val dLat = radiusMeters / PlanarGeo.metersPerDegree
        val dLon = radiusMeters / (PlanarGeo.metersPerDegree * max(0.1, cos(p.latitude * Math.PI / 180)))
        fun inBox(lat: Double, lon: Double) = abs(lat - p.latitude) <= dLat && abs(lon - p.longitude) <= dLon
        val cams = cameras.filter { inBox(it.latitude, it.longitude) && PlanarGeo.distance(p, it.coordinate) <= radiusMeters }
        val secs = sections.filter {
            (inBox(it.startLatitude, it.startLongitude) && PlanarGeo.distance(p, it.start) <= radiusMeters) ||
                (inBox(it.endLatitude, it.endLongitude) && PlanarGeo.distance(p, it.end) <= radiusMeters)
        }
        return Near(cams, secs)
    }

    companion object {
        /** Parses a catalogue file. Throws [OsmError] when it is not one (the caller keeps what it has). */
        fun parse(data: ByteArray, country: String): CameraCatalog = parse(String(data, Charsets.UTF_8), country)

        fun parse(text: String, country: String): CameraCatalog {
            val parsed = OsmSpeedCameraProvider.parseElements(text)
            // Directions come resolved to degrees; one the builder could not resolve warns both ways.
            val cameras = SpeedCameraLogic.resolveRelativeDirections(parsed.cameras, emptyList())
            var generatedAt: Double? = null
            try {
                val stamp = JSONObject(text).opt("generatedAt") as? String
                if (stamp != null) generatedAt = Instant.parse(stamp).epochSecond.toDouble()
            } catch (_: Exception) {
            }
            return CameraCatalog(country, cameras, parsed.sections, generatedAt)
        }
    }
}

/** Where and when the catalogue is fetched, and how it is combined with the live Overpass tile. */
object CameraCatalogPolicy {
    const val baseURL = "https://ridescreen.app/data/cameras/"
    /** Ask the server for a newer file at most this often (s); a country without a file is asked again after it. */
    const val refreshSeconds = 24.0 * 3600
    /** Cameras handed to the dash: those within this of the rider (m)... */
    const val nearRadiusMeters = 8_000.0
    /** ...worked out again after moving this far (m). */
    const val recenterMeters = 2_000.0
    /** A tile camera this close to a catalogue camera of the same kind is the same one (m). */
    const val sameCameraMeters = 15.0

    /** URL of a country's file ("es" -> ".../ES.json"); null for anything that is not a two-letter code. */
    fun url(country: String): String? {
        val code = country.uppercase(Locale.ROOT)
        if (code.length != 2 || !code.all { it in 'A'..'Z' }) return null
        return "$baseURL$code.json"
    }

    fun needsCheck(lastCheck: Double?, now: Double): Boolean {
        if (lastCheck == null) return true
        return now - lastCheck > refreshSeconds || now < lastCheck
    }

    fun needsRecenter(lastCenter: SafetyPoint?, position: SafetyPoint): Boolean {
        if (lastCenter == null) return true
        return PlanarGeo.distance(lastCenter, position) > recenterMeters
    }

    class Merged(val cameras: List<SpeedCamera>, val sections: List<SpeedSection>)

    /**
     * Catalogue first; a tile camera is added when the catalogue has none like it (a camera mapped since the
     * catalogue was built), and a tile section when its id is new.
     */
    fun merge(
        tileCameras: List<SpeedCamera>,
        tileSections: List<SpeedSection>,
        catalogCameras: List<SpeedCamera>,
        catalogSections: List<SpeedSection>,
    ): Merged {
        if (catalogCameras.isEmpty() && catalogSections.isEmpty()) return Merged(tileCameras, tileSections)
        val ids = catalogCameras.mapNotNull { it.osmID }.toHashSet()
        val cameras = ArrayList(catalogCameras)
        for (cam in tileCameras) {
            val id = cam.osmID
            if (id != null && id in ids) continue
            val duplicate = catalogCameras.any {
                it.kind == cam.kind && PlanarGeo.distance(it.coordinate, cam.coordinate) <= sameCameraMeters
            }
            if (!duplicate) cameras.add(cam)
        }
        val sectionIDs = catalogSections.map { it.id }.toHashSet()
        return Merged(cameras, catalogSections + tileSections.filter { it.id !in sectionIDs })
    }
}

/**
 * The downloaded catalogues on disk, with their ETag and the time the server was last asked, per country.
 * The ETag and the last check live in [SafetyPrefs] (the keys of the iOS app).
 */
object CameraCatalogStore {
    fun file(country: String, directory: File): File = File(directory, country.uppercase(Locale.ROOT) + ".json")

    fun load(country: String, directory: File): CameraCatalog? {
        val file = file(country, directory)
        val data = try {
            if (!file.isFile) return null
            file.readBytes()
        } catch (_: Exception) {
            return null
        }
        return try {
            CameraCatalog.parse(data, country.uppercase(Locale.ROOT))
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    fun save(data: ByteArray, country: String, directory: File): Boolean =
        SafetyFiles.writeAtomic(file(country, directory), data)

    fun etag(country: String, prefs: SafetyPrefs): String? =
        prefs.getString("cameraCatalog.etag." + country.uppercase(Locale.ROOT))

    fun setEtag(etag: String?, country: String, prefs: SafetyPrefs) =
        prefs.putString("cameraCatalog.etag." + country.uppercase(Locale.ROOT), etag)

    /** Seconds since the epoch. */
    fun lastCheck(country: String, prefs: SafetyPrefs): Double? =
        prefs.getString("cameraCatalog.checked." + country.uppercase(Locale.ROOT))?.toDoubleOrNull()

    fun setLastCheck(seconds: Double, country: String, prefs: SafetyPrefs) =
        prefs.putString("cameraCatalog.checked." + country.uppercase(Locale.ROOT), seconds.toString())
}

/** What the server answered for a catalogue. */
sealed class CameraCatalogResponse {
    class Fresh(val data: ByteArray, val etag: String?) : CameraCatalogResponse()
    object NotModified : CameraCatalogResponse()
    /** No file for that country. */
    object Missing : CameraCatalogResponse()
}

/** Timeouts of the catalogue download, in milliseconds (the request itself is in SafetyNetwork). */
object CameraCatalogHTTP {
    const val requestTimeoutMs = 30_000
    const val resourceTimeoutMs = 120_000
}

/** What one GPS fix gives back. */
data class SafetyFixResult(
    val limit: SpeedLimitMatch? = null,
    val section: SectionProgress? = null,
)

/** The last known country kept in [SafetyPrefs] as a small JSON text (Swift keeps it as Codable data). */
object KnownCountryStore {
    fun load(prefs: SafetyPrefs): KnownCountry? {
        val text = prefs.getString(CameraCountryState.defaultsKey) ?: return null
        return try {
            val o = JSONObject(text)
            KnownCountry(o.getString("code"), o.getDouble("latitude"), o.getDouble("longitude"), o.getDouble("resolvedAt"))
        } catch (_: Exception) {
            null
        }
    }

    fun save(known: KnownCountry, prefs: SafetyPrefs) {
        val o = JSONObject()
            .put("code", known.code)
            .put("latitude", known.latitude)
            .put("longitude", known.longitude)
            .put("resolvedAt", known.resolvedAt)
        prefs.putString(CameraCountryState.defaultsKey, o.toString())
    }
}
