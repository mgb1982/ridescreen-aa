package dev.zanderp.opencfmoto

import org.json.JSONObject
import java.net.Socket
import java.util.UUID

/**
 * Server-side PXC control dispatcher. The phone is the SERVER: after we send the
 * ECP_PXC_MDNS_RESPOND probe to the bike, the bike connects back to our listening
 * ports and drives the handshake. We reply per cmd.
 *
 * Verified against cfmoto-tcp-v5.log (official app, standard Car PXC, JSON CLIENT_INFO):
 *   bike 0x10000 (CAR_CTRL select)  -> we 0x10001
 *   bike 0x20000 (CAR_DATA select)  -> we 0x20001
 *   bike 0x10010 CLIENT_INFO (JSON) -> we 0x10011 (our info + RSA pubkey + signed HUID)
 *   bike 0x10690 {usbSpeed,wifiSpeed} -> we 0x10691
 *   bike 0x103e0 {client_set,sn}    -> we 0x103e1, then 0x201c0 CHECK_SN_RESULT {isOk:true}
 *                                      (Zontes 21340: the result goes out on CAR_DATA, see onCheckSn)
 *   bike 0x70000000 heartbeat        -> we 0x70000001
 */
class PxcHandshake(
    private val log: (String) -> Unit,
) {
    private val phoneUuid: String = UUID.randomUUID().toString()
    @Volatile var carHuid: String? = null
        private set
    @Volatile var lastClientInfo: JSONObject? = null
        private set
    /** Dashboard-variant strategy, selected from the bike's CLIENT_INFO. Read by the media plane too
     *  (via EasyConnProber.handshake.profile). Written once on the control thread, before any media
     *  socket exists. */
    @Volatile var profile: BikeProfile = BikeProfiles.legacy
        private set
    /** Rate-limit HU_TIME_SYNC log lines (bike sends ~every 2s). */
    @Volatile private var lastHuTimeSyncLogAt: Long = 0L
    @Volatile private var huTimeSyncCount: Int = 0
    @Volatile private var clockLabBannerLogged: Boolean = false
    /** APPSTATUS acks seen from the bike (logged once each). */
    private val appStatusAcksSeen = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    /** The CAR_DATA (P2C, phone→car) and CAR_CTRL (C2P) sockets of the current session. */
    @Volatile private var carDataSocket: Socket? = null
    @Volatile private var carCtrlSocket: Socket? = null
    /** True once the bike sent CHECK_SN in the current session (= first session of this dash boot). */
    @Volatile private var checkSnThisSession = false
    /** When the bike picked CAR_CTRL in this session — the reference for how late QUERY_TIME comes. */
    @Volatile private var ctrlSelectedAt = 0L
    /** The dash has asked the time on this connection, and whether a heartbeat of ours had left before ([holdFirstBeat]). */
    @Volatile private var timeAsked = false
    @Volatile private var beatBeforeTime = false

    /** Asks the prober to drop every bike socket so its reconnect path re-probes (clock resync). */
    @Volatile var onResyncRequested: ((String) -> Unit)? = null

    /** v2.5 · A handlebar button the dash sent over Wi‑Fi (0x10350 JSON body) — see [DashButtons]. */
    @Volatile var onDashButton: ((String) -> Unit)? = null

    /**
     * Called when the bike selects a PXC channel on a :10922 socket (CAR_CTRL or CAR_DATA).
     * [EasyConnProber] starts a proactive 0x70000000 heartbeat on **each** of those sockets —
     * the 800NK (sdk 0.9.23.x) tears the whole session down after ~7s of silence on either one.
     */
    @Volatile var onPxcChannelSelected: ((Socket, String) -> Unit)? = null

    /**
     * Voge (channel 37504, SR450X dash, 12 Dec 2026): the cluster zeroed its hours on every connect,
     * whatever 0x10451 said (empty, Carbit body, Zontes body, standard JSON). It keeps the phone's time,
     * confirmed from a cold dash boot, when the session looks like Carbit Ride's: the Zontes session
     * messages (APPSTATUS loop + CHECK_SN_RESULT on CAR_DATA), no unsolicited 0x70000000 of ours on
     * CAR_DATA, only answers to the dash's own heartbeats on CAR_CTRL, and the standard 0x10451 JSON.
     *
     * Measured on a DS800 Rally (migueloporto, zanderp/open-cfmoto PR 44, 22 Dec 2026): any frame the phone
     * STARTS on CAR_CTRL before the dash asks the time (0x10450), be it a heartbeat or CHECK_SN_RESULT, sends
     * the hour to 00 whatever we answer (0 of 28 connections right; 4 of 4 with none). So not even one there.
     */
    private fun vogeDash(): Boolean =
        lastClientInfo?.optString("channel").let { isVoge(it) || officialClockLab(it, ClockLab.query) }

    /** True when the phone must not start a 0x70000000 on either channel, only answer the dash's ([vogeDash]). */
    fun noPhoneHeartbeat(): Boolean = vogeDash()

    /**
     * 3.2 · The 125X (21340) seems to lose its hour for the Voge's reason: the phone starts a frame before the dash asks the
     * time. Our first 0x70000000 left 2.0 s after CAR_CTRL, which is where "asked late, clock wrong" began in the field logs
     * (24 October), and of 70 links in December the 10 asked after our beat are the 10 that were cut to set the clock. So the
     * first one waits for the question, [FIRST_BEAT_CAP_MS] at most in case it never comes.
     */
    fun holdFirstBeat(): Boolean =
        holdsFirstBeat(lastClientInfo?.optString("channel"), timeAsked, System.currentTimeMillis() - ctrlSelectedAt)

    /** A 0x70000000 of ours is leaving. */
    fun onOwnBeat() {
        if (!timeAsked) beatBeforeTime = true
    }

    /** Dispatch one inbound frame on a given socket (ctrl or media). */
    fun handle(tag: String, frame: PxcFrame, socket: Socket) {
        val out = socket.getOutputStream()
        when (frame.cmd) {
            PxcFrame.CMD_CHANNEL_CAR_CTRL -> {
                log("[$tag] bike selected CAR_CTRL (0x10000) → ack 0x10001 ${sockId(socket)}")
                carCtrlSocket = socket
                DashNight.reset()   // a new connection: the dash tells day/night again right after CLIENT_INFO
                checkSnThisSession = false
                ctrlSelectedAt = System.currentTimeMillis()
                timeAsked = false
                beatBeforeTime = false
                PxcFrame(PxcFrame.CMD_CHANNEL_CAR_CTRL + 1, ByteArray(0)).write(out)
                onPxcChannelSelected?.invoke(socket, "CAR_CTRL")
            }
            PxcFrame.CMD_CHANNEL_CAR_DATA -> {
                log("[$tag] bike selected CAR_DATA (0x20000) → ack 0x20001 ${sockId(socket)}")
                carDataSocket = socket
                PxcFrame(PxcFrame.CMD_CHANNEL_CAR_DATA + 1, ByteArray(0)).write(out)
                onPxcChannelSelected?.invoke(socket, "CAR_DATA")
                startAppStatusLoop(socket)
                startTouchFlagProbe(socket)
            }
            PxcFrame.CMD_CLIENT_INFO -> onClientInfo(tag, frame, out)
            PxcFrame.CMD_QUERY_SPEED -> {
                log("[$tag] QUERY_SPEED ${frame.payload.asText()} → reply 0x10691")
                PxcFrame(PxcFrame.CMD_QUERY_SPEED_RLY, ByteArray(0)).write(out)
            }
            PxcFrame.CMD_CHECK_SN -> onCheckSn(tag, frame, socket)
            PxcFrame.CMD_HEARTBEAT -> {
                PxcFrame(PxcFrame.CMD_HEARTBEAT_ACK, ByteArray(0)).write(out)
            }
            // Bike acks to our APPSTATUS_* notifications (0x20021/31/41/51) — log once, never re-ack.
            APPSTATUS_FOREGROUND + 1,
            APPSTATUS_BACKGROUND + 1,
            APPSTATUS_SCREEN_LOCKED + 1,
            APPSTATUS_SCREEN_UNLOCKED + 1 -> {
                if (appStatusAcksSeen.add(frame.cmd)) {
                    log("[APPSTATUS] bike acked 0x${frame.cmd.toUInt().toString(16)} len=${frame.payload.size} " +
                        "${frame.payload.asText()} (firmware understands APPSTATUS)")
                }
            }
            PxcFrame.CMD_CHECK_SN_RESULT + 1 -> {
                log("[$tag] bike acked CHECK_SN_RESULT (0x201c1) len=${frame.payload.size} on ${chanOf(socket)} ${sockId(socket)}")
            }
            PxcFrame.CMD_HEARTBEAT_ACK -> {
                // ack from the bike — nothing to do
            }
            // Clock lab: knobs choose 0x10600 echo vs phone and 0x10451
            // empty / Carbit / Zontes / no-ack. Defaults match Latest 2.0.13.
            PxcFrame.CMD_HU_TIME_SYNC -> onHuTimeSync(tag, frame, out)
            PxcFrame.CMD_HU_QUERY_TIME -> onHuQueryTime(tag, frame, out)
            else -> {
                if (frame.cmd == DashButtons.CMD_SEND_BTN_EVENT) {
                    // Handled on the side; the reply stays the profile's usual cmd+1 ack below.
                    onDashButton?.invoke(String(frame.payload, Charsets.UTF_8))
                }
                if (frame.cmd == PxcFrame.CMD_CARINFO_NIGHTMODE) {
                    // Log only: the reply stays whatever the profile does for unknown frames (cmd+1 ack).
                    DashNight.note(String(frame.payload, Charsets.UTF_8), System.currentTimeMillis(), log)
                }
                if (!profile.handleUnknownControl(tag, frame, out, log)) {
                    log("[$tag] cmd=0x${frame.cmd.toUInt().toString(16)} (${PxcFrame.nameOf(frame.cmd)}) " +
                        "len=${frame.payload.size} ${frame.payload.asText()}")
                }
            }
        }
    }

    /**
     * Zontes clock fix, part 1/2 (see also [onCheckSn]).
     *
     * The official Zontes Smart app (Carbit SDK, tayo.com.ZontesIntelligence 1.12) sends
     * ECP_P2C_APPSTATUS_FOREGROUND (0x20020) on the CAR_DATA (P2C) socket ~130 ms after the bike
     * opens it — before CHECK_SN and before the bike's 0x10450 QUERY_TIME — and then about once per
     * second for the whole session. The dash acks it with 0x20021.
     *
     * Field-tested on a ZT125T-X (channel 21340, flavor 65561, V0.0.1): APPSTATUS alone and the
     * CAR_DATA CHECK_SN_RESULT alone both still leave the cluster clock at 00:00; with BOTH, the dash
     * takes the phone's time on every connect, including cold starts. Gated to channel 21340 and
     * the Zontes 125M (see [clockFixDash]).
     */
    /** Both sides agreed on touch in this session's CLIENT_INFO (dash declared it, we advertised it). */
    @Volatile private var touchExpected = false

    /**
     * v2.5 touch experiment (GPX DZ2: "touch doesn't work"). The official Carbit app tells the dash, with
     * ECP_P2C_APPSTATUS (0x20030) mode 1, that the mirror is live, and sets `enableAccessibility=true` when
     * it can inject touches. MOTO-HUB found a CFMoto 1000 MT-X that painted their picture and never sent a
     * touch until that flag was stated (ridedaemon-lib appstatus.go). We never send it outside the Zontes
     * clock-fix channels.
     *
     * Only for a dash where touch should work and doesn't: both sides agreed on touch, it is not a Zontes
     * clock-fix channel (those keep their own 0x20020 loop untouched), and 30 s of streaming brought no
     * touch at all. Then one 0x20030 with mode 1 + enableAccessibility=true. Dashes whose touch already works
     * never see it. The log says whether a touch followed.
     */
    private fun startTouchFlagProbe(socket: Socket) {
        touchesThisSession = 0
        touchFlagSentAt = 0L
        Thread({
            try {
                var waited = 0
                while (lastClientInfo == null && waited < 3000 && !socket.isClosed) { Thread.sleep(100); waited += 100 }
                val channel = lastClientInfo?.optString("channel")?.trim().orEmpty()
                // Only for a rider who is already troubleshooting touch (Setup ▸ force touch on): without this
                // it would fire for anyone who simply doesn't tap the dash while riding.
                if (!touchExpected || !BikeProfileHolder.forceTouch || officialSession(channel)) return@Thread
                var elapsed = 0
                while (elapsed < TOUCH_FLAG_WAIT_MS && !socket.isClosed) { Thread.sleep(500); elapsed += 500 }
                if (socket.isClosed || touchesThisSession > 0) return@Thread
                val dm = android.content.res.Resources.getSystem().displayMetrics
                val payload = JSONObject().apply {
                    put("mode", 1)
                    put("displayRotation", 0)
                    put("width", minOf(dm.widthPixels, dm.heightPixels))
                    put("height", maxOf(dm.widthPixels, dm.heightPixels))
                    put("enableAccessibility", true)
                    put("enableAOAHid", true)
                }.toString().toByteArray(Charsets.UTF_8)
                PxcFrame(APPSTATUS_BACKGROUND, payload).write(socket.getOutputStream())
                touchFlagSentAt = System.currentTimeMillis()
                log("[TOUCH] no touch in ${TOUCH_FLAG_WAIT_MS / 1000} s on a touch dash (channel=${channel.ifEmpty { "-" }}) " +
                    "→ 0x20030 mode 1 enableAccessibility=true ${String(payload, Charsets.UTF_8)}")
            } catch (e: Exception) {
                log("[TOUCH] accessibility flag probe ended: ${e.javaClass.simpleName}: ${e.message}")
            }
        }, "pxc-touchflag").apply { isDaemon = true }.start()
    }

    private fun startAppStatusLoop(socket: Socket) {
        if (!APPSTATUS_ENABLED) return
        Thread({
            try {
                // CLIENT_INFO arrives on the CAR_CTRL socket before CAR_DATA opens; wait briefly just in case.
                var waited = 0
                while (lastClientInfo == null && waited < 3000 && !socket.isClosed) {
                    Thread.sleep(100); waited += 100
                }
                val channel = lastClientInfo?.optString("channel")?.trim().orEmpty()
                if (!officialSession(channel)) {
                    log("[APPSTATUS] not sending (channel=${channel.ifEmpty { "-" }}, only Zontes $ZONTES_CHANNEL, the 368, the 350D/350E, the T350X and the 125M)")
                    return@Thread
                }
                // The official app reports the phone's real portrait screen size here.
                val dm = android.content.res.Resources.getSystem().displayMetrics
                val payload = JSONObject().apply {
                    put("displayRotation", 0)
                    put("width", minOf(dm.widthPixels, dm.heightPixels))
                    put("height", maxOf(dm.widthPixels, dm.heightPixels))
                    put("enableAccessibility", false)
                    put("enableAOAHid", true)
                    put("mode", 2)
                }.toString().toByteArray(Charsets.UTF_8)
                Thread.sleep(130)
                val out = socket.getOutputStream()
                var n = 0
                val dedupe = LogStoreLogic.AppStatusDedupe()
                while (!socket.isClosed) {
                    PxcFrame(APPSTATUS_FOREGROUND, payload).write(out)
                    n++
                    val now = System.currentTimeMillis()
                    // Logged when the payload changes (counter ignored) or as a 10-min heartbeat.
                    val shown = String(payload, Charsets.UTF_8)
                    if (dedupe.shouldLog(shown, now)) {
                        log("[APPSTATUS] → 0x20020 FOREGROUND #$n $shown")
                    }
                    Thread.sleep(1000)
                }
                log("[APPSTATUS] CAR_DATA socket closed after $n frame(s)")
            } catch (e: Exception) {
                log("[APPSTATUS] loop ended: ${e.javaClass.simpleName}: ${e.message}")
            }
        }, "pxc-appstatus").apply { isDaemon = true }.start()
    }

    /** This dash gets the official app's session messages: the Zontes family and the portrait Voge ([vogeDash]). */
    private fun officialSession(channel: String?): Boolean =
        clockFixDash(channel, ClockLab.phoneHotspotDash) || isVoge(channel) || officialClockLab(channel, ClockLab.query)

    private fun logClockLabBanner() {
        if (clockLabBannerLogged) return
        clockLabBannerLogged = true
        val channel = lastClientInfo?.optString("channel")?.trim().orEmpty()
        log(ClockLab.banner(channel.ifEmpty { null }))
    }

    private fun onHuTimeSync(tag: String, frame: PxcFrame, out: java.io.OutputStream) {
        logClockLabBanner()
        val forcePhone = ClockLab.timeSync == ClockTimeSyncMode.PHONE
        val ack = HuTimeSync.ack(frame.payload, forcePhone = forcePhone)
        PxcFrame(PxcFrame.CMD_HU_TIME_SYNC_ACK, ack.payload).write(out)
        val n = ++huTimeSyncCount
        val now = System.currentTimeMillis()
        if (n <= 3 || now - lastHuTimeSyncLogAt >= 30_000L) {
            lastHuTimeSyncLogAt = now
            log("[CLOCK-LAB] HU_TIME_SYNC → ${ClockLab.timeSync.id}")
            log("[$tag] HU_TIME_SYNC #$n len=${frame.payload.size} → ack 0x10601 mode=${ack.mode} time=${ack.stamp}")
        }
    }

    private fun onHuQueryTime(tag: String, frame: PxcFrame, out: java.io.OutputStream) {
        logClockLabBanner()
        val channel = lastClientInfo?.optString("channel")?.trim().orEmpty()
        // Zontes (21340): once APPSTATUS + CHECK_SN_RESULT-on-P2C make the session valid, the dash
        // DOES apply the 0x10451 body. An empty ack sets the cluster to 13:49, and a later good
        // reply in the same dash boot does not recover it. So the default (EMPTY) answers with the
        // OEM JSON on this channel; explicit Clock-lab choices (Carbit / no-ack) are respected.
        // The Zontes 125M (Carbit dash on the phone's hotspot, channel 21322) counts from 00:00 at
        // every power-on until it gets a time (CLIENT_INFO currentHUTime = ms since boot), so it
        // needs the same answer (125M rider's log, 20 Oct 2026).
        val mode = queryModeFor(channel, ClockLab.query, ClockLab.phoneHotspotDash)
        val autoZontes = mode == ClockQueryMode.ZONTES && ClockLab.query != ClockQueryMode.ZONTES
        if (mode == ClockQueryMode.STANDARD && ClockLab.query == ClockQueryMode.EMPTY) log("[CLOCK-LAB] channel $channel (Voge): default empty 0x10451 → standard JSON")
        if (ClockLab.query == ClockQueryMode.OFFICIAL) {
            log("[CLOCK-LAB] like the official app: " +
                if (officialClockLab(channel, ClockLab.query)) "on for channel $channel (time JSON + APPSTATUS + CHECK_SN_RESULT on CAR_DATA)"
                else "not for channel ${channel.ifEmpty { "-" }} (only $QJ_CHANNEL and $VOGE_PORTRAIT_CHANNEL), answering as usual")
        }
        if (mode == ClockQueryMode.OFFICIAL && ClockLab.query == ClockQueryMode.EMPTY) log("[CLOCK-LAB] channel $channel: default empty 0x10451 → like the official app (time JSON + APPSTATUS + CHECK_SN_RESULT on CAR_DATA)")
        if (autoZontes) log("[CLOCK-LAB] channel $channel${if (channel == ZONTES_125M_CHANNEL) " (125M, phone hotspot)" else ""}: default empty 0x10451 → OEM Zontes JSON")
        val reply = when (mode) {
            ClockQueryMode.EMPTY, ClockQueryMode.PLAIN -> "empty"
            ClockQueryMode.STANDARD, ClockQueryMode.OFFICIAL -> "json"
            ClockQueryMode.CARBIT, ClockQueryMode.ZONTES -> "json"
            ClockQueryMode.NO_ACK -> "no-ack"
        }
        log("[CLOCK-LAB] HU_QUERY_TIME len=${frame.payload.size} → 0x10451 $reply")
        when (mode) {
            ClockQueryMode.NO_ACK -> { /* tester: leave 0x10450 unanswered */ }
            ClockQueryMode.EMPTY, ClockQueryMode.PLAIN -> {
                PxcFrame(PxcFrame.CMD_HU_QUERY_TIME_ACK, ByteArray(0)).write(out)
                log("[$tag] HU_QUERY_TIME (0x10450) len=${frame.payload.size} " +
                    "channel=${channel.ifEmpty { "-" }} → 0x10451 empty")
            }
            ClockQueryMode.STANDARD, ClockQueryMode.OFFICIAL -> {
                // v2.5 opt-in (Clock lab). MOTO-HUB's Voge log: a dash that asks once and gets an empty
                // answer never learns the time. dateTime only when the dash itself advertises it.
                val wantsDate = lastClientInfo?.optBoolean("supportSyncCorrectTime", false) == true
                val ack = HuQueryTime.standard(channel, wantsDate)
                PxcFrame(PxcFrame.CMD_HU_QUERY_TIME_ACK, ack.payload).write(out)
                log("[$tag] HU_QUERY_TIME (0x10450) len=${frame.payload.size} channel=${channel.ifEmpty { "-" }} " +
                    "→ 0x10451 standard currentTime=${ack.currentTime} zone=${ack.timeZone}" +
                    if (wantsDate) " dateTime=${ack.dateTime}" else " (no dateTime: dash didn't ask for it)")
            }
            ClockQueryMode.CARBIT -> {
                val ack = HuQueryTime.carbit()
                PxcFrame(PxcFrame.CMD_HU_QUERY_TIME_ACK, ack.payload).write(out)
                log("[$tag] HU_QUERY_TIME (0x10450) len=${frame.payload.size} channel=${channel.ifEmpty { "-" }} " +
                    "→ 0x10451 carbit dateTime=${ack.dateTime}")
            }
            ClockQueryMode.ZONTES -> {
                val ack = HuQueryTime.zontesOem()
                PxcFrame(PxcFrame.CMD_HU_QUERY_TIME_ACK, ack.payload).write(out)
                log("[$tag] HU_QUERY_TIME (0x10450) len=${frame.payload.size} channel=${channel.ifEmpty { "-" }} " +
                    "→ 0x10451 zontes dateTime=${ack.dateTime} currentTime=${ack.currentTime} zone=${ack.timeZone}")
            }
        }
        timeAsked = true
        maybeScheduleResync(channel)
    }

    /**
     * Zontes clock fix, part 3/3 ([ClockLab.resyncMode], SMART by default). With APPSTATUS +
     * CHECK_SN_RESULT on P2C the dash takes our time on most sessions, but some still end at 00:00 /
     * 13:49 with a wire-identical session. Field data (24 sessions, ZT125T-X): every failure was a
     * session where the dash sent QUERY_TIME late (≥ ~2.0 s after picking CAR_CTRL); every session
     * that asked before ~1.95 s set the clock. A same-boot reconnect (the dash skips CHECK_SN and
     * asks again) gets a fresh chance. So SMART drops the link only after a late ask, up to
     * [MAX_RESYNCS_PER_BOOT] times per dash boot; ONCE keeps the zontes-1 behaviour (always once,
     * first session of a boot). We answer QUERY_TIME within ~2 ms either way — the lateness is the
     * dash's.
     * 3.2: what spoils the hour looks like our own heartbeat getting there first ([holdFirstBeat]), so
     * that is what counts as late now, and with the heartbeat held it should hardly ever happen.
     */
    private fun maybeScheduleResync(channel: String) {
        val mode = ClockLab.resyncMode
        if (mode == ClockResyncMode.OFF || channel != ZONTES_CHANNEL) return
        // A fresh QUERY_TIME answer ends any "adjusting the dash clock" hint from the last session.
        ClockLab.resyncBusyUntil = 0L
        ClockLab.resyncGaveUp = false
        ConnectionState.refresh()
        val askedAfterMs = if (ctrlSelectedAt > 0) System.currentTimeMillis() - ctrlSelectedAt else -1L
        val slow = beatBeforeTime
        ClockLab.lastQueryTimeAfterMs = askedAfterMs
        ClockLab.lastBeatFirst = slow
        // v2.5 · Was this connection rebuilt by a resync (automatic or the rider's)? Then a late ask
        // means that resync didn't help; two in a row and the dash looks stuck for this boot.
        val afterResync = reconnectFromResync
        reconnectFromResync = false
        if (!slow) {
            slowAfterResync = 0
            ClockLab.resyncStuck = false
        } else if (afterResync) {
            slowAfterResync++
        }
        val upNow = if (dashInfoAtEpochMs > 0L) {
            DashBoot.fmtSeconds(DashBoot.uptimeNowMs(dashUptimeAtInfoMs, dashInfoAtEpochMs, System.currentTimeMillis()))
        } else null
        log("[CLOCK] QUERY_TIME after ${askedAfterMs} ms from CAR_CTRL · our heartbeat before it: ${if (slow) "yes" else "no"} · dash up ${if (upNow != null) "~$upNow" else "?"} · " +
            "connection $connsThisBoot of this boot · resyncs this boot $resyncsThisBoot/$MAX_RESYNCS_PER_BOOT")
        val reason: String = when (mode) {
            ClockResyncMode.ONCE -> {
                if (!checkSnThisSession) {
                    log("[RESYNC] once: not needed — dash skipped CHECK_SN (same-boot reconnect), " +
                        "QUERY_TIME after ${askedAfterMs}ms")
                    return
                }
                "once: first session of this dash boot (QUERY_TIME after ${askedAfterMs}ms)"
            }
            else -> {
                if (!slow) {
                    log("[RESYNC] smart: QUERY_TIME after ${askedAfterMs}ms, before any heartbeat of ours — looks good, no resync")
                    return
                }
                if (ClockLab.dashLooksStuck(slowAfterResync)) {
                    log("[RESYNC] smart: QUERY_TIME after ${askedAfterMs}ms, after our heartbeat — still late after " +
                        "$slowAfterResync resync(s) in a row this dash boot; the dash looks stuck, not dropping the link " +
                        "again. Rider: with the bike stopped, lock + unlock (or key off/on) to reboot the dash")
                    ClockLab.resyncStuck = true
                    ClockLab.resyncGaveUp = true
                    ConnectionState.refresh()
                    return
                }
                if (resyncsThisBoot >= MAX_RESYNCS_PER_BOOT) {
                    log("[RESYNC] smart: QUERY_TIME after ${askedAfterMs}ms, after our heartbeat, but already resynced " +
                        "$resyncsThisBoot× this dash boot — giving up (the rider can tap the dash clock to retry)")
                    ClockLab.resyncGaveUp = true
                    ConnectionState.refresh()
                    return
                }
                "smart: QUERY_TIME after ${askedAfterMs}ms, after our heartbeat — " +
                    "resync ${resyncsThisBoot + 1}/$MAX_RESYNCS_PER_BOOT"
            }
        }
        if (mode == ClockResyncMode.ONCE && resyncsThisBoot >= 1) return
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val delayMs = ClockLab.resyncDelayMs(
            resyncsThisBoot,
            if (lastResyncAtElapsed > 0L) nowElapsed - lastResyncAtElapsed else null,
            RESYNC_DELAY_MS,
        )
        resyncsThisBoot++
        ClockLab.resyncsThisBoot = resyncsThisBoot
        // This connection; if another one has started by the time the delay ends, the drop is stale.
        val generation = resyncGen
        log("[RESYNC] $reason — dropping the link in ${delayMs / 1000}s")
        val dropNow = {
            // Show "adjusting dash clock…" (phone + watch) until the reconnect answers QUERY_TIME again,
            // so the rider doesn't Stop/Connect by hand while it happens.
            lastResyncAtElapsed = android.os.SystemClock.elapsedRealtime()
            reconnectFromResync = true
            ClockLab.resyncBusyUntil = lastResyncAtElapsed + RESYNC_BUSY_GRACE_MS
            ConnectionState.refresh()
            val cb = onResyncRequested
            if (cb == null) log("[RESYNC] no prober hook — skipped") else cb("clock resync")
        }
        if (delayMs <= RESYNC_DELAY_MS) {
            ClockLab.resyncBusyUntil = nowElapsed + delayMs + RESYNC_BUSY_GRACE_MS
            ConnectionState.refresh()
        }
        Thread({
            try { Thread.sleep(delayMs) } catch (_: InterruptedException) { return@Thread }
            if (resyncGen != generation) {
                // Not refunded on purpose: a refund here could race the new connection's own count.
                log("[RESYNC] skipped: the link was rebuilt meanwhile (that connection gets its own check)")
                ClockLab.resyncBusyUntil = 0L
                ConnectionState.refresh()
                return@Thread
            }
            dropNow()
        }, "pxc-resync").apply { isDaemon = true }.start()
    }

    /** Log-only: place this connection on the dash's own boot timeline (`currentHUTime` = ms since dash boot). */
    private fun recordDashUptime(json: JSONObject) {
        val up = json.opt("currentHUTime") as? Number ?: return
        val uptimeMs = up.toLong()
        val now = System.currentTimeMillis()
        val bootMs = DashBoot.bootEpochMs(now, uptimeMs)
        val newBoot = DashBoot.isNewBoot(if (lastBootEpochMs > 0L) lastBootEpochMs else null, bootMs)
        lastBootEpochMs = bootMs
        dashUptimeAtInfoMs = uptimeMs
        dashInfoAtEpochMs = now
        connsThisBoot = if (newBoot) 1 else connsThisBoot + 1
        connsThisProcess++
        resyncGen++
        ClockLab.lastDashBootEpochMs = bootMs
        ClockLab.connsThisBoot = connsThisBoot
        log("[CLOCK] dash up ${DashBoot.fmtSeconds(uptimeMs)} at CLIENT_INFO · connection $connsThisBoot of this dash boot " +
            "($connsThisProcess since the app started)")
        if (newBoot) log("[CLOCK] new dash boot")
    }

    private fun onClientInfo(tag: String, frame: PxcFrame, out: java.io.OutputStream) {
        val text = frame.payload.asText()
        log("[$tag] *** CLIENT_INFO from bike *** $text")
        val json = try { JSONObject(text) } catch (e: Exception) {
            log("[$tag] CLIENT_INFO parse failed: $e"); return
        }
        lastClientInfo = json
        recordDashUptime(json)
        carHuid = json.optString("HUID").ifEmpty { json.optString("huid") }.ifEmpty { null }
        log("[$tag] carHuid=$carHuid HUName=${json.optString("HUName")} channel=${json.optString("channel")}")
        // TEST (368G DVR): EasyConn ECP_SUPPORT_FUNCTION_WEB_CAR_DVR = bit 262144 of supportFunction.
        val sf = json.optInt("supportFunction", 0)
        log("[$tag] [DVR] supportFunction=$sf webCarDvr=${(sf and 262144) != 0}")
        logClockLabBanner()

        profile = BikeProfiles.select(json, log)
        val early = BikeProfileHolder.active
        val startedSpec = BikeProfileHolder.aaVideo  // what Android Auto actually started / negotiated with
        // Keep a measured landscape panel (e.g. 800MT 1280×576) when CLIENT_INFO scoring would
        // flip to the near-square 800NK Advanced profile — that mis-route resized touch/margins
        // mid-session while AA stayed on the landscape stream (connect/drop flaps in field logs).
        val earlyPanel = early.panelSize
        val earlyIsWide = earlyPanel != null && earlyPanel.first >= earlyPanel.second * 3 / 2
        if (earlyIsWide && profile === Cfdl26NkTouchProfile) {
            log("[$tag] keeping landscape QR/measured profile '${early.name}' " +
                "(CLIENT_INFO preferred '${profile.name}' but panel ${earlyPanel!!.first}x${earlyPanel.second} is wide)")
            profile = early
        }
        if (early !== profile) {
            log("[$tag] profile refined from QR guess '${early.name}' → CLIENT_INFO '${profile.name}' " +
                "(AA already started at the QR-guess resolution)")
        }
        BikeProfileHolder.active = profile  // authoritative; QR modelId was only the early hint
        // Android Auto's video surface + decoder buffer were sized when AA started (from the QR guess)
        // and CANNOT be resized mid-session. If the refined profile wants a different resolution and no
        // explicit override is in effect, pin the spec to what AA is really running: otherwise the
        // compositor scales the live source (e.g. 800x480) as if it were the profile's (e.g. 720x1280),
        // producing a wildly wrong draw rect and a picture the dash rejects — which drops the link every
        // few seconds (the connect/drop flap). Known/consistent bikes hit no-op here.
        if (BikeProfileHolder.aaVideoOverride == null && BikeProfileHolder.aaVideo != startedSpec) {
            BikeProfileHolder.aaVideoOverride = startedSpec
            log("[$tag] pinned AA video to ${startedSpec.width}x${startedSpec.height} " +
                "(can't resize mid-session; refined profile wanted ${profile.aaVideo.width}x${profile.aaVideo.height})")
        }
        log("[$tag] *** BikeProfile selected: ${profile.name} ***")

        val reply = profile.buildClientInfoReply(json, carHuid, phoneUuid)
        // Clock lab, "like the official app": that app does not name this key at all.
        if (officialClockLab(json.optString("channel"), ClockLab.query)) reply.remove("supportSyncCorrectTime")
        touchExpected = json.optBoolean("supportScreenTouch", false) && reply.optBoolean("supportScreenTouch", false)
        // 14 Nov (GPX DZ2: "touch doesn't work"): one line says what the dash declared and what we told it, so a log
        // alone tells "no touch panel / not enabled" from "we never asked for touch". Touch frames log as [..] TOUCH DOWN/UP.
        log("[TOUCH] dash declares supportScreenTouch=${json.optBoolean("supportScreenTouch", false)} " +
            "supportHID=${json.optBoolean("supportHID", false)} · phone replies supportScreenTouch=${reply.optBoolean("supportScreenTouch", false)} " +
            "(force touch ${if (BikeProfileHolder.forceTouch) "on" else "off"}, no-touch ${if (BikeProfileHolder.forceNonTouch) "on" else "off"})")
        log("[$tag] → CLIENT_INFO reply ${reply.toString().take(180)}…")
        PxcFrame(PxcFrame.CMD_CLIENT_INFO_RLY, reply.toString().toByteArray(Charsets.UTF_8)).write(out)
    }

    companion object {
        /** Zontes Smart / CFDL16 dash channel (CLIENT_INFO "channel"). */
        const val ZONTES_CHANNEL = "21340"
        /**
         * Carbit Ride dashes (CLIENT_INFO "channel"). The Zontes 125M is one of them, and the only
         * one so far that joins the phone's hotspot (QR action=128); Moto Morini dashes share the
         * Carbit platform (21322/21333) but host their own Wi‑Fi.
         */
        const val ZONTES_125M_CHANNEL = "21322"
        /**
         * Zontes 368 range (G/K/E/D), also a Zontes Smart dash. A 368 with the bigger 1280×535
         * panel (HUName JCDZ34, 20 Oct 2026) took our video but kept showing its QR screen: it gets
         * the same session messages the official app sends (APPSTATUS, CHECK_SN_RESULT on CAR_DATA)
         * and the time answer. No automatic clock resync on it yet.
         */
        const val ZONTES_368_CHANNEL = "21334"

        /**
         * Zontes 350D and 350E (channel 21313, QR modelId 21313, Wi‑Fi Direct): Zontes Smart dashes with
         * the same session messages as the 368 (APPSTATUS, CHECK_SN_RESULT on CAR_DATA) and the time
         * answer. Confirmed on a 350D (build 434) and a 350E (build 408), 4 Nov 2026. No automatic clock
         * resync on it. The name keeps "350E" for history; it covers both models.
         */
        const val ZONTES_350E_CHANNEL = "21313"

        /**
         * Zontes 350E with a JCDZ21 dash (channel/QR modelId 21321, Wi‑Fi Direct QR action=8, 1024×464;
         * Salvador, 8 Nov 2026): link and video worked but the dash kept its QR — no APPSTATUS and an empty
         * HU_QUERY_TIME, the same cause as 21313 before build 390. Gets the same session messages.
         */
        const val ZONTES_350E_JCDZ21_CHANNEL = "21321"

        /**
         * Zontes T350X (2023 dash, HUName ZHKJ08, sdk 0.9.19.1, 20 Oct 2026): links CAR_CTRL and
         * CAR_DATA, then only polls 0x10430 / 0x10630 every 2 s and never opens the media ports —
         * like the 368 that kept its QR on screen. Give it the official app's session messages.
         */
        const val ZONTES_T350X_CHANNEL = "34808"

        /**
         * Dashes that get the Zontes clock fix (APPSTATUS loop, CHECK_SN_RESULT on CAR_DATA and the
         * time JSON in 0x10451): the 21340 family, and the Zontes 125M — channel 21322 on the phone's
         * hotspot. Other Carbit dashes keep the old path: upstream 2.0.12 sent a filled 0x10451 to
         * every dash and some (X-Cape, Voge, QJ…) jumped hours.
         */
        fun clockFixDash(channel: String?, phoneHotspotDash: Boolean): Boolean {
            val ch = channel?.trim().orEmpty()
            return ch == ZONTES_CHANNEL || ch == ZONTES_368_CHANNEL || ch == ZONTES_350E_CHANNEL || ch == ZONTES_350E_JCDZ21_CHANNEL ||
                ch == ZONTES_T350X_CHANNEL ||
                (ch == ZONTES_125M_CHANNEL && phoneHotspotDash)
        }
        /**
         * Portrait Voge dash (channel 37504). On connecting, its clock hour goes to 00 and the minutes stay
         * (several riders, Android and iPhone, Dec 2026), whatever we answer to QUERY_TIME. With the app closed
         * and only Bluetooth it stays right, so it is our session. See [vogeDash] for what keeps it.
         */
        const val VOGE_PORTRAIT_CHANNEL = "37504"
        fun isVoge(channel: String?): Boolean = channel?.trim() == VOGE_PORTRAIT_CHANNEL

        /**
         * QJ 125 dash. Its clock sometimes shows 00:00 once the app is closed (two riders, Dec 2026). It asks the time in some
         * connections only, 2 of the 9 we have logs of, and 12 and 109 ms before that our CHECK_SN_RESULT had left on CAR_CTRL,
         * which on the Voge is enough to lose the hour; no heartbeat had. So it gets the Voge's session: a Clock lab option in
         * 3.1 test builds, the default since 7 good connections of 7 on a QJ (27 Dec 2026). [ClockQueryMode.PLAIN] takes it away.
         * Unlike the Voge it sends no heartbeat of its own: if it hangs up, that is why. A Voge with this dash exists (its log
         * of 29 Nov 2026: the time JSON alone, with our CHECK_SN_RESULT on CAR_CTRL, left it at 0:00); not tried on it.
         */
        const val QJ_CHANNEL = "37501"

        /** How long the first heartbeat waits for the time question. The slowest dash asked after 3.7 s; the 800NK hangs up after ~7 s of silence. */
        const val FIRST_BEAT_CAP_MS = 5_000L

        /** Pure: our first heartbeat has to wait for the dash's time question ([holdFirstBeat]). */
        fun holdsFirstBeat(channel: String?, timeAsked: Boolean, sinceCtrlMs: Long): Boolean =
            channel?.trim() == ZONTES_CHANNEL && !timeAsked && sinceCtrlMs in 0 until FIRST_BEAT_CAP_MS

        /** Pure: this dash gets the session of [ClockQueryMode.OFFICIAL]: chosen in the Clock lab, or the 37501's default. */
        fun officialClockLab(channel: String?, query: ClockQueryMode): Boolean = when (query) {
            ClockQueryMode.OFFICIAL -> isVoge(channel) || isQj(channel)
            ClockQueryMode.EMPTY -> isQj(channel)
            else -> false
        }
        fun isQj(channel: String?): Boolean = channel?.trim() == QJ_CHANNEL

        /**
         * Pure: how to answer QUERY_TIME. The default (EMPTY), PLAIN, and OFFICIAL on a dash it is not for, send
         * the Zontes JSON to the clock-fix dashes, the standard one to the portrait Voge and an empty ack to the
         * rest, except that the default is OFFICIAL on the 37501; other lab choices are kept.
         */
        fun queryModeFor(channel: String?, query: ClockQueryMode, phoneHotspotDash: Boolean): ClockQueryMode = when {
            officialClockLab(channel, query) -> ClockQueryMode.OFFICIAL
            query != ClockQueryMode.EMPTY && query != ClockQueryMode.OFFICIAL && query != ClockQueryMode.PLAIN -> query
            clockFixDash(channel, phoneHotspotDash) -> ClockQueryMode.ZONTES
            isVoge(channel) -> ClockQueryMode.STANDARD
            else -> ClockQueryMode.EMPTY
        }

        /** Master switch for the Zontes APPSTATUS loop. */
        const val APPSTATUS_ENABLED = true
        const val APPSTATUS_FOREGROUND = 0x20020      // ECP_P2C_APPSTATUS_FOREGROUND
        const val APPSTATUS_BACKGROUND = 0x20030      // ECP_P2C_APPSTATUS_BACKGROUND
        private const val TOUCH_FLAG_WAIT_MS = 30_000

        /** Touches received this session; the touch-flag probe only acts on a dash that sent none. */
        @Volatile var touchesThisSession = 0
        @Volatile var touchFlagSentAt = 0L

        /** Called for every touch frame from the dash. */
        fun noteTouch(log: (String) -> Unit) {
            touchesThisSession++
            if (touchesThisSession == 1 && touchFlagSentAt > 0L) {
                log("[TOUCH] first touch arrived ${(System.currentTimeMillis() - touchFlagSentAt) / 1000} s after the accessibility flag")
            }
        }
        const val APPSTATUS_SCREEN_LOCKED = 0x20040   // ECP_P2C_APPSTATUS_SCREEN_LOCKED
        const val APPSTATUS_SCREEN_UNLOCKED = 0x20050 // ECP_P2C_APPSTATUS_SCREEN_UNLOCKED
        /**
         * Zontes clock fix, part 2/2: the official app acks CHECK_SN (0x103e1) on the socket it came
         * in on (C2P / CAR_CTRL) but writes 0x201C0 CHECK_SN_RESULT on the P2C (CAR_DATA) socket —
         * "process >>>> 0x000201C0" is logged by its PXCForCar-P2C thread. The dash then acks with
         * 0x201c1 on CAR_DATA. Gated to channel 21340; other bikes keep the old path.
         */
        const val CHECK_SN_RESULT_ON_CAR_DATA = true
        /** Clock resync: wait after QUERY_TIME before dropping the link. Was 10 s (arbitrary); at
         *  10 s riders saw 00:00 and reconnected by hand first, so try 3 s (field test Oct 2026). */
        const val RESYNC_DELAY_MS = 3_000L
        /** How long after the drop the "adjusting clock" hint may stay up waiting for the reconnect. */
        const val RESYNC_BUSY_GRACE_MS = 12_000L
        /** 2.3's SMART threshold; the live value is [ClockLab.smartThresholdMs] (v2.4 test). */
        const val SLOW_QUERY_TIME_MS = 2_000L
        const val MAX_RESYNCS_PER_BOOT = 3

        /**
         * Resyncs done in the current dash boot (reset by the CHECK_SN of a new boot, and by a
         * manual Connect: once the automatic budget was spent, a rider's Stop + Connect used to get
         * no resync at all and could stay at 00:00 — field log 8 Oct 2026).
         */
        @Volatile private var resyncsThisBoot = 0
        /** elapsedRealtime of the last automatic resync drop of this boot (0 = none). */
        @Volatile private var lastResyncAtElapsed = 0L
        /** Bumped on every new dash connection and on a manual Connect: a deferred resync drop checks it. */
        @Volatile private var resyncGen = 0

        // Log-only dash boot tracking (CLIENT_INFO currentHUTime = ms since the dash booted).
        @Volatile private var dashUptimeAtInfoMs = 0L
        @Volatile private var dashInfoAtEpochMs = 0L
        @Volatile private var lastBootEpochMs = 0L
        @Volatile private var connsThisBoot = 0
        @Volatile private var connsThisProcess = 0

        /** Late QUERY_TIMEs in a row on connections a resync rebuilt (this dash boot). */
        @Volatile private var slowAfterResync = 0
        /** The next connection comes from a resync drop (automatic or the rider's button). */
        @Volatile private var reconnectFromResync = false

        /** The rider pressed Connect: give the clock fix its full budget again. */
        fun resetResyncBudget() {
            resyncsThisBoot = 0
            lastResyncAtElapsed = 0L
            resyncGen++
            slowAfterResync = 0
            reconnectFromResync = false
            ClockLab.resyncsThisBoot = 0
            ClockLab.resyncStuck = false
        }

        /**
         * v2.5 · The rider tapped the dash clock: cancel any automatic resync still waiting (17 Nov 2026,
         * 125X: a pending automatic drop fired 1.5 s after the rider's, right as the link came back) and
         * mark the next connection as a resync one so a late ask still counts towards "stuck".
         */
        fun onManualResync() {
            resyncGen++
            reconnectFromResync = true
            ClockLab.resyncStuck = false
        }
    }

    private fun sockId(s: Socket?): String =
        if (s == null) "sock=null" else "sock=${s.inetAddress?.hostAddress}:${s.port}→:${s.localPort}"

    private fun chanOf(s: Socket): String = when (s) {
        carDataSocket -> "CAR_DATA"
        carCtrlSocket -> "CAR_CTRL"
        else -> "other"
    }

    private fun onCheckSn(tag: String, frame: PxcFrame, socket: Socket) {
        val out = socket.getOutputStream()
        checkSnThisSession = true
        resyncsThisBoot = 0
        lastResyncAtElapsed = 0L
        slowAfterResync = 0
        reconnectFromResync = false
        ClockLab.resyncsThisBoot = 0
        ClockLab.resyncStuck = false
        val text = frame.payload.asText()
        log("[$tag] CHECK_SN from bike on ${chanOf(socket)} ${sockId(socket)}: $text")
        val sn = try { JSONObject(text).optString("sn") } catch (e: Exception) { "" }
        // ack the request frame on the socket it arrived on
        PxcFrame(PxcFrame.CMD_CHECK_SN_ACK, ByteArray(0)).write(out)
        // send the result
        val result = JSONObject().apply {
            put("isOk", true)
            put("errCode", 0)
            put("errMsg", "")
            put("id", sn)
            put("client_set", "easy_conn")
        }
        val body = result.toString().toByteArray(Charsets.UTF_8)
        val zontes = officialSession(lastClientInfo?.optString("channel"))
        if (vogeDash()) { sendVogeSnResult(tag, body, sn); return }
        val p2c = carDataSocket
        if (CHECK_SN_RESULT_ON_CAR_DATA && zontes && p2c != null && !p2c.isClosed) {
            val where = if (p2c === socket) "CAR_DATA (same socket)" else "CAR_DATA (P2C, like official)"
            // Log sn= (not the JSON "id") so LogRedactor masks the dash serial like everywhere else.
            log("[$tag] → CHECK_SN_RESULT via $where ${sockId(p2c)} isOk=true sn=$sn")
            try {
                PxcFrame(PxcFrame.CMD_CHECK_SN_RESULT, body).write(p2c.getOutputStream())
                return
            } catch (e: Exception) {
                log("[$tag] CAR_DATA write failed (${e.javaClass.simpleName}: ${e.message}) — falling back to incoming socket")
            }
        } else if (CHECK_SN_RESULT_ON_CAR_DATA && zontes) {
            log("[$tag] no open CAR_DATA socket yet — CHECK_SN_RESULT on incoming socket")
        }
        log("[$tag] → CHECK_SN_RESULT isOk=true sn=$sn")
        PxcFrame(PxcFrame.CMD_CHECK_SN_RESULT, body).write(out)
    }

    /** CHECK_SN_RESULT for a [vogeDash]: on CAR_DATA or not at all, never on CAR_CTRL. */
    private fun sendVogeSnResult(tag: String, body: ByteArray, sn: String) {
        Thread({
            try {
                var waited = 0
                while (carDataSocket?.isClosed != false && waited < 5000) { Thread.sleep(50); waited += 50 }
                val data = carDataSocket?.takeIf { !it.isClosed }
                if (data == null) {
                    log("[$tag] no CAR_DATA after $waited ms, CHECK_SN_RESULT not sent (never on CAR_CTRL)")
                } else {
                    PxcFrame(PxcFrame.CMD_CHECK_SN_RESULT, body).write(data.getOutputStream())
                    log("[$tag] → CHECK_SN_RESULT via CAR_DATA ${sockId(data)} after $waited ms isOk=true sn=$sn")
                }
            } catch (e: Exception) {
                log("[$tag] CHECK_SN_RESULT on CAR_DATA failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        }, "pxc-voge-sn").apply { isDaemon = true }.start()
    }
}

private fun ByteArray.asText(): String =
    if (isEmpty()) "" else try { String(this, Charsets.UTF_8) } catch (e: Exception) { "<${size}b>" }
