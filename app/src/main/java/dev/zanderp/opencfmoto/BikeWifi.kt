// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Joins the bike's hotspot using WifiNetworkSpecifier (no system Wi-Fi config required).
 *
 * The system shows a dialog asking the user to accept the network. After acceptance, the
 * resulting Network object is process-bound so our TCP sockets and mDNS lookups go through
 * the bike's interface (which has no internet — that's fine). Once the SSID has been approved,
 * Android re-satisfies the request without prompting again, so re-joins are silent.
 *
 * ## Auto-rejoin on loss (bike power-cycle)
 * A [WifiNetworkSpecifier] request is *terminal* on loss: when the bike is switched off its hotspot
 * disappears and the framework won't re-satisfy the old request on its own. So if the network drops
 * while a session is still active, we re-issue the request (with backoff) until the bike's AP comes
 * back. The FIRST acquisition drives the normal start-up; every subsequent one is a re-acquire that
 * restarts the bike link on the fresh network via [BikeLink.onWifiReacquired] (fresh IP + rebound
 * server sockets + fresh probe). Without this, stopping and restarting the bike left the app probing
 * a dead interface and needed several manual Stop→Connect cycles to recover.
 */
object BikeWifi {
    private var cm: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var request: NetworkRequest? = null
    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null

    var currentNetwork: Network? = null
        private set

    @Volatile private var active = false
    /** Stopped by the rider, who wants the Wi-Fi kept: still joined, but nobody is waiting for it any more ([park]). */
    @Volatile private var parked = false
    @Volatile private var firstDelivered = false
    private var rejoinAttempts = 0
    private var requestedAt = 0L
    private var refusedInARow = 0
    /** When the bike's Wi-Fi was last lost (or the join started); 0 while we're on it. */
    @Volatile private var downSince = 0L

    /**
     * Called (main thread) when the bike hasn't been seen for [GIVE_UP_AFTER_MS]: the rider switched
     * it off and walked away. Set by the app to stop everything; without it we just stop rejoining.
     * Before (≤ v2 test builds) we retried forever: 494 joins in one night with the bike off.
     */
    @Volatile var onGiveUp: ((Context) -> Unit)? = null
    const val GIVE_UP_AFTER_MS = 10 * 60_000L
    /** The same, when the OBD reader has seen the engine stop (ride of 14 Dec 2026: 20 min and 24 tries for a parked bike). */
    const val GIVE_UP_ENGINE_OFF_MS = 4 * 60_000L
    private var ssid: String = ""
    private var onAvailableCb: ((Network) -> Unit)? = null
    private var onLostCb: (() -> Unit)? = null
    private var logCb: ((String) -> Unit)? = null

    // Watch for the bike's AP until the rider taps Stop (leave()): a stopped bike may be off for a
    // while, and re-issuing the (approved, silent) request is cheap. Backoff grows then caps so we
    // don't hammer the framework while parked.
    //
    // The FIRST re-request after a drop is near-instant: at home the phone races to re-join a saved
    // network the moment the bike's AP blips, and if we don't re-grab the bike AP fast the dash's
    // EasyConn times out ("device is not on the network") and needs a manual restart. Grabbing it back
    // immediately keeps us on the bike's network long enough for the dash to reconnect on its own.
    // Pause values (300 ms / 2.5 s steps / 15 s cap, then ~63 s after 3 min down) live in RejoinSchedule.
    /** After a failed *first* join (picker canceled / timed out), wait before re-prompting. */
    /**
     * Must be passed to [ConnectivityManager.requestNetwork]. Without a timeout the request can
     * wait forever after the bike AP dies — none of onAvailable/onLost/onUnavailable fire — so
     * ignition-cycle reconnect stalls until the rider toggles something. open-cflink hit 7+ min
     * hangs without this.
     *
     * First acquisition needs a long window: Android shows a "choose a device" dialog and if we
     * time out while it's open the system says "The app canceled the request to choose a device."
     * Silent re-joins (already approved) can stay short.
     */
    private const val FIRST_JOIN_TIMEOUT_MS = 90_000
    private const val REJOIN_TIMEOUT_MS = 12_000

    /** True from [join] until [leave]: the rider still wants this link. */
    val isActive: Boolean get() = active

    @Volatile private var onFirstJoinFailedCb: (() -> Unit)? = null

