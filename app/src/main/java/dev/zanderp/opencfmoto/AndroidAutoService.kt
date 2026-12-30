// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.zanderp.opencfmoto.aa.AaReceiver

/**
 * Foreground service that hosts the Android Auto receiver end-to-end (M4):
 *   VideoPipeline (H.264 encoder, external-source mode) + AaReceiver (loopback AAP receiver).
 *
 * Running as a foreground service with a partial wake lock keeps the whole decode→encode→PXC
 * chain alive while the phone is backgrounded or the screen is locked. The encoder's input
 * Surface is published to [AaVideoBridge] so [EasyConnProber] streams the re-encoded Android
 * Auto video to the bike dash.
 */
class AndroidAutoService : Service() {

    private var pipeline: VideoPipeline? = null
    private var receiver: AaReceiver? = null
    private var mediaButtons: MediaButtonBridge? = null
    private var wakeLock: PowerManager.WakeLock? = null
    /** True while the service wants the CPU wake lock (taken, not released on purpose): see [renewExpiredLocks]. */
    private var wakeLockWanted = false
    private var lastLockRenewAt = 0L
    private var lastScreenRenewAt = 0L
    /** Dim screen wake while GPX Presentation is up (VirtualDisplay stalls if the phone sleeps hard). */
    private var screenWakeLock: PowerManager.WakeLock? = null
    // Wi-Fi locks that keep the bike link fast for the whole streaming session (see [acquireWifiLocks]).
    // Two are held on purpose: LOW_LATENCY only engages while the app is foreground AND the screen is
    // on, but riders are told to ride with the screen OFF — so HIGH_PERF (which holds regardless of
    // screen state) is the workhorse that keeps Wi-Fi out of power-save while pocketed, and LOW_LATENCY
    // adds extra latency reduction when the Dash view is open / riding screen-on.
    private var wifiLockLowLatency: WifiManager.WifiLock? = null
    private var wifiLockHighPerf: WifiManager.WifiLock? = null
    private val watchdogHandler = Handler(Looper.getMainLooper())
    private var lastRecoveryAt = 0L
    /** While set, stall watchdog must not forceReconnect — AA→Map codec swap needs a quiet window. */
    @Volatile private var softSwitchGraceUntil = 0L

    // Adaptive video tuning (PowerMode.AUTO): thermal + link-driven bitrate/fps, run each watchdog tick.
    private val adaptive by lazy { AdaptiveVideoController(applicationContext, LogBus::log) }

