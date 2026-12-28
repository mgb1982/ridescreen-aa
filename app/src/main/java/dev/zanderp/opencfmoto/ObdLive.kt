// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * v2.4 · continuous read-only reading of the ECU through the ELM327 the rider chose in Help → OBD
 * ([AppSettings.obdLiveAdapter]). Runs while the projection service is alive and feeds [latest]; the
 * engine state ([engineRunning]) is taken from the real RPM instead of guessing it from the battery.
 *
 * Same rules as [ObdProbe]: only AT setup, mode 01 and 03 ever leave the phone ([ObdProbe.SAFE] is
 * checked before every send), nothing is cleared or written, and no VIN or adapter address is logged.
 * One reader at a time: the Help test stops it first and starts it again afterwards.
 *
 * Shares the phone's Bluetooth radio with the PKE keyless box (BLE): while [PkeUnlock.holdingBox] the
 * reader closes its link and waits, so lock / unlock / seat / fuel cap commands find the box (1 Nov 2026,
 * actions failed with the reader on). With the contact off it keeps one idle link instead of reconnecting.
 */
@SuppressLint("MissingPermission")
object ObdLive {
    class Snapshot(
        val rpm: Double?, val speed: Double?, val coolant: Double?, val throttle: Double?, val atMs: Long,
        val volt: Double? = null, val load: Double? = null, val intake: Double? = null, val baro: Double? = null,
        val absoluteLoad: Double? = null, val relativeThrottle: Double? = null,
        /** Epoch clock for matching the GPS route and camera clips; atMs stays monotonic for freshness. */
        val wallTimeMs: Long = System.currentTimeMillis(),
        /** When [speed] was really read (monotonic); [atMs] is when the snapshot was made, with values carried over. */
        val speedAtMs: Long = atMs,
    ) {
        /** The same reading without the speed (it got too old to count as one). */
        fun withoutSpeed() = Snapshot(
            rpm, null, coolant, throttle, atMs, volt, load, intake, baro, absoluteLoad, relativeThrottle, wallTimeMs, speedAtMs,
        )

        fun asTripSample() = ObdTripSample(
            wallTimeMs, rpm, speed, coolant, throttle, volt, load, intake, baro, absoluteLoad, relativeThrottle,
        )
    }

    private val WANT = listOf(0x0C, 0x0D, 0x05, 0x42, 0x04, 0x0F, 0x33, 0x43, 0x45)   // rpm, speed, coolant, voltage, load, intake, baro, abs load, (relative) throttle
    private const val FRESH_MS = 5_000L
    /** A speed this old (since it was read) is no longer given as a reading: consumers get null instead. */
    internal const val SPEED_FRESH_MS = 2_000L

    /**
     * The speed of a new snapshot and when it was read: the new one, or the previous one while it is not older than
     * [SPEED_FRESH_MS] (the speed PID may skip a round), else none. Before, the last speed was repeated for as long
     * as the other PIDs kept answering and every consumer took it for a fresh one.
     */
    internal fun carrySpeed(newSpeed: Double?, prevSpeed: Double?, prevSpeedAtMs: Long, now: Long): Pair<Double?, Long> = when {
        newSpeed != null -> newSpeed to now
        prevSpeed != null && now - prevSpeedAtMs <= SPEED_FRESH_MS -> prevSpeed to prevSpeedAtMs
        else -> null to 0L
    }

    /** The same, but a 0 known to be false ([ObdZeroSpeed]) is no speed, and neither is the one before it. */
    internal fun speedOf(got: Double?, prev: Snapshot?, zero: ObdZeroSpeed, now: Long): Pair<Double?, Long> =
        if (zero.stuck) null to 0L else carrySpeed(got, prev?.speed, prev?.speedAtMs ?: 0L, now)

    private const val ENGINE_ON_RPM = 400.0
    private const val RETRY_MIN_MS = 5_000L
    private const val FIX_EVERY_MS = 1_000L
    /** A fix worse than this proves nothing about the speed (the trip recorder's own limit). */
    private const val FIX_MAX_ERROR_M = 35f
    /** With the contact off the link stays open and the ECU is asked again this often (no reconnects). */
    private const val CONTACT_POLL_MS = 10_000L

    /** How one round of [WANT] is asked; chosen by timing at the start of each connection. */
    internal enum class Mode(val label: String) { SINGLE("one PID per request"), SINGLE_COUNT("one PID, response count"), MULTI("all PIDs in one request") }

    @Volatile var latest: Snapshot? = null
        private set
    @Volatile private var worker: Thread? = null
    @Volatile private var stopFlag = false

