// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.SharedPreferences
import android.location.Geocoder
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors

// The Android side of the safety data: the network (Overpass and the catalogue), SharedPreferences, the
// geocoder and the threads. Everything that decides something is in SafetyData.kt / SafetyDataService.kt and
// runs in JVM tests; this file is only wiring and is not covered by them.

/** The two downloads of the safety data, over [AppHttp] (so they go out through the phone's data on bike Wi-Fi). */
object SafetyNetwork {
    private val ownLimits = LimitCountries({ get(it) }) { LogBus.log("[SAFETY] $it") }

    /**
     * Fetches and parses one area: our own cells of [country] where there are, or else Overpass. Blocking: call it off
     * the main thread, and always from the same one.
     */
    fun fetchTile(box: OsmSpeedCameraProvider.BBox, country: String?, now: Double = SafetyClock.nowSeconds()): OsmSafetyTile {
        try { ownLimits.tile(box, country, now)?.let { return it } } catch (e: Exception) { LogBus.log("[SAFETY] our own limits: ${e.message ?: e.javaClass.simpleName}") }
        return overpass(OsmSpeedCameraProvider.tileQuery(box), box, now)
    }

    /** The area from our own cells alone, or null where there are none. On the thread of [fetchTile]. */
    fun ownLimits(box: OsmSpeedCameraProvider.BBox, country: String?, now: Double = SafetyClock.nowSeconds()): OsmSafetyTile? =
        ownLimits.tile(box, country, now)

    /** The cameras and sections of an area from Overpass, without the roads. Any thread. */
    fun fetchCameras(box: OsmSpeedCameraProvider.BBox, now: Double = SafetyClock.nowSeconds()): OsmSafetyTile =
        overpass(OsmSpeedCameraProvider.tileQuery(box, roadLimits = false), box, now)

    private fun overpass(query: String, box: OsmSpeedCameraProvider.BBox, now: Double): OsmSafetyTile {
        var first: Throwable? = null
        for (url in OsmSpeedCameraProvider.overpassURLs) {
            try { return ask(url, query, box, now) } catch (e: Exception) { if (first == null) first = e }
        }
        throw first ?: OsmError.Invalid()   // the main server's reason is the one that decides the wait
    }

    /** A file of [LimitCells.baseURL], or null when it is not there. */
    private fun get(name: String): String? {
        val conn = open(LimitCells.baseURL + name, 15_000)
        try {
            val code = conn.responseCode
            if (code == 404) return null
            if (code !in 200..299) throw OsmError.Http(code, null)
            return String(read(conn, 30_000), Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun ask(url: String, query: String, box: OsmSpeedCameraProvider.BBox, now: Double): OsmSafetyTile {
        val body = OsmSpeedCameraProvider.postBody(query)
        val conn = open(url, SafetyHTTP.requestTimeoutMs).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setFixedLengthStreamingMode(body.size)
        }
        val data = try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val retry = conn.getHeaderField("Retry-After")?.trim()?.toDoubleOrNull()
                throw OsmError.Http(code, retry)
            }
            read(conn, SafetyHTTP.resourceTimeoutMs)
        } finally {
            conn.disconnect()
        }
        return OsmSpeedCameraProvider.tileFrom(data, box, now)
    }

