// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/**
 * Phone side of the Wear OS companion (module `:wear`, same applicationId and signing key, which the
 * Wearable Data Layer requires).
 *
 * Protocol (MessageClient, all paths under /ocm/):
 *  watch → phone  /ocm/sub        lease: "stream me stats"; re-sent every few seconds while the watch
 *                                 app is on screen, so nothing is sent once it closes.
 *                 /ocm/key        payload = Android keycode as text (AaInput.KEY_*)
 *                 /ocm/scroll     payload = signed knob steps as text ("1", "-2")
 *  phone → watch  /ocm/stats      JSON trip + link snapshot, ~1 Hz while a lease is live
 *                 /ocm/session    "start" when projection to the dash begins, "stop" when it ends
 *                 /ocm/turn       next-manoeuvre buzz {k,n,d,p} (TurnHaptics), sent to every watch
 *                 /ocm/parked     where the bike was left {lat,lon,t} (Parking), "" when cleared
 *
 * Trip numbers come from the shared [TripRecorder] (the same one that saves rides), so the watch
 * shows exactly what will be stored.
 */
object WearBridge {
    const val PATH_SUB = "/ocm/sub"
    const val PATH_KEY = "/ocm/key"
    const val PATH_SCROLL = "/ocm/scroll"
    const val PATH_STATS = "/ocm/stats"
    const val PATH_SESSION = "/ocm/session"
    const val PATH_TURN = "/ocm/turn"
    const val PATH_PARKED = "/ocm/parked"
    const val PATH_TILE = "/ocm/tile"
    /** Phone to watch while a trip is recorded: "on" (every minute) / "off"; the watch keeps the heart-rate sensor on. */
    const val PATH_HR = "/ocm/hr"
    /** 🆘 Crash alarm: phone → watch "start:<s>" / "stop" / "sending" / "sent" / "failed"; watch → phone "ok". */
    const val PATH_CRASH = "/ocm/crash"
    /** 3.2 · Watch → phone "mark": keep this spot (SpotMarks); phone → watch on /ocm/markres "ok" / "nofix". */
    const val PATH_MARK = "/ocm/mark"
    const val PATH_MARK_RES = "/ocm/markres"
    /** 3.2 · Phone → watch after a trip is saved: {id, km, min, max, avg, head?} (shown 2 h, celebrated once). */
    const val PATH_SUMMARY = "/ocm/summary"
    /** 3.2 · Watch → phone: a quick message for the group (fuel / wait / stop / ok / help). */
    const val PATH_MSG = "/ocm/msg"
    /** 3.2 · Phone → watch, what became of it: "<kind>;<answer>" (see GroupRideLogic.quickAnswer). */
    const val PATH_MSG_RES = "/ocm/msgres"
    /** A spot is marked only with a position this recent: at 100 km/h, 15 s were 400 m. */
    private const val MARK_FIX_MS = 10_000L
    private const val TILE_EVERY_MS = 60_000L
    @Volatile private var lastTileAt = 0L
    @Volatile private var husAttemptAt = 0L

    private const val LEASE_MS = 12_000L
    private const val STREAM_EVERY_MS = 1_000L

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var appCtx: Context? = null
    @Volatile private var subscriber: String? = null
    @Volatile private var leaseUntil = 0L
    @Volatile private var sessionActive = false
    @Volatile private var sessionStartedAt = 0L
    private var streaming = false
    private var reconnectingSince = 0L
    private const val RIDE_END_AFTER_DROP_MS = 45_000L

    private val streamTick = object : Runnable {
        override fun run() {
            val ctx = appCtx
            if (ctx == null || SystemClock.elapsedRealtime() > leaseUntil) {
                streaming = false
                return
            }
            sendStats(ctx)
            main.postDelayed(this, STREAM_EVERY_MS)
        }
    }