    fun join(
        context: Context,
        ssid: String,
        psk: String,
        onAvailable: (Network) -> Unit,
        onLost: () -> Unit,
        log: (String) -> Unit,
        /** Also probe for the SSID by name (Wi‑Fi Direct dashes whose network rarely shows in scans). */
        hidden: Boolean = false,
        /** Exact access point to ask for (from the scan cache). Some phones never match a plain SSID request. */
        bssid: String? = null,
        /**
         * Called instead of the retry loop when the FIRST join fails (picker declined, or the phone could
         * not authenticate). The caller then tries another transport. Null = old behaviour (retry).
         */
        onFirstJoinFailed: (() -> Unit)? = null,
    ) {
        this.onFirstJoinFailedCb = onFirstJoinFailed
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        // Tear down any previous session's callback first.
        handler.removeCallbacksAndMessages(null)
        nextCall = null
        callback?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        callback = null

        this.appContext = context.applicationContext
        this.cm = cm
        this.ssid = ssid
        this.onAvailableCb = onAvailable
        this.onLostCb = onLost
        this.logCb = log
        this.active = true
        this.parked = false
        this.firstDelivered = false
        this.rejoinAttempts = 0
        this.refusedInARow = 0
        this.downSince = android.os.SystemClock.elapsedRealtime()

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .apply {
                // No password = an open network (a Wi‑Fi Direct dash's group seen open in the scan).
                if (psk.isNotEmpty()) setWpa2Passphrase(psk)
                if (hidden) setIsHiddenSsid(true)
                if (!bssid.isNullOrBlank()) {
                    try { setBssid(android.net.MacAddress.fromString(bssid)) } catch (_: Exception) {}
                }
            }
            .build()
        request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val taken = takeHeld(cm)
        if (taken != null) {
            currentNetwork = taken.network
            AppHttp.ensureCellularUplink()
            downSince = 0L
            linkLogged = false
            logLinkOnce(taken.network)
            firstDelivered = true
            log("Wi-Fi joined: $ssid (network=${taken.network}, already on it since the background watch, bind deferred until AA video)")
            onAvailable(taken.network)
            return
        }

        log("requesting Wi-Fi join: $ssid …${if (hidden) " (also probing for it by name)" else ""}${if (!bssid.isNullOrBlank()) " (exact access point $bssid)" else ""}")
        // First join of a session: Android may show "<app> wants to connect to <bike>". Say so in
        // our own words first — the most common failure was riders not tapping Connect there.
        val app = context.applicationContext
        handler.post {
            try {
                android.widget.Toast.makeText(app, app.getString(R.string.wifi_picker_hint, ssid), android.widget.Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
            }
        }
        registerCallback()
        repeatFirstRequestLater(app)
    }

    /** See [RejoinSchedule.FIRST_JOIN_REPEAT_MS]. */
    private fun repeatFirstRequestLater(app: Context) {
        val knownBike = BikeMemory.winningTransport(app, ssid) == "AP"
        val wasInFront = ourScreenInFront()
        val asked = requestedAt
        handler.postDelayed({
            if (!active || firstDelivered || requestedAt != asked) return@postDelayed
            if (!RejoinSchedule.repeatFirstJoin(knownBike, wasInFront, ourScreenInFront())) return@postDelayed
            logCb?.invoke("[WIFI] $ssid not in after ${RejoinSchedule.FIRST_JOIN_REPEAT_MS / 1000} s — asking again")
            registerCallback()
        }, RejoinSchedule.FIRST_JOIN_REPEAT_MS)
    }

    private fun ourScreenInFront(): Boolean = try {
        val state = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(state)
        state.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    } catch (_: Exception) {
        false
    }

    /**
     * Mode switches (AA↔Map↔Mirror) must keep bike Wi‑Fi and only rebuild PXC.
     * If we're already process-bound to [ssid], fire [onAvailable] immediately — do not
     * unregister/re-request (that added multi-second stalls and "already running" races).
     */
    fun reuseOrJoin(
        context: Context,
        ssid: String,
        psk: String,
        onAvailable: (Network) -> Unit,
        onLost: () -> Unit,
        log: (String) -> Unit,
        hidden: Boolean = false,
        bssid: String? = null,
        onFirstJoinFailed: (() -> Unit)? = null,
    ) {
        val net = currentNetwork
        if ((active || parked) && net != null && this.ssid.equals(ssid, ignoreCase = true)) {
            active = true
            parked = false
            this.onAvailableCb = onAvailable
            this.onLostCb = onLost
            this.logCb = log
            log("Wi-Fi already joined: $ssid — skipping re-join (mode switch)")
            onAvailable(net)
            return
        }
        join(context, ssid, psk, onAvailable, onLost, log, hidden, bssid, onFirstJoinFailed)
    }

    // ---- A link the background watch has already joined
    // Asking again for a network the app is already on makes Android drop it and join it anew: "Wi-Fi lost" 0.1 s
    // after "Wi-Fi joined", two to five seconds gone on every start by Bluetooth (14 and 15 Dec 2026, also when the
    // watch kept its own request). So Connect keeps the watch's link, with the request that holds it, and asks for
    // nothing.
    private class Held(val ssid: String, val network: Network, val callback: ConnectivityManager.NetworkCallback)
    @Volatile private var held: Held? = null

    /** The watch is on the bike's network: [callback] is its own request, to be taken over by the next [join]. */
    @Synchronized
    fun offer(ssid: String, network: Network, callback: ConnectivityManager.NetworkCallback) {
        held = Held(ssid, network, callback)
    }

    /** The watch lets go of its request: true = it was not taken over, so the watch has to unregister it. */
    @Synchronized
    fun withdraw(cb: ConnectivityManager.NetworkCallback): Boolean {
        if (held?.callback === cb) held = null
        return callback !== cb
    }

    /** The watch's request lost its network: ours to handle if it was taken over. */
    fun onHeldLost(cb: ConnectivityManager.NetworkCallback, network: Network) {
        val mine = synchronized(this) {
            if (held?.callback === cb) held = null
            callback === cb
        }
        if (mine) lost(network)
    }

    @Synchronized
    private fun takeHeld(cm: ConnectivityManager): Held? {
        val h = held ?: return null
        held = null
        if (!h.ssid.equals(ssid, ignoreCase = true) || cm.getNetworkCapabilities(h.network) == null) {
            try { cm.unregisterNetworkCallback(h.callback) } catch (_: Exception) {}
            return null
        }
        callback = h.callback
        return h
    }

    private fun lost(network: Network) {
        logCb?.invoke("Wi-Fi lost: $network")
        if (downSince == 0L) downSince = android.os.SystemClock.elapsedRealtime()
        currentNetwork = null
        linkLogged = false
        // Drop the process bind immediately. Leaving it pinned to a dead Network causes
        // ENONET on loopback binds (AA :5288) and probes until the rider taps Stop.
        unbindProcess()
        if (parked) {
            // Stopped with "keep the bike's Wi-Fi": the bike has gone, and so has the reason to keep anything.
            appContext?.let { leave(it) { m -> logCb?.invoke("$m (it was only kept for the dash clock)") } }
            return
        }
        onLostCb?.invoke()
        if (active) scheduleRejoin()
    }

    private fun registerCallback() {
        val cm = cm ?: return
        val req = request ?: return
        callback?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                currentNetwork = network
                // Do not bindProcessToNetwork here. Binding the process to the bike AP removes
                // the 127.0.0.1 route (AaReceiver.connectLoopback). That dropped AA ~500ms after
                // a successful handshake on DIRECT-go-CFMOTO / 800NK before video went steady.
                // [BikeLink] / [EasyConnProber] call [rebindProcessToBike] when PXC actually starts.
                AppHttp.ensureCellularUplink()
                rejoinAttempts = 0
                refusedInARow = 0
                downSince = 0L
                logLinkOnce(network)
                if (!firstDelivered) {
                    firstDelivered = true
                    logCb?.invoke("Wi-Fi joined: $ssid (network=$network, bind deferred until AA video)")
                    onAvailableCb?.invoke(network)
                } else {
                    logCb?.invoke("Wi-Fi re-acquired: $ssid — restarting bike link on fresh network")
                    BikeLink.onWifiReacquired(network)
                }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                // Band/RSSI logged once per join from onAvailable path via logLinkOnce.
            }

            override fun onLost(network: Network) = lost(network)

            override fun onUnavailable() {
                val timeoutSec = (if (firstDelivered) REJOIN_TIMEOUT_MS else FIRST_JOIN_TIMEOUT_MS) / 1000
                val tookMs = android.os.SystemClock.elapsedRealtime() - requestedAt
                val refused = requestedAt > 0L && tookMs < RejoinSchedule.REFUSED_UNDER_MS
                refusedInARow = if (refused) refusedInARow + 1 else 0
                logCb?.invoke(
                    if (refused) "Wi-Fi join refused by the phone at once (${tookMs} ms, $refusedInARow in a row) — will retry"
                    else "Wi-Fi join unavailable after ${timeoutSec}s " +
                        "(bike off, out of range, declined, or system picker timed out) — will retry",
                )
                // First join often means the system Wi‑Fi / Nearby picker was ignored — surface it. Not when the other
                // transport takes over: that one says what it is doing.
                if (!firstDelivered) {
                    logCb?.invoke(
                        "→ TAP the phone's Wi‑Fi / device picker NOW (SSID of the bike), " +
                            "or join that network in Settings → Wi‑Fi",
                    )
                    if (onFirstJoinFailedCb == null) try { stillLooking() } catch (_: Exception) {}
                }
                // Join timed out with no live Network — make sure we aren't still pinned to a
                // previous dead bike AP (resume / auto-connect path).
                if (currentNetwork == null) unbindProcess()
                // T350X (Inky, 22 Oct 2026): the picker showed the dash, Samsung answered "No se ha podido
                // conectar", and every re-request after that failed instantly. Hand over to the caller's
                // other transport (Wi‑Fi Direct) instead of looping on a request the phone already refused.
                val fallback = onFirstJoinFailedCb
                if (!firstDelivered && fallback != null) {
                    onFirstJoinFailedCb = null
                    logCb?.invoke("→ first Wi‑Fi join refused — handing over to the other transport")
                    handler.post { fallback() }
                    return
                }
                if (active) scheduleRejoin()
            }
        }
        callback = cb
        // Timeout is mandatory — see FIRST_JOIN_TIMEOUT_MS / REJOIN_TIMEOUT_MS.
        val timeoutMs = if (firstDelivered) REJOIN_TIMEOUT_MS else FIRST_JOIN_TIMEOUT_MS
        if (!firstDelivered) {
            logCb?.invoke(
                "→ approve the phone's Wi‑Fi / device picker if it appears " +
                    "(do not leave it open past ${FIRST_JOIN_TIMEOUT_MS / 1000}s)",
            )
        }
        requestedAt = android.os.SystemClock.elapsedRealtime()
        try {
            cm.requestNetwork(req, cb, timeoutMs)
        } catch (e: RuntimeException) {
            // DeadSystemException (the phone's system restarting, crash 2cd79b23 on 2.6.1), too many requests,
            // or a permission taken away: the app used to close here. The next Connect asks again.
            logCb?.invoke("[WIFI] the phone did not take the Wi-Fi request: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The bike hasn't been joined yet and its Wi‑Fi is asked for again in a few seconds, without the rider: what to do
     * meanwhile, and not an error. Until 3.1 it was one for four seconds ("switch it on and tap Connect") and then "link
     * dropped", with nothing ever linked.
     */
    private fun stillLooking() {
        val ctx = appContext ?: return
        // Tell the two cases apart: picker ignored vs. the bike's Wi‑Fi not around.
        val away = isSsidInRange(ctx, ssid) == false
        if (away) logCb?.invoke("[WIFI] bike Wi‑Fi $ssid not in a fresh scan — bike off / dash not on the phone screen?")
        if (rejoinAttempts == 0) DashReport.onNotJoined(away)
        // Android Auto's own error comes first, and a parked session already says it waits for the bike.
        if (ConnectionState.phase == Phase.ERROR || ConnectionState.phase == Phase.WAITING_FOR_BIKE) return
        val text = if (away) DashScreenHint.text(ctx, R.string.conn_detail_looking) else ctx.getString(R.string.wifi_picker_hint, ssid)
        if (ConnectionState.phase == Phase.JOINING_WIFI && ConnectionState.detail == text) return
        ConnectionState.set(
            Phase.JOINING_WIFI, text,
            if (away) "the bike's Wi-Fi is not around, still looking" else "the bike's Wi-Fi was not joined, asking again", passing = true,
        )
    }

    @Volatile private var linkLogged = false

    private fun logLinkOnce(network: Network) {
        if (linkLogged) return
        val cm = this.cm ?: return
        try {
            val caps = cm.getNetworkCapabilities(network) ?: return
            val info = caps.transportInfo as? android.net.wifi.WifiInfo ?: return
            linkLogged = true
            val mhz = info.frequency
            val band = if (mhz in 2400..2500) "2.4GHz — SHARED WITH BLUETOOTH" else "${mhz / 1000}GHz"
            logCb?.invoke(
                "[wifi] link: ${mhz}MHz ($band), rssi=${info.rssi}dBm, " +
                    "tx=${info.txLinkSpeedMbps}Mbps, rx=${info.rxLinkSpeedMbps}Mbps",
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Logs the state of the bike's link right now ([LinkSnapshot]): asked when the video stalls or a probe fails, to
     * tell a dead radio from a frozen dash. Never throws.
     */
    /** The phone is on the bike's Wi-Fi right now. False on a Wi-Fi Direct group, where nothing tells whether the bike is still there. */
    fun linkUp(): Boolean = try {
        currentNetwork?.let { cm?.getNetworkCapabilities(it) } != null
    } catch (_: Exception) { false }

    fun logLinkNow(reason: String) {
        try {
            val cm = this.cm
            val net = currentNetwork
            val caps = if (cm != null && net != null) cm.getNetworkCapabilities(net) else null
            val info = caps?.transportInfo as? android.net.wifi.WifiInfo
            LogBus.log(
                LinkSnapshot.line(
                    reason,
                    hasNetwork = caps != null,
                    rssiDbm = info?.rssi?.let { LinkSnapshot.known(it) },
                    txMbps = info?.txLinkSpeedMbps,
                    rxMbps = info?.rxLinkSpeedMbps,
                    mhz = info?.frequency,
                    validated = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                ),
            )
        } catch (_: Exception) {
        }
    }

    /** The next call, while it waits for its turn. */
    @Volatile private var nextCall: Runnable? = null

    /**
     * The dash is being switched on (its Bluetooth has connected): a call waiting for its turn goes out now, and the next
     * ones at the pace of the first minutes, because its Wi-Fi takes some ten seconds to be there. Main thread.
     */
    fun dashIsBack() {
        val next = nextCall ?: return
        if (!active || currentNetwork != null) return
        logCb?.invoke("[WIFI] the dash's Bluetooth is back — asking for its Wi-Fi now")
        if (downSince > 0L) downSince = android.os.SystemClock.elapsedRealtime()
        rejoinAttempts = minOf(rejoinAttempts, 1)
        refusedInARow = 0
        handler.removeCallbacks(next)
        handler.post(next)
    }

    private fun scheduleRejoin() {
        if (!active) return
        val down = downSince
        if (down > 0L && android.os.SystemClock.elapsedRealtime() - down > giveUpAfterMs()) {
            giveUp()
            return
        }
        rejoinAttempts++
        // Before the first successful join, never use the near-instant retry — that cancels the
        // system device picker mid-tap ("app canceled the request to choose a device").
        // After firstDelivered, first attempt is near-instant to beat home-Wi‑Fi / dash timeout.
        // After the first 3 min down, space the requests out (RejoinSchedule).
        val sinceLossMs = if (down > 0L) android.os.SystemClock.elapsedRealtime() - down else 0L
        val delay = if (!firstDelivered) RejoinSchedule.pauseBeforeFirstJoinRetry(refusedInARow)
        else RejoinSchedule.pauseAfterAttempt(sinceLossMs, rejoinAttempts)
        val next = Runnable {
            nextCall = null
            if (!active) return@Runnable
            val lostForS = if (down > 0L) (android.os.SystemClock.elapsedRealtime() - down) / 1000 else 0L
            logCb?.invoke("re-requesting bike Wi-Fi (attempt $rejoinAttempts) … [down ${lostForS}s]")
            // Don't stomp the WAITING_FOR_BIKE state the service sets once AA is parked. Never joined: see [stillLooking].
            if (firstDelivered && ConnectionState.phase != Phase.WAITING_FOR_BIKE) {
                ConnectionState.set(
                    Phase.RECONNECTING,
                    appContext?.getString(R.string.conn_detail_waiting_bike_wifi) ?: "waiting for bike Wi-Fi",
                    "waiting for bike Wi-Fi", passing = true,
                )
            }
            registerCallback()
        }
        nextCall = next
        handler.postDelayed(next, delay)
    }

    /**
     * How long to keep asking for the bike's Wi-Fi. With the OBD reader saying the engine is off, or its
     * adapter gone, the bike was switched off: a few minutes cover a quick stop. Without that, longer.
     */
    internal fun giveUpAfterMs(): Long =
        if (ObdLive.engineRunning() == false || ObdLive.linkLost) GIVE_UP_ENGINE_OFF_MS else GIVE_UP_AFTER_MS

    private fun giveUp() {
        val ctx = appContext ?: return
        logCb?.invoke(
            "[WIFI] bike not seen for ${giveUpAfterMs() / 60_000} min ($rejoinAttempts tries) — " +
                "stopping to save battery; tap Connect when you're back on the bike",
        )
        val hook = onGiveUp
        if (hook != null) {
            handler.post { try { hook(ctx) } catch (_: Exception) {} }
        } else {
            leave(ctx) { logCb?.invoke(it) }
            ConnectionState.set(Phase.STOPPED, "")
        }
    }

    /**
     * Best-effort "is the bike's hotspot nearby?" check for auto-connect. Deliberately biased toward
     * `null` ("unknown → try anyway"): a false "not in range" is worse than a wasted connect attempt.
     *  - `true`  : the SSID is in a fresh Wi-Fi scan (or we're already on it) → connect.
     *  - `false` : we have FRESH scan results and the SSID is not among them → the bike really is away.
     *  - `null`  : we can't be sure (Wi-Fi off, no location permission, empty/stale scan cache) →
     *              the caller should attempt anyway.
     *
     * Reads cached scan results and only trusts "absent" when at least one result is recent (Android
     * throttles active scans, so a stale cache must not be read as "bike gone"). Also fires a
     * best-effort [WifiManager.startScan] to refresh the cache for the next check.
     */
    fun isSsidInRange(context: Context, ssid: String, refresh: Boolean = true): Boolean? {
        if (ssid.isBlank()) return null
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return null
        if (!wm.isWifiEnabled) return null
        val fine = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine) return null

        // Already associated with the bike's AP counts as in range.
        val connected = wm.connectionInfo?.ssid?.trim('"')
        if (connected != null && connected.equals(ssid, ignoreCase = true)) return true

        val results = try { wm.scanResults } catch (_: SecurityException) { null } ?: return null
        // Refresh for next time (throttled/deprecated — failures are fine).
if (refresh) try { wm.startScan() } catch (_: Exception) {}
        if (results.isEmpty()) return null

        // ScanResult.timestamp is microseconds since boot when the AP was last seen.
        val nowUs = SystemClock.elapsedRealtime() * 1000L
        val fresh = results.filter { it.timestamp > 0 && nowUs - it.timestamp < FRESH_SCAN_US }
        if (fresh.any { it.SSID?.equals(ssid, ignoreCase = true) == true }) return true
        if (results.any { it.SSID?.equals(ssid, ignoreCase = true) == true }) return true
        // Not found: only a confident "no" if we actually have fresh evidence; else unknown.
        return if (fresh.isNotEmpty()) false else null
    }

    private const val FRESH_SCAN_US = 30_000_000L  // 30s

    /**
     * End the session Wi-Fi: full teardown, or [park] (stay associated) when the rider
     * enabled Setup → keep bike Wi-Fi after disconnect.
     */
    fun releaseSession(context: Context, log: (String) -> Unit) {
        if (AppSettings.keepWifiAfterDisconnect(context)) {
            park(context, log)
            BikeWifiP2p.park(log)
        } else {
            leave(context, log)
            BikeWifiP2p.stop(log)
        }
    }

    /**
     * Keep the SoftAP association (callback stays registered) but unbind the process so
     * cellular / maps work. Some dashes forget the clock the moment the group drops.
     */
    fun park(context: Context, log: (String) -> Unit) {
        val cm = this.cm ?: (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
        handler.removeCallbacksAndMessages(null)
        if (currentNetwork == null) {   // not on it: nothing to keep, and no reason to go on asking for it
            leave(context, log)
            return
        }
        active = false
        parked = true
        unbindProcess(cm)
        log("Wi-Fi kept after disconnect (dash clock) — process unbound, SoftAP still associated")
    }

    fun leave(context: Context, log: (String) -> Unit) {
        active = false
        parked = false
        handler.removeCallbacksAndMessages(null)
        val cm = this.cm ?: (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
        callback?.let {
            try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {}
        }
        callback = null
        firstDelivered = false
        linkLogged = false
        unbindProcess(cm)
        currentNetwork = null
        log("Wi-Fi released")
    }

    /**
     * Clear process→Network binding so loopback / cellular sockets work again.
     * Safe to call when already unbound. Used after bike Wi‑Fi loss and before AA :5288 bind.
     */
    fun unbindProcess(cmIn: ConnectivityManager? = null, context: Context? = null) {
        val cm = cmIn
            ?: this.cm
            ?: context?.applicationContext
                ?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        try {
            cm.bindProcessToNetwork(null)
        } catch (_: Exception) {
        }
    }

    /**
     * The bike [Network] to pin a socket to right now, given the one a caller captured earlier.
     * Android hands a re-granted network back as a NEW object, and binding to a handle it has lost
     * fails with EPERM every time (MOTO-HUB field notes; Voge 800 log 18 Nov: 3 min of EPERM on a
     * lost network 444 while the bike Wi-Fi was gone). Rules:
     *  - a live AP network exists → use it (the captured one may be stale);
     *  - none (lost, waiting to re-join) → null, so callers don't pin to a dead handle;
     *  - Wi-Fi Direct / phone-hotspot links never had a Network → the captured value (null) stands.
     */
    fun liveNetworkFor(captured: Network?): Network? {
        if (captured == null) return null
        return currentNetwork
    }

    /**
     * If we aren't on a live bike [Network], ensure the process isn't stuck on a stale bind
     * (ENONET on ServerSocket / localhost). No-op when [currentNetwork] is set.
     */
    fun unbindIfNoBikeNetwork(context: Context) {
        if (currentNetwork != null) return
        unbindProcess(context = context)
    }

    /**
     * Re-assert process→bike-network binding. VPNs (PCAPdroid, commercial clients, Always-on VPN)
     * often steal the default route after we join; without this, outbound probes can leave via the
     * tunnel even though [currentNetwork] is still the bike AP.
     */
    fun rebindProcessToBike(context: Context): Boolean {
        val n = currentNetwork ?: return false
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return try {
            cm.bindProcessToNetwork(n)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * True if a **live internet-capable** VPN network is present. Idle/leftover `TRANSPORT_VPN`
     * interfaces (OEM Secure Wi‑Fi stubs, parked clients) used to trip false "VPN blocking" errors
     * whenever a bike probe timed out for any reason — including while Maps was starting.
     *
     * Kill-switches still surface via [isVpnBindBlocked] / [testBikeSocketBind] (EPERM).
     */
    fun isVpnActive(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return try {
            cm.allNetworks.any { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@any false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Short description of VPN networks for Logs (empty when none). */
    fun vpnNetworksSummary(context: Context): String {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return try {
            cm.allNetworks.mapNotNull { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                val inet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val vali = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                "vpn(internet=$inet,validated=$vali)"
            }.joinToString(", ")
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Always-on VPN with "Block connections without VPN" returns EPERM from
     * [Network.bindSocket] / [Network.getSocketFactory] — the app cannot pin traffic to bike Wi-Fi.
     *
     * Requires a **live internet VPN** ([isVpnActive]): bare EPERM / "Operation not permitted"
     * also shows up when the bike [Network] is stale after Map↔AA toggles or a Wi‑Fi blip, and that
     * must not pop the kill-switch dialog.
     */
    fun isVpnBindBlocked(context: Context, error: Throwable?): Boolean {
        if (error == null || !isVpnActive(context)) return false
        var t: Throwable? = error
        while (t != null) {
            val m = t.message ?: ""
            if (m.contains("EPERM", ignoreCase = true) ||
                m.contains("Operation not permitted", ignoreCase = true)
            ) {
                return true
            }
            t = t.cause
        }
        return false
    }

    /**
     * Quick check: can we create a socket on the bike [Network]? Returns null if OK, else the error.
     * Call after join when a VPN may be in lockdown mode.
     */
    fun testBikeSocketBind(context: Context): Exception? {
        val n = currentNetwork ?: return null
        rebindProcessToBike(context)
        return try {
            n.socketFactory.createSocket().close()
            null
        } catch (e1: Exception) {
            if (isVpnBindBlocked(context, e1)) return e1
            try {
                val s = java.net.Socket()
                n.bindSocket(s)
                s.close()
                null
            } catch (e2: Exception) {
                e2
            }
        }
    }
}