    /** Asks ridescreen.app for a country's catalogue (`If-None-Match` when we hold the file). Blocking. */
    fun fetchCatalog(url: String, etag: String?): CameraCatalogResponse {
        val conn = open(url, CameraCatalogHTTP.requestTimeoutMs).apply {
            requestMethod = "GET"
            if (etag != null) setRequestProperty("If-None-Match", etag)
        }
        try {
            return when (val code = conn.responseCode) {
                200 -> CameraCatalogResponse.Fresh(read(conn, CameraCatalogHTTP.resourceTimeoutMs), conn.getHeaderField("ETag"))
                304 -> CameraCatalogResponse.NotModified
                404 -> CameraCatalogResponse.Missing
                else -> throw OsmError.Http(code, null)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, timeoutMs: Int): HttpURLConnection {
        AppHttp.ensureCellularUplink()
        return AppHttp.openUrl(url).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            useCaches = false
            setRequestProperty("User-Agent", AppHttp.USER_AGENT)
        }
    }

    /** The body, giving up after [totalMs] in all (each read is also bounded by the connection's read timeout). */
    private fun read(conn: HttpURLConnection, totalMs: Int): ByteArray {
        val deadline = System.nanoTime() + totalMs * 1_000_000L
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        conn.inputStream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > AppHttp.MAX_ROUTE_BYTES) throw IOException("Response too large")
                if (System.nanoTime() > deadline) throw java.net.SocketTimeoutException("resource timeout")
            }
        }
        return out.toByteArray()
    }
}

/** [SafetyPrefs] over a SharedPreferences file. Numbers are stored as floats; reads also accept any number or text. */
class SharedSafetyPrefs(private val sp: SharedPreferences) : SafetyPrefs {
    override fun getBoolean(key: String): Boolean? = sp.all[key] as? Boolean
    override fun getDouble(key: String): Double? = when (val v = sp.all[key]) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull()
        else -> null
    }
    override fun getString(key: String): String? = sp.all[key] as? String
    override fun putBoolean(key: String, value: Boolean) { sp.edit().putBoolean(key, value).apply() }
    override fun putDouble(key: String, value: Double) { sp.edit().putFloat(key, value.toFloat()).apply() }
    override fun putString(key: String, value: String?) {
        sp.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
}

object SafetyDataAndroid {
    /** SharedPreferences file of the safety settings and the catalogue bookkeeping. */
    const val prefsName = "safety"

    /** The settings alone (the same keys as iOS), for a settings screen. */
    fun prefs(context: Context): SafetyPrefs =
        SharedSafetyPrefs(context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE))

    /**
     * The real service: tile cache in `cacheDir`, catalogues in `filesDir/camera-catalog` (the system may empty
     * the cache; a catalogue is a whole country), one network/disk thread, one for the geocoder, and results on
     * the main thread (or on [handler]'s). The caller still has to set [SafetyDataService.active] and call
     * [SafetyDataService.update]; nothing is downloaded before.
     */
    fun create(context: Context, handler: Handler = Handler(Looper.getMainLooper())): SafetyDataService {
        val app = context.applicationContext
        val network: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "safety-data").apply { isDaemon = true } }
        val lookup: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "safety-country").apply { isDaemon = true } }
        // On its own: a slow Overpass must not hold back the limits, which come from our site.
        val cameras: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "safety-cameras").apply { isDaemon = true } }
        val service = SafetyDataService(
            prefs = prefs(app),
            tileDirectory = app.cacheDir,
            catalogDirectory = File(app.filesDir, "camera-catalog"),
            executor = network,
            deliver = { handler.post(it) },
            tileFetch = { box, country -> SafetyNetwork.fetchTile(box, country) },
            limitFetch = { box, country -> SafetyNetwork.ownLimits(box, country) },
            cameraFetch = { SafetyNetwork.fetchCameras(it) },
            cameraExecutor = cameras,
            catalogFetch = { url, etag -> SafetyNetwork.fetchCatalog(url, etag) },
            countryLookup = { lat, lon -> countryCode(app, lat, lon) },
            countryExecutor = lookup,
        )
        service.log = { LogBus.log(it) }
        return service
    }

    /** ISO country code of a position from the system geocoder; null when there is none (fails closed). */
    @Suppress("DEPRECATION")
    internal fun countryCode(context: Context, latitude: Double, longitude: Double): String? {
        if (!Geocoder.isPresent()) return null
        return Geocoder(context, Locale.ROOT).getFromLocation(latitude, longitude, 1)?.firstOrNull()?.countryCode
    }
}
