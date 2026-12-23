// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Mountain-pass passport, pure logic. Port of the iPhone app's PassLogic.swift / PassPassportStore.swift (same
 * catalogue file, same 150 m tolerance, same ignored road classes), so a pass is stamped by both apps for the same
 * ride. The catalogue is data/passes/passes.json of ridescreen.app (OpenStreetMap, ODbL), bundled in assets/passes.
 * No Android types here, so it is unit tested on the JVM.
 */

/** One pass of the catalogue. [osmId] is the OpenStreetMap node id: the stable key shared with the iPhone app. */
data class PassRow(
    val osmId: Long,
    val lat: Double,
    val lon: Double,
    val elevation: Int?,
    val roadClass: String,
    val ref: String?,
    val name: String,
    /** Names in app languages that differ from [name], keyed by language code (en, es, fr, de, it). */
    val names: Map<String, String> = emptyMap(),
)

class PassCatalogException(message: String) : Exception(message)

/** The passes of one catalogue version, sorted by latitude (then longitude, then id) for range queries. */
class PassIndex(val version: Int, val attribution: String?, rows: List<PassRow>) {
    val rows: List<PassRow> = rows.sortedWith(compareBy<PassRow>({ it.lat }, { it.lon }, { it.osmId }))
    val isEmpty: Boolean get() = rows.isEmpty()

    /** Index of the first row whose latitude is at least [latitude] (rows.size when there is none). */
    fun firstIndexAtLeast(latitude: Double): Int {
        var low = 0
        var high = rows.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (rows[mid].lat < latitude) low = mid + 1 else high = mid
        }
        return low
    }

    /** Rows inside a latitude band and a longitude range; the longitude is also tried 360 degrees to either side. */
    fun indices(lat: ClosedFloatingPointRange<Double>, lon: ClosedFloatingPointRange<Double>): List<Int> {
        val found = ArrayList<Int>()
        var i = firstIndexAtLeast(lat.start)
        while (i < rows.size && rows[i].lat <= lat.endInclusive) {
            val l = rows[i].lon
            if (l in lon || (l + 360) in lon || (l - 360) in lon) found += i
            i++
        }
        return found
    }
}

object PassGeo {
    const val METERS_PER_DEGREE = 111_194.93
    /** The search box is a little wider than the radius, so rounding never drops a pass at its edge. */
    const val BOX_MARGIN = 1.02

    /** Planar offset in metres (east, north) of a point from a centre; the longitude difference is wrapped. */
    fun offset(lat0: Double, lon0: Double, lat: Double, lon: Double): Pair<Double, Double> {
        var dLon = lon - lon0
        if (dLon > 180) dLon -= 360 else if (dLon < -180) dLon += 360
        return Pair(dLon * cos(Math.toRadians(lat0)) * METERS_PER_DEGREE, (lat - lat0) * METERS_PER_DEGREE)
    }

    /** Distance from the origin to the segment a-b. */
    fun distanceToSegment(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val l2 = dx * dx + dy * dy
        if (l2 <= 0.0) return sqrt(ax * ax + ay * ay)
        val t = min(1.0, max(0.0, -(ax * dx + ay * dy) / l2))
        val px = ax + t * dx
        val py = ay + t * dy
        return sqrt(px * px + py * py)
    }
}

/** One stamp. Name and coordinates are kept: a pass can vanish from a later catalogue. Dates are epoch ms. */
data class PassStamp(
    val osmId: Long,
    val name: String,
    val lat: Double,
    val lon: Double,
    val elevation: Int?,
    val ref: String?,
    val firstDate: Long,
    val lastDate: Long,
    /** Trips that crossed it. Never goes down: a deleted trip keeps the stamp it earned. */
    val count: Int,
    val tripIds: List<String>,
)

data class PassStats(val total: Int, val highest: PassStamp?, val mostRecent: PassStamp?, val crossings: Int)

enum class PassSort { DATE, ELEVATION, NAME }

/** What is kept on disk. Same JSON layout as the iPhone's pass-passport.json (dates in ms), so it can be exchanged. */
data class PassPassportFile(
    val stamps: List<PassStamp>,
    val scannedTripIds: Set<String>,
    val scannedCatalogVersion: Int,
)