    /** A reader thread stops when asked or when it is no longer the current [worker] (a quick
     *  stop() + start() resets [stopFlag]; the old thread must not keep using the adapter). */
    private fun stopping(): Boolean = stopFlag || worker !== Thread.currentThread()
    @Volatile private var engine: Boolean? = null
    /** Peak-held cap for the displayed relative throttle ([ThrottleScale]); loaded at reader start. */
    @Volatile private var throttleCap = ThrottleScale.DEFAULT_CAP
    @Volatile private var throttleCapSaved = ThrottleScale.DEFAULT_CAP
    private var throttleCapSavedAt = 0L
    /** Guards read-modify-write of [throttleCap] / [throttleCapSaved] between the reader loop and [resetThrottleCap]. */
    private val capLock = Any()
    /** Last raw PID 0x45 value, kept for the log line. */
    @Volatile private var rawRelThrottle: Double? = null
    private var appCtx: Context? = null
    private val throttlePeak = ThrottlePeak()
    private var peakLogAt = 0L
    @Volatile private var yieldedToPke = false
    /** Set by AndroidAutoService while the bike's link is lost but Android Auto is not parked yet (grace). */
    @Volatile var linkLost = false

    /** Failed links in a row to the saved address (adapter no longer paired); reset by any good link. */
    @Volatile private var unpairedFailures = 0
    /** The rider was already told to pair the adapter again; once per streak of failures. */
    @Volatile private var repairWarned = false
    private var bondRx: BroadcastReceiver? = null

    private fun log(s: String) = LogBus.log("[OBD] $s")

