// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Low-power wait for the bike (v2.2). The dash's Bluetooth can stay on with the bike off, so the only
 * reliable "bike is on" signal is its Wi-Fi. Instead of the v2 hard stop after 20 min, we look at
 * the phone's Wi-Fi scan results every so often — no wake locks, no joins — and start Connect when
 * the bike's network shows up.
 *
 *  - [Mode.LONG]: after the 20-min give-up, for up to [LONG_MAX_MS], every [LONG_EVERY_MS]. Android
 *    scans by itself whenever the screen is on, so it's quickest the moment you look at the phone.
 *  - [Mode.SHORT]: after the dash's Bluetooth connects but its Wi-Fi isn't up yet, for [SHORT_MAX_MS],
 *    every [SHORT_EVERY_MS] (asks for a scan too).
 */
class BikeWatchService : Service() {
    enum class Mode { LONG, SHORT }

    private val h = Handler(Looper.getMainLooper())
    private var mode = Mode.LONG
    private var until = 0L
    /** While a SHORT burst interrupts a LONG wait: when the LONG wait ends. 0 = none. */
    private var longUntil = 0L
    private var ssid = ""
    private var checks = 0
    private var wifiOffNotified = false

    override fun onBind(intent: Intent?): IBinder? = null

    /** The newest start seen: stopSelf() with it does nothing if a newer one is on its way, which would close the app ([StartGate]). */
    private var lastStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Started with startForegroundService(): Android kills the whole app if we stop before calling
        // startForeground() (Cloudflare, 31 Oct 2026: ForegroundServiceDidNotStartInTime in BikeWatchService
        // on 2.3). So go foreground first, even on the paths that stop straight away.
        if (intent?.action == ACTION_TICK) {
            // The long wait's inexact alarm (see [armLongAlarm]): look now, because in Doze the Handler hardly runs.
            // Not running any more: nothing to do (and nothing started that would owe a startForeground()).
            if (!running) { cancelLongAlarm(); if (instance == null) stopSelf(); return START_NOT_STICKY }
            h.removeCallbacks(check); h.post(check)
            return START_NOT_STICKY
        }
        ssid = BikeMemory.lastQr(this)?.ssid.orEmpty()
        val promoted = try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, notification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
            true
        } catch (e: Exception) {
            LogBus.log("[WATCH] can't run in the foreground: $e")
            false
        }
        if (intent?.action == ACTION_STOP) { stopNow("rider"); return START_NOT_STICKY }
        val newMode = runCatching { Mode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: "LONG") }.getOrDefault(Mode.LONG)
        if (ssid.isBlank()) { stopNow("no saved bike"); return START_NOT_STICKY }
        if (!promoted) { stopSelf(startId); return START_NOT_STICKY }
        val now = SystemClock.elapsedRealtime()
        if (running && mode == Mode.LONG && newMode == Mode.SHORT) {
            // The dash's Bluetooth just connected during the all-day LONG wait. That used to be
            // ignored ("a SHORT request never shortens a LONG wait"), so no scans and no background
            // join ran and the bike was never seen (125X log, 20 Oct 2026: BT trigger twice, no
            // connect). Do the SHORT burst now and fall back to the LONG wait afterwards.
            longUntil = until
            mode = Mode.SHORT
            until = now + SHORT_MAX_MS
        } else if (!running || newMode == Mode.LONG || mode == Mode.SHORT) {
            mode = newMode
            until = now + if (mode == Mode.LONG) LONG_MAX_MS else SHORT_MAX_MS
            if (mode == Mode.LONG) longUntil = 0L
        }
        running = true
        instance = this
        LogBus.log("[WATCH] waiting for '$ssid' in low-power mode ($mode)")
        h.removeCallbacksAndMessages(null)
        if (mode == Mode.SHORT) startProbe()
        h.post(check)
        return START_NOT_STICKY
    }

    private val check = object : Runnable {
        override fun run() {
            if (!running) return
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs > until) {
                if (mode == Mode.SHORT && longUntil > nowMs) {
                    LogBus.log("[WATCH] Bluetooth burst over — back to the low-power wait")
                    mode = Mode.LONG; until = longUntil; longUntil = 0L
                    stopProbe()
                    h.postDelayed(this, LONG_EVERY_MS)
                    return
                }
                stopNow("time limit"); return
            }
            checks++
            if (mode == Mode.LONG) armLongAlarm()
            if (mode == Mode.SHORT) {
                try { (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).startScan() } catch (_: Exception) {}
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val wifiOn = wm?.isWifiEnabled == true
            // LONG (an hour): only read the results of the scans Android does anyway (screen on etc.).
            // Asking for a Wi-Fi scan every minute costs real battery.
            val seen = BikeWifi.isSsidInRange(this@BikeWatchService, ssid, refresh = mode == Mode.SHORT)
            // v2.2 field test: logs showed "waiting…" and then nothing, so we couldn't tell "bike off"
            // from "phone Wi-Fi off" from "the process died". Log every check (SHORT) / every 10th
            // (LONG) and flush the log to disk so it survives the process being killed.
            if (mode == Mode.SHORT || checks % 30 == 1) {
                LogBus.log("[WATCH] check $checks: phone Wi-Fi ${if (wifiOn) "on" else "OFF"} · '$ssid' ${when (seen) { true -> "seen"; false -> "not seen"; null -> "unknown (no fresh scan)" }}")
                try { CrashGuard.persistSessionAsync(applicationContext) } catch (_: Exception) {}
            }
            // With the phone's Wi-Fi off we can never see (or join) the bike. Android doesn't let apps
            // switch it on, so tell the rider once, with a one-tap shortcut to the Wi-Fi panel.
            if (!wifiOn && !wifiOffNotified) {
                wifiOffNotified = true
                BtConnectTrigger.notifyWifiOff(applicationContext)
            }
            if (wifiOn && wifiOffNotified) { wifiOffNotified = false; BtConnectTrigger.clearWifiOffNotification(applicationContext) }
            if (seen == false && !overDirect()) LockHold.onWifiGone(applicationContext)
            if (seen == true && !LockHold.allowsAuto(applicationContext, LockHold.Trigger.WIFI_SEEN)) {
                h.postDelayed(this, if (mode == Mode.LONG) LONG_EVERY_MS else SHORT_EVERY_MS)
                return
            }
            if (seen == true) {
                LogBus.log("[WATCH] '$ssid' is up after $checks check(s) — starting Connect")
                running = false
                BtConnectTrigger.launchConnect(this@BikeWatchService, "bike Wi-Fi seen") { stopNow("bike found") }
                return
            }
            h.postDelayed(this, if (mode == Mode.LONG) LONG_EVERY_MS else SHORT_EVERY_MS)
        }
    }

    val inShortMode: Boolean get() = mode == Mode.SHORT

    // ---- Long wait in Doze
    // The Handler above runs on uptime and holds no wake lock: with the phone asleep and in Doze it hardly checks the
    // Wi-Fi. While the (opt-in) long wait runs, an inexact setAndAllowWhileIdle alarm wakes the service every
    // ~LONG_ALARM_MS to read the scan results again. No exact-alarm permission. Cost: Android lets such alarms through
    // at most about once per 9 min per app in Doze, each a ~1 s CPU wake, so a few percent of a day's battery at most;
    // while the screen is on the Handler's own 1-min checks keep pushing the alarm back, so it never fires.
    private fun longAlarmIntent() = PendingIntent.getService(
        this, 8, Intent(this, BikeWatchService::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun armLongAlarm() {
        try {
            val am = getSystemService(android.app.AlarmManager::class.java) ?: return
            am.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + LONG_ALARM_MS, longAlarmIntent())
        } catch (e: Exception) { LogBus.log("[WATCH] long-wait alarm not set: $e") }
    }

    private fun cancelLongAlarm() {
        try { getSystemService(android.app.AlarmManager::class.java)?.cancel(longAlarmIntent()) } catch (_: Exception) {}
    }

    fun pokeNow() {
        LogBus.log("[WATCH] poked (mode=$mode)")
        h.removeCallbacks(check); h.post(check); if (mode == Mode.SHORT) startProbe()
    }

    // ---- Background join (SHORT mode only)
    // Polling scan results doesn't work with the screen off: Android barely scans then, and the bike's
    // network isn't a saved one. OpenCfMoto connects with the phone locked because it keeps a Wi-Fi
    // request open, and *that* makes Android look for the network by itself. We do the same, but only
    // for the few minutes after the dash's Bluetooth connects (the bike is probably being started), so
    // it doesn't cost battery the rest of the day. Needs the bike network approved once before (every
    // rider who has connected has), otherwise Android would show its picker.
    private var probeCb: android.net.ConnectivityManager.NetworkCallback? = null

    private var directProbe = false

    /** Its network is on no scan's list: only its answer over Wi‑Fi Direct says that it is there. */
    private fun overDirect(): Boolean = BikeMemory.lastQr(this)?.let { BikeWifiP2p.isWayTo(this, it) } == true

    private fun startProbe() {
        if (probeCb != null) return
        if (overDirect()) {
            directProbe = true
            P2pWarmUp.start(this, BikeMemory.lastQr(this) ?: return, LogBus::log, SHORT_MAX_MS, P2pWarmUp.WAIT) {
                if (!running || !LockHold.allowsAuto(applicationContext, LockHold.Trigger.WIFI_SEEN)) return@start
                LogBus.log("[WATCH] '$ssid' answers over Wi‑Fi Direct — starting Connect")
                running = false
                BtConnectTrigger.launchConnect(this, "bike seen over Wi‑Fi Direct") { stopNow("bike found") }
            }
            return
        }
        if (BikeMemory.winningTransport(this, ssid) == "P2P") return
        val psk = BikeMemory.lastQr(this)?.pwd
        if (psk.isNullOrBlank()) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val req = android.net.NetworkRequest.Builder()
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(android.net.wifi.WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(psk).build())
            .build()
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            private val self = this
            override fun onLost(network: android.net.Network) = BikeWifi.onHeldLost(this, network)
            override fun onAvailable(network: android.net.Network) {
                h.post {
                    if (!running) return@post
                    if (!LockHold.allowsAuto(applicationContext, LockHold.Trigger.WIFI_SEEN)) { stopProbe(); return@post }
                    LogBus.log("[WATCH] joined '$ssid' in the background (phone can stay locked) — starting Connect")
                    try { CrashGuard.persistSessionAsync(applicationContext) } catch (_: Exception) {}
                    running = false
                    BikeWifi.offer(ssid, network, self)   // Connect takes this link over instead of asking again
                    // Keep our request a little longer so the link stays up while Connect asks for it.
                    h.postDelayed({ stopProbe() }, 20_000L)
                    BtConnectTrigger.launchConnect(this@BikeWatchService, "bike Wi-Fi joined") { h.postDelayed({ stopNow("bike found") }, 21_000L) }
                }
            }
            override fun onUnavailable() {
                h.post { probeCb = null; LogBus.log("[WATCH] background join: '$ssid' didn't appear") }
            }
        }
        val left = (until - SystemClock.elapsedRealtime()).coerceIn(10_000L, SHORT_MAX_MS).toInt()
        try {
            cm.requestNetwork(req, cb, left)
            probeCb = cb
            LogBus.log("[WATCH] asked Android to join '$ssid' as soon as it appears (${left / 1000}s)")
        } catch (e: Exception) {
            LogBus.log("[WATCH] background join request failed: $e")
        }
    }

    private fun stopProbe() {
        if (directProbe) P2pWarmUp.stop("the wait for the bike is over", P2pWarmUp.WAIT)
        directProbe = false
        val cb = probeCb ?: return
        probeCb = null
        if (!BikeWifi.withdraw(cb)) return   // Connect has taken it over: it is the bike's link now
        try { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
    }

    private fun stopNow(why: String) {
        running = false
        if (directProbe) P2pWarmUp.stop("the wait for the bike is over", P2pWarmUp.WAIT)
        directProbe = false
        // Stopped because Connect is starting: it takes our link over a moment later ([BikeWifi.offer]), so our
        // request is let go only if, some seconds on, nobody has.
        val mine = probeCb
        probeCb = null
        if (mine != null) {
            val cm = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (BikeWifi.withdraw(mine)) try { cm?.unregisterNetworkCallback(mine) } catch (_: Exception) {}
            }, if (why == "rider" || why == "bike found") 20_000L else 0L)
        }
        cancelLongAlarm()
        h.removeCallbacksAndMessages(null)
        LogBus.log("[WATCH] stopped ($why)")
        if (instance === this) instance = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        running = false
        stopProbe()
        cancelLongAlarm()
        h.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun notification(): android.app.Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.watch_channel), NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(
            this, 6, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 7, Intent(this, BikeWatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.watch_title, BikeMemory.lastBikeName(this) ?: ssid))
            .setContentText(getString(R.string.watch_text))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.watch_stop), stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "bike_watch"
        private const val NOTIF_ID = 4402
        private const val EXTRA_MODE = "mode"
        private const val ACTION_STOP = "dev.zanderp.opencfmoto.WATCH_STOP"
        /**
         * An hour covers a stop for lunch. It was 14: in 29 long waits it never found the bike (with the screen off
         * Android hardly scans), and left a fixed notice on the phone all day (25 Dec 2026).
         */
        private const val LONG_MAX_MS = 3600_000L
        private const val LONG_EVERY_MS = 60_000L
        private const val LONG_ALARM_MS = 5 * 60_000L
        private const val ACTION_TICK = "dev.zanderp.opencfmoto.WATCH_TICK"
        private const val SHORT_MAX_MS = 4 * 60_000L
        private const val SHORT_EVERY_MS = 15_000L

        @Volatile var running = false
            private set
        @Volatile private var instance: BikeWatchService? = null

        /** @return false if Android wouldn't let us start (caller falls back to a direct launch). */
        fun start(ctx: Context, mode: Mode): Boolean {
            // Only a burst already in SHORT can just be poked. A SHORT request during the LONG wait must
            // reach onStartCommand, which switches LONG → SHORT (case 20261030: the dash's Bluetooth
            // connected during the LONG wait and nothing was scanned).
            if (running && mode == Mode.SHORT && instance?.inShortMode == true) { instance?.pokeNow(); return true }
            return try {
                androidx.core.content.ContextCompat.startForegroundService(
                    ctx, Intent(ctx, BikeWatchService::class.java).putExtra(EXTRA_MODE, mode.name),
                )
                true
            } catch (e: Exception) {
                LogBus.log("[WATCH] start failed: $e")
                false
            }
        }

        /** Connect started (or the rider tapped Stop): no need to keep waiting. */
        fun stop(ctx: Context) {
            if (!running && instance == null) return
            try { ctx.startService(Intent(ctx, BikeWatchService::class.java).setAction(ACTION_STOP)) } catch (_: Exception) {}
        }
    }
}
