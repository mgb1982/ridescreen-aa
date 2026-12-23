// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Trip names like "Sants → Zona Franca" (or "Vuelta por Montjuïc" when you end where you started).
 *
 * 3.2 · privacy: the exact start and end of a ride (home, work) are NOT sent any more. Order of work:
 *  1. names already known on the phone: the saved Home and favourites within [LOCAL_M], then a town name
 *     found earlier for the same ~1 km cell (cached, so each cell is asked at most once);
 *  2. only then OpenStreetMap's Nominatim, with the coordinate rounded to 2 decimals (~1 km) and town-level
 *     detail (zoom [ZOOM]); at most one request per second (Nominatim's policy).
 * What the titles lose: no street or small neighbourhood any more ("Sants → Zona Franca" becomes a
 * district or town name), and rides inside one town read "Around <town>" more often.
 */
object TripNames {
    private const val PREFS = "trip_names"
    private const val CELL_PREFS = "trip_name_cells"
    private const val MAX_PER_BATCH = 12
    private const val LOOP_METERS = 400f
    private const val LOCAL_M = 250.0
    private const val ZOOM = 13

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "trip-names").apply { isDaemon = true } }
    private val pending = HashSet<String>()
    /** Trips Nominatim couldn't name in this process — don't keep asking for them. */
    private val failed = HashSet<String>()

    fun cached(ctx: Context, trip: Trip): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(trip.id, null)?.takeIf { it.isNotBlank() }

    /** Name if known, otherwise the date. */
    fun title(ctx: Context, trip: Trip): String = cached(ctx, trip) ?: trip.dateText()

    /** Names unnamed trips in the background; [onNamed] runs on the worker thread after each one. */
    fun ensure(ctx: Context, trips: List<Trip>, onNamed: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        val todo = synchronized(pending) {
            trips.filter { it.points.size >= 2 && it.id !in pending && it.id !in failed && cached(app, it) == null }
                .take(MAX_PER_BATCH)
                .also { batch -> batch.forEach { pending.add(it.id) } }
        }
        if (todo.isEmpty()) return
        io.execute {
            for (t in todo) {
                try {
                    val name = name(app, t)
                    if (name != null) {
                        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(t.id, name).apply()
                        onNamed?.invoke()
                    } else {
                        synchronized(pending) { failed.add(t.id) }
                    }
                } catch (e: Exception) {
                    // Usually no internet: try again next time the list opens.
                    LogBus.log("[NAMES] ${t.id}: ${e.message}")
                } finally {
                    synchronized(pending) { pending.remove(t.id) }
                }
            }
        }
    }

    private fun name(ctx: Context, t: Trip): String? {
        val a = t.points.first()
        val b = t.points.last()
        val saved = savedPlaces(ctx)
        if (distanceM(a.lat, a.lon, b.lat, b.lon) < LOOP_METERS) {
            // Round trip: name it after the farthest point from the start.
            val far = t.points.maxByOrNull { p -> distanceM(a.lat, a.lon, p.lat, p.lon) } ?: b
            val place = place(ctx, saved, far.lat, far.lon) ?: return null
            return ctx.getString(R.string.trip_name_loop, place)
        }
        val from = place(ctx, saved, a.lat, a.lon) ?: return null
        val to = place(ctx, saved, b.lat, b.lon) ?: return null
        return if (from == to) ctx.getString(R.string.trip_name_within, from) else "$from → $to"
    }

    private fun savedPlaces(ctx: Context): List<MapPlace> = try {
        listOfNotNull(MapPlaces.home(ctx)) + MapPlaces.favorites(ctx)
    } catch (_: Exception) { emptyList() }

    /** Town-level name for a point: saved places, then the cell cache, then (rounded, coarse) the network. */
    private fun place(ctx: Context, saved: List<MapPlace>, lat: Double, lon: Double): String? {
        nearestSaved(lat, lon, saved)?.let { return it.name.take(32) }
        val cells = ctx.getSharedPreferences(CELL_PREFS, Context.MODE_PRIVATE)
        val key = cellKey(lat, lon)
        cells.getString(key, null)?.takeIf { it.isNotBlank() }?.let { return it }
        AppHttp.throttle("nominatim.openstreetmap.org", 1_100)
        val body = AppHttp.getText(requestUrl(lat, lon, Locale.getDefault().language))
        val name = townFrom(JSONObject(body).optJSONObject("address")) ?: return null
        cells.edit().putString(key, name).apply()
        return name
    }

    // ── pure helpers (unit tested)

    /** The ~1 km cell of a point, as sent and cached: two decimals. */
    internal fun cellKey(lat: Double, lon: Double): String =
        String.format(Locale.ROOT, "%.2f,%.2f", lat, lon)

    /** The request for a point: coordinates rounded to two decimals, town-level zoom. Never the exact point. */
    internal fun requestUrl(lat: Double, lon: Double, lang: String): String =
        "https://nominatim.openstreetmap.org/reverse?lat=" + String.format(Locale.ROOT, "%.2f", lat) +
            "&lon=" + String.format(Locale.ROOT, "%.2f", lon) +
            "&format=jsonv2&zoom=$ZOOM&addressdetails=1&accept-language=$lang"

    /** District or town name from a Nominatim address; streets and small neighbourhoods are deliberately not used. */
    internal fun townFrom(addr: JSONObject?): String? {
        addr ?: return null
        for (k in listOf("suburb", "village", "town", "city_district", "city", "municipality", "county")) {
            val v = addr.optString(k)
            if (v.isNotBlank()) return v.take(32)
        }
        return null
    }

    /** The saved place (Home, favourites) within [maxM] metres of the point, nearest first. */
    internal fun nearestSaved(lat: Double, lon: Double, places: List<MapPlace>, maxM: Double = LOCAL_M): MapPlace? =
        places.filter { it.name.isNotBlank() && !it.isLoop }
            .map { it to distanceM(lat, lon, it.lat, it.lon) }
            .filter { it.second <= maxM }
            .minByOrNull { it.second }?.first

    /** Plain distance in metres (no Android classes, so it runs in JVM tests). */
    internal fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val x = Math.toRadians(lon2 - lon1) * cos(Math.toRadians((lat1 + lat2) / 2))
        val y = Math.toRadians(lat2 - lat1)
        return sqrt(x * x + y * y) * 6_371_000.0
    }
}