object PassLogic {
    /** A pass counts when the track comes this close to it (m). */
    const val TOLERANCE_METERS = 150.0
    /** Road classes that do not stamp (forest and farm tracks, local streets). */
    val IGNORED_ROAD_CLASSES = setOf("track", "service", "residential")
    /** A segment longer than this is a gap in the recording, not a straight road: only its ends count. */
    const val MAX_SEGMENT_METERS = 1_500.0
    /** The track is looked at in pieces of this many points, each with its own bounding box. */
    const val CHUNK_POINTS = 256
    const val SUPPORTED_FORMAT = 1
    const val MAX_CATALOG_BYTES = 8_000_000
    const val FILE_VERSION = 1
    private val DEFAULT_CLASSES = listOf("track", "service", "residential", "unclassified", "tertiary", "secondary", "primary", "trunk", "motorway")

    // ---- Catalogue file ----

    /** Strict about what makes the file unusable (not JSON, other format, count mismatch), tolerant of bad rows. */
    fun parseCatalog(text: String): PassIndex {
        if (text.length > MAX_CATALOG_BYTES) throw PassCatalogException("too large")
        val root = try { JSONObject(text) } catch (e: Exception) { throw PassCatalogException("not a catalogue") }
        if (!root.has("format") || root.optLong("format", -1) != SUPPORTED_FORMAT.toLong()) throw PassCatalogException("unsupported format")
        val raw = root.optJSONArray("passes") ?: throw PassCatalogException("no passes")
        if (root.optLong("count", -1) != raw.length().toLong()) throw PassCatalogException("count mismatch")
        var scale = root.optDouble("scale", 100_000.0)
        if (!(scale > 0)) scale = 100_000.0
        val classes = root.optJSONArray("classes")?.let { a -> (0 until a.length()).map { a.optString(it, "") } }
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_CLASSES
        val rows = ArrayList<PassRow>(raw.length())
        for (i in 0 until raw.length()) row(raw.optJSONArray(i), classes, scale)?.let { rows += it }
        return PassIndex(root.optInt("version", 0), root.optString("attribution", "").ifEmpty { null }, rows)
    }

    /** `[osm_id, lat, lon, ele_m|null, class, surface, ref|null, name, {names}|null]`; null when malformed. */
    private fun row(a: JSONArray?, classes: List<String>, scale: Double): PassRow? {
        if (a == null || a.length() < 8) return null
        val id = a.optLong(0, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE } ?: return null
        if (a.isNull(1) || a.isNull(2) || a.isNull(4)) return null
        val lat = a.optDouble(1, Double.NaN) / scale
        val lon = a.optDouble(2, Double.NaN) / scale
        val ci = a.optInt(4, -1)
        val name = a.optString(7, "").trim()
        if (!lat.isFinite() || !lon.isFinite() || ci < 0 || ci >= classes.size || name.isEmpty()) return null
        if (abs(lat) > 90 || abs(lon) > 180) return null
        val ele = if (a.isNull(3)) null else a.optDouble(3, Double.NaN).takeIf { it.isFinite() && abs(it) < 20_000 }?.let { Math.round(it).toInt() }
        val ref = if (a.isNull(6)) null else a.optString(6, "").trim().ifEmpty { null }
        val names = HashMap<String, String>()
        a.optJSONObject(8)?.let { o ->
            for (k in o.keys()) {
                val v = o.optString(k, "").trim()
                if (v.isNotEmpty()) names[k.lowercase()] = v
            }
        }
        return PassRow(id, lat, lon, ele, classes[ci], ref, name, names)
    }

    // ---- Matching a track ----

    /**
     * The passes a recorded track goes over: within [tolerance] of the track's segments (not only its points).
     * Each pass once, in catalogue order.
     */
    fun passes(points: List<TrackPoint>, index: PassIndex, tolerance: Double = TOLERANCE_METERS, ignored: Set<String> = IGNORED_ROAD_CLASSES): List<PassRow> {
        if (index.isEmpty) return emptyList()
        val valid = points.filter { it.lat.isFinite() && it.lon.isFinite() && abs(it.lat) <= 90 && abs(it.lon) <= 180 }
        if (valid.isEmpty()) return emptyList()
        val found = java.util.TreeSet<Int>()
        var start = 0
        while (start < valid.size) {
            val end = min(valid.size, start + CHUNK_POINTS)
            collect(valid.subList(start, end), index, tolerance, ignored, found)
            if (end == valid.size) break
            start = end - 1 // one point shared, so the segment between two pieces is tested
        }
        return found.map { index.rows[it] }
    }

