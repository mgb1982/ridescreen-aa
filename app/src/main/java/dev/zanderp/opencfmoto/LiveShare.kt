// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.EditText
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * "Share my ride live": a temporary link (RideScreen AA's own Cloudflare Worker, telemetry/src/live.js)
 * that shows where you are on a map. Off until you start it; it stops by itself a few minutes after
 * the ride ends, when you stop it, or after 12 h. Positions are deleted a day after it ends.
 *
 * With the phone asleep and no bike connected, [LiveShareService] keeps the loop and the GPS below going.
 */
object LiveShare {
    private const val PREFS = "live_share"
    private const val SEND_EVERY_MS = 10_000L
    private const val AUTO_END_AFTER_RIDE_MS = 3 * 60_000L
    private const val END_WAKE_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "live-share").apply { isDaemon = true } }

    @Volatile private var appCtx: Context? = null
    @Volatile private var id: String? = null
    @Volatile private var token: String? = null
    @Volatile var url: String? = null
        private set
    private var listening = false
    /** The bike session is on: its own foreground service keeps the app alive, and the link ends soon after it. */
    @Volatile private var bikeSession = false
    private var lifecycleHooked = false
    @Volatile private var fix: Location? = null
    @Volatile private var lastSentFix = 0L

    val available: Boolean get() = BuildConfig.TELEMETRY_URL.isNotBlank()
    val active: Boolean get() = id != null

    private val tick = object : Runnable {
        override fun run() {
            if (id == null) return
            sendPosition()
            main.postDelayed(this, SEND_EVERY_MS)
        }
    }

    private val autoEnd = Runnable { end(reason = "ride ended") }

    private val gps = LocationListener { l -> fix = l }

    /** Asks for the name shown on the page (first time), creates the link and opens the share sheet. */
    fun begin(activity: Activity) {
        if (!available) return
        // Without location the link would open and never show anything.
        if (!canLocate(activity)) {
            Toast.makeText(activity, R.string.live_need_location, Toast.LENGTH_LONG).show()
            LocationWhy.before(activity) {
                androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 4650)
            }
            return
        }
        val p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val input = EditText(activity).apply {
            setText(p.getString("name", ""))
            hint = activity.getString(R.string.live_name_hint)
            setSingleLine()
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.live_title)
            .setMessage(R.string.live_explain)
            .setView(input)
            .setPositiveButton(R.string.live_start) { _, _ ->
                val name = input.text.toString().trim().take(40)
                p.edit().putString("name", name).apply()
                create(activity, name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun create(activity: Activity, name: String) {
        val app = activity.applicationContext
        appCtx = app
        io.execute {
            try {
                val res = post("${base()}/v1/live", JSONObject().put("name", name).toString(), null)
                val o = JSONObject(res)
                id = o.getString("id")
                token = o.getString("token")
                url = o.getString("url")
                prefs(app).edit().putString(KEY_OPEN, JSONObject().put("id", id).put("token", token).put("url", url).toString()).apply()
                LogBus.log("[LIVE] sharing started")
                main.post {
                    startGps(app)
                    main.removeCallbacks(tick)
                    main.post(tick)
                    syncService()
                    shareLink(activity)
                }
            } catch (e: Exception) {
                LogBus.log("[LIVE] start failed: ${e.message}")
                main.post { Toast.makeText(activity, R.string.live_failed, Toast.LENGTH_LONG).show() }
            }
        }
    }

    fun shareLink(activity: Activity) {
        val u = url ?: return
        try {
            activity.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, activity.getString(R.string.live_share_text, u)),
                    activity.getString(R.string.live_title),
                )
            )
        } catch (_: Exception) {
        }
    }

    /**
     * The rider stops sharing. [onResult] comes once, on the main thread: true when the server has confirmed that the
     * link is over, false when the first attempt failed and it stays pending ([sendEnds] tells the rider and goes on
     * trying). The screen that asked may be gone by then.
     */
    fun stop(onResult: ((confirmed: Boolean) -> Unit)? = null) = end("user", onResult)

    private fun end(reason: String, onResult: ((Boolean) -> Unit)? = null) {
        val i = id
        if (i == null) {   // already stopped (two taps): only an end still on its way is not confirmed
            val waiting = appCtx?.let { endPending(it) } == true
            onResult?.let { main.post { it(!waiting) } }
            return
        }
        val t = token
        val ctx = appCtx
        id = null
        token = null
        url = null
        main.removeCallbacks(tick)
        main.removeCallbacks(autoEnd)
        stopGps()
        LogBus.log("[LIVE] sharing stopped ($reason)")
        if (ctx == null) { onResult?.let { main.post { it(false) } }; return }
        // On disk until the server says it is done: with no signal the link went on showing the last position.
        prefs(ctx).edit().remove(KEY_OPEN).commit()
        editEnds(ctx) { LiveEnds.add(it, i, t ?: "") }
        val awake = keepAwake(ctx)   // before the service goes: the phone may be asleep in a pocket
        syncService()
        sendEnds(ctx, 0, LiveStop(i, tell = reason == "user") { ok ->
            runCatching { if (awake?.isHeld == true) awake.release() }
            onResult?.invoke(ok)
        })
    }

    /** The stop being sent by [sendEnds]'s first attempt. */
    private class LiveStop(val id: String, val tell: Boolean, val done: (Boolean) -> Unit)

    private fun keepAwake(ctx: Context): PowerManager.WakeLock? = try {
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ridescreen:live-end")
            .apply { setReferenceCounted(false); acquire(END_WAKE_MS) }
    } catch (_: Exception) { null }

    /** Starts [LiveShareService] while sharing with the app visible, and stops it when the link is over. */
    private fun syncService() {
        val ctx = appCtx ?: return
        main.post {
            when (LiveKeepAlive.serviceAction(active, LiveShareService.running, AppVisibility.inForeground, canLocate(ctx), bikeSession)) {
                GroupKeepAlive.ServiceAction.START -> LiveShareService.start(ctx)
                GroupKeepAlive.ServiceAction.STOP -> LiveShareService.stop(ctx)
                GroupKeepAlive.ServiceAction.NONE -> Unit
            }
        }
    }

    /** A link resumed after Android closed the app, or a bike session that ended: the service starts with the next screen opened. */
    private fun hookLifecycle(ctx: Context) {
        val app = ctx as? Application ?: return
        if (lifecycleHooked) return
        lifecycleHooked = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) { if (id != null) syncService() }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** A link already stopped here that the server has not confirmed as ended yet. */
    fun endPending(ctx: Context): Boolean = LiveEnds.list(prefs(ctx).getString(KEY_ENDS, null)).isNotEmpty()

    /** Stopping (main thread) and confirming (network thread) both write the list: one at a time. */
    @Synchronized private fun editEnds(ctx: Context, change: (String?) -> String) {
        prefs(ctx).edit().putString(KEY_ENDS, change(prefs(ctx).getString(KEY_ENDS, null))).commit()
    }

    private fun sendEnds(ctx: Context, tries: Int, stop: LiveStop? = null) {
        io.execute {
            fun answer(done: Boolean) {
                if (stop == null) return
                main.post {
                    if (!done && stop.tell) Toast.makeText(ctx, R.string.live_stop_pending, Toast.LENGTH_LONG).show()
                    stop.done(done)
                }
            }
            var answered = false
            // The one just stopped goes first: an older one with no answer would hold its result back.
            for ((i, t) in LiveEnds.list(prefs(ctx).getString(KEY_ENDS, null)).sortedByDescending { it.first == stop?.id }) {
                val done = try { post("${base()}/v1/live/$i/end", "{}", t); true } catch (_: HttpGone) { true } catch (_: Exception) { false }
                if (done) editEnds(ctx) { LiveEnds.remove(it, i) }
                if (i == stop?.id) { answered = true; answer(done) }
            }
            if (!answered) answer(true)   // no longer in the list: a retry already on its way ended it
            if (!endPending(ctx)) return@execute
            LogBus.log("[LIVE] the server has not confirmed the end yet — trying again")
            main.postDelayed({ sendEnds(ctx, tries + 1) }, LiveEnds.waitMs(tries))
        }
    }

    /**
     * When the app starts: ends that never reached the server go out now, and a link left open because Android
     * closed the app goes on, or ends by itself in a few minutes if there is no ride.
     */
    fun restore(context: Context) {
        if (!available) return
        val ctx = context.applicationContext
        appCtx = ctx
        hookLifecycle(ctx)
        if (endPending(ctx)) sendEnds(ctx, 0)
        val o = prefs(ctx).getString(KEY_OPEN, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        id = o.optString("id").ifEmpty { return }
        token = o.optString("token")
        url = o.optString("url")
        LogBus.log("[LIVE] link still open from before — going on")
        main.post {
            startGps(ctx)
            main.removeCallbacks(tick); main.post(tick)
            main.removeCallbacks(autoEnd); main.postDelayed(autoEnd, AUTO_END_AFTER_RIDE_MS)   // onSession(true) stops this
            syncService()   // only if a screen is already open; from the background Android refuses it
        }
    }

    private const val KEY_OPEN = "open"
    private const val KEY_ENDS = "ends"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun canLocate(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Called from RideExtras.onSession: end a few minutes after the ride (not on a quick reconnect). */
    fun onSession(active: Boolean) {
        bikeSession = active
        main.post {
            main.removeCallbacks(autoEnd)
            if (!active && id != null) { main.postDelayed(autoEnd, AUTO_END_AFTER_RIDE_MS); syncService() }
        }
    }

    private fun sendPosition() {
        val ctx = appCtx ?: return
        val i = id ?: return
        val t = token ?: return
        val loc = fix?.takeIf { System.currentTimeMillis() - it.time < 60_000 }
            ?: RideExtras.lastLocation(ctx, 60_000) ?: return
        // Same fix as last time (stopped, or no new GPS): nothing new to send.
        if (loc.time == lastSentFix) return
        lastSentFix = loc.time
        val body = JSONObject()
            .put("lat", loc.latitude)
            .put("lon", loc.longitude)
            .put("spd", if (loc.hasSpeed()) (loc.speed * 3.6f).toInt() else 0)
            .put("ts", loc.time)
            .toString()
        io.execute {
            try {
                post("${base()}/v1/live/$i", body, t)
            } catch (e: HttpGone) {
                main.post { end(reason = "expired") }
            } catch (_: Exception) {
                // No signal for a moment: the next tick tries again.
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGps(ctx: Context) {
        if (listening) return
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        listening = LocationHub.subscribe(
            ctx, this,
            listOf(LocationFanout.Spec(LocationManager.GPS_PROVIDER, 5_000L, 10f)),
            gps, Looper.getMainLooper(),
        )
    }

    private fun stopGps() {
        if (appCtx == null) return
        if (!listening) return
        listening = false
        LocationHub.unsubscribe(this)
    }

    private class HttpGone : Exception()

    private fun base() = BuildConfig.TELEMETRY_URL.trim().trimEnd('/')

    private fun post(url: String, body: String, bearer: String?): String {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val conn = AppHttp.openUrl(url)
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
        if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        // No disconnect(): reading the body to the end and closing it lets the connection be
        // reused for the next update instead of a new TLS handshake every 10 s.
        if (code == 410 || code == 404) {
            runCatching { conn.errorStream?.use { it.readBytes() } }
            throw HttpGone()
        }
        if (code !in 200..299) {
            runCatching { conn.errorStream?.use { it.readBytes() } }
            throw java.io.IOException("HTTP $code")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }
}
