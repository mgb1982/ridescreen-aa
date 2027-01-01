// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.location.Location
import org.json.JSONObject
import java.net.HttpURLConnection
import kotlin.math.cos
import kotlin.math.floor

/**
 * Petrol stations near the rider, with their Gasolina 95 (SP95, E5) price where we publish it. Elsewhere, the nearest
 * ones of OpenStreetMap without a price, as the iPhone app does with those of its maps.
 *
 * Prices are the Ministerio's open data, cut into 0.25° tiles (~25 km) every hour by the Pages
 * workflow (scripts/fuel_tiles.py) and served from GitHub Pages, so the phone downloads a few KB
 * around it instead of the 10 MB national list.
 */
object FuelStations {
    const val BASE = "https://ridescreen.app/fuel/"
    private const val CACHE_MS = 30 * 60_000L
    /** The Ministry's clock, whatever the phone's. */
    const val SPAIN = "Europe/Madrid"
    private val SOURCE_TIME = java.time.format.DateTimeFormatter.ofPattern("d/M/uuuu H:mm:ss", java.util.Locale.ROOT)

    /**
     * When the prices are from (epoch ms), if that is not today in Spain: then the hour alone would pass them off as
     * today's, as it did for 17 days in December 2026. Null: they are today's, or it can't be told.
     */
    fun olderThanToday(sourceTime: String, nowMs: Long): Long? {
        val zone = java.time.ZoneId.of(SPAIN)
        val at = try { java.time.LocalDateTime.parse(sourceTime.trim(), SOURCE_TIME).atZone(zone) } catch (_: java.time.DateTimeException) { return null }
        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return if (at.toLocalDate().isBefore(today)) at.toInstant().toEpochMilli() else null
    }

    data class Station(
        /** Null where nobody tells us the prices. */
        val lat: Double, val lon: Double, val price: Double?,
        val brand: String, val address: String, val town: String, val hours: String,
        val distanceM: Float,
    )

    /** [credit]: whose data these are, where the licence asks for it to be said. */
    class Result(val stations: List<Station>, val radiusKm: Int, val sourceTime: String, val credit: String = "") {
        val withoutPrices: Boolean get() = stations.isNotEmpty() && stations.all { it.price == null }
    }

    private class Tile(val at: Long, val time: String, val rows: List<DoubleArrayWithText>?, val credit: String = "")
    private class DoubleArrayWithText(val lat: Double, val lon: Double, val price: Double, val text: Array<String>)

    private val cache = HashMap<String, Tile>()

    /** Tile keys covering a circle of [radiusKm] around ([lat], [lon]). */
    fun tilesAround(lat: Double, lon: Double, radiusKm: Double, cell: Double = 0.25): List<String> {
        val dLat = radiusKm / 111.0
        val dLon = radiusKm / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        val keys = ArrayList<String>()
        for (y in floor((lat - dLat) / cell).toInt()..floor((lat + dLat) / cell).toInt()) {
            for (x in floor((lon - dLon) / cell).toInt()..floor((lon + dLon) / cell).toInt()) keys += "${y}_$x"
        }
        return keys
    }

    /**
     * Blocking (network): stations within 5 km, widening to 10 / 20 km when fewer than 3 are found.
     * Sorted cheapest first; the caller re-sorts by distance if the rider wants that. Where there are none with a
     * price, the nearest ones of the map without it: those we publish for the rider's [country], or else Overpass's.
     */
    fun near(here: Location, country: () -> String?): Result {
        val priced = withPrice(here)
        if (priced.stations.isNotEmpty()) return priced
        val ours = try {
            mapStations.around(here.latitude, here.longitude, 20.0, country(), System.currentTimeMillis())
        } catch (e: Exception) {
            LogBus.log("[FUEL] our own stations: ${e.message ?: e.javaClass.simpleName}")
            null
        }
        if (ours != null) {
            val near = ours.map { Station(it.lat, it.lon, null, it.name, it.address, it.town, it.hours, metres(here, it.lat, it.lon)) }
                .filter { it.distanceM <= 20_000f }
            if (near.isNotEmpty()) return Result(near.sortedBy { it.distanceM }, 20, "", OSM)
        }
        // The map's server is told where the rider is to about a kilometre, no closer.
        val places = OverpassClient.nearbyByTag("amenity=fuel", rough(here.latitude), rough(here.longitude), radiusM = 4_000, maxResults = 150, enough = 3)
        val found = places.map { p -> Station(p.lat, p.lon, null, p.name.takeIf { it != NO_NAME }.orEmpty(), p.subtitle, "", "", metres(here, p.lat, p.lon)) }
        return Result(found.sortedBy { it.distanceM }, priced.radiusKm, "", OSM)
    }

    /** What [OverpassClient] calls a station without a name: its tag. */
    private const val NO_NAME = "Fuel"
    private const val OSM = "© OpenStreetMap contributors"

    private val mapStations = MapStations { text(MapStations.BASE + it) }

    private fun metres(here: Location, lat: Double, lon: Double): Float {
        val out = FloatArray(1)
        Location.distanceBetween(here.latitude, here.longitude, lat, lon, out)
        return out[0]
    }

    /** A hundredth of a degree: about a kilometre. */
    internal fun rough(v: Double): Double = Math.round(v * 100) / 100.0

    private fun withPrice(here: Location): Result {
        var time = ""
        var credit = ""
        for (radius in intArrayOf(5, 10, 20)) {
            val found = ArrayList<Station>()
            for (key in tilesAround(here.latitude, here.longitude, radius.toDouble())) {
                val tile = tile(key)
                if (tile.rows != null && tile.time.isNotEmpty()) time = tile.time
                if (tile.credit.isNotEmpty()) credit = tile.credit
                for (r in tile.rows.orEmpty()) {
                    val away = metres(here, r.lat, r.lon)
                    if (away <= radius * 1000f) found += Station(r.lat, r.lon, r.price, r.text[0], r.text[1], r.text[2], r.text[3], away)
                }
            }
            if (found.size >= 3 || radius == 20) {
                return Result(found.sortedWith(compareBy({ it.price }, { it.distanceM })), radius, time, credit)
            }
        }
        return Result(emptyList(), 20, time)
    }

    /** A file of our site, or null when it is not there. */
    private fun text(url: String): String? {
        val conn = AppHttp.openUrl(url) as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
        val code = conn.responseCode
        if (code == 404) {
            runCatching { conn.errorStream?.close() }
            return null
        }
        if (code !in 200..299) throw java.io.IOException("HTTP $code")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun tile(key: String): Tile {
        synchronized(cache) {
            cache[key]?.let { if (System.currentTimeMillis() - it.at < CACHE_MS) return it }
        }
        val t = try {
            val json = text("$BASE$key.json")
            if (json == null) {
                Tile(System.currentTimeMillis(), "", null) // no prices here (sea, or a country without them)
            } else {
                val o = JSONObject(json)
                val arr = o.getJSONArray("s")
                val rows = ArrayList<DoubleArrayWithText>(arr.length())
                for (i in 0 until arr.length()) {
                    val a = arr.getJSONArray(i)
                    rows += DoubleArrayWithText(
                        a.getDouble(0), a.getDouble(1), a.getDouble(2),
                        arrayOf(a.optString(3), a.optString(4), a.optString(5), a.optString(6)),
                    )
                }
                Tile(System.currentTimeMillis(), o.optString("t"), rows, o.optString("credit"))
            }
        } catch (e: Exception) {
            LogBus.log("[FUEL] tile $key failed: ${e.message}")
            throw e
        }
        synchronized(cache) { cache[key] = t }
        return t
    }
}