    // Hybrid reconnect supervisor state (see tickReconnectSupervisor / parkAa / doResume).
    @Volatile private var aaParked = false          // AA torn down to save battery while bike is gone
    private var saidScreenMaySleep = false
    @Volatile private var mapParked = false         // own map: the bike is gone, the screen is let go until it is back
    @Volatile private var sawStream = false         // we reached STREAMING at least once this session
    @Volatile private var resumeSteadyReached = false
    private var wifiDownSince = 0L
    private var watchdogStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        active = this
        lastStartId = startId
        val counted = intent?.getBooleanExtra(StartGate.EXTRA_COUNTED, false) == true
        when (intent?.action) {
            // Notification "Stop" — same full teardown as the main screen's Stop button.
            ACTION_STOP -> {
                LogBus.log("[AA] Stop tapped from notification")
                // If this start was a startForegroundService(), Android kills the app unless the
                // service goes foreground first, even to stop (2.3 crash, 31 Oct). Harmless otherwise.
                try { tryStartAsForeground(allowMicrophone = false) } catch (_: Exception) {}
                fullTeardown()
                return START_NOT_STICKY
            }
            ACTION_GPX_WAKE -> {
                // Map Presentation only — do NOT start the AA receiver here. Starting AA would
                // publish AaVideoBridge.pipeline and steal the bike's next REQ_RV_DATA_START away
                // from the owned GPX VideoPipeline (blank / stuck "connected" dash).
                if (!tryStartAsForeground(allowMicrophone = false)) {
                    if (counted) gate.arrived()
                    serviceUp()   // without it, as until 3.2: it is enough with the app on screen
                    return START_NOT_STICKY
                }
                if (counted && gate.arrived()) return stopOnArrival()
                startWatchdog()
                isRunning = true
                pwrSessionStart()
                ObdLive.start(this)
                AppHttp.ensureCellularUplink()
                // Up before the bike's Wi-Fi is asked for: the screen and the handlebar buttons wait for the picture.
                if (intent.getBooleanExtra(EXTRA_BEFORE_PICTURE, false)) serviceUp() else mapShown()
                return START_STICKY
            }
        }
        // Sticky/null-action restarts (Intent FLAG_FROM_BACKGROUND) must not claim the microphone
        // FGS type — targetSdk 36 throws and AMS crash-loops the service.
        val stickyRestart = intent == null || (flags and START_FLAG_REDELIVERY) != 0 ||
            (intent.flags and Intent.FLAG_FROM_BACKGROUND) != 0
        if (intent == null) {
            // v2.3 (22 Oct 2026 log): after the process died mid-ride, Android restarted this service on
            // its own. The receiver came up and Android Auto went live, but nothing joins the bike from
            // here (that is MainActivity's flow) — and the running service then blocked auto-connect and
            // the Bluetooth trigger ("session already running"). A restart with no session: just go.
            LogBus.log("[AA] restarted by Android after the app closed — no session to resume, stopping (auto-connect / Bluetooth trigger take over)")
            try { tryStartAsForeground(allowMicrophone = false) } catch (_: Exception) {}
            ClosedByPhone.offerToCarryOn(this)
            if (active === this) active = null
            stopSelf(startId)   // not if the app, just opened, is starting it as well: that one is the good one
            return START_NOT_STICKY
        }
        if (!tryStartAsForeground(allowMicrophone = !stickyRestart)) {
            if (counted) gate.arrived()
            return START_NOT_STICKY
        }
        if (counted && gate.arrived()) return stopOnArrival()
        if (!startReceiver()) {
            // Port 5288 unusable (or surface missing): ConnectionState carries the error, the service is stopping.
            return START_NOT_STICKY
        }
        startWatchdog()
        isRunning = true
        pwrSessionStart()
        ObdLive.start(this)   // no-op unless the rider turned on continuous OBD reading
        return START_STICKY
    }

    /** The newest start this service has seen. stopSelf() with it does nothing if a newer one is on its way (see [StartGate]). */
    private var lastStartId = 0

    /** Stopped while it was starting: it had to go foreground first, and now it can leave. */
    private fun stopOnArrival(): Int {
        LogBus.log("[AA] it was stopped while it was starting — leaving now that it is up")
        stopSelf(lastStartId)
        return START_NOT_STICKY
    }

    private val tickFailLogAt = HashMap<String, Long>()

    /** Logs a watchdog tick failure, at most once per 30 s per tick name. */
    private fun logTickFailure(name: String, e: Exception) {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = tickFailLogAt[name]
        if (last != null && now - last < 30_000L) return
        tickFailLogAt[name] = now
        LogBus.log("[WD] tick$name failed: $e")
    }

    /**
     * Auto-recovery watchdog. Every [WATCHDOG_TICK_MS] it checks the bike link and, if enabled:
     *  - STREAMING but no frames for [STALL_MS] → the dash stopped pulling (half-open link / stall):
     *    force a clean reconnect (drops sockets → the prober re-probes).
     *  - ERROR (reconnect budget spent) → periodically re-arm so a bike back in range re-links itself.
     * A cooldown between actions stops it from thrashing. The rider can disable it in Setup.
     */
    private fun startWatchdog() {
        if (watchdogStarted) return
        watchdogStarted = true
        watchdogHandler.postDelayed(object : Runnable {
            override fun run() {
                if (!isRunning) return
                try { tickReconnectSupervisor() } catch (e: Exception) { logTickFailure("ReconnectSupervisor", e) }
                // The map's service is up before the first link: what was never there is not lost, and the bike is looked for as long as before.
                ObdLive.linkLost = wifiDownSince != 0L && !aaParked && (sawStream || !GpxSession.active)
                try { tickWatchdog() } catch (e: Exception) { logTickFailure("Watchdog", e) }
                try { adaptive.onTick(pipeline) } catch (e: Exception) { logTickFailure("Adaptive", e) }
                try { tickTripLogging() } catch (e: Exception) { logTickFailure("TripLogging", e) }
                try { renewExpiredLocks() } catch (e: Exception) { logTickFailure("LockRenewal", e) }
                try { tickGpsScreen() } catch (e: Exception) { logTickFailure("GpsScreen", e) }
                try { tickPocketDim() } catch (e: Exception) { logTickFailure("PocketDim", e) }
                try { tickBatteryLog() } catch (e: Exception) { logTickFailure("BatteryLog", e) }
                watchdogHandler.postDelayed(this, WATCHDOG_TICK_MS)
            }
        }, WATCHDOG_TICK_MS)
    }

    /**
     * Auto-log the ride while AA is streaming and/or the built-in map UI is live (see [TripAutoLog]).
     * A transient RECONNECTING blip with the map still up is left alone so one ride isn't split.
     */
    private fun tickTripLogging() {
        TripAutoLog.sync(this)
        SpeedVolume.sync(this)
        WearBridge.sync(this)
        // Save the log to disk every ~30 s while riding: if Android kills the process after the
        // ride (app in the background), the ride's log survives for Share Logs.
        if (++persistTicks % 6 == 0) try { CrashGuard.persistSessionAsync(this) } catch (_: Exception) {}
    }
    private var persistTicks = 0

    // Battery MEASUREMENT logs (log only, no behaviour): see [BatteryLog].
    private var pwrStartAt = 0L
    private var pwrStartLevel = -1
    private var pwrLastAt = 0L
    private var pwrParkedAt = 0L
    private var pwrParkedLevel = -1
    private var pwrParkedLogged25 = false
    private var vidLastAt = 0L
    private var vidLastFrames = -1L

    /** Sticky ACTION_BATTERY_CHANGED: no permission, no receiver. Returns (percent or -1, charging). */
    private fun readBattery(): Pair<Int, Boolean> {
        val i = try { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null }
            ?: return Pair(-1, false)
        val pct = BatteryLog.percent(i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), i.getIntExtra(BatteryManager.EXTRA_SCALE, -1))
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL ||
            i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return Pair(pct, charging)
    }

    private fun pwrSessionStart() {
        if (pwrStartAt != 0L) return
        val now = android.os.SystemClock.elapsedRealtime()
        val (lv, ch) = readBattery()
        pwrStartAt = now; pwrStartLevel = lv; pwrLastAt = now
        LogBus.log(BatteryLog.pwrLine("start", 0L, lv, lv, ch))
    }

    private fun pwrLog(label: String) {
        if (pwrStartAt == 0L) return
        val (lv, ch) = readBattery()
        LogBus.log(BatteryLog.pwrLine(label, android.os.SystemClock.elapsedRealtime() - pwrStartAt, pwrStartLevel, lv, ch))
    }

    /** Parked-wait lines count from the moment of parking and give the change since then. */
    private fun pwrParkedLog(label: String) {
        if (pwrParkedAt == 0L) return
        val (lv, ch) = readBattery()
        LogBus.log(BatteryLog.pwrLine(label, android.os.SystemClock.elapsedRealtime() - pwrParkedAt, pwrParkedLevel, lv, ch))
    }

    private fun tickBatteryLog() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (aaParked) {
            if (!pwrParkedLogged25 && pwrParkedAt != 0L && now - pwrParkedAt >= BatteryLog.PARKED_AT_MS) {
                pwrParkedLogged25 = true
                pwrParkedLog("parked-wait")
            }
            return
        }
        if (pwrStartAt != 0L && BatteryLog.due(pwrLastAt, now, BatteryLog.PROJECTING_EVERY_MS)) {
            pwrLastAt = now
            pwrLog("projecting")
        }
        val p = pipeline
        if (ConnectionState.phase != Phase.STREAMING || p == null) { vidLastFrames = -1L; return }
        if (vidLastFrames < 0L) { vidLastFrames = p.pullStats()[0]; vidLastAt = now; return }
        if (!BatteryLog.due(vidLastAt, now, BatteryLog.VIDEO_EVERY_MS)) return
        val frames = p.pullStats()[0]
        val power = VideoPrefs.power(this)
        if (frames >= vidLastFrames) {
            LogBus.log(BatteryLog.videoLine(BatteryLog.fps(frames - vidLastFrames, now - vidLastAt), power.fps, power.name))
        }
        vidLastFrames = frames; vidLastAt = now
    }

    private fun tickWatchdog() {
        if (!AppSettings.autoRecovery(this)) return
        val prober = BikeLink.prober ?: return
        if (!prober.isRunning) return
        val now = System.currentTimeMillis()
        if (now < softSwitchGraceUntil) return
        when {
            ConnectionState.phase == Phase.STREAMING &&
                prober.msSinceLastFrame() > STALL_MS &&
                now - lastRecoveryAt > ACTION_COOLDOWN_MS -> {
                LogBus.log("[watchdog] streaming stalled (${prober.msSinceLastFrame()}ms, no frames) — recovering")
                BikeWifi.logLinkNow("watchdog")
                lastRecoveryAt = now
                prober.forceReconnect()
            }
            ConnectionState.phase == Phase.ERROR &&
                now - lastRecoveryAt > ERROR_COOLDOWN_MS -> {
                lastRecoveryAt = now
                prober.rearmFromError()
            }
        }
    }

    /**
     * Hybrid reconnect supervisor (the "stop AA + watch for the bike" behaviour).
     *
     * While Wi-Fi is up, brief drops are handled by the fast paths ([EasyConnProber] re-probe and
     * [BikeLink.onWifiReacquired]) — AA stays live for an instant resume. But if the bike's Wi-Fi has
     * been gone for [GRACE_MS] (rider stopped/parked the bike), we **park** AA: tear down the live
     * transcode to save battery/heat and let [BikeWifi] keep watching for the AP. When the AP returns
     * ([BikeWifi] re-acquires the network → [requestResume]) we rebuild AA and reconnect.
     */
    private fun tickReconnectSupervisor() {
        if (ConnectionState.phase == Phase.STREAMING) sawStream = true
        if (!AppSettings.autoRecovery(this)) return
        if (!isRunning || aaParked) return
        // Never tear down while the Map / GPX Presentation is live — backgrounding or a brief
        // Wi‑Fi blip must not kill the dash map (wake lock + VirtualDisplay stay up).
        if (GpxSession.active) {
            // ...but with the bike gone for good (switched off, the rider walked away) the map was holding the
            // screen on under the pocket cover for as long as the rider did not stop it by hand: the phone could
            // not lock, and the session never ended (rc7 rides, 10 Dec: 20 minutes after arriving). Past the same
            // grace as Android Auto the screen is let go; the destination stays and the map is back with the bike.
            val up = bikeTransportConnected(
                BikeWifi.currentNetwork != null, BikeWifiP2p.isConnected,
                BikeLink.prober?.let { it.isRunning && it.msSinceLastFrame() < LIVE_LINK_MS } == true,
            )
            val now = System.currentTimeMillis()
            when (MapPark.next(mapParked, up, wifiDownSince, now, ParkPolicy.graceMs(sawStream))) {
                MapPark.Step.PARK -> parkMap()
                MapPark.Step.RESUME -> { wifiDownSince = 0L; unparkMap("the bike is back") }
                MapPark.Step.START_GRACE -> { wifiDownSince = now; LogBus.log("[GPX] bike transport unavailable — starting grace") }
                MapPark.Step.UP -> { wifiDownSince = 0L; if (screenWakeLock?.isHeld != true) applyGpxScreenWake(true) }
                MapPark.Step.WAIT -> Unit
            }
            return
        }
        // Only park for a real Wi-Fi outage — a dash-only drop with Wi-Fi still up is the prober's job.
        val apConnected = BikeWifi.currentNetwork != null
        val p2pConnected = BikeWifiP2p.isConnected
        // Phone-hotspot dashes (Zontes 125M) are neither on the bike's AP nor on P2P: the dash joins
        // our own hotspot. Frames still reaching the dash mean the link is alive, whatever the
        // transport — without this the 125M was parked 3 min into every ride (20 Oct 2026 log).
        val liveLink = BikeLink.prober?.let { it.isRunning && it.msSinceLastFrame() < LIVE_LINK_MS } == true
        if (!bikeTransportConnected(apConnected, p2pConnected, liveLink)) {
            if (AppSettings.keepWifiAfterDisconnect(this)) {
                wifiDownSince = 0L
                return
            }
            val now = System.currentTimeMillis()
            if (wifiDownSince == 0L) {
                wifiDownSince = now
                LogBus.log("[AA] bike transport unavailable (ap=$apConnected p2p=$p2pConnected) — starting grace")
            }
            else if (now - wifiDownSince > ParkPolicy.graceMs(sawStream)) parkAa()
        } else {
            if (wifiDownSince != 0L) {
                LogBus.log("[AA] bike transport recovered (ap=$apConnected p2p=$p2pConnected)")
            }
            wifiDownSince = 0L
        }
    }

    /**
     * Tear AA down after the grace window so a parked/stopped bike doesn't cook the phone. Keeps the
     * foreground service alive (so [BikeWifi]'s network callback keeps watching for the AP) but drops
     * the wake lock so the phone can doze. Resumed by [doResume] when the bike's Wi-Fi comes back.
     */
    /** Stop the AA receiver + transcode (and any futile probing) but keep the service alive. */
    private fun tearDownAaKeepService() {
        AaVideoBridge.onSteadyVideo = null
        // Don't bank the trip if the map HUD is still live — [TripAutoLog] keeps recording.
        try { TripAutoLog.sync(this) } catch (_: Exception) {}
        try { SpeedVolume.sync(this) } catch (_: Exception) {}
        try { WearBridge.sync(this) } catch (_: Exception) {}
        try { CrashGuard.persistSessionAsync(this) } catch (_: Exception) {}
        try { BikeLink.prober?.stop() } catch (_: Exception) {}
        try { mediaButtons?.stop() } catch (_: Exception) {}
        mediaButtons = null
        try { ExternalControl.stop(applicationContext) } catch (_: Exception) {}
        try { receiver?.stop() } catch (_: Exception) {}
        receiver = null
        AaVideoBridge.pipeline = null
        try { pipeline?.stop() } catch (_: Exception) {}
        pipeline = null
        if (GpxSession.active) {
            // Map Presentation still needs CPU + screen wake even if AA video is parked.
            reacquireLocks()
            applyGpxScreenWake(true)
            LogBus.log("[GPX] keeping wake locks — map session still active")
        } else {
            wakeLockWanted = false
            try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
            releaseScreenWake()
            releaseWifiLocks()   // parked: let the radio idle again while we wait for the bike
            ObdLive.linkLost = false
            try { ObdLive.stop() } catch (_: Exception) {}   // no classic-BT searching for an unpowered adapter; restarted on resume
            LogBus.log("[OBD] live reader paused while parked")
        }
    }

    private fun parkMap() {
        if (mapParked) return
        mapParked = true
        LogBus.log("[GPX] bike gone > ${ParkPolicy.graceMs(sawStream) / 1000}s — letting the screen go; the map resumes when the bike is back")
        releaseScreenWake()
        PocketCover.hide("map parked")
        try { BikeLink.prober?.stop(keepNavigation = true) } catch (_: Exception) {}
        ConnectionState.set(Phase.WAITING_FOR_BIKE, getString(R.string.status_resume_when_bike_back), passing = true)
        updateNotification(getString(R.string.conn_waiting_for_bike), getString(R.string.notif_map_paused))
    }

    private fun unparkMap(why: String) {
        if (!mapParked) return
        mapParked = false
        LogBus.log("[GPX] map resumes ($why)")
        if (GpxSession.active) applyGpxScreenWake(true)
        renewNotice()
    }

    private fun parkAa() {
        if (aaParked) return
        aaParked = true
        pwrLog("parked")
        pwrParkedAt = android.os.SystemClock.elapsedRealtime()
        pwrParkedLevel = readBattery().first
        pwrParkedLogged25 = false
        LogBus.log(
            if (sawStream) "[AA] bike Wi-Fi gone > ${GRACE_MS / 1000}s — parking Android Auto to save battery; watching for the bike"
            else "[AA] bike never linked in ${ParkPolicy.NEVER_LINKED_MS / 1000}s — parking Android Auto to save battery; watching for the bike",
        )
        ConnectionState.set(Phase.WAITING_FOR_BIKE, getString(R.string.status_resume_when_bike_back), passing = true)
        tearDownAaKeepService()
        updateNotification(
            getString(R.string.conn_waiting_for_bike),
            getString(R.string.notif_aa_paused_battery),
        )
    }

    /**
     * The bike's Wi-Fi is back — rebuild the AA pipeline and reconnect. Re-triggering Google Android
     * Auto uses `startActivity`, which Android 12+ restricts from the background, so this is a
     * best-effort auto-resume; if AA doesn't come up in time we re-park (to keep battery low) and post
     * a tap-to-resume notification — [MainActivity] then finishes from the foreground (BAL-safe).
     */
    private fun doResume() {
        if (!aaParked) return
        aaParked = false
        pwrParkedLog("parked-wait resumed")
        pwrParkedAt = 0L
        wifiDownSince = 0L
        resumeSteadyReached = false
        LogBus.log("[AA] bike Wi-Fi back — resuming Android Auto (auto attempt)")
        try { ObdLive.start(this) } catch (_: Exception) {}   // no-op unless continuous OBD reading is on
        // Reset the trailing detail (the park set it to "will resume…") back to the bike name so it
        // doesn't linger onto STREAMING as "Connected … — will resume when the bike is back".
        ConnectionState.set(Phase.STARTING_AA, BikeMemory.lastBikeName(applicationContext) ?: "")
        reacquireLocks()
        updateNotification(getString(R.string.notif_aa_title), getString(R.string.notif_aa_reconnecting))

        if (!startReceiver()) return   // error state already set and service stopping
        if (receiver == null) { resumeFailedFallback(); return }

        BikeLink.beginHandoff(this)
        AaVideoBridge.onSteadyVideo = {
            AaVideoBridge.onSteadyVideo = null
            resumeSteadyReached = true
            ConnectionState.set(Phase.AA_VIDEO_LIVE)
            LogBus.log("→ Android Auto video is live (resume)")
            BikeLink.markAaVideoSteady()
        }
        BikeLink.markBikeReady()
        dev.zanderp.opencfmoto.aa.AaSelfMode.trigger(applicationContext, log = LogBus::log)

        // If AA can't self-start from the background (BAL), retry once then hand off to the foreground.
        watchdogHandler.postDelayed({
            if (!isRunning || aaParked || resumeSteadyReached) return@postDelayed
            LogBus.log("[AA] resume: no AA video yet — re-triggering self-mode once")
            dev.zanderp.opencfmoto.aa.AaSelfMode.trigger(applicationContext, log = LogBus::log)
            watchdogHandler.postDelayed({
                if (!isRunning || aaParked || resumeSteadyReached) return@postDelayed
                resumeFailedFallback()
            }, RESUME_STEADY_TIMEOUT_MS)
        }, RESUME_STEADY_TIMEOUT_MS)
    }

    /** Background AA relaunch was blocked — park again (battery) and prompt the rider to tap to resume. */
    private fun resumeFailedFallback() {
        if (!isRunning || resumeSteadyReached) return
        aaParked = true
        LogBus.log("[AA] background AA relaunch blocked — parking + prompting tap-to-resume")
        ConnectionState.set(Phase.WAITING_FOR_BIKE, getString(R.string.notif_tap_resume), "tap to resume")
        tearDownAaKeepService()
        postResumeFallbackNotification()
    }

    /** (Re)acquire every lock the streaming session needs to stay alive backgrounded / screen-off. */
    /**
     * A9 · the CPU and screen wake locks carry a 4 h ceiling and expire silently on a longer ride, and only
     * events (start, resume, reconnect) took them again. Called from the watchdog tick: renew a lock that
     * expired while it was still wanted. A lock released on purpose (parked, stopping) stays released.
     */
    private fun renewExpiredLocks() {
        if (!isRunning) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (LockRenewal.due(wakeLockWanted, wakeLock?.isHeld == true, now, lastLockRenewAt)) {
            lastLockRenewAt = now
            LogBus.log("[AA] CPU wake lock expired (4 h ceiling) — taking it again")
            reacquireLocks()
        }
        if (mapHoldsScreen && LockRenewal.due(true, screenWakeLock?.isHeld == true, now, lastScreenRenewAt)) {
            lastScreenRenewAt = now
            LogBus.log("[GPX] screen wake lock expired (4 h ceiling) — taking it again")
            applyGpxScreenWake(true)
        }
    }

    /** The own map is on the dash: from the first picture on, not while the bike is still looked for. */
    private val mapOnDash: Boolean
        get() = GpxSession.active && !mapParked && (sawStream || VideoPipeline.liveMap != null)

    /** On a phone that stops drawing the map, or cuts its GPS, with the screen off. */
    private val screenWanted: Boolean get() = AppSettings.mapNeedsScreen(this) || gpsScreen.holds
    private val mapHoldsScreen: Boolean get() = mapOnDash && screenWanted

    private val gpsScreen = GpsScreenWatch()

    /** The GPS stopped with the phone's screen off: see [GpsScreenWatch]. */
    private fun tickGpsScreen() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val now = android.os.SystemClock.elapsedRealtime()
        val fixAt = LocationHub.gpsFixAt
        val saver = GpsScreenWatch.saverCuts(pm.isPowerSaveMode, pm.locationPowerSaveMode)
        when (gpsScreen.tick(now, mapOnDash, pm.isInteractive, fixAt, saver)) {
            GpsScreenWatch.Step.LIGHT -> {
                val ago = if (fixAt == 0L) "none yet" else "the last ${(now - fixAt) / 1000} s ago"
                LogBus.log("[GPX] no GPS with the screen off ($ago, battery saver ${if (saver) "cuts it" else "not to blame"}) — turning the screen on")
                // A lock taken before does not turn on a screen that was switched off by hand.
                try { screenWakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
                screenWakeLock = null
                applyGpxScreenWake(true)
            }
            GpsScreenWatch.Step.CONFIRMED -> LogBus.log("[GPX] the GPS is back with the screen on: it stays on")
            GpsScreenWatch.Step.LET_GO -> {
                LogBus.log("[GPX] the screen is no longer held for the GPS (last position ${if (fixAt == 0L) "never" else "${(now - fixAt) / 1000} s ago"})")
                if (!AppSettings.mapNeedsScreen(this)) releaseScreenWake()
            }
            GpsScreenWatch.Step.NONE -> Unit
        }
    }

    /** A1 · cover the (still lit) phone screen with a minimum-brightness black overlay while pocketed in map mode. */
    private fun tickPocketDim() {
        val canDraw = android.provider.Settings.canDrawOverlays(this)
        val enabled = AppSettings.pocketDim(this)
        val gpx = mapHoldsScreen
        val bg = AppVisibility.backgroundForMs()
        if (PocketCover.covering) {
            if (PocketDim.shouldUncover(enabled, gpx, canDraw, AppVisibility.inForeground, true)) {
                val why = when {
                    !enabled -> "disabled"
                    !gpx -> "no-map"
                    !canDraw -> "no-permission"
                    else -> "app-foreground"
                }
                PocketCover.hide(why)
            }
        } else if (PocketDim.shouldCover(enabled, gpx, canDraw, bg, PocketCover.sinceDismissMs(), false)) {
            PocketCover.show(this)
        }
    }

    private fun reacquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenCfMoto:AndroidAuto")
                    .apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld != true) wakeLock?.acquire(4 * 60 * 60 * 1000L)
            wakeLockWanted = true
        } catch (e: Exception) { LogBus.log("[AA] wake lock failed: $e") }
        acquireWifiLocks()
    }

    /** Hold a bright/dim screen wake while the GPX Presentation / VirtualDisplay is streaming. */
    fun applyGpxScreenWake(on: Boolean) {
        try {
            if (on) {
                reacquireLocks() // CPU + Wi‑Fi locks — screen-off must not stall the map pipeline
                if (screenWakeLock?.isHeld == true) return
                if (!screenWanted) {
                    if (!saidScreenMaySleep) { saidScreenMaySleep = true; LogBus.log("[GPX] the screen may lock: the map draws with it off (held on only if the picture stops)") }
                    return
                }
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                @Suppress("DEPRECATION")
                // SCREEN_BRIGHT keeps the VirtualDisplay painting when the rider pockets the phone;
                // SCREEN_DIM alone is ignored on several OEMs once the Activity is backgrounded.
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "OpenCfMoto:GpxPresentation",
                )
                wl.setReferenceCounted(false)
                wl.acquire(4 * 60 * 60 * 1000L)
                screenWakeLock = wl
                LogBus.log("[GPX] screen wake lock held (Presentation stay-alive)")
            } else {
                if (GpxSession.active) {
                    LogBus.log("[GPX] ignoring screen-wake release — map session still active")
                    return
                }
                releaseScreenWake()
            }
        } catch (e: Exception) {
            LogBus.log("[GPX] screen wake failed: $e")
        }
    }

    private fun releaseScreenWake() {
        PocketCover.hide("map mode ended")
        try {
            screenWakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        screenWakeLock = null
    }

    /**
     * Hold Wi-Fi locks so the bike link doesn't drop into power-save mid-ride. A streaming session is
     * real-time video over the bike AP with the phone screen off — exactly when Android would otherwise
     * park the radio between beacons and add latency/jitter. HIGH_PERF keeps Wi-Fi awake regardless of
     * screen state (the screen-off case); LOW_LATENCY additionally cuts latency while foreground +
     * screen-on. Both are safe no-ops when Wi-Fi isn't the active transport. Released on park/stop so a
     * parked bike lets the radio idle again.
     */
    private fun acquireWifiLocks() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLockLowLatency == null) {
                wifiLockLowLatency = wm.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "OpenCfMoto:LowLatency",
                ).apply { setReferenceCounted(false) }
            }
            if (wifiLockHighPerf == null) {
                @Suppress("DEPRECATION") // deprecated but still the reliable screen-off, no-power-save mode
                val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLockHighPerf = wm.createWifiLock(mode, "OpenCfMoto:HighPerf")
                    .apply { setReferenceCounted(false) }
            }
            var acquired = false
            if (wifiLockLowLatency?.isHeld != true) { wifiLockLowLatency?.acquire(); acquired = true }
            if (wifiLockHighPerf?.isHeld != true) { wifiLockHighPerf?.acquire(); acquired = true }
            if (acquired) LogBus.log("[AA] Wi-Fi locks held (high-perf + low-latency) — keeping the bike link hot")
        } catch (e: Exception) { LogBus.log("[AA] Wi-Fi lock failed: $e") }
    }

    private fun releaseWifiLocks() {
        try { if (wifiLockLowLatency?.isHeld == true) wifiLockLowLatency?.release() } catch (_: Exception) {}
        try { if (wifiLockHighPerf?.isHeld == true) wifiLockHighPerf?.release() } catch (_: Exception) {}
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.settings_sec_connection), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    /** Content intent → open MainActivity; [resume] adds the flag that makes it re-project on open. */
    private fun buildNotification(title: String, text: String, resume: Boolean): Notification {
        val open = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (resume) putExtra(EXTRA_RESUME, true)
        }
        val pi = PendingIntent.getActivity(this, if (resume) 1 else 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopIntent = Intent(this, AndroidAutoService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 2, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop), getString(R.string.main_stop), stopPi,
                ).build(),
            )
            .build()
    }

    /** The own map, with no Android Auto behind it: another notice, and no microphone. */
    private val forMap: Boolean get() = GpxSession.active && receiver == null

    /** Title and text of the notice for what this service is doing. */
    private fun notice(): Pair<String, String> {
        val title = getString(if (forMap) R.string.notif_map_title else R.string.notif_aa_title)
        val text = when (ServiceNotice.of(forMap, mapParked, VideoPipeline.liveMap != null, wantsGps() && !hasLocationType)) {
            ServiceNotice.MAP_PAUSED -> return getString(R.string.conn_waiting_for_bike) to getString(R.string.notif_map_paused)
            ServiceNotice.TAP_FOR_TRIP -> R.string.notif_tap_for_trip
            ServiceNotice.MAP -> R.string.notif_map_text
            ServiceNotice.MAP_CONNECTING -> R.string.conn_joining_wifi
            ServiceNotice.ANDROID_AUTO -> R.string.notif_aa_receiving
        }
        return title to getString(text)
    }

    private fun renewNotice() = notice().let { (title, text) -> updateNotification(title, text) }

    private fun wantsGps() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The map's picture is on the dash (or about to be). Main thread. */
    private fun mapShown() {
        ensureMediaButtons()
        applyGpxScreenWake(true)
        renewNotice()
    }

    private fun updateNotification(title: String, text: String, resume: Boolean = false) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(title, text, resume))
        } catch (_: Exception) {}
    }

    /** Guaranteed BAL-safe resume path: prompt the rider to tap; [MainActivity] then re-projects. */
    private fun postResumeFallbackNotification() {
        LogBus.log("[AA] auto-resume couldn't relaunch Android Auto in the background — prompting to tap")
        val hint = if (!SetupHelper.canAutoResume(this))
            getString(R.string.notif_tap_resume_overlay)
        else
            getString(R.string.notif_tap_resume)
        updateNotification(getString(R.string.notif_bike_reconnected), hint, resume = true)
    }

    /**
     * Promote to a typed FGS. Prefer the richest type the process is allowed to claim; never call
     * bare [startForeground] on API 29+ (that inherits all manifest types, including microphone,
     * and crashes sticky restarts when mic isn't eligible).
     *
     * @param allowMicrophone include mic type when RECORD_AUDIO is granted (skip on sticky/bg restart). Only Android
     *   Auto's assistant listens: with the own map it is never asked for.
     * @return false if every typed attempt failed — caller should [stopSelf] + START_NOT_STICKY
     */
    @Volatile private var hasLocationType = false
    @Volatile private var hasMicType = false

    fun updateForegroundType(allowMicrophone: Boolean = true): Boolean {
        // Until Android answers, as if it had said yes to the location ([notice]).
        val hasLocation = wantsGps()
        if (hasLocation) hasLocationType = true
        val notification = notice().let { (title, text) -> buildNotification(title, text, resume = false) }
        val hasMicrophone = allowMicrophone && !forMap &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification)
            return true
        }

        // Ladder: richest → safest. Each step is try/caught so a mic/location denial can't kill the process.
        val candidates = ArrayList<Int>(3)
        var rich = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (hasLocation) rich = rich or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (hasMicrophone && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            rich = rich or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        candidates.add(rich)
        if (hasMicrophone && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var noMic = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (hasLocation) noMic = noMic or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (noMic != rich) candidates.add(noMic)
        }
        if (hasLocation) {
            candidates.add(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
        // Always end with connectedDevice-only.
        if (candidates.last() != ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) {
            candidates.add(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }

        var lastError: Exception? = null
        for (fgType in candidates.distinct()) {
            try {
                startForeground(NOTIF_ID, notification, fgType)
                LogBus.log("[AA] foreground service type updated (fgType=$fgType, mic=$hasMicrophone)")
                hasLocationType = fgType and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0
                hasMicType = fgType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0
                if (hasLocation && !hasLocationType) {
                    // Started from the background (Bluetooth auto-start, phone in the pocket): Android
                    // refuses the location type, GPS gets throttled and the trip is lost. Ask for one tap:
                    // opening the app lets [regainForegroundTypes] claim location again.
                    LogBus.log("[trip] no location FGS type (app in background) — asking the rider to tap the notification")
                    renewNotice()
                }
                return true
            } catch (e: Exception) {
                lastError = e
                LogBus.log("[AA] startForeground($fgType) failed: $e")
            }
        }
        LogBus.log("[AA] startForeground exhausted typed ladder — last: $lastError")
        return false
    }

    /** @return false if FGS promote failed (service should stop, not stick). */
    private fun tryStartAsForeground(allowMicrophone: Boolean): Boolean {
        ensureChannel()
        if (!updateForegroundType(allowMicrophone)) {
            LogBus.log("[AA] cannot start foreground service — stopping (won't sticky-loop)")
            try { stopSelf(lastStartId) } catch (_: Exception) {}
            return false
        }
        reacquireLocks()
        LogBus.log("[AA] foreground service up (wake + Wi-Fi locks held)")
        // Ask for the weather now: the welcome card is drawn as soon as the dash attaches, before
        // RideExtras.onSession runs (12 Nov log: card at 19:13:11, weather cached at 19:13:21).
        try { DashCards.refreshWeather(applicationContext) } catch (_: Exception) {}
        return true
    }

    /** Re-promote with mic when the rider/session is clearly foreground-eligible (AA live). */
    fun upgradeForegroundForMicrophone() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        updateForegroundType(allowMicrophone = true)
    }

    /** @return false if the receiver could not start (error state already set, service stopping). */
    private fun startReceiver(): Boolean {
        if (receiver != null) { LogBus.log("[AA] receiver already started"); return true }
        try {
            // Resume/Connect after a park: process may still be pinned to a dead bike Network.
            BikeWifi.unbindIfNoBikeNetwork(applicationContext)
            // Compositor mode: the AA decoder renders into the compositor's input surface; the
            // compositor letterboxes it into the bike's canvas (encoder created later, sized to the
            // bike's REQ_CONFIG_CAPTURE dims — see EasyConnProber / VideoPipeline.configureBikeCanvas).
            val vp = VideoPipeline(applicationContext, 0, 0, LogBus::log, compositor = true)
            vp.start()
            val surface = vp.decoderInputSurface()
            if (surface == null) {
                LogBus.log("[AA] compositor input surface null — cannot start receiver")
                vp.stop()
                stopSelf(lastStartId)
                return false
            }
            pipeline = vp
            AaVideoBridge.pipeline = vp
            adaptive.reset()   // fresh session: start adaptation from the user's target
            val rx = AaReceiver(applicationContext, surface, LogBus::log)
            rx.onSessionEnded = { userExit -> onAaSessionEnded(userExit) }
            if (!rx.start()) {
                // Port 5288 could not be opened even after retries: don't leave a "started" dead receiver.
                LogBus.log("[AA] receiver could not listen on :${AaReceiver.PORT} — reporting error, stopping service so Connect can start clean")
                try { rx.stop() } catch (_: Exception) {}
                AaVideoBridge.pipeline = null
                try { vp.stop() } catch (_: Exception) {}
                pipeline = null
                ConnectionState.fail(Cause.AA_PORT_BUSY, getString(R.string.conn_detail_aa_port_busy))
                stopSelf(lastStartId)
                return false
            }
            receiver = rx
            // Capture the bike's handlebar buttons (Bluetooth AVRCP) → AA / Map navigation.
            ensureMediaButtons()
            return true
        } catch (e: Exception) {
            LogBus.log("[AA] receiver start failed: $e")
            stopSelf(lastStartId)
            return false
        }
    }

    /** Keep AVRCP capture alive for AA and for Map (same ButtonMap presets). */
    private fun ensureMediaButtons() {
        if (mediaButtons != null) return
        if (!canCaptureHandlebarButtons()) {
            LogBus.log("[BTN] skipped — Bluetooth off or no Nearby/BLUETOOTH_CONNECT (no focus/volume hijack)")
            return
        }
        mediaButtons = MediaButtonBridge(applicationContext, LogBus::log).also { it.start() }
        try { ExternalControl.start(applicationContext) } catch (e: Exception) { LogBus.log("[EXT] start failed: $e") }
    }

    /** Handlebar bridge needs BT on + CONNECT (API 31+); otherwise it fights phone media for nothing. */
    private fun canCaptureHandlebarButtons(): Boolean {
        if (!BluetoothHelper.hasConnectPermission(applicationContext)) return false
        return try {
            val mgr = getSystemService(BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
            mgr?.adapter?.isEnabled == true
        } catch (_: Exception) {
            false
        }
    }

    /** Stop AA decode/encode only — keep FGS, Wi‑Fi locks, and [MediaButtonBridge]. */
    private fun parkAaVideoOnly() {
        AaVideoBridge.onSteadyVideo = null
        // Avoid onSessionEnded(userExit) → fullTeardown while we swap sources.
        try { receiver?.onSessionEnded = null } catch (_: Exception) {}
        try { receiver?.stop() } catch (_: Exception) {}
        receiver = null
        AaVideoBridge.pipeline = null
        try { pipeline?.stop(abandonNavigation = false) } catch (_: Exception) {}
        pipeline = null
        ensureMediaButtons()
        reacquireLocks()
        applyGpxScreenWake(true)
        AppHttp.ensureCellularUplink()
    }

    /**
     * Soft AA→Map: stop Android Auto video, keep FGS + Wi‑Fi + PXC + handlebar bridge, attach a
     * GPX Presentation to the existing prober. Does not rejoin the bike AP.
     */
    private fun parkAaForMap(): Boolean {
        if (!GpxSession.active) {
            LogBus.log("[AA→MAP] no map session — abort soft-switch")
            return false
        }
        val prober = BikeLink.prober
        if (prober == null || !prober.isRunning) {
            LogBus.log("[AA→MAP] prober not live — caller should join Wi‑Fi")
            return false
        }
        LogBus.log("[AA→MAP] parking AA video; keeping bike link + handlebar bridge")
        softSwitchGraceUntil = System.currentTimeMillis() + 8_000L
        // Drop shared AA frames immediately so 114 doesn't poll a dead codec (stall → reconnect).
        try { prober.detachVideoSource() } catch (_: Exception) {}
        parkAaVideoOnly()
        // The microphone was for Android Auto. With the app out of sight it is let go the next time it is opened: asking
        // for the types again from there could cost the GPS.
        if (AppVisibility.inForeground) updateForegroundType(allowMicrophone = false) else renewNotice()
        // Attach now — delayed attach left a multi-second black/unresponsive gap and often lost
        // the media plane until a full Stop/Start.
        val ok = prober.attachOwnedGpxVideo()
        if (ok) {
            LogBus.log("[AA→MAP] Map video attached")
            ConnectionState.set(Phase.STREAMING)
        } else {
            LogBus.log("[AA→MAP] Map attach failed — try Stop then Map")
            ConnectionState.fail(Cause.MAP_SWITCH, getString(R.string.conn_detail_map_switch_failed))
        }
        return ok
    }

    /**
     * The Android Auto session ended. If the rider tapped Exit in AA ([userExit]), fully stop
     * projection — otherwise the bike keeps pulling the compositor's last frame and the dash freezes
     * on a stale image while the app still looks "connected". A transient drop is left alone so the
     * receiver can accept a reconnect. Runs on the main thread to avoid tearing down from the AAP
     * poll thread that just fired this callback.
     */
    private fun onAaSessionEnded(userExit: Boolean) {
        if (!userExit) {
            if (!AaDropPolicy.mayRelaunch(aaParked, ConnectionState.phase == Phase.STOPPED)) {
                // parkAa()/resumeFailedFallback() stop the receiver themselves: not a drop.
                LogBus.log("[AA] Android Auto session ended while parked — not relaunching")
                return
            }
            if (receiver?.serverHung == true) {
                // It took two calls and answered none: say it now, with the way out. Insisting every ten seconds made
                // it worse and, as a session was always "starting", the message never came up (15 Dec 2026).
                LogBus.log("[AA] Android Auto's head unit server is hung — not dialling again until it is restarted")
                AaVideoBridge.husWedged = true
                ConnectionState.fail(Cause.AA_FROZEN, getString(R.string.conn_detail_hus_wedged))
                return
            }
            LogBus.log("[AA] session dropped — receiver still listening for reconnect")
            // Android 16 blocks the self-mode Activity trigger below ("Permission Denial"), so also
            // re-arm the :5277 head-unit-server dial — the AA 17.4 path that recovers a dropped session.
            receiver?.redialHeadUnitServer()
            if (BikeLink.takeAaDropRetry()) {
                LogBus.log("[AA] re-triggering self-mode after handshake drop")
                try {
                    dev.zanderp.opencfmoto.aa.AaSelfMode.trigger(this, log = LogBus::log)
                } catch (e: Exception) {
                    LogBus.log("[AA] drop re-trigger failed: $e")
                }
                return
            }
            val n = BikeLink.takeAaLiveDropRetry()
            if (n > 0) {
                LogBus.log("[AA] Android Auto dropped while the dash is linked — bringing it back (try $n/3)")
                watchdogHandler.postDelayed({
                    if (!AaDropPolicy.mayRelaunch(aaParked, ConnectionState.phase == Phase.STOPPED)) return@postDelayed
                    try {
                        dev.zanderp.opencfmoto.aa.AaSelfMode.trigger(this, log = LogBus::log)
                    } catch (e: Exception) {
                        LogBus.log("[AA] live re-trigger failed: $e")
                    }
                }, 1500L * n)
            }
            return
        }
        LogBus.log("[AA] user exited Android Auto — stopping projection to the dash")
        watchdogHandler.post { fullTeardown() }
    }

    /**
     * Drop the whole projection: stop the bike link (dash stops pulling the compositor's last frame,
     * so no frozen image), leave the bike Wi-Fi, mark STOPPED, and stop the service (which tears down
     * the receiver, pipeline, and wake lock in [onDestroy]). Mirrors [MainActivity]'s Stop path so the
     * notification Stop action behaves the same. Used by explicit Stop / Connect-Stop / AA-exit /
     * notification ACTION_STOP — not by swiping the app away ([onTaskRemoved] keeps the HUD streaming).
     */
    private fun fullTeardown() {
        AaStartTimers.clear()
        AaVideoBridge.onSteadyVideo = null
        try { BikeLink.prober?.stop() } catch (_: Exception) {}
        GpxSession.abandonStaleNavigation("stopped")   // a parked map keeps its destination, and has no picture left to stop
        try { ProjectionHolder.projection?.stop() } catch (_: Exception) {}
        ProjectionHolder.projection = null
        try { ProjectionService.stop(applicationContext) } catch (_: Exception) {}
        try { DashClockBle.stop() } catch (_: Exception) {}
        try { BikeWifi.releaseSession(applicationContext, LogBus::log) } catch (_: Exception) {}
        ConnectionState.set(Phase.STOPPED, "")
        waiting = null
        // Bank the trip unless the map UI is still bound (phone preview); onDestroy syncs again.
        try { TripAutoLog.sync(this) } catch (_: Exception) {}
        try { SpeedVolume.sync(this) } catch (_: Exception) {}
        try { WearBridge.sync(this) } catch (_: Exception) {}
        stopSelf(lastStartId)   // onDestroy tears down the receiver, pipeline, and wake lock
    }

    /**
     * App task removed (swipe from recents / leave to launcher). Keep the FGS + wake locks +
     * video pipeline running so the bike HUD map keeps streaming until the rider taps Stop.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        LogBus.log("[AA] app task removed — keeping projection / FGS alive for bike HUD")
        reacquireLocks()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (aaParked) pwrParkedLog("parked-wait abandoned")
        pwrLog("ended")
        pwrStartAt = 0L; pwrParkedAt = 0L
        ObdLive.linkLost = false   // static: must not carry the grace state into the next service start
        try { ObdLive.stop() } catch (_: Exception) {}
        isRunning = false
        aaParked = false
        if (active === this) active = null
        watchdogHandler.removeCallbacksAndMessages(null)
        try { TripAutoLog.sync(this) } catch (_: Exception) {}
        try { SpeedVolume.sync(this) } catch (_: Exception) {}
        try { WearBridge.sync(this) } catch (_: Exception) {}
        try { mediaButtons?.stop() } catch (_: Exception) {}
        mediaButtons = null
        try { receiver?.stop() } catch (_: Exception) {}
        receiver = null
        AaVideoBridge.pipeline = null
        try { pipeline?.stop() } catch (_: Exception) {}
        pipeline = null
        wakeLockWanted = false
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        PocketCover.hide("service stopping")
        releaseScreenWake()
        releaseWifiLocks()
        wifiLockLowLatency = null
        wifiLockHighPerf = null
        LogBus.log("[AA] foreground service stopped")
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 2
        private const val CHANNEL_ID = "opencfmoto_androidauto"

        // Watchdog cadence / thresholds.
        private const val WATCHDOG_TICK_MS = 5_000L
        private const val STALL_MS = 8_000L            // no frames this long while STREAMING = stalled
        private const val ACTION_COOLDOWN_MS = 20_000L // min gap between forced reconnects
        private const val ERROR_COOLDOWN_MS = 20_000L  // min gap between re-arm attempts after ERROR
        private const val GRACE_MS = ParkPolicy.AFTER_STREAM_MS   // SoftAP blinks; 60s was parking mid-ride
        private const val RESUME_STEADY_TIMEOUT_MS = 12_000L // wait for AA video before falling back

        internal fun bikeTransportConnected(apConnected: Boolean, p2pConnected: Boolean, liveLink: Boolean = false): Boolean =
            apConnected || p2pConnected || liveLink

        /** Frames sent to the dash this recently count as a live bike link (see the supervisor). */
        internal const val LIVE_LINK_MS = 15_000L

        /** Intent extra: MainActivity should re-project on open (BAL-safe resume after a park). */
        const val EXTRA_RESUME = "dev.zanderp.opencfmoto.RESUME_PROJECTION"

        @Volatile var isRunning = false
            private set

        // Running instance, so the Wi-Fi layer can ask a parked service to resume without an Intent.
        @Volatile private var active: AndroidAutoService? = null

        /** True while AA is parked (torn down, waiting for the bike's Wi-Fi to return). */
        val isParked: Boolean get() = active?.aaParked == true

        /**
         * Running, not parked, yet no connect flow behind it (phase IDLE / STOPPED): a left-over service.
         * Auto-connect and the Bluetooth trigger must not treat it as "already connected".
         */
        val isOrphan: Boolean get() = isRunning && !isParked &&
            (ConnectionState.phase == Phase.IDLE || ConnectionState.phase == Phase.STOPPED)

        /** Ask a parked service to rebuild AA and reconnect (called by [BikeWifi] on AP re-acquire). */
        /**
         * The dash asked for a picture and the map had none. With the phone's screen off, this phone is one that
         * stops drawing the map when it locks: from now on the screen is held on (under the pocket cover), as before.
         */
        fun mapPictureMissing() {
            val svc = active ?: return
            svc.watchdogHandler.post {
                if (!GpxSession.active || svc.mapParked || AppSettings.mapNeedsScreen(svc)) return@post
                val pm = svc.getSystemService(Context.POWER_SERVICE) as PowerManager
                if (pm.isInteractive) return@post   // the screen was on: not the cause
                AppSettings.setMapNeedsScreen(svc, true)
                LogBus.log("[GPX] the picture stopped with the screen off — holding the screen on from now on (this phone needs it)")
                svc.applyGpxScreenWake(true)
            }
        }

        /** The bike's Wi-Fi is back while the map was parked: take the screen again before the link restarts. */
        fun mapBikeBack() {
            val svc = active ?: return
            svc.watchdogHandler.post { svc.wifiDownSince = 0L; svc.unparkMap("bike Wi-Fi back") }
        }

        fun requestResume() {
            val svc = active ?: return
            svc.watchdogHandler.post { svc.doResume() }
        }

        /**
         * The foreground ([MainActivity]) is taking over the resume (it will rebuild AA itself), so drop
         * the parked flag and reacquire the locks — otherwise the supervisor/Wi-Fi hooks would fight
         * the foreground path.
         */
        fun notifyForegroundResuming() {
            active?.let { it.aaParked = false; it.wifiDownSince = 0L; it.reacquireLocks(); try { ObdLive.start(it) } catch (_: Exception) {} }
        }

        fun updateForegroundType() {
            active?.updateForegroundType(allowMicrophone = true)
        }

        /**
         * The app is on screen: if the service was promoted from the background without location
         * (or mic) type, claim them now so the trip records with full GPS. No-op when already held.
         */
        @Volatile private var lastRegainAt: Long? = null

        fun regainForegroundTypes(ctx: Context) {
            val svc = active ?: return
            // Opening the app calls this several times within ~0.1 s; each re-ran startForeground.
            val now = android.os.SystemClock.elapsedRealtime()
            if (!ReclaimDebounce.shouldRun(lastRegainAt, now)) return
            lastRegainAt = now
            val wantLoc = svc.wantsGps()
            val wantMic = !svc.forMap && ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if ((wantLoc && !svc.hasLocationType) || wantMic != svc.hasMicType) {
                LogBus.log("[AA] app opened — re-claiming foreground types (location=${svc.hasLocationType}, mic=${svc.hasMicType})")
                svc.updateForegroundType(allowMicrophone = true)
            }
        }

        fun upgradeForegroundForMicrophone() {
            active?.upgradeForegroundForMicrophone()
        }

        /**
         * Screen + CPU wake for GPX Presentation. Starts the FGS if needed so backgrounding /
         * screen-off cannot stall the VirtualDisplay (previously a no-op when AA wasn't up yet).
         */
        fun setGpxScreenWake(ctx: Context, on: Boolean) {
            val svc = active
            if (svc != null) {
                if (on) svc.watchdogHandler.post { if (isRunning && GpxSession.active) svc.mapShown() } else svc.applyGpxScreenWake(false)
                return
            }
            if (!on) return
            // Bring the FGS up (wake path) so backgrounding can't kill the VirtualDisplay.
            try {
                ask(ctx, Intent(ctx, AndroidAutoService::class.java).setAction(ACTION_GPX_WAKE))
                LogBus.log("[GPX] starting FGS for Presentation stay-alive")
            } catch (e: Exception) {
                LogBus.log("[GPX] could not start FGS for wake: $e")
            }
        }

        /**
         * Soft-switch a live AA (or FGS) session to Map / GPX on the same bike link.
         * Call from the main thread. Returns false when the caller should fall back to a fresh Wi‑Fi join.
         */
        fun switchToMapProjection(ctx: Context): Boolean {
            val svc = active
            if (svc != null) return svc.parkAaForMap()
            // No AA service — drop any orphaned shared pipeline so 112/attach won't reuse AA.
            AaVideoBridge.onSteadyVideo = null
            AaVideoBridge.pipeline = null
            val prober = BikeLink.prober
            if (prober != null && prober.isRunning && GpxSession.active) {
                LogBus.log("[AA→MAP] no AA service — attaching GPX on live prober")
                return prober.attachOwnedGpxVideo()
            }
            return false
        }

        const val ACTION_STOP = "dev.zanderp.opencfmoto.ACTION_STOP_AA"
        const val ACTION_GPX_WAKE = "dev.zanderp.opencfmoto.ACTION_GPX_WAKE"
        private const val EXTRA_BEFORE_PICTURE = "before_picture"

        private val gate = StartGate()

        /** What waits for the service to be up ([startForMap]). */
        private class Waiting(val go: () -> Unit)
        @Volatile private var waiting: Waiting? = null
        private const val UP_MAX_MS = 3_000L

        /**
         * The own map: the service first, and [then] the bike's Wi-Fi. Android only takes that request from an app on screen
         * or with a service in the foreground. The map's service came up with its picture, so a start by the dash's Bluetooth
         * with the phone locked was refused until the rider unlocked it (27 Dec 2026). A Stop meanwhile forgets [then].
         * Main thread.
         */
        fun startForMap(ctx: Context, then: () -> Unit) {
            val mine = Waiting(then)
            waiting = mine
            try {
                ask(ctx, Intent(ctx, AndroidAutoService::class.java).setAction(ACTION_GPX_WAKE).putExtra(EXTRA_BEFORE_PICTURE, true))
            } catch (e: Exception) {
                LogBus.log("[GPX] the service could not start yet: $e")
                serviceUp()
                return
            }
            Handler(Looper.getMainLooper()).postDelayed({
                if (waiting === mine) {
                    LogBus.log("[GPX] the service is not up after ${UP_MAX_MS / 1000} s — going on without it")
                    serviceUp()
                }
            }, UP_MAX_MS)
        }

        private fun serviceUp() {
            val w = waiting ?: return
            waiting = null
            w.go()
        }

        fun start(ctx: Context) = ask(ctx, Intent(ctx, AndroidAutoService::class.java))

        private fun ask(ctx: Context, i: Intent) {
            gate.starting(android.os.SystemClock.elapsedRealtime())
            try {
                ctx.startForegroundService(i.putExtra(StartGate.EXTRA_COUNTED, true))
            } catch (e: Exception) {
                gate.startFailed()
                throw e
            }
        }

        /** Stops it, or lets it stop by itself if a start is still on its way (see [StartGate]). */
        fun stop(ctx: Context) {
            waiting = null
            if (!gate.mayStop(android.os.SystemClock.elapsedRealtime())) {
                LogBus.log("[AA] stop asked while the service is starting — it will leave as soon as it is up")
                return
            }
            val app = ctx.applicationContext
            app.stopService(Intent(app, AndroidAutoService::class.java))
        }
    }
}
