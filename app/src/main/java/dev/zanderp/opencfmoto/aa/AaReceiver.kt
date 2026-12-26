// OpenCfMoto glue (uses AGPLv3 code ported from headunit-revived). Orchestrates the loopback
// "self-mode" Android Auto Projection receiver:
//   1. Listen on TCP 127.0.0.1:5288 (+ NSD _aawireless._tcp).
//   2. Launch Google Android Auto's WirelessStartupActivity pointed at 127.0.0.1:5288 (no VPN).
//   3. Accept the inbound socket, run the AAP version+SSL handshake, point the H.264 decoder at
//      the supplied encoder Surface, and start the message loop → AA video flows into the encoder.
package dev.zanderp.opencfmoto.aa

import android.content.Context
import android.net.ConnectivityManager
import dev.zanderp.opencfmoto.AaVideoBridge
import dev.zanderp.opencfmoto.BikeWifi
import dev.zanderp.opencfmoto.Cause
import dev.zanderp.opencfmoto.ConnectionState
import dev.zanderp.opencfmoto.DashNight
import dev.zanderp.opencfmoto.NightPrefs
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.view.Surface
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class AaReceiver(
    private val context: Context,
    private val encoderSurface: Surface,
    private val log: (String) -> Unit,
) {
    companion object {
        const val PORT = 5288

        /**
         * Android Auto's own head unit server — the port the Desktop Head Unit talks to over
         * adb forward. AA 17.4 ships WirelessStartupReceiver with android:enabled="false" and the
         * activity it forwards to is not exported, so every AaSelfMode poke is swallowed silently:
         * result=0, no log, no error. This port is the path Google left open — the rider starts
         * it once from Android Auto's developer settings and gearhead listens here.
         */
        const val HEADUNIT_SERVER_PORT = 5277

        /** Tries to open :5288 (the previous instance may still be closing / the port in TIME_WAIT). */
        internal const val BIND_ATTEMPTS = 4
        /** Short on purpose (0.6 s in all): start() runs on the main thread. */
        internal const val BIND_WAIT_MS = 100L

        /**
         * Opens the listening socket, retrying a few times with short waits. Never loops forever:
         * at most [attempts] tries and (attempts-1) waits. [onFail] gets (attempt, error) after each
         * failed try (used to clear a stale network bind). Returns null if every try failed or the
         * wait was interrupted.
         */
        internal fun bindWithRetry(
            open: () -> ServerSocket,
            attempts: Int = BIND_ATTEMPTS,
            waitMs: Long = BIND_WAIT_MS,
            sleep: (Long) -> Unit = { Thread.sleep(it) },
            onFail: (Int, Exception) -> Unit = { _, _ -> },
        ): ServerSocket? {
            for (n in 1..attempts) {
                try {
                    return open()
                } catch (e: Exception) {
                    onFail(n, e)
                    if (n == attempts) return null
                    try { sleep(waitMs * n) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return null
                    }
                }
            }
            return null
        }

        /** reuseAddress must be set BEFORE bind, or it does nothing (the old code set it after). */
        internal fun openServerSocket(): ServerSocket =
            ServerSocket().apply {
                reuseAddress = true
                try { bind(InetSocketAddress(PORT)) } catch (e: Exception) {
                    try { close() } catch (_: Exception) {}
                    throw e
                }
            }

        /** Let the three AaSelfMode pokes (~3.6 s of escalation) play out before dialling out. */
        private const val FIRST_DIAL_DELAY_MS = 4_000L
        /** Android Auto 17.4 and later ignore the pokes ([HeadUnitServer.isOnlyWay]): up to 3.7 s sooner on the dash. */
        private const val FIRST_DIAL_SERVER_ONLY_MS = 200L
        private const val DIAL_INTERVAL_MS = 2_000L
        private const val DIAL_ATTEMPTS = 20
        /** Turned down for this long: the server is not running, and only the rider can start it. */
        private const val TELL_RIDER_AFTER_MS = 4_000L
        /** How long the calls go on while the rider is on the way to starting it. */
        const val WAIT_FOR_RIDER_MS = 3 * 60_000L
        private const val DIAL_TIMEOUT_MS = 800
        /** Two dials without an answer (some 14 s) and the server is taken for hung. */
        private const val MAX_MUTED_DIALS = 2
        /** Longest a handshake left to finish after Stop can take (three tries and the SSL part). */
        private const val LINGER_MAX_MS = 9_000L
        /** Until when a handshake of a stopped receiver may still be talking to the server; 0 = none. */
        @Volatile private var lingerUntil = 0L
    }

    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var dialThread: Thread? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    @Volatile private var transport: AapTransport? = null
    @Volatile private var connection: SocketAccessoryConnection? = null
    /**
     * Held between claiming the session slot and [transport] going live, so an inbound accept and
     * the head-unit-server dial-out can never both start a session.
     */
    @Volatile private var sessionStarting = false
    private val sessionLock = Any()
    @Volatile private var steadyVideoFired = false
    /** Consecutive seconds with real (≥10 fps) but slow video: slow phones never reach 25 fps. */
    @Volatile private var slowVideoSeconds = 0
    // A7 · "[AA] decode fps" was a third of every log (one line a second). Only on a change > 3 fps or every 30 s.
    private var lastFpsLogged = -100
    private var lastFpsLogAt = 0L

    /**
     * Fired when an AA session ends. [userExit] is true when the rider tapped Exit in Android Auto
     * (VIDEO_FOCUS_NATIVE) — the caller should fully stop projection so the dash doesn't freeze on the
     * last frame; false means a transient drop where the server keeps listening for a reconnect.
     */
    @Volatile var onSessionEnded: ((userExit: Boolean) -> Unit)? = null

    /** A handshake with the head unit server is under way (see [stop]). */
    @Volatile private var handshaking = false
    /** Dials in a row that the head unit server took without answering. */
    @Volatile private var mutedDials = 0
    /** The server is hung: only the rider can restart it, so no more dialling ([redialHeadUnitServer]). */
    val serverHung: Boolean get() = mutedDials >= MAX_MUTED_DIALS
    private val videoDecoder = VideoDecoder().apply {
        fallbackWidth = ServiceDiscoveryResponse.AA_WIDTH
        fallbackHeight = ServiceDiscoveryResponse.AA_HEIGHT
        onFpsChanged = { fps ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (fps > 0) dev.zanderp.opencfmoto.AaVideoBridge.lastAaFrameAtMs = now
            if (FpsLog.shouldLog(lastFpsLogged, fps, now - lastFpsLogAt)) {
                log("[AA] decode fps=$fps")
                lastFpsLogged = fps; lastFpsLogAt = now
            }
            AaVideoBridge.aaDecoding = true
            slowVideoSeconds = if (fps >= 10) slowVideoSeconds + 1 else 0
            if (!steadyVideoFired && (fps >= 25 || slowVideoSeconds >= 2)) {
                steadyVideoFired = true
                log("[AA] steady video reached (fps=$fps) — signalling ready for bike hand-off")
                try { AaVideoBridge.onSteadyVideo?.invoke() } catch (_: Exception) {}
                AaVideoBridge.aaSteady = true
                try { dev.zanderp.opencfmoto.DashboardMode.onAaSteadyVideo() } catch (_: Exception) {}
            }
        }
    }

    /** Ensure Conscrypt/AAP logging are wired before anything touches SSL. */
    /** @return true if listening on :5288; false if the port could not be opened (receiver left stopped). */
    fun start(): Boolean {
        if (running) { log("[AA] already running"); return true }
        running = true
        AaLog.sink = log
        ConscryptInitializer.initialize()

        // Loopback listen must not ride a dead bike Network bind (ENONET after Wi‑Fi loss).
        BikeWifi.unbindIfNoBikeNetwork(context)
        val ss = bindWithRetry({ openServerSocket() }, onFail = { n, e ->
            val msg = e.message.orEmpty()
            log("[AA] bind :$PORT failed (try $n/$BIND_ATTEMPTS) — $msg")
            if (msg.contains("ENONET", ignoreCase = true) ||
                msg.contains("Network is unreachable", ignoreCase = true)
            ) {
                log("[AA] bind :$PORT hit stale network — clearing bind")
                BikeWifi.unbindProcess(context = context)
            }
        })
        if (ss == null) {
            log("[AA] failed to bind :$PORT after $BIND_ATTEMPTS tries — receiver NOT started")
            running = false
            AaLog.sink = null
            return false
        }
        serverSocket = ss
        log("[AA] WirelessServer listening on :$PORT")

        registerNsd()

        acceptThread = thread(name = "aa-accept", isDaemon = true) { acceptLoop() }
        // Self-mode (launching Google Android Auto) is triggered by MainActivity from the
        // foreground, via AaSelfMode.trigger(), to satisfy background-activity-launch rules.
        // Those pokes never land on AA 17.4+, so we also dial OUT to gearhead's head unit server.
        dialThread = thread(name = "aa-dial-hu", isDaemon = true) {
            try { dialHeadunitServerLoop() } catch (_: InterruptedException) {}
        }
        return true
    }

    /**
     * While this session is alive, re-evaluate the auto day/night value every minute and push it if it
     * changed — so a ride that crosses sunset flips the dash to dark on its own. Only [MapTheme.AUTO]
     * is time-driven; Day/Night are fixed and handled by the initial send + the UI toggle.
     */
    private fun startNightAutoLoop(t: AapTransport) = thread(name = "aa-night", isDaemon = true) {
        try {
            while (transport === t && running) {
                Thread.sleep(60_000)
                if (transport !== t) break
                val want = NightPrefs.isNightNow(context)
                if (want != t.nightMode) {
                    log("[AA] auto map theme → ${if (want) "night" else "day"}")
                    t.sendNightMode(want)
                }
            }
        } catch (_: InterruptedException) {
        }
    }

    fun stop() {
        running = false
        AaVideoBridge.aaSessionLive = false
        AaVideoBridge.aaDecoding = false
        AaVideoBridge.touchSink = null
        AaVideoBridge.keySink = null
        AaVideoBridge.scrollSink = null
        AaVideoBridge.previewTouchSink = null
        AaVideoBridge.nightSink = null
        DashNight.onChange = null
        val t = transport
        if (handshaking) {
            // Hanging up on Android Auto's server in the middle of the greeting leaves it hung: it takes
            // connections and never answers again until the rider restarts it (15 Dec 2026, 00:56: Stop tapped in the
            // same instant as the dial; no Android Auto for the rest of the day). The greeting is left to finish on
            // its own thread, which then says goodbye and closes ([handleConnection]).
            log("[AA] stop during the handshake — letting it finish so Android Auto's server isn't left hung")
            lingerUntil = android.os.SystemClock.elapsedRealtime() + LINGER_MAX_MS
            t?.onQuit = { }
        } else {
            try { if (t != null && steadyVideoFired) t.stop() else t?.quit() } catch (_: Exception) {}
            try { connection?.disconnect() } catch (_: Exception) {}
        }
        transport = null
        connection = null
        try { videoDecoder.stop("AaReceiver.stop") } catch (_: Exception) {}
        unregisterNsd()
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        acceptThread?.interrupt(); acceptThread = null
        dialThread?.interrupt(); dialThread = null
        dev.zanderp.opencfmoto.HeadUnitServer.doneWaiting()
        releaseSession()
        AaLog.sink = null
        log("[AA] receiver stopped")
    }

    private fun acceptLoop() {
        val ss = serverSocket ?: return
        while (running) {
            val client = try {
                ss.accept()
            } catch (e: Exception) {
                if (running) log("[AA] accept ended: ${e.message}")
                break
            }
            if (!isThisPhone(client)) {
                // Android Auto runs on this same phone. Anybody else on the bike's Wi-Fi or on the hotspot could draw
                // on the dash and open the microphone.
                log("[AA] connection from another device refused")
                try { client.close() } catch (_: Exception) {}
                continue
            }
            log("[AA] <<< Android Auto connected from ${client.inetAddress?.hostAddress}")
            if (!claimSession()) {
                log("[AA] already have a session — dropping extra connection")
                try { client.close() } catch (_: Exception) {}
                continue
            }
            thread(name = "aa-session", isDaemon = true) { handleConnection(client) }
        }
    }

    private fun isThisPhone(client: Socket): Boolean {
        val from = client.inetAddress ?: return false
        return from.isLoopbackAddress || from == client.localAddress
    }

    private fun handleConnection(client: Socket) {
        // From here on a Stop must not hang up: the server already holds this connection ([stop]).
        handshaking = true
        val conn = SocketAccessoryConnection(client)
        connection = conn
        val t = try { AapTransport(videoDecoder, context) } catch (e: Throwable) {
            handshaking = false
            releaseSession()
            try { conn.disconnect() } catch (_: Exception) {}
            throw e
        }
        t.onQuit = { clean ->
            val userExit = t.wasUserExit
            log("[AA] transport quit (clean=$clean, userExit=$userExit)")
            AaVideoBridge.aaSessionLive = false
            AaVideoBridge.aaDecoding = false
            AaVideoBridge.aaSteady = false
            dev.zanderp.opencfmoto.DashboardMode.onAaSessionReset("Android Auto session ended")
            AaVideoBridge.touchSink = null
            AaVideoBridge.keySink = null
            AaVideoBridge.scrollSink = null
            AaVideoBridge.previewTouchSink = null
            AaVideoBridge.nightSink = null
            DashNight.onChange = null
            try { t.microphone?.stop("transport quit") } catch (_: Exception) {}
            transport = null
            releaseSession()
            try { conn.disconnect() } catch (_: Exception) {}
            connection = null
            // Server keeps listening — AA (or the user) can reconnect. On a genuine user Exit we
            // notify the owner so it can fully stop the bike link instead of leaving the dash frozen.
            try { onSessionEnded?.invoke(userExit) } catch (_: Exception) {}
        }
        transport = t
        dev.zanderp.opencfmoto.AaVideoBridge.sendVideoFocus = { gain ->
            if (transport === t) t.send(VideoFocusEvent(gain = gain, unsolicited = true))
        }
        dev.zanderp.opencfmoto.AaVideoBridge.requestAaKeyframe = { if (transport === t) t.requestKeyframe() }
        AaVideoBridge.aaSessionLive = true
        AaVideoBridge.aaSessionSeen = true
        AaVideoBridge.aaSteady = false
        dev.zanderp.opencfmoto.DashboardMode.onAaSessionReset("new Android Auto session")
        AaVideoBridge.aaDecoding = false
        steadyVideoFired = false; slowVideoSeconds = 0

        // Bike touchscreen → Android Auto: EasyConnProber decodes dash touches (PXC cmdType 32) and
        // calls this sink with raw bike-canvas coords + a normalised action. Letterbox-map into AA
        // video space and forward over the AAP INPUT channel. Dropped if the point is in a black bar.
        val input = AaInput(t, log)
        var loggedTouchMap = false
        AaVideoBridge.touchSink = { action, pointerId, cx, cy ->
            val mapped = AaVideoBridge.pipeline?.mapBikeTouchToSource(cx, cy)
            if (mapped != null) {
                if (!loggedTouchMap || action != AaInput.ACTION_MOVE) {
                    log("[AA] touch action=$action p$pointerId bike=($cx,$cy) → AA=(${mapped.first},${mapped.second})")
                    loggedTouchMap = true
                }
                input.sendTouch(action, pointerId, mapped.first, mapped.second)
            }
        }

        // Phone/handlebar D-pad + rotary knob → Android Auto (drives a non-touch dash, and lets the
        // handlebar buttons navigate AA — see MediaButtonBridge). Cleared on transport quit / stop().
        AaVideoBridge.keySink = { keycode -> input.sendKey(keycode) }
        AaVideoBridge.scrollSink = { delta -> input.sendScroll(delta) }

        // In-app HUD preview (HudViewActivity) touches — already in AA source space, sent as-is.
        AaVideoBridge.previewTouchSink = { action, pointerId, sx, sy -> input.sendTouch(action, pointerId, sx, sy) }

        // Map day/night → Android Auto NIGHT sensor (drives Maps' dark/light theme). Seed from the
        // user's Map theme setting, let the UI push live changes, and — in Auto mode — re-evaluate on
        // a timer so the dash follows nightfall mid-ride without any interaction.
        t.nightMode = NightPrefs.isNightNow(context)
        AaVideoBridge.nightSink = { on -> t.sendNightMode(on) }
        // The dash (its own light sensor) can tell day/night after we started: follow it now, not at the next minute tick.
        DashNight.onChange = {
            val want = NightPrefs.isNightNow(context)
            if (want != t.nightMode) {
                log("[AA] map theme → ${if (want) "night" else "day"} (the dash's light sensor)")
                t.sendNightMode(want)
            }
        }
        startNightAutoLoop(t)

        // Microphone: AA requests it (MICROPHONE_REQUEST) when the Assistant starts; AaMicrophone then
        // streams the phone/helmet mic up the MIC channel so voice destination entry works hands-free.
        t.microphone = AaMicrophone(context, t, log)

        log("[AA] starting AAP handshake (version + SSL)…")
        val toServer = client.port == HEADUNIT_SERVER_PORT
        // Counted before the owner hears that the session ended, so it knows whether to insist.
        val ended = t.onQuit
        if (toServer) t.onQuit = { clean -> if (handshaking && running) mutedDials++; ended?.invoke(clean) }
        val ok = try { t.startHandshake(conn) } finally { handshaking = false }
        if (!running) {
            // Stopped meanwhile: nobody is waiting for this session any more. Close it properly.
            log("[AA] handshake ${if (ok) "finished" else "unanswered"} after Stop — closing")
            t.onQuit = { }
            try { if (ok) t.stop() } catch (_: Exception) {}
            if (transport === t) transport = null
            if (connection === conn) connection = null
            releaseSession()
            try { conn.disconnect() } catch (_: Exception) {}
            lingerUntil = 0L
            return
        }
        if (!ok) {
            log("[AA] handshake FAILED")
            if (toServer) {
                // TCP accepted but no VERSION_RESPONSE: Android Auto's head unit server is wedged.
                dev.zanderp.opencfmoto.AaVideoBridge.husWedged = true
                log(
                    "[AA] → Android Auto's head unit server accepted the connection but didn't answer. " +
                        "Restart it: Android Auto settings → ⋮ → Stop head unit server, then Start head unit server " +
                        "(or force-stop Android Auto), then Connect again",
                )
            }
            transport = null
            releaseSession()
            try { conn.disconnect() } catch (_: Exception) {}
            connection = null
            return
        }
        dev.zanderp.opencfmoto.AaVideoBridge.husWedged = false
        mutedDials = 0
        log("[AA] handshake OK — pointing decoder at encoder surface and starting read loop")
        videoDecoder.setSurface(encoderSurface)
        t.startReading()
        log("[AA] read loop started — expecting ServiceDiscovery then video")
    }

    /** Claim the single session slot; false when one is live or another path got there first. */
    private fun claimSession(): Boolean = synchronized(sessionLock) {
        if (sessionStarting || transport != null) false else { sessionStarting = true; true }
    }

    private fun releaseSession() = synchronized(sessionLock) { sessionStarting = false }

    /**
     * Re-arm the AA 17.4 `:5277` dial after a session drop. Android 16 blocks the self-mode Activity
     * trigger ("Permission Denial" — see [AaSelfMode]), so the head-unit-server dial is the recovery
     * that still works once the rider has started it in Android Auto's developer settings.
     */
    fun redialHeadUnitServer() {
        if (!running || transport != null || sessionStarting) return
        if (serverHung) return   // every further dial only piles up on a server that does not answer
        if (dialThread?.isAlive == true) return   // a dial loop is already running
        log("[AA] re-arming head unit server dial after drop")
        dialThread = thread(name = "aa-dial-hu", isDaemon = true) {
            try { dialHeadunitServerLoop(reportMiss = false) } catch (_: InterruptedException) {}
        }
    }

    /**
     * AA 17.4+ fallback: connect OUT to Android Auto's head unit server instead of waiting for
     * gearhead to connect IN. The AAP roles do not change — we are still the head unit, exactly
     * as on an inbound :5288 socket — only the TCP direction flips, so [handleConnection] runs
     * unmodified. Needs the rider to have started the server from Android Auto's developer settings
     * (tap Version 10x, then the overflow menu).
     */
    private fun dialHeadunitServerLoop(reportMiss: Boolean = true) {
        val onlyWay = dev.zanderp.opencfmoto.HeadUnitServer.isOnlyWay(context)
        val startedAt = android.os.SystemClock.elapsedRealtime()
        // A Stop in the same instant as a call turned down could leave the last connect's wait on.
        if (reportMiss) dev.zanderp.opencfmoto.HeadUnitServer.doneWaiting()
        // A drop is not a fresh start: Android Auto may be closing, so that one keeps its few seconds.
        Thread.sleep(if (onlyWay && reportMiss) FIRST_DIAL_SERVER_ONLY_MS else FIRST_DIAL_DELAY_MS)
        val attempts = if (onlyWay && reportMiss) (WAIT_FOR_RIDER_MS / DIAL_INTERVAL_MS).toInt() else DIAL_ATTEMPTS
        var attempt = 0
        while (running && attempt < attempts) {
            attempt++
            if (transport != null || sessionStarting) {
                dev.zanderp.opencfmoto.HeadUnitServer.doneWaiting()   // Android Auto came in by another way
                return
            }
            // The last receiver's handshake is still being finished: one caller at a time.
            while (running && android.os.SystemClock.elapsedRealtime() < lingerUntil) Thread.sleep(200)
            if (!running) return
            val sock = try {
                connectLoopback(HEADUNIT_SERVER_PORT)
            } catch (e: Exception) {
                if (attempt == 1 || attempt % 5 == 0) {
                    log(
                        "[AA] head unit server :$HEADUNIT_SERVER_PORT no answer " +
                            "(try $attempt/$attempts) — ${e.javaClass.simpleName}: ${e.message}",
                    )
                }
                if (onlyWay && reportMiss && running &&
                    android.os.SystemClock.elapsedRealtime() - startedAt >= TELL_RIDER_AFTER_MS
                ) dev.zanderp.opencfmoto.HeadUnitServer.waitForRider(context)
                null
            }
            if (sock != null) {
                if (!claimSession()) {
                    try { sock.close() } catch (_: Exception) {}
                    dev.zanderp.opencfmoto.HeadUnitServer.doneWaiting()
                    return
                }
                dev.zanderp.opencfmoto.HeadUnitServer.report(true)
                dev.zanderp.opencfmoto.HeadUnitServer.doneWaiting()
                log("[AA] >>> dialled OUT to Android Auto head unit server :$HEADUNIT_SERVER_PORT (AA 17.4 path)")
                thread(name = "aa-session", isDaemon = true) { handleConnection(sock) }
                return
            }
            Thread.sleep(DIAL_INTERVAL_MS)
        }
        // A re-dial after a drop (reportMiss = false) must not claim "the server is not running": Android Auto
        // may simply be closed because the rider left, and that would show a false "start the server" hint.
        if (running && transport == null) {
            if (reportMiss) dev.zanderp.opencfmoto.HeadUnitServer.report(false)
            val waited = dev.zanderp.opencfmoto.HeadUnitServer.waitingForRider
            dev.zanderp.opencfmoto.HeadUnitServer.doneWaiting()
            // MainActivity's 18 s check left this connect alone while the rider was being waited for.
            if (waited && ConnectionState.phase.busy) ConnectionState.fail(
                Cause.AA_NOT_ATTACHED, context.getString(dev.zanderp.opencfmoto.R.string.conn_detail_aa_not_started),
            )
            log(
                "[AA] head unit server never answered on :$HEADUNIT_SERVER_PORT — in Android Auto " +
                    "tap Version 10x, then overflow menu → Start head unit server",
            )
        }
    }

    /**
     * Loopback connect that survives the bike Wi-Fi bind. While the process is bound to the bike
     * [android.net.Network] there is no route to 127.0.0.1 — the same ENONET [start] already
     * works around for the ServerSocket. Drop the bind for the few ms the connect takes, then
     * restore the exact same Network. Established sockets ignore the process bind, so the bike link
     * never notices.
     */
    private fun connectLoopback(port: Int): Socket {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val bound = try { cm?.boundNetworkForProcess } catch (_: Exception) { null }
        try {
            if (bound != null) try { cm?.bindProcessToNetwork(null) } catch (_: Exception) {}
            return Socket().apply { connect(InetSocketAddress("127.0.0.1", port), DIAL_TIMEOUT_MS) }
        } finally {
            // The Network can be gone by now (the bike's Wi-Fi dropped during the connect): binding the process to a
            // dead handle gives ENONET/EPERM on every later socket. Bind back only to a Network that is still alive,
            // and let the bike link's own state ([BikeWifi.currentNetwork]) decide which one that is.
            if (bound != null) try {
                val live = dev.zanderp.opencfmoto.BikeWifi.currentNetwork
                val target = when {
                    live != null -> live   // the bike link as BikeWifi knows it now (may be a newer one)
                    cm?.getNetworkCapabilities(bound) != null -> bound   // not the bike's: still alive, same as before
                    else -> null
                }
                if (target != null) cm?.bindProcessToNetwork(target)
                else log("[AA] loopback connect: the bound network is gone — leaving the process unbound")
            } catch (_: Exception) {}
        }
    }

    private fun registerNsd() {
        try {
            nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            if (nsdManager == null) { log("[AA] NSD unavailable"); return }
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "AAWireless"
                serviceType = "_aawireless._tcp"
                port = PORT
            }
            registrationListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) = log("[AA] NSD registered: ${info.serviceName}")
                override fun onRegistrationFailed(info: NsdServiceInfo, err: Int) = log("[AA] NSD reg fail: $err")
                override fun onServiceUnregistered(info: NsdServiceInfo) = log("[AA] NSD unregistered")
                override fun onUnregistrationFailed(info: NsdServiceInfo, err: Int) = log("[AA] NSD unreg fail: $err")
            }
            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (e: Exception) {
            log("[AA] NSD register error: ${e.message}")
        }
    }

    private fun unregisterNsd() {
        try { registrationListener?.let { nsdManager?.unregisterService(it) } } catch (_: Exception) {}
        registrationListener = null
    }
}

/** A7 · pure rule (unit tested) for the decode-fps log line. */
internal object FpsLog {
    const val MIN_CHANGE = 3
    const val EVERY_MS = 30_000L
    fun shouldLog(lastLogged: Int, fps: Int, msSinceLast: Long): Boolean =
        kotlin.math.abs(fps - lastLogged) > MIN_CHANGE || msSinceLast >= EVERY_MS
}