    /** Called from the AA service ticks/teardown: detects session start/stop and tells the watch. */
    fun sync(context: Context) {
        val ctx = context.applicationContext
        appCtx = ctx
        val phase = ConnectionState.phase
        // A short drop mid-ride (clock resync, Wi-Fi hiccup) keeps the session; switching the bike off
        // does not: the app then waits for the bike indefinitely, and the ride must still end here
        // (parking spot, watch back to idle). Before, only the Stop button ended it.
        val now = SystemClock.elapsedRealtime()
        if (phase == Phase.RECONNECTING) {
            if (reconnectingSince == 0L) reconnectingSince = now
        } else {
            reconnectingSince = 0L
        }
        val dropTooLong = phase == Phase.WAITING_FOR_BIKE ||
            (reconnectingSince > 0L && now - reconnectingSince > RIDE_END_AFTER_DROP_MS)
        // While the dash link is up, remember where the bike is: the ride is only declared over
        // 45 s after the link drops, and by then the rider has walked away from the bike.
        if (phase == Phase.STREAMING) try { Parking.noteWhileLinked(ctx) } catch (_: Exception) {}
        val active = phase == Phase.STREAMING || (sessionActive && phase.busy && !dropTooLong)
        if (active && sessionActive) rememberRide()
        // Tile / complication on the watch: a summary about once a minute while riding.
        if (active && sessionActive && SystemClock.elapsedRealtime() - lastTileAt >= TILE_EVERY_MS) {
            lastTileAt = SystemClock.elapsedRealtime()
            broadcast(ctx, PATH_TILE, snapshotJson(ctx))
        }
        if (active == sessionActive) return
        sessionActive = active
        if (!active) TurnHaptics.clear()
        if (active) sessionStartedAt = SystemClock.elapsedRealtime()
        LogBus.log("[WEAR] session ${if (active) "start" else "stop"} → watch")
        broadcast(ctx, PATH_SESSION, if (active) "start" else "stop")
        lastTileAt = SystemClock.elapsedRealtime()
        broadcast(ctx, PATH_TILE, snapshotJson(ctx))
        RideExtras.onSession(ctx, active)
    }

    internal fun onMessage(ctx: Context, event: MessageEvent) {
        appCtx = ctx.applicationContext
        val text = String(event.data, Charsets.UTF_8).trim()
        if (event.path == PATH_CRASH) {
            if (text == "ok") CrashDetector.okFromWatch(ctx)
            return
        }
        when (event.path) {
            "/ocm/heart" -> HeartRateStore.receive(ctx.applicationContext, text)
            // Watch in ambient mode: one snapshot, no 1 Hz stream.
            PATH_SUB -> if (text == "once") main.post { subscriber = event.sourceNodeId; sendStats(ctx.applicationContext) } else main.post {
                val first = subscriber == null || SystemClock.elapsedRealtime() > leaseUntil
                subscriber = event.sourceNodeId
                leaseUntil = SystemClock.elapsedRealtime() + LEASE_MS
                if (first) {
                    LogBus.log("[WEAR] watch subscribed (${event.sourceNodeId})")
                    // Bring the watch up to date: where the bike is (also cleared state), and the
                    // Garage photo if the watch says it doesn't have it.
                    val node = event.sourceNodeId
                    try {
                        Wearable.getMessageClient(ctx).sendMessage(
                            node, PATH_PARKED, Parking.json(Parking.get(ctx)).toByteArray(Charsets.UTF_8),
                        )
                    } catch (_: Exception) {}
                }
                if (text.contains(";np")) WearBikePhoto.push(ctx, force = true)
                if (!streaming) {
                    streaming = true
                    main.post(streamTick)
                }
            }
            PATH_KEY -> text.toIntOrNull()?.let { code -> main.post { sendKey(code) } }
            PATH_SCROLL -> text.toIntOrNull()?.let { d -> main.post { sendScroll(d) } }
            WearTrips.PATH_TRIPS -> WearTrips.sendList(ctx.applicationContext, event.sourceNodeId, text)
            WearTrips.PATH_TRIPMAP -> WearTrips.sendMap(ctx.applicationContext, text, event.sourceNodeId)
            WearLock.PATH_LOCK -> WearLock.handle(ctx.applicationContext, event.sourceNodeId, text)
            PATH_MARK -> markSpot(ctx.applicationContext, event.sourceNodeId)
            PATH_MSG -> main.post {
                GroupRide.sendMsg(text) { answer ->
                    try {
                        Wearable.getMessageClient(ctx.applicationContext)
                            .sendMessage(event.sourceNodeId, PATH_MSG_RES, "$text;$answer".toByteArray(Charsets.UTF_8))
                    } catch (_: Exception) {}
                }
            }
        }
    }

    /** 3.2 · The watch marks a spot: the phone keeps its own fresh position (the watch's GPS stays off). */
    private fun markSpot(ctx: Context, node: String) {
        val loc = TripRecorder.lastSeen?.takeIf { System.currentTimeMillis() - it.time <= MARK_FIX_MS }
        val res = if (loc == null) "nofix" else try {
            SpotMarks.add(ctx, SpotMarks.Mark(System.currentTimeMillis(), loc.latitude, loc.longitude))
            LogBus.log("[WEAR] spot marked")
            "ok"
        } catch (e: Exception) { LogBus.log("[WEAR] mark failed: ${e.message}"); "nofix" }
        try { Wearable.getMessageClient(ctx).sendMessage(node, PATH_MARK_RES, res.toByteArray(Charsets.UTF_8)) } catch (_: Exception) {}
    }