    private fun warnRepair(ctx: Context) {
        repairWarned = true
        log("live reader: asking the rider to pair the adapter again")
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(ctx.applicationContext, R.string.obd_adapter_repair, Toast.LENGTH_LONG).show() }
        }
    }

    /** Logs bond changes (state and Android's reason) of the saved adapter only, never its address. */
    private fun watchBond(app: Context) {
        if (bondRx != null) return
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                try {
                    val dev: BluetoothDevice = deviceFrom(i) ?: return
                    val saved = ObdAdapterStore.address(c) ?: return
                    if (!dev.address.equals(saved, ignoreCase = true)) return
                    val now = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
                    val before = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                    // EXTRA_REASON is hidden API: read by its string value, -1 when the broadcast has none.
                    val reason = i.getIntExtra("android.bluetooth.device.extra.REASON", -1)
                    log(ObdAdapterPolicy.bondLine(before, now, reason))
                } catch (_: SecurityException) {} catch (_: Exception) {}
            }
        }
        try {
            ContextCompat.registerReceiver(app, rx, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            bondRx = rx
        } catch (_: Exception) {}
    }

    private fun deviceFrom(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun unwatchBond() {
        val rx = bondRx ?: return
        bondRx = null
        val c = appCtx ?: return
        runCatching { c.unregisterReceiver(rx) }
    }

    /** True / false while a reading under 5 s old has an RPM; null when there is no live reading. */
    fun engineRunning(): Boolean? {
        val s = latest ?: return null
        if (SystemClock.elapsedRealtime() - s.atMs > FRESH_MS) return null
        return s.rpm?.let { engineFromRpm(it) }
    }

    internal fun engineFromRpm(rpm: Double): Boolean = rpm >= ENGINE_ON_RPM

    /** A6 · the ECU's module voltage if read under [maxAgeMs] ago, else null. */
    fun freshVolt(maxAgeMs: Long = PkeLivePolicy.OBD_VOLT_FRESH_MS): Double? {
        val s = latest ?: return null
        return s.volt?.takeIf { SystemClock.elapsedRealtime() - s.atMs < maxAgeMs }
    }

    fun running(): Boolean = worker?.isAlive == true

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        val name = AppSettings.obdLiveAdapter(app) ?: return
        if (running()) return
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(app, android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            log("live reader not started: no Bluetooth permission")
            return
        }
        stopFlag = false
        appCtx = app
        unpairedFailures = 0
        repairWarned = false
        watchBond(app)
        throttleCap = AppSettings.throttleCap(app)
        throttleCapSaved = throttleCap
        throttleCapSavedAt = SystemClock.elapsedRealtime()
        rawRelThrottle = null
        throttlePeak.take()
        peakLogAt = SystemClock.elapsedRealtime()
        val t = Thread({ loop(app, name) }, "obd-live")
        t.isDaemon = true
        worker = t
        t.start()
    }

    /** Stops the reader; [wait] (off the main thread only) holds up to 3 s so the adapter is free to reopen. */
    fun stop(wait: Boolean = false) {
        val t = worker ?: return
        stopFlag = true
        unwatchBond()
        t.interrupt()
        if (wait) runCatching { t.join(3_000) }
        worker = null
        latest = null
        saveThrottleCap(force = true)
        setEngine(null)
    }

    /** Persists the cap only when it changed, at most every [ThrottleScale.SAVE_EVERY_MS] unless [force]. */
    private fun saveThrottleCap(force: Boolean = false) = synchronized(capLock) {
        val c = appCtx ?: return@synchronized
        val cap = throttleCap
        if (cap == throttleCapSaved) return@synchronized
        val now = SystemClock.elapsedRealtime()
        if (!force && now - throttleCapSavedAt < ThrottleScale.SAVE_EVERY_MS) return@synchronized
        runCatching { AppSettings.setThrottleCap(c, cap) }
        throttleCapSaved = cap
        throttleCapSavedAt = now
    }

    /** Cap in use: the live one while the reader runs, else the saved one for the current bike. */
    fun throttleCapNow(ctx: Context): Double =
        if (worker != null) throttleCap else AppSettings.throttleCap(ctx.applicationContext)

    /** Back to [ThrottleScale.DEFAULT_CAP] for the current bike; the reader loop keeps raising it from there. */
    fun resetThrottleCap(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(capLock) {
            val old = throttleCapNow(app)
            val fresh = ThrottleScale.resetValue()
            throttleCap = fresh
            runCatching { AppSettings.setThrottleCap(app, fresh) }
            throttleCapSaved = fresh
            throttleCapSavedAt = SystemClock.elapsedRealtime()
            log(ThrottleScale.resetLine(old))
        }
    }

    private fun setEngine(now: Boolean?) {
        if (now == engine) return
        engine = now
        PkeBattery.onEngineChanged?.invoke()
    }

    private fun loop(ctx: Context, adapterName: String) {
        var failures = 0
        val zero = ObdZeroSpeed(runCatching { ObdAdapterStore.zeroSpeed(ctx, adapterName) }.getOrDefault(false))
        log("live reader on for '$adapterName' (read only)")
        if (zero.stuck) log("live reader: last time this bike's speed was a 0 that never moved — the phone's until it gives one")
        while (!stopping()) {
            if (pkeBusy()) { waitForPke(); continue }
            yieldedToPke = false
            val ok = try { session(ctx, adapterName, zero) } catch (e: InterruptedException) { break } catch (e: Exception) { log("live reader error: $e"); false }
            if (stopping()) break
            latest = null
            setEngine(null)
            if (yieldedToPke) continue
            failures = if (ok) 0 else failures + 1
            val wait = if (ok) RETRY_MIN_MS else ObdBackoff.waitAfter(failures, projecting(), linkLost)
            if (failures == 5) log("live reader: adapter not reachable 5 times in a row (bike off?) · trying less often")
            if (!backoff(wait) && stopping()) break
        }
        log("live reader off")
    }

    private fun pkeBusy(): Boolean = runCatching { PkeUnlock.holdingBox }.getOrDefault(false)

    /** Waits (radio free) until the keyless box is released, plus a short grace so the box isn't raced. */
    private fun waitForPke() {
        log("live reader: paused while the keyless box is in use")
        while (!stopping() && pkeBusy()) {
            try { Thread.sleep(250) } catch (_: InterruptedException) { return }
        }
        try { Thread.sleep(1_000) } catch (_: InterruptedException) { return }
        if (!stopping()) log("live reader: resuming")
    }

    private fun projecting(): Boolean = ConnectionState.phase == Phase.STREAMING

    /**
     * Waits [ms] before the next try, in small steps, so a stop() or a keyless-box command is not
     * held up. A long wait (bike was off) is cut to [ObdBackoff.PROJECTING_MAX_MS] once projection
     * starts: the bike is on again and the adapter should have power. False like [idle].
     */
    private fun backoff(ms: Long): Boolean {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < ms) {
            if (stopping()) return false
            if (pkeBusy()) { yieldedToPke = true; return false }
            if (ObdBackoff.cutShort(SystemClock.elapsedRealtime() - start, projecting(), linkLost)) return true
            try { Thread.sleep(250) } catch (_: InterruptedException) { return false }
        }
        return true
    }

    /** Sleeps [ms] in small steps; false if the reader is stopping or the keyless box needs the radio. */
    private fun idle(ms: Long): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (stopping()) return false
            if (pkeBusy()) { yieldedToPke = true; return false }
            try { Thread.sleep(250) } catch (_: InterruptedException) { return false }
        }
        return true
    }

    /** When the phone's position was last looked at, for [judgeSpeed]. */
    private var fixAskedAt = 0L

    /** Is the bike's 0 a real one? The GPS says: looked at once a second at most, and only while the answer is a 0 in doubt. */
    private fun judgeSpeed(ctx: Context, zero: ObdZeroSpeed, kmh: Double?, now: Long) {
        val before = zero.stuck
        zero.onObd(kmh, now)
        if (zero.wantsFix(now) && now - fixAskedAt >= FIX_EVERY_MS) {
            fixAskedAt = now
            phoneSpeed(ctx)?.let { (gps, at) -> zero.onGps(gps, at, now) }
        }
        if (zero.stuck == before) return
        log(if (zero.stuck) "live reader: the bike answers speed 0 while the GPS sees it moving — the phone's speed from now on"
            else "live reader: the bike gives a speed after all — back to it")
        runCatching { ObdAdapterStore.setZeroSpeed(ctx, zero.stuck) }
    }

    /** The phone's own speed (km/h) and when it was measured, from a fix good enough to be believed. */
    private fun phoneSpeed(ctx: Context): Pair<Double, Long>? {
        val l = runCatching { RideExtras.lastSpeedFix(ctx) }.getOrNull() ?: return null
        if (l.hasAccuracy() && l.accuracy > FIX_MAX_ERROR_M) return null
        if (Build.VERSION.SDK_INT >= 31 && l.isMock) return null
        val error = l.speedAccuracyMetersPerSecond.takeIf { l.hasSpeedAccuracy() }
        return ObdZeroSpeed.provenKmh(l.speed, error) to l.elapsedRealtimeNanos / 1_000_000L
    }

    /** One connection: true if it ran and was lost after reading, false if it never got going. */
    private fun session(ctx: Context, adapterName: String, zero: ObdZeroSpeed): Boolean {
        val bt = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (bt == null || !bt.isEnabled) return false
        val paired = runCatching { bt.bondedDevices.firstOrNull { runCatching { it.name }.getOrNull() == adapterName } }.getOrNull()
        val saved = runCatching { ObdAdapterStore.addressFor(ctx, adapterName) }.getOrNull()
        val pick = ObdAdapterPolicy.pick(paired != null, saved)
        // 3.1 · Android may erase the pairing of a clone adapter (Vlink on Android 17): then the saved address is tried without a bond.
        val dev: BluetoothDevice = when (pick) {
            ObdAdapterPolicy.Pick.PAIRED_BY_NAME -> paired!!
            ObdAdapterPolicy.Pick.SAVED_ADDRESS ->
                runCatching { bt.getRemoteDevice(saved!!) }.getOrNull()
                    ?.also { log("live reader: '$adapterName' is not paired any more · trying the saved adapter") }
            ObdAdapterPolicy.Pick.NONE -> null
        } ?: run {
            log("live reader: '$adapterName' is not paired any more")
            if (ObdAdapterPolicy.shouldWarn(ObdAdapterPolicy.Pick.NONE, 0, repairWarned)) warnRepair(ctx)
            return false
        }
        val bonded = pick == ObdAdapterPolicy.Pick.PAIRED_BY_NAME || runCatching { dev.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
        runCatching { bt.cancelDiscovery() }
        val link = runCatching { ObdProbe.connectLink(dev, bonded, runCatching { ObdAdapterStore.link(ctx) }.getOrNull()) }.getOrNull()
        if (link == null) {
            if (pick == ObdAdapterPolicy.Pick.SAVED_ADDRESS) {
                unpairedFailures++
                if (ObdAdapterPolicy.shouldWarn(pick, unpairedFailures, repairWarned)) warnRepair(ctx)
            }
            return false
        }
        val socket = link.first
        unpairedFailures = 0
        repairWarned = false
        try {
            if (ObdAdapterStore.save(ctx, adapterName, dev.address, link.second)) log("saved adapter")
        } catch (_: SecurityException) {} catch (_: Exception) {}
        val stats = ObdExtras.Stats()   // every PID read on this connection, for the closing "ranges" line
        try {
            val elm = ObdProbe.Elm(socket.inputStream, socket.outputStream)
            elm.cmd("ATZ", 3_000)
            for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) elm.cmd(c)
            // The first request makes the adapter search for the protocol; the ECU answers only with contact on.
            var first = elm.cmd("0100", 12_000)
            if (ObdDecode.supported(first, 0x00).isEmpty()) {
                log("live reader: the ECU didn't answer (contact off?) · asking again every ${CONTACT_POLL_MS / 1000} s on the same link")
                elm.verbose = false
                var asked = 0
                while (ObdDecode.supported(first, 0x00).isEmpty()) {
                    if (!idle(CONTACT_POLL_MS)) return true
                    // Every third try the adapter starts over: on the ride of 14 Dec 2026 it lost the ECU with
                    // the engine running and, left searching, never found it again for the rest of the ride.
                    if (++asked % 3 == 0) {
                        elm.cmd("ATZ", 3_000)
                        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) elm.cmd(c)
                    }
                    first = elm.cmd("0100", if (asked % 3 == 0) 12_000 else 8_000)
                }
                elm.verbose = true
                log("live reader: the ECU answers now")
            }
            // Module voltage (0x42) sits in the third block: walk the support bitmaps 00 → 20 → 40.
            val base = ObdDecode.supported(first, 0x00)
            val supported = HashSet<Int>(base)
            if (0x20 in base) {
                val s20 = ObdDecode.supported(elm.cmd("0120", 4_000), 0x20)
                supported += s20
                if (0x40 in s20) supported += ObdDecode.supported(elm.cmd("0140", 4_000), 0x40)
            }
            // For comparing adapters: the PID list comes from the ECU (it is the same with any adapter), the protocol
            // and the speed come from the adapter. Only a read-only AT query; no secrets in either line.
            log("live reader: the ECU lists ${supported.count { it % 0x20 != 0 }} PIDs: " +
                supported.filter { it % 0x20 != 0 }.sorted().joinToString(" ") { "%02X".format(it) })
            val protocol = elm.cmd("ATDP").trim()
            if (protocol.isNotEmpty()) log("live reader: protocol $protocol")
            val pids = WANT.filter { it in supported }
            if (0x0C !in pids) { log("live reader: the ECU doesn't offer RPM"); return false }
            val mode = pickMode(elm, pids)
            elm.verbose = false   // from here on only summaries: a live reader must not flood the log
            log("live reader: reading ${pids.joinToString(", ") { ObdDecode.pid(it)!!.name }} · ${mode.label}")
            val countSuffix = if (mode == Mode.SINGLE_COUNT) "1" else ""
            if (!readOnceInfo(ctx, elm, supported, stats, countSuffix)) { if (pkeBusy()) yieldedToPke = true; return true }
            // What the engine and the wheels said, until the next speed is read: a line of the log puts it between the two.
            var seen: Glance? = null
            // Tyres, km and fuel, from what the bike's own modules say to each other (11-bit bus at 500 kbit/s only).
            val ear = if (earStrikes < EAR_STRIKES && "11/500" in protocol) BikeEar(
                elm, SystemClock::elapsedRealtime, { stopping() || pkeBusy() }, { log("live reader: $it") }, BikeBox.latest,
                glances = glanceStrikes < EAR_STRIKES,
                onGlance = { box, since -> seen = Glance(latest?.speed, latest?.speedAtMs ?: 0L, latest?.rpm, box.busAtMs(0x12C)?.takeIf { it >= since } ?: since, box.busText(since)) },
            ) { BikeBox.latest = it } else null
            // Revs and speed without asking, on the bikes that say them by themselves; it hears the modules too, so [ear] waits.
            var fuelAt = 0L; var tripAt = 0L
            FuelUse.latest.engine = FuelUse.engineLitres(BikePicker.selected(ctx), BikeMemory.lastQr(ctx)?.modelId)
            var airHeard: Double? = null
            val fast = if (ear != null && glanceStrikes < EAR_STRIKES && AppSettings.obdListen(ctx)) BikeFast(
                elm, SystemClock::elapsedRealtime, { stopping() || pkeBusy() || !dashboardVisible() }, { log("live reader: $it") },
                { BikeBox.latest }, { BikeBox.latest = it },
            ) { h ->
                val prev = latest
                val (speed, speedAt) = speedOf(h.kmh, prev, zero, h.atMs)
                val s = Snapshot(
                    h.rpm, speed, prev?.coolant, prev?.throttle, h.atMs, prev?.volt, prev?.load, prev?.intake, prev?.baro, prev?.absoluteLoad,
                    h.throttleRaw?.let { ThrottleScale.scale(it, throttleCap) } ?: prev?.relativeThrottle, speedAtMs = speedAt,
                )
                latest = s
                if (h.atMs - fuelAt >= 250) { fuelAt = h.atMs; FuelUse.latest.add(h.atMs, airHeard, h.rpm, speed) }
                if (h.atMs - tripAt >= 250) { tripAt = h.atMs; TripLogger.current?.recordObdSample(s.asTripSample()) }
                val e = engineFromRpm(h.rpm)
                if (e != engine) log("engine ${if (e) "ON" else "OFF"} at ${"%.0f".format(h.rpm)} rpm (heard)")
                setEngine(e)
            } else null
            var air: Double? = null  // absolute load, for the fuel worked out: asked for more often than for the dashboard
            var heardSince = false   // it listened after the last good round: if none follows, that was why
            var roundMs = 0L
            val misses = ObdExtras.Misses()
            val rate = ObdExtras.Rate(SystemClock.elapsedRealtime())
            var extraStep = 0
            var round = 0
            var failed = 0
            while (!stopping()) {
                if (pkeBusy()) { yieldedToPke = true; return true }
                // While the engine runs with the dashboard on: a stretch of listening, and then a round of questions to check it.
                val listening = fast != null && fast.alive && dashboardVisible() && (fast.trusted || (latest?.rpm ?: 0.0) >= ENGINE_ON_RPM)
                if (listening) { fast!!.listen(); heardSince = true; if (stopping()) break; if (pkeBusy()) { yieldedToPke = true; return true } }
                // Once it is trusted the other one has nothing left to hear.
                if (ear != null && !(listening && fast?.trusted == true) && ear.msToWindow(roundMs) == 0L) { ear.listen(); heardSince = true; if (stopping()) break; if (pkeBusy()) { yieldedToPke = true; return true } }
                val t0 = SystemClock.elapsedRealtime()
                val got = readRound(elm, mode, pids, round, checking = listening && fast?.trusted == true)
                val now = SystemClock.elapsedRealtime()
                judgeSpeed(ctx, zero, got[0x0D], now)
                if (got.isEmpty()) {
                    if (++failed >= 5) {
                        // The engine's own frames come thick and fast: they are given up first, and the tyres go on.
                        if (heardSince && ear?.isGlancing == true) { if (++glanceStrikes == EAR_STRIKES) log("live reader: the engine stops answering after its own frames were heard · from now on, only the tyres") }
                        else if (heardSince && ++earStrikes == EAR_STRIKES) log("live reader: the engine stops answering after listening to the bike · not listening any more")
                        log("live reader: 5 empty rounds in a row — reconnecting"); return true
                    }
                    // Nothing answered: the last snapshot keeps its other values, but its speed must not stay "fresh".
                    latest?.let { s -> if (s.speed != null && now - s.speedAtMs > SPEED_FRESH_MS) latest = s.withoutSpeed() }
                } else {
                    failed = 0
                    if (listening) fast?.compare(got[0x0C], got[0x0D].takeUnless { zero.stuck }, got[0x45])
                    if (heardSince) { heardSince = false; earStrikes = 0; if (ear?.isGlancing == true) glanceStrikes = 0 }
                    got.forEach { (pid, v) -> stats.record(pid, v) }
                    val prev = latest
                    got[0x45]?.let { raw ->
                        rawRelThrottle = raw
                        synchronized(capLock) { throttleCap = ThrottleScale.nextCap(throttleCap, raw) }
                        saveThrottleCap()
                        throttlePeak.add(raw, got[0x11])
                    }
                    if (now - peakLogAt >= 60_000L) {
                        peakLogAt = now
                        throttlePeak.take()?.let { log(ThrottlePeak.line(it, throttleCap)) }
                    }
                    val relThrottle = got[0x45]?.let { ThrottleScale.scale(it, throttleCap) } ?: prev?.relativeThrottle
                    val (speed, speedAt) = speedOf(got[0x0D], prev, zero, now)
                    val snapshot = Snapshot(
                        got[0x0C], speed, got[0x05] ?: prev?.coolant,
                        got[0x11] ?: prev?.throttle, now, got[0x42] ?: prev?.volt,
                        got[0x04] ?: prev?.load, got[0x0F] ?: prev?.intake, got[0x33] ?: prev?.baro,
                        got[0x43] ?: prev?.absoluteLoad, relThrottle,
                        speedAtMs = speedAt,
                    )
                    latest = snapshot
                    seen?.let { g -> if (got[0x0D] != null) { log(g.line(got[0x0D], now, got[0x0C])); seen = null } }
                    if (ear != null) { got[0x43]?.let { air = it; airHeard = it }; FuelUse.latest.add(now, air, got[0x0C], speed) }
                    TripLogger.current?.recordObdSample(snapshot.asTripSample())
                    val rpm = got[0x0C]
                    if (rpm != null) {
                        val e = engineFromRpm(rpm)
                        if (e != engine) log("engine ${if (e) "ON" else "OFF"} at ${"%.0f".format(rpm)} rpm")
                        setEngine(e)
                    }
                }
                // One extra PID per round (rotating), outside the nine dashboard PIDs: never in the snapshot.
                if (got.isNotEmpty() && ear?.alive == true && round % 2 == 1 && 0x43 in pids) ObdDecode.value(elm.cmd("0143$countSuffix", 2_000), 0x43)?.let { air = it; airHeard = it }
                else if (got.isNotEmpty()) ObdExtras.rotatingPid(supported, misses.dead, extraStep++)?.let { readExtra(elm, it, stats, misses, countSuffix) }
                rate.onRound(got.containsKey(0x0C))
                if (rate.due(SystemClock.elapsedRealtime())) {
                    ObdExtras.extrasLine(stats)?.let { log("extras: $it") }
                    log("rate: ${rate.take(SystemClock.elapsedRealtime(), dashboardVisible())}")
                    if (fast?.trusted == true) log("live reader: ${fast.take()}")
                }
                if (round % 40 == 0) LogBus.logThrottled("obd-live", "[OBD] live: ${describe(latest)} (${now - t0} ms/round)", 60_000)
                round++
                // A5 · full rate only with the dashboard on the dash; otherwise one round every ~700 ms.
                // The wait is cut short the moment the dashboard comes up, or the keyless box needs the radio.
                val full = dashboardVisible()
                if (full != lastFull) { lastFull = full; log("live reader: ${if (full) "full rate (dashboard on the dash)" else "one round every ${ObdPace.SLOW_ROUND_MS} ms (no dashboard)"}") }
                roundMs = SystemClock.elapsedRealtime() - t0
                val gap = minOf(ObdPace.gapMs(full, roundMs), ear?.msToWindow(roundMs) ?: Long.MAX_VALUE)
                if (gap > 0 && !paceWait(gap)) { if (pkeBusy()) { yieldedToPke = true; return true } }
            }
            return true
        } finally {
            runCatching { ObdExtras.rangesLine(stats)?.let { log("ranges: $it") } }
            if (!BikeBox.latest.isEmpty) log(FuelUse.latest.line())
            runCatching { socket.close() }
        }
    }

    /** Once per connection: the fixed text PIDs and the counters (only those the ECU lists), one log line; PID 31 feeds [EcuOdoStore]. */
    private fun readOnceInfo(ctx: Context, elm: ObdProbe.Elm, supported: Set<Int>, stats: ObdExtras.Stats, countSuffix: String): Boolean {
        val fixed = ObdExtras.fixedFor(supported).mapNotNull { pid ->
            if (stopping() || pkeBusy()) return false
            ObdDecode.fixedText(pid, elm.cmd("01%02X".format(pid) + countSuffix, 2_000))?.let { pid to it }
        }
        val counters = ObdExtras.countersFor(supported).mapNotNull { pid ->
            if (stopping() || pkeBusy()) return false
            ObdDecode.value(elm.cmd("01%02X".format(pid) + countSuffix, 2_000), pid)?.let { pid to it }
        }
        counters.forEach { (pid, v) -> stats.record(pid, v) }
        ObdExtras.connectLine(fixed, counters)?.let { log("once: $it") }
        counters.firstOrNull { it.first == 0x31 }?.let { (_, v) ->
            runCatching { EcuOdoStore.onReading(ctx, v.toInt()) }.getOrNull()?.let { LogBus.log(it) }
        }
        return true
    }

    /** One rotating extra PID; its value (and the O2 sensors' fuel trim) goes to [stats], a silent PID to [misses]. */
    private fun readExtra(elm: ObdProbe.Elm, pid: Int, stats: ObdExtras.Stats, misses: ObdExtras.Misses, countSuffix: String) {
        val reply = elm.cmd("01%02X".format(pid) + countSuffix, 2_000)
        val v = ObdDecode.value(reply, pid)
        if (v != null) {
            stats.record(pid, v)
            if (pid == 0x14 || pid == 0x15) ObdDecode.mode01Data(reply, pid)?.let { d -> ObdDecode.o2Trim(d)?.let { stats.record(pid + ObdExtras.TRIM_KEY, it) } }
        }
        if (misses.record(pid, v != null)) log("live reader: PID %02X doesn't answer · not asked again on this connection".format(pid))
    }

    /** Times in a row that the engine stopped answering just after listening to the bike ([BikeEar]). */
    /** One look at the bike's own bus, with the engine's answers just before and just after, to find out what is in it. */
    internal class Glance(private val kmh: Double?, private val kmhAt: Long, private val rpm: Double?, private val at: Long, private val frames: String) {
        fun line(kmhAfter: Double?, after: Long, rpmAfter: Double?): String {
            fun n(v: Double?) = v?.let { Math.round(it).toString() } ?: "-"
            return "bus · ${n(kmh)} km/h ${at - kmhAt} ms before, ${n(kmhAfter)} km/h ${after - at} ms after · ${n(rpm)}, ${n(rpmAfter)} rpm · $frames"
        }
    }
    private var earStrikes = 0
    /** The same, while it heard the engine's own frames too: those go first. */
    private var glanceStrikes = 0
    private const val EAR_STRIKES = 2

    @Volatile private var lastFull: Boolean? = null

    private fun dashboardVisible(): Boolean = DashboardMode.wanted && (AaVideoBridge.pipeline != null || DashOnMap.live)

    /** Sleeps up to [ms] in 50 ms steps; returns early (true) if the dashboard appears, false if stopping / box busy. */
    private fun paceWait(ms: Long): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (stopping() || pkeBusy()) return false
            if (dashboardVisible()) return true
            try { Thread.sleep(50) } catch (_: InterruptedException) { return false }
        }
        return true
    }

    private fun describe(s: Snapshot?): String = if (s == null) "-" else listOfNotNull(
        s.rpm?.let { "rpm ${"%.0f".format(it)}" }, s.speed?.let { "speed ${"%.0f".format(it)}" },
        s.coolant?.let { "coolant ${"%.0f".format(it)}" }, s.relativeThrottle?.let { "throttle ${"%.1f".format(it)}" + (rawRelThrottle?.let { r -> " (raw ${"%.1f".format(r)}, cap ${"%.1f".format(throttleCap)})" } ?: "") },
        s.volt?.let { "volt ${"%.1f".format(it)}" },
    ).joinToString(" · ")

    /** One round of reads; coolant and module voltage, which barely move, only every 10th round in the one-PID modes. */
    private fun readRound(elm: ObdProbe.Elm, mode: Mode, pids: List<Int>, round: Int, checking: Boolean = false): Map<Int, Double> {
        if (mode == Mode.MULTI) {
            val cmd = "01" + pids.joinToString("") { "%02X".format(it) }
            return ObdDecode.multi(elm.cmd(cmd, 2_000), pids) ?: emptyMap()
        }
        val out = HashMap<Int, Double>()
        for (pid in pids) {
            if (!(if (checking) ObdPace.shouldCheck(pid, round) else ObdPace.shouldRead(pid, round))) continue
            val cmd = "01%02X".format(pid) + if (mode == Mode.SINGLE_COUNT) "1" else ""
            ObdDecode.value(elm.cmd(cmd, 2_000), pid)?.let { out[pid] = it }
        }
        return out
    }

    /**
     * Times three ways of asking for the same data and keeps the fastest one that returns everything:
     * plain, with the ELM327 "responses expected" digit, and all PIDs in one request. A clone that
     * doesn't like one of them simply fails that test and the plain way stays.
     */
    private fun pickMode(elm: ObdProbe.Elm, pids: List<Int>): Mode {
        var best = Mode.SINGLE
        var bestMs = Long.MAX_VALUE
        val report = ArrayList<String>()
        for (m in Mode.values()) {
            var ok = 0
            val t0 = SystemClock.elapsedRealtime()
            repeat(3) {
                val got = runCatching { readRound(elm, m, pids, 0) }.getOrDefault(emptyMap())
                if (got.keys.containsAll(pids)) ok++
            }
            val avg = (SystemClock.elapsedRealtime() - t0) / 3
            report += "${m.name} ${if (ok == 3) "$avg ms" else "failed $ok/3"}"
            if (ok == 3 && avg < bestMs) { best = m; bestMs = avg }
        }
        log("live reader: speed test · ${report.joinToString(" · ")} → ${best.name}")
        return best
    }
}