    private fun collect(chunk: List<TrackPoint>, index: PassIndex, tolerance: Double, ignored: Set<String>, found: MutableSet<Int>) {
        var minLat = Double.POSITIVE_INFINITY; var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY; var maxLon = Double.NEGATIVE_INFINITY
        var minSh = Double.POSITIVE_INFINITY; var maxSh = Double.NEGATIVE_INFINITY
        for (p in chunk) {
            minLat = min(minLat, p.lat); maxLat = max(maxLat, p.lat)
            minLon = min(minLon, p.lon); maxLon = max(maxLon, p.lon)
            val sh = if (p.lon < 0) p.lon + 360 else p.lon
            minSh = min(minSh, sh); maxSh = max(maxSh, sh)
        }
        val wraps = (maxLon - minLon) > 180
        val lowLon = if (wraps) minSh else minLon
        val highLon = if (wraps) maxSh else maxLon
        val dLat = tolerance * PassGeo.BOX_MARGIN / PassGeo.METERS_PER_DEGREE
        val cosLat = max(0.01, cos(Math.toRadians(max(abs(minLat), abs(maxLat)))))
        val dLon = dLat / cosLat
        for (i in index.indices((minLat - dLat)..(maxLat + dLat), (lowLon - dLon)..(highLon + dLon))) {
            if (i in found) continue
            val row = index.rows[i]
            if (row.roadClass in ignored) continue
            if (distance(row, chunk, tolerance) <= tolerance) found += i
        }
    }

    /** Smallest distance (m) from a pass to a polyline (long gaps are counted by their ends only). */
    fun distance(row: PassRow, points: List<TrackPoint>, tolerance: Double = TOLERANCE_METERS): Double {
        var best = Double.POSITIVE_INFINITY
        var px = 0.0
        var py = 0.0
        var has = false
        for (p in points) {
            val (cx, cy) = PassGeo.offset(row.lat, row.lon, p.lat, p.lon)
            if (has) {
                val length = sqrt((cx - px) * (cx - px) + (cy - py) * (cy - py))
                if (length <= MAX_SEGMENT_METERS) {
                    val far = (px > tolerance && cx > tolerance) || (px < -tolerance && cx < -tolerance) ||
                        (py > tolerance && cy > tolerance) || (py < -tolerance && cy < -tolerance)
                    if (!far) best = min(best, PassGeo.distanceToSegment(px, py, cx, cy))
                } else {
                    best = min(best, sqrt(cx * cx + cy * cy))
                }
            } else {
                best = min(best, sqrt(cx * cx + cy * cy))
            }
            px = cx; py = cy; has = true
        }
        return best
    }

    // ---- Names ----

    /** "es-ES" / "pt_BR" -> "es" / "pt". */
    fun languageCode(id: String): String {
        val lower = id.lowercase()
        val end = lower.indexOfFirst { it == '-' || it == '_' }
        return if (end < 0) lower else lower.substring(0, end)
    }

    /** The name in the app's language when the catalogue has it (en, es, fr, de, it), else the mapped name. */
    fun displayName(row: PassRow, language: String): String =
        row.names[languageCode(language)]?.takeIf { it.isNotEmpty() } ?: row.name

    // ---- Stamps ----

    /**
     * Puts a pass on the stamps for one trip. Doing it twice for the same trip changes nothing but the descriptive
     * fields. Returns true when the pass had no stamp yet.
     */
    fun stamp(stamps: MutableMap<Long, PassStamp>, pass: PassRow, tripId: String, date: Long, language: String): Boolean {
        val name = displayName(pass, language)
        val old = stamps[pass.osmId]
        if (old != null) {
            val has = tripId in old.tripIds
            stamps[pass.osmId] = old.copy(
                tripIds = if (has) old.tripIds else old.tripIds + tripId,
                count = if (has) old.count else old.count + 1,
                firstDate = min(old.firstDate, date), lastDate = max(old.lastDate, date),
                name = name, lat = pass.lat, lon = pass.lon,
                elevation = pass.elevation ?: old.elevation, ref = pass.ref ?: old.ref,
            )
            return false
        }
        stamps[pass.osmId] = PassStamp(pass.osmId, name, pass.lat, pass.lon, pass.elevation, pass.ref, date, date, 1, listOf(tripId))
        return true
    }

    // ---- Merged trips ----

    /**
     * Which rides to match. A merged trip holds the same crossings as its originals, which were (or will be) matched
     * on their own: counting the merged one too counted every pass twice, and undoing the merge counted them again.
     * So a merged trip is never matched itself: its originals are, and the merged id is only marked as seen.
     * [visible] = (id, mergedFromIds) of the trips on the list (the archived originals are not there).
     */
    class ScanPlan(val rides: List<String>, val markScanned: List<String>)

