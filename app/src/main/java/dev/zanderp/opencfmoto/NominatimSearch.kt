// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Worldwide place search / autocomplete for Map.
 * Uses Photon (location-biased) + settlement query so short prefixes prefer major
 * nearby cities over tiny locals / far-away name collisions. No region hardcoding.
 */
object NominatimSearch {
    data class PoiChip(val label: String, val query: String)

    val POI_CHIPS = listOf(
        PoiChip("Fuel", "amenity=fuel"),
        PoiChip("Cafe", "amenity=cafe"),
        PoiChip("Food", "amenity=restaurant"),
        PoiChip("Parking", "amenity=parking"),
        PoiChip("Hotel", "tourism=hotel"),
        PoiChip("ATM", "amenity=atm"),
        PoiChip("Hospital", "amenity=hospital"),
        PoiChip("Viewpoint", "tourism=viewpoint"),
    )

    fun searchAsync(
        query: String,
        nearLat: Double? = null,
        nearLon: Double? = null,
        /** Search-as-you-type: Photon only, never Nominatim (its usage policy forbids autocomplete). */
        liveOnly: Boolean = false,
        onResult: (List<MapPlace>) -> Unit,
        onError: (String) -> Unit,
        /**
         * Who is asking (one per screen). Each source has its own "only the last one counts" ticket, so a search on the
         * phone no longer cancels one on the dash map. Typing (liveOnly) and a full search (Go) of the same source also
         * have separate tickets, so Go is always answered. The default keeps the old callers working.
         */
        source: String = DEFAULT_SOURCE,
        /**
         * Called (on the search thread) instead of [onResult]/[onError] when a newer search of the same source and kind
         * replaced this one, so the caller can restore what it showed while waiting (button text, "searching...").
         */
        onSuperseded: (() -> Unit)? = null,
    ) {
        // Typing fires one search per pause; each took seconds and they queued one behind the other, so the list
        // showed the answer to what had been typed three letters ago (rc5 ride, 9 Dec). Only the last one counts.
        val key = SearchTickets.key(source, liveOnly)
        val ticket = tickets.next(key)
        thread(name = "place-search") {
            try {
                val found = search(query, nearLat, nearLon, liveOnly) { tickets.isLatest(key, ticket) }
                if (tickets.isLatest(key, ticket)) onResult(found) else onSuperseded?.invoke()
            } catch (e: Exception) {
                if (tickets.isLatest(key, ticket)) onError(e.message ?: "Search failed") else onSuperseded?.invoke()
            }
        }
    }

    const val DEFAULT_SOURCE = ""
    private val tickets = SearchTickets()
    private const val PHOTON_TIMEOUT_MS = 5_000
    /** Nominatim can't be reached from mainland China (25 Dec 2026): each search that needed it waited in vain, then said it failed. */
    private val nominatimPause = ServerPause(10 * 60_000L)
    private val photonGate = PhotonGate()
    /** For [photonGate]: the phone setting its clock back must not leave the search waiting. */
    private fun ticks() = System.nanoTime() / 1_000_000

    fun search(
        query: String, nearLat: Double? = null, nearLon: Double? = null, liveOnly: Boolean = false,
        wanted: () -> Boolean = { true },
    ): List<MapPlace> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()

        val cacheKey = cacheKey(q, nearLat, nearLon)
        cacheGet(cacheKey)?.let { return it }
        if (!wanted()) return emptyList()