    /**
     * 3.2 · After a trip is saved: the watch shows its summary for 2 hours and celebrates once. [headline] is a record
     * or a trophy, already in the rider's language; a later call for the same trip adds it.
     */
    fun sendSummary(ctx: Context, trip: Trip, headline: String?) {
        val o = JSONObject()
            .put("id", trip.id)
            .put("km", trip.distanceKm)
            .put("min", (trip.movingTimeMs / 60_000L).toInt())
            .put("max", trip.maxKmh)
            .put("avg", trip.avgKmh)
        headline?.takeIf { it.isNotBlank() }?.let { o.put("head", it) }
        broadcast(ctx.applicationContext, PATH_SUMMARY, o.toString())
    }

    /** Same routing as the phone's on-screen pad ([ControlsActivity]): map UI first, then AA. */
    private fun sendKey(code: Int) {
        val sink = MapInputBridge.keySink ?: AaVideoBridge.keySink
        if (sink == null) LogBus.log("[WEAR] key $code ignored — Android Auto / map not running")
        else try { sink(code) } catch (e: Exception) { LogBus.log("[WEAR] key $code failed: ${e.message}") }
    }

    private fun sendScroll(delta: Int) {
        if (delta == 0) return
        val sink = MapInputBridge.scrollSink ?: AaVideoBridge.scrollSink
        if (sink == null) LogBus.log("[WEAR] scroll $delta ignored — Android Auto / map not running")
        else try { sink(delta) } catch (e: Exception) { LogBus.log("[WEAR] scroll failed: ${e.message}") }
    }

    /**
     * The ride's numbers as of the last few seconds, kept after the recorder resets at the end of the
     * ride so the watch can show a summary card ("last"). {dist, mov, avg, max, end}.
     */
    @Volatile private var lastRide: JSONObject? = null
    @Volatile private var lastRideAt = 0L