/** A6 · pure rules for the keyless box's live link (unit tested). */
internal object PkeLivePolicy {
    const val OBD_VOLT_FRESH_MS = 5_000L
    /** Voltage from the box this often when there is no OBD voltage (was 2 s). */
    const val VOLT_EVERY_MS = 5_000L
    /** Lock state at most this long apart (always also re-read after a command, in PkeUnlock). */
    const val LOCK_EVERY_MS = 30_000L
    /** The dash shows a voltage from the box for this long after it was read: some 5 missed reads, then it is missing again. */
    const val DASH_VOLT_FRESH_MS = 30_000L
    /** The dash asks for the voltage with every redraw check; this long without asking, it no longer needs it. */
    const val DASH_ASKS_MS = 15_000L
    fun useObdVolt(obdVolt: Double?): Boolean = obdVolt != null
    fun dashVolts(heard: Pair<Float, Long>?, nowMs: Long): Double? =
        heard?.takeIf { nowMs - it.second in 0 until DASH_VOLT_FRESH_MS }?.let { Math.round(it.first * 10.0) / 10.0 }
    /** [projecting]: with a picture on the dash and nothing else needing the radio. [dashAskedAt] 0: never. */
    fun wanted(projecting: Boolean, inFront: Boolean, dashAskedAt: Long, nowMs: Long): Boolean =
        projecting && (inFront || (dashAskedAt != 0L && nowMs - dashAskedAt < DASH_ASKS_MS))
    fun lockDue(msSinceLockRead: Long): Boolean = msSinceLockRead >= LOCK_EVERY_MS
}