        val number = PlaceSearchLogic.houseNumber(q)
        val result = if (nearLat != null && nearLon != null) {
            val t0 = System.currentTimeMillis()
            if (liveOnly && !waitForPhoton(q, cacheKey, wanted)) return emptyList()
            // Told off a moment ago: "Go" asks the other server instead of insisting, unless that one can't be reached here.
            val leaveIt = !liveOnly && photonGate.pausedMs(ticks()) > 0 && !nominatimPause.on(t0)
            val asked = if (leaveIt) Result.failure(IOException("Photon is being left alone")) else runCatching { askPhoton(q, nearLat, nearLon, cacheKey) }
                .onFailure { LogBus.log("[search] Photon failed: $it" + photonGate.pausedMs(ticks()).let { ms -> if (ms > 0) " · left alone for ${(ms + 999) / 1000} s" else "" }) }
            if (liveOnly) asked.exceptionOrNull()?.let { throw it }
            var photon = asked.getOrDefault(emptyList())
            if (!wanted()) return emptyList()
            // A street with its number: Photon often answers with the street alone. Nominatim knows the door
            // when it is mapped, so its answer goes first.
            var doors = 0
            if (!liveOnly && number != null && photon.none { PlaceSearchLogic.sameNumber(it.houseNumber, number) }) {
                val exact = runCatching { askNominatim(q, nearLat, nearLon, asked.isSuccess) }.getOrDefault(emptyList())
                    .filter { PlaceSearchLogic.sameNumber(it.houseNumber, number) }
                doors = exact.size
                photon = exact + photon
            }
            LogBus.log("[search] ${q.length} letters${if (number != null) ", house number ($doors doors from Nominatim)" else ""}: " +
                "${photon.size} results in ${System.currentTimeMillis() - t0} ms")
            if (photon.isNotEmpty() || liveOnly) rankScored(photon, q, nearLat, nearLon)
            else rankScored(askNominatim(q, nearLat, nearLon, asked.isSuccess), q, nearLat, nearLon)
        } else if (liveOnly) {
            if (!waitForPhoton(q, cacheKey, wanted)) return emptyList()
            rankScored(askPhoton(q, null, null, cacheKey), q, null, null)
        } else {
            rankScored(searchAnywhere(q), q, nearLat, nearLon)
        }
        // A live (Photon-only) answer is not kept: the full search may add the exact door from Nominatim.
        if (result.isNotEmpty() && !liveOnly) cachePut(cacheKey, result)
        return result
    }

    /** While typing: waits for its turn. False: not wanted any more. Throws when the server is being left alone for longer than that. */
    private fun waitForPhoton(q: String, key: String, wanted: () -> Boolean): Boolean {
        while (wanted()) {
            if (synchronized(photonCache) { key in photonCache }) return true   // the phone's list and the dash ask the same at once
            val now = ticks()
            if (photonGate.pausedMs(now) > PhotonGate.WORTH_WAITING_MS) throw IOException("Map service temporarily unavailable")
            val ms = photonGate.takeTurn(now, if (PhotonGate.mayBeATown(q)) 2 else 1)
            if (ms <= 0) return true
            Thread.sleep(minOf(ms, 100L))
        }
        return false
    }

    private fun askPhoton(q: String, nearLat: Double?, nearLon: Double?, key: String): List<ScoredPlace> {
        synchronized(photonCache) { photonCache[key] }?.let { return it }
        return try {
            val (found, whole) = if (nearLat != null && nearLon != null) searchPhotonBiased(q, nearLat, nearLon)
                else fetchPhoton(q, null, null, limit = 12, settlementsOnly = false) to true
            photonGate.answered()
            if (whole) synchronized(photonCache) { photonCache[key] = found }
            found
        } catch (e: IOException) {
            // No internet at all is not the server's doing.
            if (e !is java.net.UnknownHostException) photonGate.refused(ticks())
            throw e
        }
    }

    /** Nominatim, unless it is known not to answer here. [photonAnswered]: there is internet, so not reaching it is its own fault. */
    private fun askNominatim(q: String, nearLat: Double, nearLon: Double, photonAnswered: Boolean): List<ScoredPlace> {
        if (nominatimPause.on(System.currentTimeMillis())) return emptyList()
        return try {
            searchNominatim(q, nearLat, nearLon)
        } catch (e: IOException) {
            if (e is AppHttp.HttpError || !photonAnswered) throw e
            pauseNominatim(e)
            emptyList()
        }
    }

    /** With no position yet. Photon needs none either: it answers where Nominatim can't be reached. */
    private fun searchAnywhere(q: String): List<ScoredPlace> {
        var failed: IOException? = null
        if (!nominatimPause.on(System.currentTimeMillis())) {
            try { return searchNominatim(q, null, null) } catch (e: IOException) { if (e is AppHttp.HttpError) throw e; failed = e }
        }
        val found = fetchPhoton(q, null, null, limit = 12, settlementsOnly = false)   // with no internet this fails too
        failed?.let { pauseNominatim(it) }
        return found
    }

    private fun pauseNominatim(e: IOException) {
        nominatimPause.start(System.currentTimeMillis())
        LogBus.log("[search] Nominatim can't be reached (${e.javaClass.simpleName}) and Photon can: not asked for 10 min")
    }

    // --- Tiny LRU cache so retyping / re-searching the same thing doesn't re-hit the network. ---
    private const val CACHE_MAX = 64
    private val cache = object : LinkedHashMap<String, List<MapPlace>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MapPlace>>) =
            size > CACHE_MAX
    }

    /** What Photon said, so that going back a letter or pressing "Go" doesn't ask it the same again. */
    private val photonCache = object : LinkedHashMap<String, List<ScoredPlace>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ScoredPlace>>) = size > CACHE_MAX
    }

    private fun cacheKey(q: String, lat: Double?, lon: Double?): String {
        val near = if (lat != null && lon != null) "%.2f,%.2f".format(lat, lon) else "-"
        return "${q.lowercase()}|$near"
    }

    private fun cacheGet(key: String): List<MapPlace>? = synchronized(cache) { cache[key] }
    private fun cachePut(key: String, value: List<MapPlace>) { synchronized(cache) { cache[key] = value } }

    /**
     * Two Photon queries, then one rank:
     * 1) general autocomplete (POIs / streets / everything near you)
     * 2) settlements only (city/town/municipality) so "Cons" → Constanța, not a metro stop; not when there is a number: an address
     *
     * With whether both were answered.
     */
    private fun searchPhotonBiased(query: String, nearLat: Double, nearLon: Double): Pair<List<ScoredPlace>, Boolean> {
        if (!PhotonGate.mayBeATown(query)) return fetchPhoton(query, nearLat, nearLon, limit = 12, settlementsOnly = false) to true
        // Both at once: one after the other doubled the wait for every suggestion.
        var settlements: List<ScoredPlace>? = null
        val side = thread(name = "place-search-towns") {
            settlements = runCatching { fetchPhoton(query, nearLat, nearLon, limit = 10, settlementsOnly = true) }.getOrNull()
        }
        val general = fetchPhoton(query, nearLat, nearLon, limit = 12, settlementsOnly = false)
        side.join(PHOTON_TIMEOUT_MS.toLong())
        val towns = settlements
        return (general + towns.orEmpty()) to (towns != null)
    }

    private fun fetchPhoton(
        query: String,
        nearLat: Double?,
        nearLon: Double?,
        limit: Int,
        settlementsOnly: Boolean,
    ): List<ScoredPlace> {
        val enc = AppHttp.encode(query)
        val bias = if (settlementsOnly) 0.12 else 0.2
        var url = "https://photon.komoot.io/api/?q=$enc&limit=$limit&lang=default"
        if (nearLat != null && nearLon != null) url += "&lat=$nearLat&lon=$nearLon&location_bias_scale=$bias"
        if (settlementsOnly) {
            url += "&osm_tag=place:city&osm_tag=place:town&osm_tag=place:municipality"
        }
        run {
            val root = JSONObject(AppHttp.getText(url, connectTimeoutMs = PHOTON_TIMEOUT_MS, readTimeoutMs = PHOTON_TIMEOUT_MS))
            val features = root.optJSONArray("features") ?: JSONArray()
            return buildList {
                for (i in 0 until features.length()) {
                    val f = features.getJSONObject(i)
                    val geom = f.getJSONObject("geometry")
                    val coords = geom.getJSONArray("coordinates")
                    val lon = coords.getDouble(0)
                    val lat = coords.getDouble(1)
                    val p = f.getJSONObject("properties")
                    val door = p.optString("housenumber")
                    val name = PlaceSearchLogic.displayName(p.optString("name"), p.optString("street"), door)
                    val type = p.optString("osm_value").ifBlank { p.optString("type") }
                    add(
                        ScoredPlace(
                            place = MapPlace(
                                name = name,
                                lat = lat,
                                lon = lon,
                                category = type,
                                subtitle = buildPhotonSubtitle(p),
                            ),
                            type = type,
                            importance = extentImportance(p) + p.optDouble("importance", 0.0),
                            nameMatch = name,
                            houseNumber = door,
                        ),
                    )
                }
            }
        }
    }

    private fun searchNominatim(
        query: String,
        nearLat: Double?,
        nearLon: Double?,
    ): List<ScoredPlace> {
        val enc = AppHttp.encode(query)
        var url =
            "https://nominatim.openstreetmap.org/search?q=$enc&format=jsonv2&addressdetails=1&limit=20"
        if (nearLat != null && nearLon != null) {
            // Soft regional preference (~180 km); bounded=0 still allows farther matches.
            val d = 1.6
            url += "&viewbox=${nearLon - d},${nearLat + d},${nearLon + d},${nearLat - d}&bounded=0"
        }
        // Nominatim usage policy: at most 1 request/second from a single source.
        AppHttp.throttle("nominatim.openstreetmap.org", 1_100)
        run {
            val arr = JSONArray(AppHttp.getText(url, connectTimeoutMs = PHOTON_TIMEOUT_MS))
            return buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val display = o.optString("display_name")
                    val address = o.optJSONObject("address")
                    val door = address?.optString("house_number").orEmpty()
                    val road = address?.optString("road").orEmpty()
                    val name = if (door.isNotBlank() && road.isNotBlank()) {
                        PlaceSearchLogic.displayName(o.optString("name"), road, door)
                    } else {
                        o.optString("name").ifBlank { display.substringBefore(',').ifBlank { "Place" } }
                    }
                    val type = o.optString("type").ifBlank { o.optString("addresstype") }
                    add(
                        ScoredPlace(
                            place = MapPlace(
                                name = name,
                                lat = o.getDouble("lat"),
                                lon = o.getDouble("lon"),
                                category = type,
                                subtitle = display,
                            ),
                            type = type,
                            importance = o.optDouble("importance", 0.0),
                            nameMatch = name,
                            houseNumber = door,
                        ),
                    )
                }
            }
        }
    }

    private fun rankScored(
        items: List<ScoredPlace>,
        query: String,
        nearLat: Double?,
        nearLon: Double?,
    ): List<MapPlace> {
        val q = query.trim().lowercase()
        val number = PlaceSearchLogic.houseNumber(query)
        val km = { s: ScoredPlace ->
            if (nearLat != null && nearLon != null) haversineKm(nearLat, nearLon, s.place.lat, s.place.lon) else 0.0
        }
        return PlaceSearchLogic.dropFarAway(items, km)
            .map { s ->
                val distKm = if (nearLat != null && nearLon != null) {
                    haversineKm(nearLat, nearLon, s.place.lat, s.place.lon)
                } else {
                    500.0
                }
                val typeW = typeWeight(s.type)
                val name = s.nameMatch.lowercase()
                val nameBonus = when {
                    name == q -> 40.0
                    name.startsWith(q) -> 28.0
                    name.contains(q) -> 10.0
                    else -> 0.0
                }
                // Soft distance: nearby wins ties; major cities a few hundred km away still beat
                // hamlets/POIs next door and same-name cities on other continents.
                val distPenalty = when {
                    distKm < 50 -> distKm * 0.12
                    distKm < 150 -> 6.0 + (distKm - 50) * 0.35
                    distKm < 500 -> 41.0 + (distKm - 150) * 0.55
                    distKm < 2000 -> 233.0 + (distKm - 500) * 0.35
                    else -> 758.0 + distKm * 0.15
                }
                // The door that was asked for comes before its street and before anything else with that name.
                val doorBonus = if (PlaceSearchLogic.sameNumber(s.houseNumber, number)) 2_000.0 else 0.0
                val score = typeW * 12.0 + s.importance * 90.0 + nameBonus + doorBonus - distPenalty
                s.place to score
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { "${it.name.lowercase()}|${"%.3f".format(it.lat)}|${"%.3f".format(it.lon)}" }
            .take(12)
    }

    /** Place rank: city/municipality ≫ village/hamlet ≫ random POI. */
    private fun typeWeight(type: String): Double = when (type.lowercase()) {
        "city", "municipality" -> 100.0
        "town" -> 88.0
        "administrative", "county", "state", "region" -> 70.0
        "suburb", "borough", "quarter", "neighbourhood", "neighborhood" -> 45.0
        "village" -> 28.0
        "hamlet", "isolated_dwelling", "farm", "allotments" -> 8.0
        "locality" -> 22.0
        "highway", "road", "residential" -> 35.0
        "station", "bus_stop", "tram_stop", "subway_entrance" -> 12.0
        else -> 20.0
    }

    /** Larger Photon extent ≈ bigger settlement — useful worldwide importance proxy. */
    private fun extentImportance(p: JSONObject): Double {
        val ext = p.optJSONArray("extent") ?: return 0.0
        if (ext.length() < 4) return 0.0
        val w = abs(ext.getDouble(2) - ext.getDouble(0))
        val h = abs(ext.getDouble(1) - ext.getDouble(3))
        return min(0.9, w * h * 80.0)
    }

    private fun buildPhotonSubtitle(p: JSONObject): String {
        val parts = listOfNotNull(
            p.optString("city").takeIf { it.isNotBlank() },
            p.optString("county").takeIf { it.isNotBlank() },
            p.optString("state").takeIf { it.isNotBlank() },
            p.optString("country").takeIf { it.isNotBlank() },
        ).distinct()
        val type = p.optString("osm_value").takeIf { it.isNotBlank() }
        return buildString {
            if (type != null) append(type)
            if (parts.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append(parts.joinToString(", "))
            }
        }.ifBlank { p.optString("country") }
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).let { it * it }
        return 2 * r * asin(min(1.0, sqrt(a)))
    }

    private data class ScoredPlace(
        val place: MapPlace,
        val type: String,
        val importance: Double,
        val nameMatch: String,
        val houseNumber: String = "",
    )
}