    fun scanPlan(visible: List<Pair<String, List<String>>>, scanned: Set<String>): ScanPlan {
        val rides = LinkedHashSet<String>()
        val mark = LinkedHashSet<String>()
        for ((id, from) in visible) {
            if (from.isEmpty()) {
                if (id !in scanned) { rides += id; mark += id }
            } else {
                // Originals not matched yet (also when the merged trip itself was marked by an older version).
                for (o in from) if (o !in scanned) { rides += o; mark += o }
                if (id !in scanned) mark += id
            }
        }
        return ScanPlan(rides.toList(), mark.toList())
    }

    /**
     * Repairs what the old rule did to a merge: a stamp holding both the merged trip and one of its originals counted
     * the same crossing twice, so the merged id goes (and the count with it). A stamp with only the merged id is left
     * alone. Returns how many stamps changed.
     */
    fun dropMergedDuplicate(stamps: MutableMap<Long, PassStamp>, mergedId: String, originals: Collection<String>): Int {
        var n = 0
        for ((k, s) in stamps.entries.toList()) {
            if (mergedId !in s.tripIds || s.tripIds.none { it in originals }) continue
            stamps[k] = s.copy(tripIds = s.tripIds - mergedId, count = (s.count - 1).coerceAtLeast(1))
            n++
        }
        return n
    }

    fun stats(stamps: Collection<PassStamp>): PassStats {
        var highest: PassStamp? = null
        var recent: PassStamp? = null
        var crossings = 0
        for (s in stamps) {
            crossings += s.count
            val e = s.elevation
            if (e != null) {
                val h = highest
                val he = h?.elevation
                if (h == null || he == null || e > he || (e == he && s.osmId < h.osmId)) highest = s
            }
            val r = recent
            if (r == null || s.lastDate > r.lastDate || (s.lastDate == r.lastDate && s.osmId < r.osmId)) recent = s
        }
        return PassStats(stamps.size, highest, recent, crossings)
    }

    fun sorted(stamps: Collection<PassStamp>, by: PassSort): List<PassStamp> = when (by) {
        PassSort.DATE -> stamps.sortedWith(compareByDescending<PassStamp> { it.lastDate }.thenBy { it.osmId })
        PassSort.ELEVATION -> stamps.sortedWith(compareByDescending<PassStamp> { it.elevation ?: Int.MIN_VALUE }.thenBy { it.osmId })
        PassSort.NAME -> stamps.sortedWith(compareBy<PassStamp, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.osmId })
    }

    // ---- Disk (same layout as the iPhone file) ----

    fun encode(file: PassPassportFile): String {
        val stamps = JSONArray()
        for (s in file.stamps.sortedBy { it.osmId }) {
            stamps.put(JSONObject().apply {
                put("osm_id", s.osmId); put("name", s.name); put("lat", s.lat); put("lon", s.lon)
                if (s.elevation != null) put("elevation", s.elevation)
                if (s.ref != null) put("ref", s.ref)
                put("first", s.firstDate); put("last", s.lastDate); put("count", s.count)
                put("trips", JSONArray(s.tripIds))
            })
        }
        return JSONObject().apply {
            put("version", FILE_VERSION)
            put("stamps", stamps)
            put("scannedTripIDs", JSONArray(file.scannedTripIds.sorted()))
            put("scannedCatalogVersion", file.scannedCatalogVersion)
        }.toString()
    }

    /** Null when the text is not a passport file of this or an older version. */
    fun decode(text: String): PassPassportFile? = try {
        val o = JSONObject(text)
        if (o.optInt("version", 0) > FILE_VERSION) null else {
            val arr = o.optJSONArray("stamps") ?: JSONArray()
            val stamps = (0 until arr.length()).mapNotNull { i ->
                val s = arr.optJSONObject(i) ?: return@mapNotNull null
                if (!s.has("osm_id")) return@mapNotNull null
                val trips = s.optJSONArray("trips")?.let { t -> (0 until t.length()).map { t.optString(it) } } ?: emptyList()
                PassStamp(
                    s.getLong("osm_id"), s.optString("name", ""), s.optDouble("lat"), s.optDouble("lon"),
                    if (s.isNull("elevation") || !s.has("elevation")) null else s.optInt("elevation"),
                    if (s.isNull("ref") || !s.has("ref")) null else s.optString("ref"),
                    s.optLong("first"), s.optLong("last"), s.optInt("count", 1), trips,
                )
            }
            val ids = o.optJSONArray("scannedTripIDs")?.let { t -> (0 until t.length()).map { t.optString(it) }.toSet() } ?: emptySet()
            PassPassportFile(stamps.distinctBy { it.osmId }, ids, o.optInt("scannedCatalogVersion", 0))
        }
    } catch (e: Exception) { null }
}