    private fun rememberRide() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRideAt < 5_000L) return
        val s = TripLogger.current?.snapshot() ?: return
        if (s.distanceMeters <= 0.0) return
        lastRideAt = now
        val movH = s.movingTimeMs / 3_600_000.0
        lastRide = JSONObject()
            .put("dist", s.distanceMeters)
            .put("mov", s.movingTimeMs)
            .put("avg", if (movH > 0.0) (s.distanceMeters / 1000.0) / movH else 0.0)
            .put("max", s.maxSpeedMs * 3.6f)
            .put("end", System.currentTimeMillis())
    }

    private fun snapshotJson(ctx: Context): String {
        val s = TripLogger.current?.snapshot()
        val o = JSONObject()
        o.put("phase", ConnectionState.phase.name)
        o.put("session", sessionActive)
        o.put("imp", Fmt.imperial(ctx))
        o.put("rec", s?.recording == true)
        o.put("fix", s?.hasFix == true)
        o.put("spd", s?.speedKmh ?: 0)
        o.put("dist", s?.distanceMeters ?: 0.0)
        o.put("mov", s?.movingTimeMs ?: 0L)
        o.put("max", (s?.maxSpeedMs ?: 0f) * 3.6f)
        val movH = (s?.movingTimeMs ?: 0L) / 3_600_000.0
        o.put("avg", if (movH > 0.0) (s!!.distanceMeters / 1000.0) / movH else 0.0)
        o.put("el", if (sessionActive) SystemClock.elapsedRealtime() - sessionStartedAt else 0L)
        o.put("acc", s?.accuracyM ?: 0)
        o.put("clk", ClockLab.resyncInProgress())
        if (!sessionActive) lastRide?.let { o.put("last", it) }
        TurnHaptics.current()?.let { o.put("turn", it) }
        if (sessionActive) WearSafety.put(o)
        WearGroup.put(o)
        if (!sessionActive) {
            // Re-check now and then while the watch is looking (works with the phone app closed).
            if (System.currentTimeMillis() - husAttemptAt > 15_000L) {
                husAttemptAt = System.currentTimeMillis()
                Thread({ try { HeadUnitServer.probe(ctx) } catch (_: Exception) {} }, "hus-probe").start()
            }
            if (HeadUnitServer.freshKnown == false) o.put("hus", false)
            // Parking spot in every idle snapshot ("" = none): the watch stays in sync even if the
            // one-off /ocm/parked message got lost.
            o.put("park", Parking.json(Parking.get(ctx)))
        }
        // v2.5: the watch shows "Lock" during a ride (lock ends the trip), only if the keyless lock is set up.
        // Sent in every snapshot, ride or idle, so the watch always has the current answer.
        val lockOk = WearLock.available(ctx)
        o.put("lock", lockOk)
        // Diagnosis (14 Nov: no Lock button on the watch): one line per 10 min says what the watch was told.
        LogBus.logThrottled("wear-lock-flag", "[WEAR] snapshot to the watch: keyless lock available=$lockOk", 10 * 60_000L)
        putInfo(ctx, o)
        return o.toString()
    }

    /** Third watch page: altitude, heading, phone battery/temperature, media volume. */
    private fun putInfo(ctx: Context, o: JSONObject) {
        try {
            // The trip recorder's fix is already in memory; only ask the system when there isn't one.
            val loc = TripRecorder.lastSeen?.takeIf { System.currentTimeMillis() - it.time < 15_000L }
                ?: (ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager)
                    ?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (loc != null && System.currentTimeMillis() - loc.time < 15_000L) {
                // Mean-sea-level altitude when the phone can compute it (Android 14+); raw GPS
                // altitude is ellipsoidal (~50 m high around Barcelona).
                if (Build.VERSION.SDK_INT >= 34 && loc.hasMslAltitude()) o.put("alt", loc.mslAltitudeMeters)
                else if (loc.hasAltitude()) { o.put("alt", loc.altitude); o.put("altRaw", true) }
                if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1.5f) o.put("brg", loc.bearing.toDouble())
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        // Battery and volume change slowly: read them every 30 s, not on every 1 Hz snapshot.
        val now = SystemClock.elapsedRealtime()
        if (now - slowAt < 30_000L && slowCache != null) {
            val c = slowCache!!
            c.keys().forEach { k -> o.put(k, c.get(k)) }
            o.put("boost", if (SpeedVolume.running) SpeedVolume.boostSteps else -1)
            return
        }
        val before = o.keys().asSequence().toSet()
        try {
            val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (b != null) {
                val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (level >= 0 && scale > 0) o.put("bat", level * 100 / scale)
                val t = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                if (t != Int.MIN_VALUE) o.put("batT", t / 10.0)
                o.put("chg", b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
            }
        } catch (_: Exception) {
        }
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                o.put("vol", am.getStreamVolume(AudioManager.STREAM_MUSIC))
                o.put("volMax", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
            }
            o.put("boost", if (SpeedVolume.running) SpeedVolume.boostSteps else -1)
        } catch (_: Exception) {
        }
        slowCache = JSONObject().also { c ->
            o.keys().forEach { k -> if (k !in before && k != "boost") c.put(k, o.get(k)) }
        }
        slowAt = now
    }

    private var slowCache: JSONObject? = null
    private var slowAt = 0L

    private fun sendStats(ctx: Context) {
        val node = subscriber ?: return
        try {
            Wearable.getMessageClient(ctx)
                .sendMessage(node, PATH_STATS, snapshotJson(ctx).toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
            // No Play services / Wear OS app on this phone: nothing to talk to.
        }
    }

    /** One-off message to every connected watch (no lease needed: the watch's listener wakes up). */
    fun sendToWatches(ctx: Context, path: String, text: String) = broadcast(ctx.applicationContext, path, text)

    /**
     * Whether a watch can be talked to at all. On a phone with no Play services it cannot, and asking anyway makes Google's
     * library post its own "won't run without Google Play services" notification, which is not true of this app.
     */
    internal fun available(ctx: Context): Boolean = SetupHelper.isPlayServicesPresent(ctx)

    private fun broadcast(ctx: Context, path: String, text: String) {
        if (!available(ctx)) return
        try {
            Wearable.getNodeClient(ctx).connectedNodes.addOnSuccessListener { nodes ->
                val client = Wearable.getMessageClient(ctx)
                for (n in nodes) client.sendMessage(n.id, path, text.toByteArray(Charsets.UTF_8))
            }
        } catch (_: Exception) {
        }
    }
}

/** Receives the watch's messages even when no OpenCfMoto screen is open. */
class WearListenerService : WearableListenerService() {
    override fun onMessageReceived(messageEvent: MessageEvent) {
        WearBridge.onMessage(this, messageEvent)
    }
}