/** One [LatestOnly] ticket per search source and kind (live typing vs full search). */
internal class SearchTickets {
    private val map = java.util.concurrent.ConcurrentHashMap<String, LatestOnly>()
    private fun of(key: String) = map.getOrPut(key) { LatestOnly() }
    fun next(key: String): Int = of(key).next()
    fun isLatest(key: String, ticket: Int): Boolean = of(key).isLatest(ticket)

    companion object {
        fun key(source: String, liveOnly: Boolean): String = source + if (liveOnly) "#live" else "#full"
    }
}

/**
 * How often Photon, a free server shared by everybody, may be asked. On 28 Dec 2026 it answered 503 to a rider who was
 * typing and then stopped answering for two minutes, while the app went on asking twice a pause: 63 failures. The 503 is its
 * limit: with two questions every 0.9 s it came again the same evening.
 */
internal class PhotonGate {
    private var nextAt = 0L
    private var until = 0L
    private var refusals = 0

    /** While typing: 0 when it can be asked now, and the turn is taken for as many [questions]; else how long to wait. */
    @Synchronized fun takeTurn(now: Long, questions: Int): Long {
        val ms = maxOf(nextAt - now, until - now)
        if (ms <= 0) nextAt = now + EVERY_MS * questions
        return maxOf(ms, 0L)
    }
    @Synchronized fun pausedMs(now: Long): Long = maxOf(until - now, 0L)
    @Synchronized fun answered() { refusals = 0; until = 0L }
    /** Several asked at once fail together: that is one refusal. */
    @Synchronized fun refused(now: Long) {
        if (now < until) return
        until = now + minOf(FIRST_PAUSE_MS shl minOf(refusals, 5), LONGEST_PAUSE_MS)
        refusals++
    }

    companion object {
        const val EVERY_MS = 1_000L
        const val FIRST_PAUSE_MS = 3_000L
        const val LONGEST_PAUSE_MS = 60_000L
        /** A pause as short as the first one is waited for; with a longer one the rider is told. */
        const val WORTH_WAITING_MS = FIRST_PAUSE_MS
        /** Written whole too: "san fernando" from Barcelona brings twelve streets and shops, and no town. */
        fun mayBeATown(q: String): Boolean = q.none { it.isDigit() } && q.length <= 40
    }
}

/** A server that can't be reached while another one can is left alone for [ms]: waiting for it every time only makes the rider wait. */
internal class ServerPause(private val ms: Long) {
    @Volatile private var until = 0L
    fun on(now: Long): Boolean = now < until
    fun start(now: Long) { until = now + ms }
}
