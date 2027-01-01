// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.text.method.ScrollingMovementMethod
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (RemotePad.consume(this, event)) return true
        return super.dispatchKeyEvent(event)
    }

    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var logPanel: View
    private lateinit var tipsPanel: View
    private lateinit var statusView: TextView
    private lateinit var statusIcon: android.widget.ImageView
    private lateinit var statusProgress: View
    private lateinit var bikeView: TextView
    private lateinit var connectBtn: Button
    private lateinit var toggleLogBtn: Button
    private lateinit var prober: EasyConnProber
    private var bleWakeUp: BleWakeUp? = null
    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    /** True when the pending QR scan should end in a Connect (Android Auto or the map, see [ConnectMode]), not in the mirror. */
    private var pendingAaStart = false
    /** Guards the "close the official CFMoto app" prompt so it shows once per error, not every redraw. */
    private var rivalPromptShown = false
    /** Guards the VPN kill-switch prompt so it shows once per error, not every redraw. */
    private var vpnPromptShown = false

    private val scanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val raw = result.data?.getStringExtra(QrScanActivity.RESULT_QR)
        if (result.resultCode != RESULT_OK || raw == null) {
            log("QR scan cancelled")
            return@registerForActivityResult
        }
        log("QR raw: ${QrData.loggableRaw(raw)}")
        val qr = QrData.parse(raw)
        if (qr == null) {
            val hint = QrData.parseFailureHint(raw)
            log("QR parse FAILED — missing ssid/pwd?" + (hint?.let { " (@${resources.getResourceEntryName(it)})" } ?: ""))
            Toast.makeText(
                this,
                getString(hint ?: R.string.main_invalid_qr),
                Toast.LENGTH_LONG,
            ).show()
            return@registerForActivityResult
        }
        log(
            "QR parsed: ssid=${qr.ssid} mac=${qr.mac} action=${qr.action} " +
                "(ap=${qr.supportsAp}, p2p=${qr.supportsP2p}, hotspot=${qr.supportsPhoneHotspot}) " +
                "modelId=${qr.modelId} sn=${qr.sn}"
        )
        // Remember this bike so the next ride is a one-tap reconnect (skips the scan entirely).
        BikeMemory.save(this, raw, qr)
        refreshBikeLabel()
        // v2.3: which bike is it? (once per bike; names it and applies known screen setups)
        BikePicker.maybeAsk(this, raw) { refreshBikeLabel() }

        if (pendingAaStart) {
            pendingAaStart = false
            startConnect(qr)
        } else {
            // Mirror path (screen projection already armed): connect straight away.
            applyProfile(qr)
            MirrorOrientationLock.apply(this)
            ConnectionState.set(Phase.JOINING_WIFI, BikeMemory.lastBikeName(this) ?: qr.ssid)
            joinWifi(qr, gateOnAaSteady = false)
            // Same as startMirrorLink: single-app capture needs the shared app visible.
            moveTaskToBack(true)
            Toast.makeText(
                this,
                getString(R.string.main_mirror_leave_shared_app),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** Pick the bike profile from the QR up front — it drives the Android Auto resolution/orientation,
     *  which must be set before AA starts. CLIENT_INFO refines it later during the PXC handshake. */
    private fun applyProfile(qr: QrData) {
        AppSettings.applyToHolder(this)
        BikeProfileHolder.active = BikeProfiles.selectByQr(qr, this)
        DashMemory.setLastDashTouch(this, BikeProfileHolder.advertisesScreenTouch)
        val userOverride = VideoPrefs.resolutionOverride(this, BikeProfileHolder.active)
        // In AUTO mode, if a previous session revealed this dash is a different orientation than the
        // profile assumes, flip AA to match. Learned from the dash's REQ_CONFIG_CAPTURE (see DashMemory).
        val autoGeo = if (userOverride == null) DashMemory.specFor(this, qr.ssid, BikeProfileHolder.active) else null
        BikeProfileHolder.aaVideoOverride = userOverride ?: autoGeo
        val spec = BikeProfileHolder.aaVideo
        BikeProfileHolder.aaContentMargins = VideoPrefs.aaMarginsFor(this, spec, qr.ssid)
        val aspectMode = VideoPrefs.matchAspectMode(this)
        val aspectNote = BikeProfileHolder.aaContentMargins.let { m ->
            when {
                m.any -> " [match-aspect ${aspectMode.name}: margins ${m.marginW}x${m.marginH}]"
                aspectMode == MatchAspectMode.OFF -> " [match-aspect OFF]"
                VideoPrefs.detectedPanelSize(this) == null -> " [match-aspect: waiting for panel size]"
                else -> " [match-aspect ${aspectMode.name}: margins 0]"
            }
        }
        val note = when {
            userOverride != null -> " (override: ${VideoPrefs.resolution(this).label})"
            autoGeo != null -> " (auto-orientation from last connect)"
            else -> ""
        }
        val touchNote = when {
            BikeProfileHolder.forceNonTouch -> " [Disable touchscreen ON — focus/knob AA]"
            BikeProfileHolder.forceTouch -> " [Force touchscreen ON — touch AA]"
            else -> ""
        }
        val ov = BikeProfileHolder.profileOverride
        val ovNote = if (ov != ProfileOverride.AUTO) " [profile override: ${ov.shortLabel}]" else ""
        log("→ bike profile (QR ssid=${qr.ssid} modelId=${qr.modelId}): ${BikeProfileHolder.active.name} " +
            "→ AA ${spec.width}x${spec.height} @${spec.dpi}dpi$note$touchNote$ovNote$aspectNote")
    }

    /** What the link was doing when the last mode switch stopped it (see [MapSwitch.keepGroup]). */
    private var phaseBeforeSwitch: Phase? = null

    /**
     * Stop the current dash projection so the next mode can open a clean PXC session.
     * Keeps bike Wi‑Fi (fast re-probe). Optionally preserves an armed Map session / mirror token.
     */
    private fun tearDownForModeSwitch(clearMap: Boolean, clearMirror: Boolean) {
        log("→ mode switch: stop previous projection (keep Wi‑Fi)")
        // Why each attempt restarts (350D/350E support, 5 Nov 2026): every restart in those logs came
        // from the rider tapping Connect/Mirror after an error, not from the watchdog.
        log("[RESTART] new projection requested · state was '${ConnectionState.phase.logLabel}'" +
            if (P2pClientDiscovery.isActive) " · Wi‑Fi Direct discovery had been waiting ${P2pClientDiscovery.elapsedText()} s" else "")
        phaseBeforeSwitch = ConnectionState.phase
        AaStartTimers.clear()
        cancelLaterConnect()
        try { AaVideoBridge.onSteadyVideo = null } catch (_: Exception) {}
        AaVideoBridge.pipeline = null
        AaVideoBridge.touchSink = null
        AaVideoBridge.keySink = null
        AaVideoBridge.scrollSink = null
        AaVideoBridge.previewTouchSink = null
        AaVideoBridge.nightSink = null
        try { AndroidAutoService.stop(this) } catch (e: Exception) { log("AA stop: $e") }
        try { BikeLink.prober?.stop() } catch (e: Exception) { log("prober stop: $e") }
        try {
            if (::prober.isInitialized && BikeLink.prober !== prober) prober.stop()
        } catch (_: Exception) {}
        if (clearMirror) {
            ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
            ProjectionHolder.projection = null
            try { ProjectionService.stop(this) } catch (_: Exception) {}
            MirrorOrientationLock.clear(this)
        }
        if (clearMap) {
            try { GpxSession.clear() } catch (_: Exception) {}
            MapInputBridge.clear()
        }
        BikeLink.beginHandoff(this)
    }

    /** Start the Android Auto → bike projection for [qr]. Shared by the one-tap Connect reconnect
     *  and a fresh scan, so both paths behave identically. */
    /**
     * Connect for a saved bike, with what the rider chose to see on the dash ([ConnectMode]): Android Auto,
     * or the app's own map as a free ride (the same path as Map → free ride, which needs no Android Auto).
     */
    private fun startConnect(qr: QrData) {
        if (ConnectMode.load(this) == ConnectMode.MAP) {
            val keep = GpxSession.hasRoute
            log("→ Connect: RideScreen map (no Android Auto)${if (keep) ", with the route already chosen: ${GpxSession.logName}" else ""}")
            if (!keep) GpxSession.prepareFreeRide()
            beginGpxProjection(toBike = true, restart = true)
            return
        }
        // A map left prepared would take the dash instead of Android Auto.
        GpxSession.clear()
        startAaFlow(qr)
    }

    private fun startAaFlow(qr: QrData) {
        connectStartedAt = android.os.SystemClock.elapsedRealtime()
        try {
            if (!WifiGate.ensureEnabledOrPrompt(this)) {
                pendingAaQr = qr
                return
            }
            // AA Connect needs Nearby + Bluetooth so HUR (START_WIRELESS_PROJECTION) can run when
            // WirelessStartupActivity is a no-op (common on AA 16.4+/17.4+). Mirror/Map unchanged.
            if (!ensureNearbyBtForAaConnect()) {
                pendingAaQr = qr
                return
            }
            if (!ensureMicForAaConnect()) {
                pendingAaQr = qr
                return
            }
            if (!ensureLocalNetworkForConnect()) {
                pendingAaQr = qr
                return
            }
            pendingAaQr = null
            // Map / Mirror / stale PXC must die first — half-switches leave framesSent=0.
            tearDownForModeSwitch(clearMap = true, clearMirror = true)
            applyProfile(qr)
            val bikeName = BikeMemory.lastBikeName(this) ?: qr.ssid
            ConnectionState.set(Phase.STARTING_AA, bikeName)
            log("→ starting Android Auto receiver (loopback self-mode). Ensure Android Auto is installed & set up.")

            // Parallel startup: the two slow steps (AA reaching steady video, and the user accepting the
            // bike Wi-Fi dialog) now overlap. [BikeLink] gates the actual bike probe until BOTH complete,
            // so the bike is never contacted before AA has frames to serve. These callbacks fire against
            // process-global state (applicationContext + BikeLink.prober), NOT this activity: launching
            // Google AA can destroy/recreate MainActivity mid-startup and the hand-off must still finish.
            BikeLink.beginHandoff(this)
            AaVideoBridge.onSteadyVideo = {
                AaVideoBridge.onSteadyVideo = null
                ConnectionState.set(Phase.AA_VIDEO_LIVE)
                LogBus.log("→ Android Auto video is live")
                AndroidAutoService.upgradeForegroundForMicrophone()
                BikeLink.markAaVideoSteady()
            }
            AndroidAutoService.start(this)
            // Trigger Google AA to project from the FOREGROUND activity (background-activity-launch
            // safe on Android 12+/15), after giving the service's :5288 server time to bind.
            // AA 16.4+/17.4+ often need the broadcast fallbacks; retry once if video never arrives
            // (common when the first WirelessStartupReceiver is ignored).
            AaStartTimers.later(900) {
                try {
                    dev.zanderp.opencfmoto.aa.AaSelfMode.trigger(this, log = ::log)
                } catch (e: Exception) {
                    log("AA self-mode trigger failed: $e")
                }
            }
            // Additive retry for AA 16.4+/17.4+ that ignore the first broadcast — skipped if
            // a session is already live (re-firing START_WIRELESS_PROJECTION kills AAP).
            AaStartTimers.later(4_500) {
                if (aaAlreadyLiveOrTerminal()) {
                    if (AaVideoBridge.aaSessionLive || AaVideoBridge.aaDecoding) {
                        log("[AA] skip re-trigger — AA already connected/decoding")
                    }
                    return@later
                }
                try {
                    log("[AA] no video yet — re-triggering self-mode (AA 16.4+/17.4+ fallbacks)")
                    dev.zanderp.opencfmoto.aa.AaSelfMode.trigger(this, log = ::log)
                } catch (e: Exception) {
                    log("AA self-mode re-trigger failed: $e")
                }
            }
            // Give up the silent black/QR reconnect loop — surface a clear error after several tries.
            AaStartTimers.later(18_000) {
                val p = ConnectionState.phase
                if (p == Phase.IDLE || p == Phase.STOPPED || p == Phase.ERROR ||
                    p == Phase.STREAMING || p == Phase.MIRRORING
                ) return@later
                if (AaVideoBridge.aaSessionLive || AaVideoBridge.aaDecoding) return@later
                // The rider has been told to start Android Auto's server and it is still being called: not an error yet
                // ([AaReceiver] ends the wait).
                if (HeadUnitServer.waitingForRider) return@later
                // Still no AA after retries — stop thrashing (bike SoftAP may already be up).
                log("[AA] Android Auto never attached — stopping silent retry")
                val (cause, text) = when {
                    AaVideoBridge.husWedged -> Cause.AA_FROZEN to R.string.conn_detail_hus_wedged
                    AaVideoBridge.aaSessionSeen -> Cause.AA_DROPPED to R.string.conn_detail_aa_dropped
                    else -> Cause.AA_NOT_ATTACHED to R.string.conn_detail_aa_not_started
                }
                ConnectionState.fail(cause, getString(text))
            }
            // Kick off the Wi-Fi join right away, in parallel with AA boot.
            joinWifi(qr, gateOnAaSteady = true)
        } catch (e: Exception) {
            log("Connect failed (app stays open): $e")
            CrashGuard.persistSession(this)
            ConnectionState.fail(Cause.NOT_STARTED, getString(R.string.conn_detail_connect_failed))
        }
    }

    private fun aaAlreadyLiveOrTerminal(): Boolean {
        val p = ConnectionState.phase
        return AaVideoBridge.aaSessionLive || AaVideoBridge.aaDecoding ||
            p == Phase.AA_VIDEO_LIVE || p == Phase.PXC_CONNECTING || p == Phase.STREAMING ||
            p == Phase.IDLE || p == Phase.STOPPED || p == Phase.ERROR ||
            p == Phase.MIRRORING
    }

    /**
     * Block AA Connect until Nearby (API 31+) is granted and Bluetooth is on — otherwise HUR
     * never runs and Activity/Receiver alone often leave SoftAP up with no AA on the phone.
     */
    private fun ensureNearbyBtForAaConnect(): Boolean {
        if (dev.zanderp.opencfmoto.aa.AaSelfMode.canAttemptHur(this)) return true
        val needNearby = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        if (needNearby) {
            ConnectionState.fail(Cause.NEARBY_PERMISSION, getString(R.string.conn_detail_need_nearby))
            val asked = getSharedPreferences(PREFS_PERMS, MODE_PRIVATE).getBoolean(KEY_BT_SYSTEM_ASKED, false)
            if (NearbyAsk.canAskSystem(asked, ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.BLUETOOTH_CONNECT))) {
                // The system dialog alone; Connect carries on by itself once it's granted.
                log("→ Nearby devices needed for Android Auto — asking")
                ActivityCompat.requestPermissions(
                    this,
                    // Same «Nearby devices» group: ask the Wi‑Fi half too, Wi‑Fi Direct dashes need it.
                    (listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN) +
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.NEARBY_WIFI_DEVICES) else emptyList())).toTypedArray(),
                    REQ_BT_FOR_AA,
                )
            } else {
                // Denied for good: Android won't show its dialog again → straight to the app's permissions.
                log("→ Nearby devices denied permanently — offering app settings")
                showNearbyBtForAaDialog(needNearby = true)
            }
            return false
        }
        // Permission fine, Bluetooth off: one tap on Android's own "turn on Bluetooth?" dialog.
        ConnectionState.fail(Cause.BLUETOOTH_OFF, getString(R.string.conn_detail_need_bt_on))
        log("→ Bluetooth is off — asking to turn it on")
        try {
            @Suppress("MissingPermission")
            btEnableLauncher.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (e: Exception) {
            log("Bluetooth enable request failed: $e")
            showNearbyBtForAaDialog(needNearby = false)
        }
        return false
    }

    // ── 📸 Park with photo (v2.1): optional, separate from Stop. Photo first, then disconnect.
    private val parkPrefs by lazy { getSharedPreferences("park_photo_flow", MODE_PRIVATE) }
    /** True while the camera is open for "Park with photo" (persisted: the camera may outlive us). */
    private var photoThenStop: Boolean
        get() = parkPrefs.getBoolean("then_stop", false)
        set(v) { parkPrefs.edit().putBoolean("then_stop", v).apply() }

    /** v2.3 quick destinations: calendar permission asked from the 📅 chip. */
    private val calendarPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        renderQuickDestinations()
    }

    private fun renderQuickDestinations() {
        val row = findViewById<android.widget.LinearLayout>(R.id.quick_dest) ?: return
        QuickDestinations.render(this, row, navigate = { dest ->
            findViewById<android.widget.EditText>(R.id.et_destination)?.setText(dest)
            navigateToTyped()
        }, askCalendar = {
            try { calendarPermLauncher.launch(android.Manifest.permission.READ_CALENDAR) } catch (_: Exception) {}
        }, pickContact = { then ->
            onContactPicked = then
            try {
                arrivalContactLauncher.launch(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
            } catch (_: Exception) { Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show() }
        })
    }

    /** v2.3 · 📨 contact for "on my way" texts (Home / Work). */
    private var onContactPicked: ((ArrivalNotice.Contact) -> Unit)? = null
    private val arrivalContactLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data ?: return@registerForActivityResult
        try {
            contentResolver.query(uri, arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.getString(1).isNullOrBlank()) {
                    onContactPicked?.invoke(ArrivalNotice.Contact(c.getString(0).orEmpty(), c.getString(1)))
                    // GitHub build: ask for SMS now so the text can go out by itself while riding.
                    if (ArrivalNotice.textsByItself && !CrashDetector.canSms(this)) {
                        try { smsPermLauncher.launch(android.Manifest.permission.SEND_SMS) } catch (_: Exception) {}
                    }
                }
            }
        } catch (_: Exception) { Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show() }
        onContactPicked = null
    }
    private val smsPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Toast.makeText(this, R.string.arrive_no_sms, Toast.LENGTH_LONG).show()
    }

    /** ⌚ Watch updater: an APK file the rider already has on the phone. */
    private val wearApkLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (BuildConfig.SELF_UPDATE && uri != null) WearUpdater.sendFromUri(this, uri)
    }

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
        val thenStop = photoThenStop
        photoThenStop = false
        // Some camera apps report "cancelled" after writing the file: trust the file, not the flag.
        val saved = Parking.commitPendingPhoto(this)
        // Parking usually starts with the bike's Wi-Fi going away: "reconnecting" still counts.
        val live = sessionAlive(ConnectionState.phase)
        if (thenStop && saved && live) {
            log("→ Park with photo: photo taken — saving the spot and disconnecting")
            Parking.saveNow(this)
            DashCards.farewell(this) { stopEverything() }
        } else if (thenStop && !saved) {
            log("→ Park with photo: no photo taken — staying connected")
        }
        if (saved) Toast.makeText(this, R.string.park_photo_saved, Toast.LENGTH_SHORT).show()
        renderParked()
    }

    private val cameraPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchParkingCamera() else {
            photoThenStop = false
            Toast.makeText(this, R.string.park_photo_need_camera, Toast.LENGTH_LONG).show()
        }
    }

    private fun takeParkingPhoto(thenStop: Boolean) {
        photoThenStop = thenStop
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        launchParkingCamera()
    }

    /** A projection session exists (connected, or reconnecting after the bike's Wi-Fi blipped). */
    private fun sessionAlive(phase: Phase) = phase == Phase.STREAMING || phase == Phase.MIRRORING ||
        ((phase == Phase.RECONNECTING || phase == Phase.WAITING_FOR_BIKE) && AndroidAutoService.isRunning)

    private fun launchParkingCamera() {
        Parking.pendingPhotoFile(this).delete()
        try {
            takePhotoLauncher.launch(Intent(this, ParkingCameraActivity::class.java))
        } catch (e: Exception) {
            log("parking camera failed: $e")
            photoThenStop = false
            Toast.makeText(this, R.string.park_photo_no_camera, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showParkedOptions(spot: Parking.Spot) {
        val hasPhoto = Parking.hasPhoto(this)
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels += getString(R.string.parked_walk)
        actions += {
            try { startActivity(Parking.walkIntent(spot)) } catch (_: Exception) {
                Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
            }
        }
        if (hasPhoto) {
            labels += getString(R.string.parked_view_photo)
            actions += {
                ParkingPhotoActivity.start(this)   // v2.2: in-app viewer, no external gallery app
            }
        }
        labels += getString(if (hasPhoto) R.string.parked_retake_photo else R.string.parked_add_photo)
        actions += { takeParkingPhoto(thenStop = false) }
        labels += getString(R.string.parked_delete)
        actions += {
            Parking.clear(this)
            Toast.makeText(this, R.string.parked_cleared, Toast.LENGTH_SHORT).show()
            renderParked()
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.parked_options_title)
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .show()
    }

    /** Connect waiting for Nearby / Bluetooth: resumed as soon as both are OK. */
    private var pendingAaQr: QrData? = null

    private val btEnableLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == RESULT_OK) resumePendingAaConnect("Bluetooth on")
        else log("→ Bluetooth left off — Connect needs it for Android Auto")
    }

    private fun resumePendingAaConnect(why: String) {
        val qr = pendingAaQr ?: return
        if (!dev.zanderp.opencfmoto.aa.AaSelfMode.canAttemptHur(this)) {
            // e.g. permission granted but Bluetooth still off → next step of the same flow
            ensureNearbyBtForAaConnect()
            return
        }
        pendingAaQr = null
        log("→ $why — continuing Connect")
        startAaFlow(qr)
    }

    private var localNetAsked = false

    /**
     * Android 17 · Local network protection: without ACCESS_LOCAL_NETWORK the dash's Wi‑Fi joins
     * fine but every connection to it times out (Galaxy S25 Ultra on Android 17, 20 Oct 2026:
     * "NSD register error: Missing local network permission", :10930 timeouts, port scan empty).
     * It sits in the «Nearby devices» group. Asked at most once per app run; Connect goes on either way.
     */
    private fun ensureLocalNetworkForConnect(): Boolean {
        if (Build.VERSION.SDK_INT < 37) return true
        if (ContextCompat.checkSelfPermission(this, PERM_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) return true
        if (localNetAsked) {
            log("→ local network access NOT allowed — the dash will not answer (Settings → Apps → RideScreen → Permissions → Nearby devices)")
            return true
        }
        localNetAsked = true
        log("→ Android 17: local network access needed to talk to the dash — asking")
        ConnectionState.fail(Cause.LOCAL_NETWORK, getString(R.string.conn_local_network))
        ActivityCompat.requestPermissions(this, arrayOf(PERM_LOCAL_NETWORK), REQ_LOCAL_NET)
        return false
    }

    /** Asked at most once per app run, so Connect never loops on the microphone question. */
    private var micPromptDone = false

    /**
     * Voice (Ok Google, the intercom / watch voice button) goes through our "head unit microphone".
     * Without RECORD_AUDIO Android Auto opens the Assistant, we answer the mic request with an error
     * and it closes after a blip — the v2 bug. "Ask every time" leaves it ungranted, so ask here,
     * explaining which option to pick. Never blocks Connect: any answer carries on.
     * @return true to continue now; false when a dialog is up (Connect resumes after it).
     */
    private fun ensureMicForAaConnect(): Boolean {
        if (micPromptDone) return true
        val mic = Manifest.permission.RECORD_AUDIO
        if (ContextCompat.checkSelfPermission(this, mic) == PackageManager.PERMISSION_GRANTED) return true
        val prefs = getSharedPreferences(PREFS_PERMS, MODE_PRIVATE)
        val declinedAt = prefs.getLong(KEY_MIC_DECLINED, 0L)
        if (System.currentTimeMillis() - declinedAt < 14L * 24 * 3600_000L) return true
        micPromptDone = true
        if (isFinishing || isDestroyed) return true
        val asked = prefs.getBoolean(KEY_MIC_ASKED, false)
        val blocked = asked && !ActivityCompat.shouldShowRequestPermissionRationale(this, mic)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.mic_perm_title)
            .setMessage(R.string.mic_perm_message)
            .setPositiveButton(if (blocked) R.string.mic_perm_settings else R.string.mic_perm_allow) { _, _ ->
                prefs.edit().putBoolean(KEY_MIC_ASKED, true).apply()
                if (blocked) {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)))
                    } catch (_: Exception) {}
                    // Connect carries on from onResume (pendingAaQr) when they come back.
                } else {
                    ActivityCompat.requestPermissions(this, arrayOf(mic), REQ_MIC_FOR_AA)
                }
            }
            .setNegativeButton(R.string.mic_perm_not_now) { _, _ ->
                prefs.edit().putLong(KEY_MIC_DECLINED, System.currentTimeMillis()).apply()
                log("→ microphone not allowed — voice commands won't work while connected")
                resumePendingAaConnect("mic skipped")
            }
            .setCancelable(false)
            .show()
        return false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == BackgroundLocationAsk.REQ) {
            log(if (BackgroundLocationAsk.granted(this)) "→ location allowed all the time — trips record with the phone in the pocket"
                else "→ background location not allowed — open the app once per ride to record the trip")
            return
        }
        if (requestCode == REQ_LOCATION && locationAskedForAuto && !locationAnswered) {
            // Empty: Android dropped the question (another one was up). It is asked again at the next [onResume].
            if (grantResults.isEmpty()) { locationAskedForAuto = false; return }
            locationAnswered = true
            maybeAutoConnect()
            return
        }
        if (requestCode == REQ_MIC_FOR_AA) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            log(if (ok) "→ microphone allowed — voice commands will work" else "→ microphone denied — voice commands won't work")
            resumePendingAaConnect("mic answered")
            return
        }
        if (requestCode == REQ_LOCAL_NET) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            log(if (ok) "→ local network access allowed" else "→ local network access denied — the dash won't answer")
            resumePendingAaConnect("local network answered")
            return
        }
        if (requestCode == REQ_P2P_PERM) {
            val ok = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            val p = pendingP2p; pendingP2p = null
            if (ok && p != null) {
                log("→ Wi‑Fi Direct permission granted — joining the dash")
                joinWifiP2p(p.first, p.second)
            } else if (!ok) {
                log("→ Wi‑Fi Direct permission denied — can't reach a Wi‑Fi Direct dash")
                ConnectionState.fail(Cause.NEARBY_PERMISSION, getString(R.string.conn_p2p_permission))
            }
            return
        }
        // Only an answer counts as "asked": an empty one is a request Android dropped (another dialog was up).
        if ((requestCode == REQ_NEARBY_UPFRONT || requestCode == REQ_BT_FOR_AA) && grantResults.isNotEmpty()) {
            getSharedPreferences(PREFS_PERMS, MODE_PRIVATE).edit().putBoolean(KEY_BT_SYSTEM_ASKED, true).apply()
        }
        if (requestCode == REQ_NEARBY_UPFRONT) {
            log("→ Nearby devices up front: ${if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) "granted" else "not granted (asked again at Connect)"}")
            return
        }
        if (requestCode != REQ_BT_FOR_AA) return
        if (grantResults.isEmpty()) {
            log("→ Nearby devices: the question was interrupted — it is asked again at the next Connect")
            return
        }
        if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            resumePendingAaConnect("Nearby devices granted")
        } else if (!ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.BLUETOOTH_CONNECT)) {
            showNearbyBtForAaDialog(needNearby = true)
        } else {
            log("→ Nearby devices denied — Android Auto Connect needs it")
        }
    }

    /**
     * v2.3 · Ask for «Nearby devices» once, on launch, with one line of why — instead of only when
     * Connect is tapped (telemetry, 19 Oct: ~40 riders a week hit the permission error at Connect).
     * @return true when the explanation was shown (so other one-time sheets wait).
     */
    private fun maybeAskNearbyUpfront(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED) return false
        val prefs = getSharedPreferences(PREFS_PERMS, MODE_PRIVATE)
        if (isFinishing || isDestroyed || !NearbyAsk.shouldExplain(
                explained = prefs.getBoolean(KEY_BT_EXPLAINED, false),
                legacy = prefs.getBoolean(KEY_BT_ASKED, false),
                systemAsked = prefs.getBoolean(KEY_BT_SYSTEM_ASKED, false),
            )) return false
        // Explained, not asked: with "Later" Connect still has Android's own dialog to show.
        prefs.edit().putBoolean(KEY_BT_EXPLAINED, true).apply()
        log("→ asking for Nearby devices up front (needed to reach the dash)")
        val perms = mutableListOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms += Manifest.permission.NEARBY_WIFI_DEVICES
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.nearby_upfront_title)
            .setMessage(R.string.nearby_upfront_body)
            .setPositiveButton(R.string.nearby_upfront_ok) { _, _ ->
                ActivityCompat.requestPermissions(this, perms.toTypedArray(), REQ_NEARBY_UPFRONT)
            }
            .setNegativeButton(R.string.nearby_upfront_later, null)
            .show()
        return true
    }

    /**
     * v2.3 · Xiaomi / Redmi / POCO (HyperOS, MIUI) block a closed app from waking on the dash's
     * Bluetooth unless «Autostart» is on (field log 19 Oct: the trigger never fired after Stop).
     * Once a bike is saved, explain it once and open that screen.
     * @return true when the explanation was shown.
     */
    private fun maybeAskXiaomiAutostart(): Boolean {
        val brand = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        if (!(brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco"))) return false
        if (BikeMemory.lastQr(this) == null || isFinishing || isDestroyed) return false
        val prefs = getSharedPreferences(PREFS_PERMS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_XIAOMI_AUTOSTART_ASKED, false)) return false
        prefs.edit().putBoolean(KEY_XIAOMI_AUTOSTART_ASKED, true).apply()
        log("→ Xiaomi: explaining Autostart (needed to connect by itself when the bike's Bluetooth comes up)")
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.xiaomi_autostart_title)
            .setMessage(R.string.xiaomi_autostart_body)
            .setPositiveButton(R.string.xiaomi_autostart_open) { _, _ -> openXiaomiAutostart() }
            .setNegativeButton(R.string.nearby_upfront_later, null)
            .show()
        return true
    }

    private fun openXiaomiAutostart() {
        val tries = listOf(
            Intent().setComponent(android.content.ComponentName(
                "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", packageName, null)),
        )
        for (i in tries) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                log("→ Xiaomi Autostart: opened ${i.component?.className ?: i.action}")
                return
            } catch (e: Exception) {
                log("→ Xiaomi Autostart: ${i.component?.className ?: i.action} failed (${e.javaClass.simpleName})")
            }
        }
    }

    private fun showNearbyBtForAaDialog(needNearby: Boolean) {
        if (isFinishing || isDestroyed) return
        try {
            val msg = if (needNearby) {
                getString(R.string.main_aa_need_nearby_message)
            } else {
                getString(R.string.main_aa_need_bt_on_message)
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.main_aa_need_nearby_title)
                .setMessage(msg)
                .setPositiveButton(R.string.main_aa_need_nearby_settings) { _, _ ->
                    try {
                        if (needNearby) {
                            startActivity(
                                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                    .setData(Uri.fromParts("package", packageName, null)),
                            )
                        } else {
                            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                        }
                    } catch (_: Exception) {
                        try {
                            startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
                        } catch (_: Exception) {
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } catch (e: Exception) {
            log("Nearby/BT dialog failed: $e")
        }
    }

    /** After a fatal crash, tell the rider logs survived and keep Share Logs useful. */
    private fun maybeShowCrashRecovery() {
        if (CrashGuard.pendingCrashText(this) == null) return
        try {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.main_crash_title)
                .setMessage(R.string.crash_dialog_message)
                .setPositiveButton(R.string.crash_dialog_share) { _, _ -> shareLog() }
                .setNegativeButton(R.string.crash_dialog_keep) { _, _ -> }
                .setNeutralButton(R.string.crash_dialog_dismiss) { _, _ -> CrashGuard.clearCrash(this) }
                .show()
        } catch (e: Exception) {
            log("crash recovery UI failed: $e")
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK || result.data == null) {
            log("screen-capture consent declined")
            MirrorOrientationLock.clear(this)
            return@registerForActivityResult
        }
        // FGS of type mediaProjection must be RUNNING before getMediaProjection() on API 34+.
        // startForegroundService is async, so poll the service's foreground flag (~every 100ms)
        // instead of guessing a fixed delay.
        ProjectionService.start(this)
        val code = result.resultCode
        val data = result.data!!
        val maxTries = 50  // 50 * 100ms = 5s ceiling
        val poll = object : Runnable {
            var tries = 0
            override fun run() {
                if (ProjectionService.isForeground) {
                    try {
                        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        ProjectionHolder.projection = mpm.getMediaProjection(code, data)
                        GpxSession.clear()
                        log("screen-capture armed (FGS up after ${tries * 100}ms) — pick Entire screen or a single app (Android 14+)")
                        androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                            .setTitle(R.string.main_mirror_ready_title)
                            .setMessage(R.string.main_mirror_ready_body)
                            .setPositiveButton(R.string.map_dash_man_continue) { _, _ -> startMirrorLink() }
                            .setCancelable(false)
                            .show()
                    } catch (e: Exception) {
                        log("getMediaProjection failed: $e")
                        ProjectionService.stop(this@MainActivity)
                        MirrorOrientationLock.clear(this@MainActivity)
                    }
                } else if (tries++ < maxTries) {
                    logView.postDelayed(this, 100)
                } else {
                    log("foreground service did not start within 5s — aborting mirror")
                    ProjectionService.stop(this@MainActivity)
                    MirrorOrientationLock.clear(this@MainActivity)
                }
            }
        }
        logView.post(poll)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android gives a screen it rebuilds its first intent again: an old "Connect" (which can unlock the bike) must
        // not run a second time without anybody tapping.
        if (LaunchOrders.stale(savedInstanceState != null, intent?.flags ?: 0)) LaunchOrders.KEYS.forEach { intent?.removeExtra(it) }
        AppSettings.applyToHolder(this)
        DashboardMode.publishShortcut(this)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        logView = findViewById(R.id.log_view)
        logScroll = findViewById(R.id.log_scroll)
        logPanel = findViewById(R.id.log_panel)
        tipsPanel = findViewById(R.id.tips_panel)
        statusView = findViewById(R.id.status_view)
        statusIcon = findViewById(R.id.status_icon)
        statusProgress = findViewById(R.id.status_progress)
        bikeView = findViewById(R.id.bike_view)
        fitHero()
        connectBtn = findViewById(R.id.btn_connect)
        toggleLogBtn = findViewById(R.id.btn_toggle_log)
        logView.movementMethod = ScrollingMovementMethod()

        // Icons are set here rather than in XML: in this AGP/compileSdk setup, library (res-auto)
        // attributes like app:icon don't resolve in layouts, so we assign them programmatically.
        (connectBtn as? MaterialButton)?.setIconResource(R.drawable.ic_power)
        (connectBtn as? MaterialButton)?.cornerRadius = (16 * resources.displayMetrics.density).toInt()
        findViewById<android.widget.TextView>(R.id.brand_version).text =
            "v${BuildConfig.VERSION_NAME}"
        // v2.2 home (proposal A): "Más" row icons + the tiles (icon bubble, title, live detail).
        (findViewById<View>(R.id.btn_gpx) as? MaterialButton)?.setIconResource(R.drawable.ic_place)
        (findViewById<View>(R.id.btn_devices) as? MaterialButton)?.setIconResource(R.drawable.ic_devices)
        (findViewById<View>(R.id.btn_controls_more) as? MaterialButton)?.setIconResource(R.drawable.ic_tune)
        (findViewById<View>(R.id.btn_setup) as? MaterialButton)?.setIconResource(R.drawable.ic_settings)
        setupHomeTiles()
        setupQuickRow()
        setupPreviewSwipe()

        // All components (bike PXC, Android Auto receiver, video pipeline — including those
        // running in the foreground service) log through LogBus; mirror it into the view.
        LogBus.listener = { line ->
            runOnUiThread {
                logView.append("$line\n")
                // The buffer may hold 1.5 MB; the TextView keeps its own, smaller limit.
                if (logView.length() > 300_000) logView.text = logView.text.let { it.subSequence(it.length - 200_000, it.length) }
                logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
        // Application already hydrated a prior session/crash into LogBus — show it in the view.
        val prior = LogBus.snapshot()
        if (prior.isNotBlank()) {
            logView.text = if (prior.length > 200_000) prior.substring(prior.length - 200_000) else prior
            logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
        maybeShowCrashRecovery()
        // Soft dep check after auto-connect has had time to start — never race Connect.
        logView.postDelayed({
            DependencyPrompt.showOnLaunchIfNeeded(this) {
                useMapInstead()
                Toast.makeText(
                    this, getString(R.string.rt_connect_mode) + ": " + getString(R.string.connect_mode_map), Toast.LENGTH_LONG,
                ).show()
            }
        }, 2500)
        // Opening the home screen must not resume a killed NAV_TO (looks like "Arrived at X").
        val startingGpx = intent?.getBooleanExtra(EXTRA_START_GPX, false) == true
        val projecting = ConnectionState.phase == Phase.STREAMING ||
            ConnectionState.phase == Phase.MIRRORING
        if (!startingGpx && !projecting) {
            GpxSession.abandonStaleNavigation("app open")
        }
        if (startingGpx) {
            intent.removeExtra(EXTRA_START_GPX)
            logView.post { beginGpxProjection() }
        }

        // Reflect the coarse connection state in the big status header (so users don't read the log).
        ConnectionState.listener = { phase, detail ->
            runOnUiThread { renderStatus(phase, detail) }
        }
        renderStatus(ConnectionState.phase, ConnectionState.detail)
        refreshBikeLabel()

        // Reuse the process-global prober if one already exists (e.g. this activity was recreated
        // while the Android Auto receiver kept running in the foreground service). Constructing a
        // fresh one here would orphan the running instance — leaking its sockets/threads and making
        // the Stop button operate on the wrong object. See [BikeLink].
        prober = BikeLink.prober ?: EasyConnProber(applicationContext, LogBus::log).also { BikeLink.prober = it }

        // Android 13+: request notification permission up front so the mediaProjection
        // foreground-service notification can be posted (some setups gate the FGS on it).
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3,
            )
        }

        // Connect while idle; Stop while busy / projecting (merged former Stop button).
        connectBtn.setOnClickListener {
            val phase = ConnectionState.phase
            if (phase.busy || phase == Phase.STREAMING || phase == Phase.MIRRORING) {
                // Luis Gil: Cancel got hit by accident while putting the phone in a bag. For the first
                // seconds of a connect attempt the button does nothing.
                val since = android.os.SystemClock.elapsedRealtime() - connectStartedAt
                if (phase.busy && since in 0 until CANCEL_LOCK_MS) {
                    log("→ Cancel tap ${since} ms after starting — ignored (lock ${CANCEL_LOCK_MS} ms)")
                    Toast.makeText(this, getString(R.string.stop_wait_toast, getString(R.string.main_stop)), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                DashCards.farewell(this) { stopEverything() }
                return@setOnClickListener
            }
            DashReport.automatic = false
            val blocked = DependencyPrompt.showForConnect(this, forScan = false) {
                useMapInstead()
                connectBtn.performClick()
            }
            if (blocked) {
                log("→ Connect blocked — missing dependencies (see dialog)")
                return@setOnClickListener
            }
            LockHold.release(this, "Connect tapped")
            val saved = BikeMemory.lastQr(this)
            if (saved != null) {
                log("→ Connect: reusing saved bike '${BikeMemory.lastBikeName(this)}' (no scan needed)")
                PxcHandshake.resetResyncBudget()
                ProjectionHolder.projection = null
                ensureLocationPermission()
                PkeUnlockUi.unlockWithConnect(applicationContext)
                startConnect(saved)
            } else {
                log("→ Connect: no saved bike — scan the dash QR.")
                startAaScan()
            }
        }

        findViewById<View>(R.id.btn_gpx).setOnClickListener { onMapPressed() }
        findViewById<Button>(R.id.btn_aa_stop).setOnClickListener { stopEverything() }

        toggleLogBtn.setOnClickListener {
            val show = logPanel.visibility != View.VISIBLE
            logPanel.visibility = if (show) View.VISIBLE else View.GONE
            // v2.2: opened from ❓ Help → Logs; scroll down to it.
            if (show) findViewById<androidx.core.widget.NestedScrollView>(R.id.main_scroll)?.post {
                findViewById<androidx.core.widget.NestedScrollView>(R.id.main_scroll)?.smoothScrollTo(0, logPanel.top)
            }
        }

        // 2.6 menus: "Cuadro" (picture of the dash) and "Mando" (D-pad) are the same screen, Mando unfolded or not.
        findViewById<View>(R.id.btn_hud_view).setOnClickListener { HudViewActivity.start(this, openControls = false) }
        findViewById<View>(R.id.btn_controls).setOnClickListener { HudViewActivity.start(this, openControls = true) }
        findViewById<Button>(R.id.btn_navigate).setOnClickListener { navigateToTyped() }
        val destField = findViewById<android.widget.EditText>(R.id.et_destination)
        destField?.setOnEditorActionListener { _, _, _ ->
            navigateToTyped(); true
        }
        // Bike Search tap → the Routes tab focuses its search field and shows the phone keyboard (Presentation has no IME).
        DashRemote.setTypeOnPhoneHandler {
            runOnUiThread {
                try {
                    startActivity(
                        Intent(this, RoutesHubActivity::class.java)
                            .putExtra(RoutesHubActivity.EXTRA_FOCUS_SEARCH, true)
                            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    )
                } catch (_: Exception) {}
                try {
                    @Suppress("DEPRECATION")
                    (getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator)?.vibrate(40)
                } catch (_: Exception) {}
                Toast.makeText(this, R.string.main_bike_search_open_toast, Toast.LENGTH_LONG).show()
            }
        }
        // 3.1: the destination field moved to the Routes tab; the old row stays in the layout, hidden, so no id is lost.
        (destField?.parent as? View)?.visibility = View.GONE
        findViewById<View?>(R.id.quick_dest)?.let { (it.parent as? View)?.visibility = View.GONE }
        // Live suggestions on the dash while typing on the phone.
        destField?.addTextChangedListener(object : android.text.TextWatcher {
            private val debounce = android.os.Handler(android.os.Looper.getMainLooper())
            private val run = Runnable {
                val q = destField.text?.toString()?.trim().orEmpty()
                // Live suggestions only while OUR map is on the bike — not while Android Auto is live.
                if (q.length >= 2 && GpxSession.active && DashRemote.isAvailable) DashRemote.submit(q, typing = true)
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                debounce.removeCallbacks(run)
                debounce.postDelayed(run, 350)
            }
        })
        findViewById<View>(R.id.btn_devices).setOnClickListener { GarageActivity.start(this) }
        // v2.3: Controls (handlebar-button mode, remote, map theme…) must be reachable while disconnected too.
        findViewById<View>(R.id.btn_controls_more)?.setOnClickListener { startActivity(Intent(this, ControlsActivity::class.java)) }

        findViewById<Button>(R.id.btn_share_log).setOnClickListener { shareLog() }

        findViewById<Button>(R.id.btn_setup).setOnClickListener { SetupActivity.start(this) }
        // Menus: tapping the bike header opens the Garage; Help lives in Settings (first row); tabs at the bottom.
        findViewById<View>(R.id.hero_card).setOnClickListener { GarageActivity.start(this) }
        BottomNav.bind(this, NavTab.HOME)
        findViewById<View>(R.id.btn_home_settings)?.setOnClickListener { startActivity(BottomNav.settingsIntent(this)) }
        findViewById<View>(R.id.btn_home_search)?.setOnClickListener { FeatureSearchActivity.start(this) }
        HubHooks.stopEverything = { stopEverything() }
        findViewById<View>(R.id.btn_trips_list).setOnClickListener { TripsListActivity.start(this) }
        findViewById<View>(R.id.brand_title).setOnClickListener { AboutActivity.start(this) }
        findViewById<View>(R.id.btn_about_page).setOnClickListener { AboutActivity.start(this) }
        findViewById<View>(R.id.btn_check_update).setOnClickListener { checkUpdateManual() }
        findViewById<View>(R.id.btn_problem_report).setOnClickListener { reportProblem() }
        findViewById<View>(R.id.btn_donate).apply {
            setOnClickListener { Support.open(this@MainActivity) }
            if (!Support.available) visibility = View.GONE
        }
        findViewById<View>(R.id.btn_fuel)?.setOnClickListener { FuelActivity.start(this) }
        findViewById<View>(R.id.btn_help)?.setOnClickListener {
            HelpMenu.show(this, shareLogs = { shareLog() }, reportProblem = { reportProblem() }, extras = helpExtras())
        }
        findViewById<View>(R.id.btn_park_photo)?.setOnClickListener { takeParkingPhoto(thenStop = true) }
        // Play build: updates come from Google Play only (Play policy forbids self-updating).
        if (!BuildConfig.SELF_UPDATE) findViewById<View>(R.id.btn_check_update).visibility = View.GONE

        findViewById<Button>(R.id.btn_clear).setOnClickListener {
            LogBus.clear()
            CrashGuard.clearSession(this)
            DiskLog.clearAll()
            logView.text = ""
            LogBus.logSessionBanner()
        }

        wireDashClockTap()
        log("Ready. Tap Connect to project Android Auto to your dash.")

        // First launch: walk the user through the one-time prerequisites.
        try {
            if (MoveInActivity.resume(this)) {
                // Google Play build, everything just brought from the other copy: its permissions first, the bike later.
            } else if (!SetupActivity.hasSeen(this)) {
                if (!OtherCopy.maybeShow(this) { SetupActivity.start(this) }) SetupActivity.start(this)
            } else {
                maybeAutoConnect()
                if (!OtherCopy.maybeShow(this) {} && !maybeAskNearbyUpfront() && !maybeAskXiaomiAutostart() && !WhatsNew.maybeShow(this)) TelemetryNotice.maybeShow(this)
            }
            maybeResumeFromParked(intent)
            maybeStartFromBtTrigger(intent)
            maybeStartFromWidget(intent)
        } catch (e: Exception) {
            log("startup failed (UI still up): $e")
            CrashGuard.persistSession(this)
        }
    }

    override fun onPause() {
        statsHandler.removeCallbacks(todayTicker)
        statsHandler.removeCallbacks(husTicker)
        statsHandler.removeCallbacks(pkeTicker)
        resumedNow = false
        stopLooking()
        PkeLive.inFront = false
        PkeLive.onUpdate = null
        PkeBattery.onEngineChanged = null
        LogBus.log("[UI] paused")
        CrashGuard.persistSession(this)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        maybeResumeFromParked(intent)
        maybeStartFromBtTrigger(intent)
        maybeStartFromWidget(intent)
        if (intent.getBooleanExtra(EXTRA_RECONNECT, false)) {
            intent.removeExtra(EXTRA_RECONNECT)
            log("→ Fit to dash: restarting Android Auto with the new panel shape")
            stopEverything()
            connectLater(2500)
        }
        if (intent.getBooleanExtra(EXTRA_START_GPX, false)) {
            intent.removeExtra(EXTRA_START_GPX)
            beginGpxProjection()
        }
    }

    override fun onResume() {
        super.onResume()
        // The parking widget has no periodic refresh: redraw it (distance from here) whenever the app opens.
        try { ParkingWidget.updateAll(this) } catch (_: Exception) {}
        // "Mirror" is picked on the Cuadro screen, which closes and hands the tap over to this Activity.
        if (HubHooks.mirrorPending) { HubHooks.mirrorPending = false; onMirrorPressed() }
        // Settings ▸ Help: the same menu (and callbacks) the "?" icon on Home used to open.
        if (HubHooks.helpPending) {
            HubHooks.helpPending = false
            HelpMenu.show(this, shareLogs = { shareLog() }, reportProblem = { reportProblem() }, extras = helpExtras())
        }
        HubHooks.helpItem.takeIf { it != 0 }?.let { t ->
            HubHooks.helpItem = 0
            if (!HelpMenu.run(this, t, shareLogs = { shareLog() }, reportProblem = { reportProblem() }, extras = helpExtras())) {
                HelpMenu.show(this, shareLogs = { shareLog() }, reportProblem = { reportProblem() }, extras = helpExtras())
            }
        }
        // Mirror ended while we were away (Stop, bike gone for 20 min, a crash): never leave the phone stuck in landscape.
        if (ProjectionHolder.projection == null) MirrorOrientationLock.clear(this)
        try { AndroidAutoService.regainForegroundTypes(this) } catch (_: Exception) {}
        try { if (!ClosedByPhone.maybeExplain(this)) BackgroundLocationAsk.maybeAsk(this) } catch (_: Exception) {}
        LiftOff.expectSoon(this)
        renderQuickDestinations()
        renderDashCard(redrawPreview = true)
        renderGroupCard()
        // Back from the app's permission page / Bluetooth / Wi‑Fi settings: carry on with Connect.
        if (pendingAaQr != null && dev.zanderp.opencfmoto.aa.AaSelfMode.canAttemptHur(this) &&
            WifiGate.isWifiEnabled(this)
        ) {
            resumePendingAaConnect("permissions OK")
        }
        // Maintenance status only changes with rides / edits: once per resume, not every 5 s tick.
        renderMaint()
        try { YearInReview.maybeNotify(this) } catch (_: Exception) {}
        // The active bike (and its name) may have changed in the Garage — reflect it on the label and
        // the Connect button.
        refreshBikeLabel()
        refreshHero()
        loadToday()
        statsHandler.removeCallbacks(todayTicker)
        statsHandler.post(todayTicker)
        statsHandler.removeCallbacks(husTicker)
        statsHandler.post(husTicker)
        statsHandler.removeCallbacks(pkeTicker)
        statsHandler.post(pkeTicker)
        resumedNow = true
        LogBus.log("[UI] resumed")
        PkeBattery.onEngineChanged = { runOnUiThread { renderStatus(ConnectionState.phase, ConnectionState.detail); renderPkeCard() } }
        PkeLive.inFront = true
        PkeLive.onUpdate = { read -> runOnUiThread { if (read) pkeFails = 0; renderPkeCard() } }
        maybeStartLive()
        // Engine state straight away from the last reading (if fresh), not after the next read.
        if (PkeBattery.engineRunning == null) PkeBattery.last(this)?.takeIf { System.currentTimeMillis() - it.voltsAtMs <= 3 * 60_000L }?.volts?.let { PkeBattery.noteVolts(it) }
        renderStatus(ConnectionState.phase, ConnectionState.detail)
        if (WifiGate.isWifiEnabled(this)) WifiGate.cancelNotification(this)
        // Retry auto-connect on resume: after finishing first-run setup, or once the bike's Wi-Fi
        // comes into range shortly after launch. Guarded so it only ever starts one attempt.
        if (SetupActivity.hasSeen(this)) maybeAutoConnect()
        maybeCheckUpdate()
        maybeResumeFromParked(intent)
    }

    /**
     * Guaranteed, BAL-safe resume after the service parked Android Auto (long bike outage). Re-launching
     * Google AA needs a foreground Activity, so when the rider taps the "Bike reconnected" notification
     * (or just opens the app while parked and the bike looks in range) we finish the resume here — this
     * `startActivity(gearhead)` is allowed because we're in the foreground.
     */
    private fun maybeResumeFromParked(intent: Intent?) {
        val explicit = intent?.getBooleanExtra(AndroidAutoService.EXTRA_RESUME, false) == true
        if (!explicit && !AndroidAutoService.isParked && ConnectionState.phase != Phase.WAITING_FOR_BIKE) return
        val saved = BikeMemory.lastQr(this) ?: return
        // On a plain open (not an explicit tap), only with the bike in sight: resuming starts the session all over again.
        if (!explicit) when (BikeLookout.near(this, saved)) {
            BikeLookout.Near.SEEN, BikeLookout.Near.CANNOT_LOOK -> {
                if (!LockHold.allowsAuto(this, LockHold.Trigger.APP_OPENED)) { lookFor(saved); return }
                stopLooking()
            }
            BikeLookout.Near.NOT_SEEN, BikeLookout.Near.UNKNOWN -> { lookFor(saved); return }
        }
        intent?.removeExtra(AndroidAutoService.EXTRA_RESUME)
        log("→ Resuming projection to '${BikeMemory.lastBikeName(this)}' from the foreground")
        autoConnectStarted = true
        AndroidAutoService.notifyForegroundResuming()
        ProjectionHolder.projection = null
        ensureLocationPermission()
        startAaFlow(saved)
    }

    /**
     * 1x1 Connect widget. Idle → Connect with the saved bike. Connecting or projecting → nothing (the
     * widget never cancels: a brush must not undo a connect or cut a ride).
     */
    private fun maybeStartFromWidget(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_WIDGET_CONNECT, false) != true) return
        intent.removeExtra(EXTRA_WIDGET_CONNECT)
        if (!SetupActivity.hasSeen(this)) return
        val now = android.os.SystemClock.elapsedRealtime()
        val phase = ConnectionState.phase
        if (phase == Phase.STREAMING || phase == Phase.MIRRORING) {
            log("→ widget tap: already connected — ignored")
            Toast.makeText(this, R.string.widget_connect_already, Toast.LENGTH_SHORT).show()
            return
        }
        if (phase.busy) {
            // Cancelling lives on the app's own button (locked for the first seconds); the widget only
            // brings the app up so a brush can't undo a connect.
            log("→ widget tap while connecting — nothing to do")
            return
        }
        if (AndroidAutoService.isParked) {
            log("→ widget tap: resuming the parked session")
            connectStartedAt = now
            AndroidAutoService.requestResume()
            PkeUnlockUi.unlockWithConnect(applicationContext)
            Toast.makeText(this, R.string.widget_connect_starting, Toast.LENGTH_SHORT).show()
            return
        }
        val saved = BikeMemory.lastQr(this)
        if (saved == null) {
            Toast.makeText(this, R.string.widget_connect_no_bike, Toast.LENGTH_LONG).show()
            return
        }
        log("→ widget tap: starting Connect for '${BikeMemory.lastBikeName(this)}'")
        autoConnectStarted = true
        ProjectionHolder.projection = null
        Toast.makeText(this, R.string.widget_connect_starting, Toast.LENGTH_SHORT).show()
        ensureLocationPermission()
        PkeUnlockUi.unlockWithConnect(applicationContext)
        startConnect(saved)
    }

    /** Helmet remote / watch ACL → same one-tap Connect as a saved-QR tap. */
    private fun maybeStartFromBtTrigger(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_BT_TRIGGER, false) != true) return
        intent.removeExtra(EXTRA_BT_TRIGGER)
        BtConnectTrigger.clearNotification(this)
        if (AndroidAutoService.isRunning && !AndroidAutoService.isOrphan) return
        if (ConnectionState.phase.busy ||
            ConnectionState.phase == Phase.STREAMING ||
            ConnectionState.phase == Phase.MIRRORING
        ) return
        val saved = BikeMemory.lastQr(this) ?: return
        log("→ Bluetooth trigger: starting Connect for '${BikeMemory.lastBikeName(this)}'")
        autoConnectStarted = true
        ProjectionHolder.projection = null
        ensureLocationPermission()
        startConnect(saved)
    }

    /**
     * Auto-connect on launch: if the rider left the feature on, a bike is paired, Android Auto is
     * installed (when it is what Connect shows), nothing is already running, and the bike's Wi-Fi is in sight, kick off the same
     * one-tap Connect flow automatically. Fires at most once per process ([autoConnectStarted]) — but
     * only that success latches it: until then, with the app on screen, every new Wi-Fi scan asks again
     * ([lookFor]). Never interrupts an active session or the setup wizard.
     */
    private fun maybeAutoConnect() {
        if (autoConnectStarted) return
        if (!AppSettings.autoConnect(this)) return
        if (AndroidAutoService.isRunning && !AndroidAutoService.isOrphan) return
        if (ConnectionState.phase.busy ||
            ConnectionState.phase == Phase.STREAMING ||
            ConnectionState.phase == Phase.MIRRORING) return
        val saved = BikeMemory.lastQr(this)
        if (saved == null) {
            logAutoConnectSkipOnce("no bike paired")
            return
        }
        if (ConnectMode.load(this) == ConnectMode.ANDROID_AUTO && !SetupHelper.isAndroidAutoInstalled(this)) {
            logAutoConnectSkipOnce("Android Auto not installed")
            return
        }
        if (!WifiGate.isWifiEnabled(this)) {
            // Don't latch autoConnectStarted — retry once the rider turns Wi‑Fi back on.
            WifiGate.ensureEnabledOrPrompt(this, direct = false)
            logAutoConnectSkipOnce("phone Wi‑Fi is off — turn it on to connect")
            return
        }

        val near = BikeLookout.near(this, saved)
        if (near == BikeLookout.Near.NOT_SEEN || near == BikeLookout.Near.UNKNOWN) {
            logAutoConnectSkipOnce("'${BikeMemory.lastBikeName(this)}' not in sight — it will connect when its Wi-Fi appears, with the app open")
            lookFor(saved)
            return
        }
        // A new installation has no location permission yet, so it can't tell whether the bike is near: it looked for it
        // anyway, with Android's search window over the screen of somebody who was on the sofa (28 Dec 2026). The
        // permission first; [onRequestPermissionsResult] comes back here with the answer.
        if (BikeLookout.askFirst(near, locationAllowed(), locationAnswered)) {
            logAutoConnectSkipOnce("asking for the location permission first: without it the phone doesn't say whether the bike is near")
            // This is also reached from under the question itself: asked twice, Android would drop one.
            if (!locationAskedForAuto) {
                locationAskedForAuto = true
                ensureLocationPermission(
                    later = { locationAnswered = true; maybeAutoConnect() },
                    dropped = { locationAskedForAuto = false },
                )
            }
            return
        }
        // Locked from the app a moment ago with the dash still on, or importing from the bike's camera: not a new ride.
        if (!LockHold.allowsAuto(this, LockHold.Trigger.APP_OPENED)) {
            lookFor(saved)
            return
        }
        stopLooking()

        // Committed to connecting — latch so an activity recreation (Google AA foregrounding) or a
        // later onResume doesn't fire a second attempt. Use the main looper (not the view) so a
        // dependency dialog can't cancel the delayed start with the view.
        autoConnectStarted = true
        val why = if (near == BikeLookout.Near.SEEN) "Wi-Fi in range" else "the phone doesn't say what is near (location off or not allowed) — trying anyway"
        log("→ Auto-connect: '${BikeMemory.lastBikeName(this)}' ($why). Disable in Setup ▸ Startup.")
        ProjectionHolder.projection = null   // bike uses the AA pipeline, not mirror
        ensureLocationPermission()
        val activity = this
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try {
                if (activity.isFinishing || activity.isDestroyed) {
                    // Recreated before we fired — let the new instance retry.
                    autoConnectStarted = false
                    return@postDelayed
                }
                if (AndroidAutoService.isOrphan) {
                    log("→ Auto-connect: Android Auto service running with no session (left over) — starting a fresh Connect")
                }
                if ((!AndroidAutoService.isRunning || AndroidAutoService.isOrphan) && !ConnectionState.phase.busy) {
                    DashReport.automatic = true
                    activity.startConnect(saved)
                }
            } catch (e: Exception) {
                LogBus.log("auto-connect failed (app stays open): $e")
                CrashGuard.persistSession(activity)
                ConnectionState.fail(Cause.NOT_STARTED, getString(R.string.conn_detail_auto_connect_failed))
            }
        }, 1200)
    }

    /** Looks for the bike while the app is on screen, see [BikeLookout]. */
    private var lookout: BikeLookout? = null

    private fun lookFor(qr: QrData) {
        if (lookout != null || !resumedNow) return
        lookout = BikeLookout(this, qr) { near ->
            if (near == BikeLookout.Near.NOT_SEEN) LockHold.onWifiGone(this)
            if (near != BikeLookout.Near.SEEN) return@BikeLookout
            maybeAutoConnect()
            maybeResumeFromParked(null)
        }.also { it.start() }
    }

    private fun stopLooking() {
        lookout?.stop()
        lookout = null
    }

    /** Log an auto-connect skip reason only when it changes, so onResume retries don't spam. */
    private fun logAutoConnectSkipOnce(reason: String) {
        if (autoConnectSkipLogged == reason) return
        autoConnectSkipLogged = reason
        log("→ Auto-connect idle: $reason.")
    }

    override fun onDestroy() {
        HubHooks.stopEverything = null
        DashRemote.setTypeOnPhoneHandler(null)
        LogBus.listener = null
        ConnectionState.listener = null
        // When the Android Auto receiver service is running, the whole AA→bike chain (receiver +
        // encoder in the FGS, plus the Wi-Fi + prober in process globals) must OUTLIVE this activity:
        // launching Google Android Auto can destroy/recreate MainActivity mid-hand-off, and tearing
        // the bike down here is exactly what left the dash on a black screen (the pending
        // onSteadyVideo hand-off was cancelled before it could fire). Only tear down when AA is NOT
        // running — i.e. the mirror path or a genuine exit. Full teardown is the "Stop" button.
        // A rebuild (new colours, language or font size) is not an exit: the map and mirror paths have no such service,
        // and the next instance takes the same prober from [BikeLink] and finds the same projection and Wi‑Fi.
        if (!isChangingConfigurations && !AndroidAutoService.isRunning) {
            AaVideoBridge.onSteadyVideo = null
            prober.stop()
            bleWakeUp?.stop()
            bleWakeUp = null
            ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
            ProjectionHolder.projection = null
            ProjectionService.stop(this)
            // NOTE: AndroidAutoService is intentionally NOT stopped here — it is a foreground service
            // meant to keep running when the phone is backgrounded/locked. Use "Stop Android Auto".
            BikeWifi.leave(this, ::log)
            BikeWifiP2p.stop(::log)
        }
        super.onDestroy()
    }

    /** In the "no Android Auto" notice the rider picked the RideScreen map: from now on it is what Connect shows. */
    private fun useMapInstead() {
        ConnectMode.save(this, ConnectMode.MAP)
        log("→ Connect mode: ${ConnectMode.MAP.stored} (picked in the missing-apps notice)")
        renderQuickRow()
        renderDashCard()
    }

    /** First Connect with no saved bike: scan the dash QR (the profile is chosen from it), then [startConnect]. */
    private fun startAaScan() {
        val blocked = DependencyPrompt.showForConnect(this, forScan = true) {
            useMapInstead()
            startAaScan()
        }
        if (blocked) {
            log("→ Scan blocked — missing dependencies (see dialog)")
            return
        }
        log("→ ${if (ConnectMode.load(this) == ConnectMode.MAP) "RideScreen map" else "Android Auto"}: " +
            "scan the bike QR first so we pick the right screen profile.")
        pendingAaStart = true
        ProjectionHolder.projection = null   // the bike gets Android Auto or the map, not the mirror
        ensureLocationPermission()
        try {
            scanLauncher.launch(Intent(this, QrScanActivity::class.java))
        } catch (e: Exception) {
            log("scan launch failed ($e)")
            pendingAaStart = false
        }
    }

    /** Visual test: the active bike's Garage photo as the hero (a faint bike glyph without one). */
    private fun refreshHero() {
        val photo = findViewById<android.widget.ImageView?>(R.id.hero_photo) ?: return
        val bike = BikeMemory.selected(this)
        val bmp = bike?.photoPath?.let { p ->
            runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(p, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 1080) sample *= 2
                android.graphics.BitmapFactory.decodeFile(p, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }
        photo.setImageBitmap(bmp)
        findViewById<View>(R.id.hero_placeholder).visibility = if (bmp == null) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.hero_name).apply {
            text = bike?.name ?: ""
            visibility = if (text.isBlank()) View.GONE else View.VISIBLE // an empty line of 40sp still takes its height
        }
        findViewById<TextView>(R.id.hero_sub).text = bike?.qr?.ssid ?: getString(R.string.main_no_bike_paired_yet)
        // Wordmark: "Ride" and, in gold, "Screen".
        findViewById<TextView>(R.id.brand_title).apply {
            val t = getString(R.string.brand_wordmark)
            val split = t.indexOf("Screen").coerceAtLeast(0)
            text = android.text.SpannableString(t).apply {
                setSpan(
                    android.text.style.ForegroundColorSpan(RideColors.of(this@MainActivity, R.color.brand_gold)),
                    split, t.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
    }

    // ---- Visual test: "today" tiles (km, max speed, dash clock) ----

    private var savedTodayKm = 0.0
    private var savedTodayMax = 0
    /** Android Auto head unit server check: on resume (e.g. back from AA settings), then every 15 s. */
    private val husTicker = object : Runnable {
        override fun run() {
            checkHeadUnitServer()
            statsHandler.postDelayed(this, 15_000L)
        }
    }

    private fun checkHeadUnitServer() {
        val banner = findViewById<View?>(R.id.hus_banner) ?: return
        if (!HeadUnitServer.androidAutoInstalled(this)) return
        Thread({
            val running = HeadUnitServer.probe(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // Only warn on a definite "no"; while connected we can't look (and it's clearly running).
                val aaError = ConnectionState.cause?.aaServer == true
                banner.visibility = if (running == false || aaError) View.VISIBLE else View.GONE
            }
        }, "hus-probe").start()
        findViewById<View>(R.id.hus_open).setOnClickListener { HeadUnitServer.openSettings(this) }
        findViewById<View>(R.id.hus_how).setOnClickListener { HeadUnitServer.showHowTo(this) }
    }

    private val todayTicker = object : Runnable {
        override fun run() {
            renderToday()
            // Manel (22 Oct): "Leído hace 0 s" never moved — the card was only redrawn right after a read.
            renderPkeCard()
            // Live speed on the card while projecting: refresh every second then.
            statsHandler.postDelayed(this, if (ConnectionState.phase == Phase.STREAMING) 1_000L else 5_000L)
        }
    }
    private val statsHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Saved trips of today (read once per resume, off the main thread), then the live ride on top. */
    private fun loadToday() {
        Thread({
            val since = TripsListActivity.startOfDay(System.currentTimeMillis())
            val today = try { TripStore.summaries(this).filter { it.start >= since } } catch (_: Exception) { emptyList() }
            val km = today.sumOf { it.distanceKm }
            val max = today.maxOfOrNull { it.maxKmh } ?: 0
            runOnUiThread {
                savedTodayKm = km
                savedTodayMax = max
                renderToday()
            }
        }, "today-stats").start()
    }

    private fun renderToday() {
        val live = TripLogger.current?.takeIf { it.recording }?.snapshot()
        val km = savedTodayKm + (live?.distanceMeters ?: 0.0) / 1000.0
        val max = maxOf(savedTodayMax, ((live?.maxSpeedMs ?: 0f) * 3.6f).toInt())
        val loc = java.util.Locale.getDefault()
        val imperial = Fmt.imperial(this)
        findViewById<TextView?>(R.id.stat_km)?.text = String.format(loc, "%.1f", FmtCore.distanceValue(km * 1000.0, imperial))
        findViewById<TextView?>(R.id.stat_km_label)?.text = FmtCore.relabel(getString(R.string.stat_km_today), imperial)
        markRecording(live != null)
        findViewById<TextView?>(R.id.stat_max)?.text = if (max > 0) FmtCore.speedValue(max.toDouble(), imperial).toString() else "--"
        findViewById<TextView?>(R.id.stat_max_label)?.text = FmtCore.relabel(getString(R.string.stat_max_today), imperial)
        findViewById<TextView?>(R.id.stat_speed_unit)?.text = FmtCore.speedUnit(imperial)
        // v2.3: while projecting, the current speed takes the place of today's top speed.
        val streaming = ConnectionState.phase == Phase.STREAMING
        findViewById<View?>(R.id.stat_speed_box)?.visibility = if (streaming) View.VISIBLE else View.GONE
        findViewById<View?>(R.id.stat_max_box)?.visibility = if (streaming) View.GONE else View.VISIBLE
        if (streaming) findViewById<TextView?>(R.id.stat_speed)?.text = live?.speedKmh?.let { FmtCore.speedValue(it.toDouble(), imperial).toString() } ?: "--"
        renderQuickRow()
        findViewById<TextView?>(R.id.stat_clock)?.let {
            it.text = java.text.SimpleDateFormat("HH:mm", loc).format(java.util.Date())
            // A button only with the dashes it helps ([ClockLab.canSetClock]); on the rest it is just the time.
            val fixable = ClockLab.canSetClock(BikeMemory.lastQr(this)?.modelId)
            (it.parent as? View)?.apply { isClickable = fixable; isFocusable = fixable }
        }
        renderParked()
        renderLive()
        findViewById<TextView?>(R.id.stat_clock_label)?.setText(
            when {
                ClockLab.resyncInProgress() -> R.string.stat_clock_adjusting
                ClockLab.resyncStuck && ConnectionState.phase == Phase.STREAMING -> R.string.stat_clock_stuck
                ClockLab.resyncGaveUp && ConnectionState.phase == Phase.STREAMING -> R.string.stat_clock_fix
                ConnectionState.phase == Phase.STREAMING -> R.string.stat_clock_ok
                else -> R.string.stat_clock
            }
        )
    }

    /**
     * A ride being recorded: a red dot by today's kilometres, which then open it (to see it or stop it). Until 3.1
     * the "Record" access told it; with nothing recorded, a ride is started from Trips ▸ This ride.
     */
    private fun markRecording(on: Boolean) {
        val label = findViewById<TextView?>(R.id.stat_km_label) ?: return
        val box = label.parent as? View ?: return
        if (on) {
            label.text = android.text.SpannableString("● ${label.text}").apply {
                setSpan(android.text.style.ForegroundColorSpan(RideColors.of(this@MainActivity, R.color.status_error)), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (on == box.isClickable) return
        box.setOnClickListener(if (on) View.OnClickListener { TripActivity.start(this) } else null)
        box.isClickable = on
        box.isFocusable = on
        ViewCompat.setStateDescription(box, if (on) getString(R.string.hn32_recording_cd) else null)
    }

    /** v2.3 · Tap the dash clock while projecting: set it again (one extra resync). */
    private fun wireDashClockTap() {
        val box = findViewById<View?>(R.id.stat_clock)?.parent as? View ?: return
        box.setOnClickListener {
            if (!ClockLab.canSetClock(BikeMemory.lastQr(this)?.modelId)) return@setOnClickListener
            if (ConnectionState.phase != Phase.STREAMING) {
                Toast.makeText(this, R.string.clock_fix_not_connected, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clock_fix_title)
                .setMessage(if (ClockLab.resyncStuck) R.string.clock_stuck_body else R.string.clock_fix_body)
                .setPositiveButton(R.string.clock_fix_ok) { _, _ ->
                    log(ClockLab.clockWrongLine("button"))
                    val ok = BikeLink.prober?.requestClockResync() == true
                    log(if (ok) "→ rider: set the dash clock (manual resync)" else "→ rider: set the dash clock — no live link")
                    if (!ok) Toast.makeText(this, R.string.clock_fix_not_connected, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    // ---- v2.2 home (proposal A) ----

    private class Tile(val sub: TextView, val title: TextView)
    private val tiles = HashMap<Int, Tile>()

    /** Icon bubble (soft colour per shortcut) + title + a live detail line, inside a HomeTile container. */
    private fun buildTile(id: Int, icon: Int, color: Int, title: String, sub: String = "", big: Boolean = false) {
        val box = findViewById<android.widget.LinearLayout?>(id) ?: return
        box.removeAllViews()
        val dp = resources.displayMetrics.density
        // v2.4 line icon (vector, tinted with the tile's accent) in the tinted circle, same look as the widget.
        val bubble = android.widget.ImageView(this).apply {
            setImageResource(icon)
            setColorFilter((color and 0x00FFFFFF) or 0xFF000000.toInt())
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            val pad = ((if (big) 10 else 11) * dp).toInt()
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor((color and 0x00FFFFFF) or 0x33000000)
            }
        }
        val size = ((if (big) 42 else 46) * dp).toInt()
        box.addView(bubble, android.widget.LinearLayout.LayoutParams(size, size))
        val t = TextView(this).apply {
            text = title
            textSize = if (big) 15f else 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            typeface = androidx.core.content.res.ResourcesCompat.getFont(this@MainActivity, R.font.archivo_medium)
            gravity = if (big) android.view.Gravity.START else android.view.Gravity.CENTER
            maxLines = 2
            setPadding(0, (8 * dp).toInt(), 0, 0)
        }
        box.addView(t)
        val st = TextView(this).apply {
            text = sub
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            gravity = t.gravity
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
        }
        box.addView(st)
        tiles[id] = Tile(st, t)
    }

    private fun setTileSub(id: Int, sub: String?) {
        val tile = tiles[id] ?: return
        tile.sub.text = sub.orEmpty()
        tile.sub.visibility = if (sub.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun setupHomeTiles() {
        buildTile(R.id.btn_trips_list, R.drawable.ic_line_trips, 0xFF5B8DEF.toInt(), getString(R.string.home_tile_trips))
        buildTile(R.id.btn_fuel, R.drawable.ic_line_fuel, 0xFFE5774E.toInt(), getString(R.string.home_tile_fuel), getString(R.string.home_tile_fuel_sub))
        buildTile(R.id.btn_maint, R.drawable.ic_line_maint, 0xFF4FB6A6.toInt(), getString(R.string.home_tile_maint))
        buildTile(R.id.btn_traffic_lights, R.drawable.ic_line_traffic, 0xFFE05A5A.toInt(), getString(R.string.home_tile_tl))
        buildTile(R.id.btn_live, R.drawable.ic_line_live, 0xFF5FD07A.toInt(), getString(R.string.home_tile_live))
        buildTile(R.id.btn_help, R.drawable.ic_line_help, 0xFFA98BE0.toInt(), getString(R.string.home_tile_help), getString(R.string.home_tile_help_sub))
        buildTile(R.id.btn_park_photo, R.drawable.ic_line_camera, RideColors.of(this, R.color.brand_gold), getString(R.string.home_big_park), getString(R.string.home_big_park_sub), big = true)
        buildTile(R.id.btn_controls, R.drawable.ic_line_pad, 0xFF5B8DEF.toInt(), getString(R.string.home_big_pad), getString(R.string.home_big_controls_sub), big = true)
        findViewById<View>(R.id.btn_traffic_lights)?.setOnClickListener { startActivity(Intent(this, TrafficLightsActivity::class.java)) }
        findViewById<View>(R.id.parked_walk)?.setOnClickListener {
            val spot = Parking.get(this) ?: return@setOnClickListener
            try { startActivity(Parking.walkIntent(spot)) } catch (_: Exception) {
                Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.parked_view_photo)?.setOnClickListener {
            if (Parking.hasPhoto(this)) ParkingPhotoActivity.start(this) else takeParkingPhoto(thenStop = false)
        }
    }

    /** Extra entries for ❓ Help: the bits that used to sit at the bottom of the home screen. */
    private fun helpExtras(): List<Pair<String, () -> Unit>> = buildList {
        add(getString(if (logPanel.visibility == View.VISIBLE) R.string.main_hide_logs else R.string.help_view_logs) to { toggleLogBtn.performClick(); Unit })
        add(getString(R.string.help_about) to { AboutActivity.start(this@MainActivity); Unit })
        if (BuildConfig.SELF_UPDATE) add(getString(R.string.help_check_update) to { checkUpdateManual(); Unit })
        if (BuildConfig.SELF_UPDATE) add(getString(R.string.help_update_watch) to {
            WearUpdater.showDialog(this@MainActivity) {
                try { wearApkLauncher.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "*/*")) }
                catch (_: Exception) { Toast.makeText(this@MainActivity, R.string.open_failed, Toast.LENGTH_SHORT).show() }
            }; Unit
        })
        // 2.6 menus: passenger mode, keyless box, OBD, camera clips and heart rate moved to the Trips / Bike
        // tabs; the DVR probe to Settings ▸ Advanced. Help only holds help.
        if (Support.available) add(getString(R.string.help_support) to { Support.open(this@MainActivity); Unit })
    }

    /**
     * Parked vs connected: the hero shrinks and the riding shortcuts (park with photo, controls, dash
     * view, current trip, destination search) appear; the parking card only shows when parked.
     */
    // ── 2.6: dashboard card on Home

    private var dashCardKey = ""

    /**
     * The Home dashboard card: preview of the chosen style (drawn offline with sample data, so it works with
     * the bike off), a button to show / hide it on the dash, and one to pick the style. Disconnected, the
     * button turns "Open in the dashboard when connecting" on/off instead.
     */
    /** Called by the style sheet when it closes (also after a rotation: the sheet looks the live Activity up itself). */
    fun refreshDashCard() = renderDashCard(redrawPreview = true)

    private fun renderDashCard(redrawPreview: Boolean = false) {
        val card = findViewById<View?>(R.id.dash_card) ?: return
        val connected = AaVideoBridge.pipeline != null && ConnectionState.phase == Phase.STREAMING
        val design = DashboardMode.design(this)
        val key = "${design.id}|${DashboardMode.isLight(this)}|${DashboardMode.accent(this)}|${DashboardMode.visibleFields(this).sorted()}|${DashboardMode.cardOrder(this)}|${DashPhone.adapterConfigured(this)}|${DashboardMode.background(this).key()}|${DashboardMode.packKey(this)}|${DashboardMode.previewSize(this)}"
        val img = findViewById<ImageView>(R.id.dash_card_preview)
        // 3.1: the picture is drawn at the dash's own 800x416 (or the size of a portrait dash) and shown at the full width of the card, with round corners.
        if (img.clipToOutline.not()) {
            img.clipToOutline = true
            img.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, 14 * resources.displayMetrics.density)
                }
            }
        }
        if (redrawPreview && key != dashCardKey) {
            dashCardKey = key
            val (pw, ph) = DashboardMode.previewSize(this)
            // A portrait dash gets a square box: at the full width it would fill the whole screen.
            (img.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)?.let { lp ->
                val ratio = if (TallLayout.isTall(pw, ph)) "1:1" else "800:416"
                if (lp.dimensionRatio != ratio) { lp.dimensionRatio = ratio; img.layoutParams = lp }
            }
            requestPreview(PreviewJob(design, pw, ph))
        }
        val on = DashboardMode.wanted && connected
        val designName = DashboardMode.activePack(this)?.let { DashPackUi.name(this, it) } ?: getString(DashStyleSheet.designLabelRes(design))
        // "design · mode · hint", like the iPhone's line under the picture.
        val modeName = getString(if (ConnectMode.load(this) == ConnectMode.MAP) R.string.connect_mode_map else R.string.connect_mode_aa)
        val hint = getString(when {
            on -> R.string.hn_hint_on
            connected -> R.string.hn_hint_ready
            else -> R.string.hn_hint_off
        })
        findViewById<TextView>(R.id.dash_card_sub).text = "$designName · $modeName · $hint"
        findViewById<TextView>(R.id.dash_card_style_name).text = designName
        ViewCompat.setStateDescription(img, designName)
        // The picture opens the dashboard settings (show / hide on the dash, open at connect, fields); "Style", the designs
        // straight away, as in the iPhone app. Each leads to the other.
        val open = View.OnClickListener {
            startActivity(
                Intent(this, ControlsActivity::class.java)
                    .putExtra(SettingsSection.EXTRA, SettingsSection.DASHBOARD.key),
            )
        }
        findViewById<View>(R.id.dash_card_options).setOnClickListener {
            if (!supportFragmentManager.isStateSaved && supportFragmentManager.findFragmentByTag(DashStyleSheet.TAG) == null)
                DashStyleSheet().show(supportFragmentManager, DashStyleSheet.TAG)
        }
        img.setOnClickListener(open)
        card.visibility = View.VISIBLE
    }

    // ── 3.2: swiping over the preview changes the design ─────────────────────────────────────────

    private class PreviewJob(val design: DashboardMode.Design, val width: Int, val height: Int)
    private val previews = NewestJob<PreviewJob>()
    private val previewSlide by lazy { DashPreviewSlide(findViewById(R.id.dash_card_preview)) }

    /** Draws the preview off the main thread, one at a time: only the last design asked for is shown. */
    private fun requestPreview(request: PreviewJob) {
        if (!previews.offer(request)) return
        val app = applicationContext
        Thread({
            while (true) {
                val job = previews.take() ?: break
                val bmp = try { DashboardMode.preview(app, job.value.design, job.value.width, job.value.height) } catch (_: Throwable) { null }
                runOnUiThread {
                    if (isDestroyed || !previews.isLatest(job)) return@runOnUiThread
                    if (bmp == null) dashCardKey = ""   // not drawn: try again the next time the card is refreshed
                    previewSlide.show(bmp)
                }
            }
        }, "dash-card-preview").start()
    }

    /** The next (1) or previous (-1) design, like the swipe in the Style sheet: saved at once, and on the dash if it is up. */
    private fun stepDashStyle(delta: Int) {
        if (!DashStyleChoices.step(this, delta)) { previewSlide.release(); return }
        previewSlide.leave(delta)
        dashCardKey = ""   // always draw: the old picture is on its way out
        renderDashCard(redrawPreview = true)
    }

    /**
     * Swipe over the preview. The view keeps its own touch handling (the tap that opens the settings) and the page
     * its scroll until the finger is clearly going sideways; from then on the gesture is ours alone.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewSwipe() {
        val img = findViewById<ImageView?>(R.id.dash_card_preview) ?: return
        val swipe = SwipeGesture(
            slop = android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat(),
            min = 40 * resources.displayMetrics.density,
        )
        img.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { swipe.down(e.rawX, e.rawY); false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (swipe.move(e.rawX, e.rawY)) {
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        // It is no longer a tap: the view drops its pressed state and its click.
                        val cancel = android.view.MotionEvent.obtain(e).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                        v.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    if (swipe.horizontal) previewSlide.drag(swipe.dx(e.rawX))
                    swipe.horizontal
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val ours = swipe.horizontal
                    if (ours) {
                        v.parent.requestDisallowInterceptTouchEvent(false)
                        val delta = swipe.up(e.rawX, e.rawY)
                        if (delta != 0) stepDashStyle(delta) else previewSlide.release()
                    }
                    ours
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    val ours = swipe.horizontal
                    if (ours) previewSlide.release()
                    ours
                }
                else -> swipe.horizontal
            }
        }
        ViewCompat.addAccessibilityAction(img, getString(R.string.hn32_style_next)) { _, _ -> stepDashStyle(1); true }
        ViewCompat.addAccessibilityAction(img, getString(R.string.hn32_style_prev)) { _, _ -> stepDashStyle(-1); true }
    }

    /**
     * 2.7 · group rides on Home, for everybody. Until 3.0-rc3 a rider with a bike linked only had the entry in the
     * Trips tab and took it for missing (test of 10 Dec 2026).
     */
    private fun renderGroupCard() {
        // 3.1: the card became the "Group" access of the quick row (same destination, same states).
        renderQuickRow()
    }

    // ── 3.1: the four quick accesses under the numbers: Key, Park, Group and, since 3.2, what Connect shows ───

    /** [badge]: the small "tap to change" arrows beside the icon (only the Android Auto / map access has them). */
    private class QuickSlot(val box: LinearLayout, val icon: ImageView, val title: TextView, val badge: ImageView?)
    private val quick = HashMap<String, QuickSlot>()

    private fun setupQuickRow() {
        val row = findViewById<LinearLayout?>(R.id.quick_row) ?: return
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        fun slot(id: String, iconRes: Int, badgeRes: Int? = null, onClick: () -> Unit) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                minimumHeight = (60 * dp).toInt()
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
                setBackgroundResource(R.drawable.bg_quick_access)
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
            val icon = ImageView(this).apply { setImageResource(iconRes); scaleType = ImageView.ScaleType.FIT_CENTER }
            val badge = badgeRes?.let { res -> ImageView(this).apply { setImageResource(res); scaleType = ImageView.ScaleType.FIT_CENTER } }
            val iconSize = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt())
            if (badge == null) box.addView(icon, iconSize) else box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(icon, iconSize)
                addView(badge, LinearLayout.LayoutParams((13 * dp).toInt(), (13 * dp).toInt()).apply { marginStart = (5 * dp).toInt() })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (22 * dp).toInt()))
            val title = TextView(this).apply {
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                // One line in every tile so the four keep the same height; a long word shrinks instead of wrapping.
                maxLines = 1
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                typeface = androidx.core.content.res.ResourcesCompat.getFont(this@MainActivity, R.font.archivo_semibold)
                setPadding(0, (5 * dp).toInt(), 0, 0)
                // 13 sp at most, but the floor is in dp: with a big system font "Android Auto" must still fit whole.
                val top = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics).toInt()
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this, (8 * dp).toInt(), top.coerceAtLeast((9 * dp).toInt()), 1, android.util.TypedValue.COMPLEX_UNIT_PX,
                )
            }
            box.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (24 * dp).toInt()))
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (row.childCount > 0) lp.marginStart = (10 * dp).toInt()
            row.addView(box, lp)
            quick[id] = QuickSlot(box, icon, title, badge)
        }
        slot("key", R.drawable.ic_line_lock) { openPkeSheet() }
        slot("park", R.drawable.ic_line_camera) { takeParkingPhoto(thenStop = true) }
        slot("group", R.drawable.ic_line_people) { GroupRideActivity.start(this) }
        slot("mode", R.drawable.ic_line_nav, R.drawable.ic_line_swap) { switchConnectMode() }
        quick["mode"]?.box?.let {
            it.contentDescription = getString(R.string.rt_connect_mode)
            ViewCompat.replaceAccessibilityAction(
                it, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                getString(R.string.hn32_mode_change), null,
            )
        }
        renderQuickRow()
    }

    /** One tap: Connect shows the other thing (Android Auto ⇄ the app's map). Same choice as Bike ▸ "What Connect shows". */
    private fun switchConnectMode() {
        val mode = ConnectModeTile.tap(ConnectMode.load(this), ConnectionState.phase)
        if (mode == null) {
            Toast.makeText(this, R.string.rt_connect_mode_locked, Toast.LENGTH_SHORT).show()
            return
        }
        ConnectMode.save(this, mode)
        log("→ Connect mode: ${mode.stored}")
        renderQuickRow()
        renderDashCard()
    }

    private fun renderQuickRow() {
        if (quick.isEmpty()) return
        val accent = RideColors.of(this, R.color.brand_gold)
        val live = ContextCompat.getColor(this, R.color.status_live)
        fun set(id: String, title: Int, color: Int) {
            val s = quick[id] ?: return
            s.title.setText(title)
            s.icon.setColorFilter(color)
        }
        set("key", R.string.hn_quick_key, accent)
        set("park", R.string.hn_quick_park, accent)
        set("group", R.string.hn_quick_group, if (GroupRide.active) live else accent)
        quick["group"]?.box?.visibility = if (GroupRide.available) View.VISIBLE else View.GONE
        // Read every time: it can also be changed in the Bike tab. The short "Map" because the full name doesn't fit at 360 dp.
        val map = ConnectMode.load(this) == ConnectMode.MAP
        set("mode", if (map) R.string.gpx_map else R.string.connect_mode_aa, accent)
        quick["mode"]?.let { s ->
            s.icon.setImageResource(if (map) R.drawable.ic_line_map else R.drawable.ic_line_nav)
            // No arrows while it cannot be changed; the mode in use stays readable.
            s.badge?.setColorFilter(ContextCompat.getColor(this, R.color.text_secondary))
            s.badge?.visibility = if (ConnectModeTile.locked(ConnectionState.phase)) View.INVISIBLE else View.VISIBLE
            ViewCompat.setStateDescription(s.box, getString(if (map) R.string.connect_mode_map else R.string.connect_mode_aa))
        }
    }

    // ── 3.1: the keyless-box card lives in a sheet (layout sheet_pke), opened by "Key" ──────────

    private val pkeSheet: LinearLayout by lazy { layoutInflater.inflate(R.layout.sheet_pke, null) as LinearLayout }
    private fun <T : View> pkeFind(id: Int): T? = pkeSheet.findViewById(id)

    private fun openPkeSheet() {
        // Without the code set there is nothing to show here: the keyless setup menu opens instead (unchanged).
        if (PkeBattery.code(this).length < 8) { PkeUnlockUi.show(this); return }
        renderPkeCard()
        (pkeSheet.parent as? android.view.ViewGroup)?.removeView(pkeSheet)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.hn_quick_key)
            .setView(pkeSheet)
            .setNeutralButton(R.string.hn_key_more) { _, _ -> PkeUnlockUi.show(this) }
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { (pkeSheet.parent as? android.view.ViewGroup)?.removeView(pkeSheet) }
            .show()
    }

    /** The header is 280dp, or taller when its texts need it (large system font), so the status never covers the title. */
    private fun fitHero() {
        val hero = findViewById<View?>(R.id.hero_card) ?: return
        val top = findViewById<View?>(R.id.hero_top) ?: return
        val block = findViewById<View?>(R.id.hero_block) ?: return
        val density = resources.displayMetrics.density
        val fit = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val below = (block.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin
            val want = maxOf((280 * density).toInt(), top.height + (6 * density).toInt() + block.height + below)
            if (hero.layoutParams.height != want) hero.post { hero.layoutParams = hero.layoutParams.apply { height = want } }
        }
        top.addOnLayoutChangeListener(fit)
        block.addOnLayoutChangeListener(fit)
    }

    private fun renderHomeMode(phase: Phase) {
        renderDashCard()
        renderGroupCard()
        val live = sessionAlive(phase)
        // 3.1: the riding tiles (park, pad, this ride) became the quick row; the section stays in the layout, hidden.
        findViewById<View?>(R.id.live_section)?.visibility = View.GONE
        findViewById<TextView?>(R.id.hero_name)?.textSize = if (live) 34f else 40f
        placeLiveShare(big = live)
        renderParked()
        renderPkeCard()
    }

    /**
     * Manel (14 oct): while connected, "Ruta en directo" belongs among the big riding tiles and
     * "Controles" can drop into the grid. Swap the two views (and their layout params) in place.
     */
    private val TILE_SWAP = false

    private fun placeLiveShare(big: Boolean) {
        // 2.6 menus: the small tiles are hidden (Live route lives in the Trips tab) and "Mando" stays in the big row,
        // so the swap between the two tiles no longer applies.
        if (!TILE_SWAP) return
        val liveTile = findViewById<android.widget.LinearLayout?>(R.id.btn_live) ?: return
        val controls = findViewById<android.widget.LinearLayout?>(R.id.btn_controls) ?: return
        val liveIsBig = liveTile.parent === (findViewById<View>(R.id.btn_park_photo)?.parent)
        if (liveIsBig == big) return
        val pa = liveTile.parent as? android.view.ViewGroup ?: return
        val pb = controls.parent as? android.view.ViewGroup ?: return
        val ia = pa.indexOfChild(liveTile); val ib = pb.indexOfChild(controls)
        val la = liveTile.layoutParams; val lb = controls.layoutParams
        pa.removeView(liveTile); pb.removeView(controls)
        pb.addView(liveTile, ib, lb); pa.addView(controls, ia, la)
        val dp = resources.displayMetrics.density
        fun style(v: android.widget.LinearLayout, asBig: Boolean) {
            v.gravity = if (asBig) (android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START) else android.view.Gravity.CENTER
            v.minimumHeight = ((if (asBig) 112 else 108) * dp).toInt()
            if (asBig) v.setPadding((16 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
            else v.setPadding((6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt())
        }
        style(liveTile, big); style(controls, !big)
        buildTile(R.id.btn_live, R.drawable.ic_line_live, 0xFF5FD07A.toInt(), getString(R.string.home_tile_live), big = big)
        buildTile(R.id.btn_controls, R.drawable.ic_line_pad, 0xFF5B8DEF.toInt(), getString(R.string.controls_controls),
            getString(R.string.home_big_controls_sub), big = !big)
        controls.setOnClickListener { startActivity(Intent(this, ControlsActivity::class.java)) }
        renderLive()
    }

    // ── v2.3: battery + lock card from the keyless box (read only: PkeBattery asks only 008 + 001,7).
    // Only once the PKE code is set (Ayuda → Batería). Reads while the app is in front: every 45 s
    // (15 s while projecting, to catch the engine starting / stopping); after two misses in a row (bike out of range) every 3 min. A reading
    // older than 10 min hides the card.
    private val pkeTicker = object : Runnable {
        override fun run() {
            pkeRefresh()
            val running = ConnectionState.phase.let { it == Phase.STREAMING || it == Phase.MIRRORING }
            val next = when {
                pkeFails >= 2 -> 180_000L
                running -> 15_000L
                else -> 45_000L
            }
            statsHandler.postDelayed(this, next)
        }
    }
    @Volatile private var resumedNow = false
    private var pkeFails = 0

    // Engine state from the battery voltage (Manel, 22 Oct: the dash starts projecting BEFORE the engine
    // starts). The charging system lifts the battery above ~13.2 V; once the engine stops it falls back
    // below ~12.8 V. Two readings in a row, hysteresis in between. Thresholds are a first guess: every
    // transition is logged with its voltage ([PKE] engine ON/OFF) so they can be tuned from real rides.
    /** True / false once known from a voltage read under 3 min ago, else null. State lives in [PkeBattery]. */
    private fun engineState(): Boolean? = PkeBattery.engineState(this)

    private fun pkeRefresh() {
        if (PkeBattery.code(this).length < 8) { renderPkeCard(); return }
        // Don't compete with the connect flow for the radio.
        // B4: no keyless-box reads while bike camera clips download.
        if (PkeLive.cardReading || PkeLive.on || PkeUnlock.holdingBox || ConnectionState.phase.busy || DashcamImport.busy()) { renderPkeCard(); return }
        PkeLive.cardReading = true
        val app = applicationContext
        Thread({
            val res = try { PkeBattery.read(app) } catch (_: Exception) { null }
            runOnUiThread {
                PkeLive.cardReading = false
                if (res?.reading != null) pkeFails = 0 else pkeFails++
                renderPkeCard()
            }
        }, "pke-card").start()
    }


    /** Live voltage while projecting: see [PkeLive]. */
    private fun maybeStartLive() = PkeLive.maybeStart(this)

    /** Unlock / lock / seat / fuel-cap buttons: only once the PKE code and a valid McuID are set. */
    private fun renderPkeActions() {
        val card = pkeFind<View>(R.id.pke_actions_card) ?: return
        val ready = PkeBattery.code(this).length >= 8 && PkeUnlock.isValidMcuId(PkeUnlock.mcuId(this))
        card.visibility = if (ready) View.VISIBLE else View.GONE
        if (!ready) return
        val dp = resources.displayMetrics.density
        fun bind(id: Int, icon: Int, accent: Int, label: Int, action: PkeUnlock.Action) {
            pkeFind<TextView>(id)!!.apply {
                // Tinted circle + line icon on top, label below — same look as the home tiles and the widget.
                val circle = (ContextCompat.getDrawable(this@MainActivity, icon)!!.mutate()).apply { setTint(accent) }
                val size = (34 * dp).toInt()
                val inset = (8 * dp).toInt()
                val bubble = android.graphics.drawable.LayerDrawable(arrayOf(
                    android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor((accent and 0x00FFFFFF) or 0x33000000)
                    },
                    circle,
                )).apply {
                    setLayerInset(1, inset, inset, inset, inset)
                    setBounds(0, 0, size, size)
                }
                setCompoundDrawables(null, bubble, null, null)
                compoundDrawablePadding = (4 * dp).toInt()
                text = getString(label)
                setOnClickListener { PkeUnlockUi.quick(this@MainActivity, action) { pkeRefresh() } }
            }
        }
        bind(R.id.pke_act_unlock, R.drawable.ic_line_unlock, 0xFF5FD07A.toInt(), R.string.pke_short_unlock, PkeUnlock.Action.UNLOCK)
        bind(R.id.pke_act_lock, R.drawable.ic_line_lock, 0xFF5B8DEF.toInt(), R.string.pke_short_lock, PkeUnlock.Action.LOCK)
        bind(R.id.pke_act_seat, R.drawable.ic_line_seat, 0xFF4FB6A6.toInt(), R.string.pke_short_seat, PkeUnlock.Action.CUSHION)
        bind(R.id.pke_act_fuel, R.drawable.ic_line_fuel, 0xFFE5774E.toInt(), R.string.pke_short_fuel, PkeUnlock.Action.OILBOX)
    }

    private fun renderPkeCard() {
        renderPkeActions()
        try { ControlWidget.onReading(applicationContext) } catch (_: Exception) {}
        val card = pkeFind<View>(R.id.pke_card) ?: return
        val r = if (PkeBattery.code(this).length >= 8) PkeBattery.last(this) else null
        val now = System.currentTimeMillis()
        if (r == null || now - r.atMs > 10 * 60_000L || (r.volts == null && r.locked == null)) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        val running = engineState() == true
        // A6: a fresh OBD voltage wins (the box's live link isn't opened for it then).
        val v = ObdLive.freshVolt()?.toFloat() ?: r.volts
        val volts = pkeFind<TextView>(R.id.pke_volts)!!
        volts.text = if (v != null) String.format(java.util.Locale.getDefault(), "%.1f", v) else "--"
        // Manel (22 Oct): orange < 11.5 V parked / < 12.1 V running; red < 11.2 V parked / < 11.8 V running.
        val red = if (running) 11.8f else 11.2f
        val orange = if (running) 12.1f else 11.5f
        volts.setTextColor(
            when {
                v == null -> getColor(R.color.text_primary)
                v < red -> 0xFFE05A5A.toInt()
                v < orange -> 0xFFE5774E.toInt()
                else -> getColor(R.color.text_primary)
            },
        )
        val readText = getString(
            R.string.pke_card_read,
            if (now - r.atMs < 10_000L) getString(R.string.pke_card_just_now)
            else InSentence.relativeTime(
                android.text.format.DateUtils.getRelativeTimeSpanString(r.atMs, now, android.text.format.DateUtils.SECOND_IN_MILLIS).toString(),
                getString(R.string.pke_card_read), now - r.atMs, resources.configuration.locales[0],
            ),
        )
        pkeFind<TextView>(R.id.pke_sub)!!.text = when (engineState()) {
            true -> getString(R.string.engine_running) + " · " + readText
            false -> getString(R.string.engine_stopped) + " · " + readText
            null -> readText
        }
        pkeFind<TextView>(R.id.pke_lock)!!.apply {
            when (r.locked) {
                true -> { text = getString(R.string.pke_card_locked); visibility = View.VISIBLE }
                false -> { text = getString(R.string.pke_card_unlocked); visibility = View.VISIBLE }
                null -> visibility = View.GONE
            }
        }
    }

    private fun renderMaint() {
        findViewById<View?>(R.id.btn_maint)?.setOnClickListener { MaintenanceActivity.start(this) }
        val s = try { Maintenance.mostUrgent(this) } catch (_: Exception) { null }
        setTileSub(R.id.btn_maint, s?.let { "${it.task.name}: ${Maintenance.statusText(this, it)}" })
        val all = try { TripStore.summaries(this) } catch (_: Exception) { emptyList() }
        val trips = all.count { android.text.format.DateUtils.isToday(it.start) }
        // v2.3 · current streak (🔥 N days in a row), from 2 days on.
        val streak = Trophies.currentStreak(all)
        val parts = listOfNotNull(
            if (streak >= 2) getString(R.string.home_streak, streak) else null,
            if (trips > 0) resources.getQuantityString(R.plurals.home_tile_trips_today, trips, trips) else null,
        )
        setTileSub(R.id.btn_trips_list, parts.joinToString(" · ").ifBlank { null })
    }

    private fun renderLive() {
        val box = findViewById<View?>(R.id.btn_live) ?: return
        if (!LiveShare.available) {
            box.alpha = 0.4f
            box.setOnClickListener(null)
            setTileSub(R.id.btn_live, null)
            return
        }
        box.alpha = 1f
        if (LiveShare.active) {
            setTileSub(R.id.btn_live, getString(R.string.home_tile_live_on))
            box.setOnClickListener {
                val app = applicationContext
                // "Stopped" only once the server says so; while it doesn't, LiveShare shows its own message.
                LiveShare.stop(onResult = { confirmed ->
                    if (confirmed) Toast.makeText(app, R.string.live_stopped, Toast.LENGTH_SHORT).show()
                    if (!isDestroyed) renderLive()
                })
                renderLive()
            }
            box.setOnLongClickListener { LiveShare.shareLink(this); true }
        } else {
            setTileSub(R.id.btn_live, if (LiveShare.endPending(this)) getString(R.string.live_end_pending) else null)
            box.setOnClickListener { LiveShare.begin(this) }
            box.setOnLongClickListener(null)
        }
    }

    private fun renderParked() {
        val card = findViewById<View?>(R.id.btn_parked) ?: return
        val spot = Parking.get(this)
        if (spot == null || sessionAlive(ConnectionState.phase)) {
            card.visibility = View.GONE
            return
        }
        val ago = android.text.format.DateUtils.getRelativeTimeSpanString(
            spot.time, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
        )
        val dist = Parking.distanceFromHere(this, spot)
        findViewById<TextView>(R.id.parked_title).text =
            if (dist != null) getString(R.string.home_parked_title_dist, Parking.distanceText(this, dist)) else getString(R.string.home_parked_title)
        // Some languages give "Fa 4 hores", with a capital that is wrong in the middle of "Aparcada …".
        findViewById<TextView>(R.id.parked_sub).text = getString(
            R.string.home_parked_sub,
            InSentence.relativeTime(ago.toString(), getString(R.string.home_parked_sub), System.currentTimeMillis() - spot.time, resources.configuration.locales[0]),
        )
        val hasPhoto = Parking.hasPhoto(this)
        val thumb = findViewById<android.widget.ImageView>(R.id.parked_thumb)
        val file = Parking.photoFile(this)
        if (hasPhoto && thumb.tag != file.lastModified()) {
            thumb.tag = file.lastModified()
            val bmp = runCatching {
                val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 16 }
                android.graphics.BitmapFactory.decodeFile(file.absolutePath, o)?.let { raw ->
                    val deg = when (android.media.ExifInterface(file.absolutePath).getAttributeInt(
                        android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
                        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                    if (deg == 0f) raw else android.graphics.Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height,
                        android.graphics.Matrix().apply { postRotate(deg) }, true)
                }
            }.getOrNull()
            thumb.setImageBitmap(bmp)
        } else if (!hasPhoto) {
            thumb.tag = null
            thumb.setImageResource(R.drawable.ic_place)
            thumb.scaleType = android.widget.ImageView.ScaleType.CENTER
        }
        if (hasPhoto) thumb.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        thumb.clipToOutline = true
        thumb.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                o.setRoundRect(0, 0, v.width, v.height, 16 * resources.displayMetrics.density)
            }
        }
        (findViewById<View>(R.id.parked_view_photo) as? MaterialButton)?.setText(
            if (hasPhoto) R.string.home_view_photo else R.string.parked_add_photo,
        )
        card.visibility = View.VISIBLE
        card.setOnClickListener { showParkedOptions(spot) }
        card.setOnLongClickListener {
            Parking.clear(this)
            Toast.makeText(this, R.string.parked_cleared, Toast.LENGTH_SHORT).show()
            renderParked()
            true
        }
    }

    /** Update the big status header + Connect button label from a [ConnectionState] transition. */
    private fun renderStatus(phase: Phase, detail: String) {
        maybeStartLive()
        statusView.text = getString(ConnectionState.labelRes) +
            (if (ClockLab.resyncInProgress() && phase != Phase.STOPPED && phase != Phase.IDLE)
                " · " + getString(R.string.clock_resyncing) else "") +
            (if ((phase == Phase.STREAMING || phase == Phase.MIRRORING) && engineState() == true)
                " · " + getString(R.string.engine_running) else "")
        // Without a text of its own, a connection under way shows the bike: "tap Connect" is only for when there is none.
        bikeView.text = detail.ifBlank { (if (phase.inUse) BikeMemory.lastBikeName(this) else null) ?: bikeLabelText() }
        val color = when (phase) {
            Phase.STREAMING, Phase.MIRRORING -> ContextCompat.getColor(this, R.color.status_live)
            Phase.ERROR -> RideColors.of(this, R.color.status_error)
            else -> if (phase.busy) ContextCompat.getColor(this, R.color.status_busy)
                    else ContextCompat.getColor(this, R.color.status_idle)
        }
        statusView.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        statusIcon.setColorFilter(color)
        statusProgress.visibility = if (phase.busy) View.VISIBLE else View.GONE

        // The bike's link ports are held by the official CFMoto app — offer to close it (see
        // EasyConnProber's bind-conflict path). Show once per error so we don't nag on every redraw.
        if (phase == Phase.ERROR && RivalClient.portsHeld) {
            if (!rivalPromptShown) { rivalPromptShown = true; promptCloseRival() }
        } else {
            rivalPromptShown = false
        }
        // Only a confirmed kill-switch with a live internet VPN — Map↔AA blips can leave a stale
        // "kill-switch" detail without an actual VPN; don't nag in that case.
        if (phase == Phase.ERROR &&
            ConnectionState.cause == Cause.VPN &&
            BikeWifi.isVpnActive(this)
        ) {
            if (!vpnPromptShown) { vpnPromptShown = true; promptVpnKillSwitch() }
        } else {
            vpnPromptShown = false
        }
        connectBtn.text = when {
            phase.busy -> getString(R.string.main_stop)
            phase == Phase.STREAMING || phase == Phase.MIRRORING -> getString(R.string.main_stop)
            BikeMemory.hasSaved(this) ->
                getString(R.string.main_connect_to, BikeMemory.lastBikeName(this) ?: "")
            else -> getString(R.string.main_connect)
        }
        (connectBtn as? MaterialButton)?.setIconResource(
            if (phase.busy || phase == Phase.STREAMING || phase == Phase.MIRRORING) {
                R.drawable.ic_stop
            } else {
                R.drawable.ic_power
            },
        )
        updateButtonStates(phase)
        // New app colours chosen while a connect was under way wait for its end (see RideThemeStore.mayRecreate).
        if (resumedNow) RideThemeStore.recreateIfOld(this)
    }

    /** Enable actions that make sense in the current [phase]. */
    private fun updateButtonStates(phase: Phase) {
        val live = phase == Phase.STREAMING || phase == Phase.MIRRORING
        val busy = phase.busy
        // Connect/Stop always tappable except pure idle race — Stop while busy/live, Connect otherwise.
        connectBtn.isEnabled = true
        applyCancelLockLook()
        // Map stays available while live so the rider can switch dash content.
        setEnabled(R.id.btn_gpx, !busy || live)
        setEnabled(R.id.btn_aa_stop, busy || live)
        renderHomeMode(phase)
        // v2.2: "Android Auto didn't attach / attached then dropped" is almost always its head unit
        // server (stopped, or hung after the last session). Put the shortcut right under the error
        // instead of waiting for the 15 s probe, which can't see the hung case at all.
        val aaFailed = ConnectionState.cause?.aaServer == true
        findViewById<View?>(R.id.hus_banner)?.let { banner ->
            if (aaFailed || HeadUnitServer.waitingForRider) {
                banner.visibility = View.VISIBLE
                findViewById<View>(R.id.hus_open).setOnClickListener { HeadUnitServer.openSettings(this) }
                findViewById<View>(R.id.hus_how).setOnClickListener { HeadUnitServer.showHowTo(this) }
            } else if (sessionAlive(phase) || (phase.busy && HeadUnitServer.lastKnown == true)) banner.visibility = View.GONE
        }
    }

    private val cancelLockRestore = Runnable { applyCancelLockLook() }

    /** While the Stop tap is ignored (first seconds of a connect), show the button faded so it reads as not pressable. */
    private fun applyCancelLockLook() {
        connectBtn.removeCallbacks(cancelLockRestore)
        val left = CANCEL_LOCK_MS - (android.os.SystemClock.elapsedRealtime() - connectStartedAt)
        if (ConnectionState.phase.busy && left in 1..CANCEL_LOCK_MS) {
            connectBtn.animate().cancel()
            connectBtn.alpha = 0.4f
            connectBtn.postDelayed(cancelLockRestore, left)
        } else if (connectBtn.alpha < 1f) {
            connectBtn.animate().alpha(1f).setDuration(250).start()
        }
    }

    private fun setEnabled(id: Int, enabled: Boolean) {
        findViewById<View>(id)?.let {
            it.isEnabled = enabled
            it.alpha = if (enabled) 1f else 0.4f
        }
    }

    /** Show which bike (if any) is remembered, under the status header. */
    private fun refreshBikeLabel() {
        bikeView.text = bikeLabelText()
    }

    /**
     * The official CFMoto app is holding the mirroring-link ports. Android won't let us silently
     * force-stop another app, so offer a best-effort background kill and a one-tap jump to its
     * App-info screen (guaranteed Force stop), then reconnect.
     */
    private fun promptCloseRival() = showSafely("other app dialog") {
        val appName = RivalClient.suspectLabel(this)
        val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.main_rival_title)
            .setNegativeButton(R.string.crash_dialog_dismiss, null)
            .setCancelable(true)
        if (appName != null) {
            // An official bike app (Zontes, CFMoto, Carbit Ride) is installed: offer to close it, or its App-info page.
            builder.setMessage(getString(R.string.main_rival_msg_installed, appName))
                .setPositiveButton(R.string.main_rival_close_retry) { _, _ ->
                    val killed = RivalClient.closeBestEffort(this)
                    log(if (killed) "→ asked Android to close the other apps that use the link (named: $appName); retrying…"
                        else "→ couldn't auto-close $appName — open its settings to Force stop.")
                    connectLater(1500)
                }
                .setNeutralButton(R.string.setup_app_settings) { _, _ ->
                    if (!RivalClient.openAppInfo(this)) {
                        Toast.makeText(this, R.string.main_settings_failed, Toast.LENGTH_SHORT).show()
                    }
                }
        } else {
            // None of the known apps is installed: say what to look for, and just offer to retry.
            builder.setMessage(R.string.main_rival_msg_unknown)
                .setPositiveButton(R.string.ux_retry) { _, _ -> reconnectSavedBike() }
        }
        builder.show()
    }

    /**
     * Always-on VPN with connection blocking prevents pinning sockets to bike Wi-Fi (EPERM).
     * Offer a shortcut into system VPN settings; the user must disable the kill-switch or VPN.
     */
    private fun promptVpnKillSwitch() = showSafely("VPN dialog") {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vpn_dialog_title)
            .setMessage(R.string.vpn_dialog_message)
            .setPositiveButton(R.string.vpn_dialog_settings) { _, _ ->
                try {
                    startActivity(Intent("android.net.vpn.SETTINGS"))
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
                    } catch (_: Exception) {
                        Toast.makeText(this, R.string.main_vpn_hint, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(R.string.crash_dialog_dismiss, null)
            .setCancelable(true)
            .show()
    }

    /** A Connect put off a moment (the official app is being closed, the panel changes shape). Any other Connect or a Stop takes its place. */
    private var laterConnect: Runnable? = null

    private fun connectLater(ms: Long) {
        cancelLaterConnect()
        laterConnect = Runnable { laterConnect = null; reconnectSavedBike() }.also { connectBtn.postDelayed(it, ms) }
    }

    private fun cancelLaterConnect() {
        laterConnect?.let { connectBtn.removeCallbacks(it) }
        laterConnect = null
    }

    /**
     * Try again with the saved bike what was being started: the map with its route, or Android Auto (which clears the map
     * session when it starts). Until 3.2 it was always Android Auto, also when the map was what had failed.
     */
    private fun reconnectSavedBike() {
        val saved = BikeMemory.lastQr(this) ?: return
        ProjectionHolder.projection = null
        ensureLocationPermission()
        if (GpxSession.active) beginGpxProjection(toBike = true, restart = true) else startAaFlow(saved)
    }

    private fun bikeLabelText(): String {
        val name = BikeMemory.lastBikeName(this)
        return if (name != null) getString(R.string.main_paired, name)
        else getString(R.string.main_no_bike_paired)
    }

    /**
     * Join the bike Wi-Fi and start the PXC prober.
     *
     * When [gateOnAaSteady] is true (Android Auto path), the prober start is handed to [BikeLink],
     * which waits until AA video is also steady — so this Wi-Fi join can run in parallel with AA
     * boot. When false (mirror path), the prober starts as soon as Wi-Fi is bound.
     *
     * Uses applicationContext + the process-global prober (not this activity) so the hand-off
     * completes even if the activity is destroyed/recreated after it was armed.
     */
    /** T350X-style dashes: switch from the SoftAP request to Wi‑Fi Direct once per connect. */
    private val p2pFallbackDone = java.util.concurrent.atomic.AtomicBoolean(false)
    private var p2pFallback: (String) -> Unit = {}

    private fun joinWifi(qr: QrData, gateOnAaSteady: Boolean) {
        if (!WifiGate.ensureEnabledOrPrompt(this)) return
        // Whatever goes on the dash, the wait for the bike is over, and so is its "tap to connect" notice: only
        // Android Auto ended it, and with the map the notice came up 40 s into the ride (3.0).
        BikeWatchService.stop(this)
        BtConnectTrigger.clearNotification(this)
        stopLooking()
        ConnectionState.set(Phase.JOINING_WIFI)
        val transport = AppSettings.transport(this)
        ClockLab.phoneHotspotDash = qr.supportsPhoneHotspot && qr.pwd.isEmpty()
        // Phone-hosts-hotspot (Zontes action=128 / no SoftAP pwd): dash joins the phone.
        if (qr.supportsPhoneHotspot && qr.pwd.isEmpty()) {
            joinPhoneHotspot(qr, gateOnAaSteady)
            return
        }
        // AUTO: P2P when the QR is P2P-only (incl. non-DIRECT SSIDs — join by MAC), or DIRECT-*.
        // SoftAP fallback remains in joinWifiP2p.onFailed for SoftAP-capable units.
        // Never force P2P when the QR is SoftAP-only (action bit3 clear) — Setup→P2P on those
        // bikes only burns 25s then falls back (Benelli TRK / bj* SSIDs in the field).
        val useP2p = when (transport) {
            WifiTransport.P2P -> qr.supportsP2p || !qr.supportsAp
            WifiTransport.AP -> false
            WifiTransport.AUTO ->
                (qr.supportsP2p && !qr.supportsAp) ||
                    (qr.ssid.startsWith("DIRECT-", ignoreCase = true) &&
                        (qr.supportsP2p || !qr.supportsAp))
        }
        // Per-bike memory refines AUTO only (an explicit P2P/AP setting is the rider's call): once a
        // transport has produced a live link for THIS bike, use it and skip the dead path. Some dashes
        // advertise DIRECT-* + SoftAP, so AUTO tries P2P first and burns the whole timeout on every
        // connect even when P2P never forms a group on this phone, while SoftAP connects in seconds.
        val remembered = if (transport == WifiTransport.AUTO) BikeMemory.winningTransport(this, qr.ssid) else null
        val effUseP2p = when {
            remembered == "AP" && qr.supportsAp -> false
            remembered == "P2P" && qr.supportsP2p -> true
            else -> useP2p
        }
        if (remembered != null && effUseP2p != useP2p) {
            log("→ transport memory: '$remembered' connected before for '${qr.ssid}' — using it, skipping the dead path")
        }
        if (transport == WifiTransport.P2P && !useP2p) {
            log(
                "→ Setup Wi‑Fi transport is P2P but QR is SoftAP-only " +
                    "(action=${qr.action} ssid=${qr.ssid}) — joining SoftAP instead",
            )
        }
        if (effUseP2p) {
            val isDirect = qr.ssid.startsWith("DIRECT-", ignoreCase = true)
            // P2P-only QRs with a SoftAP-style SSID and a password burn ~40s on MAC ERROR
            // (Voge-5G / ZT5G…). Prefer SoftAP immediately, MAC or not: the Zontes T350X (QR
            // action=8 + ssid ZT5G… + pwd + mac, 20 Oct 2026) never formed a P2P group, then joined
            // its SoftAP in 3 s.
            // Once Wi‑Fi Direct has worked for this dash, go straight there next time.
            // "Force Wi‑Fi Direct" is the rider's word and is tried first when there is an address to call: it was ignored
            // here (368K, 30 Dec: forced, and still on the access point that kept dropping).
            val forced = transport == WifiTransport.P2P && !qr.mac.isNullOrBlank()
            if (!isDirect && qr.pwd.isNotEmpty() && remembered != "P2P" && !forced) {
                log(
                    "→ QR says P2P-only; SSID '${qr.ssid}' is not DIRECT-* and has a password — " +
                        "joining SoftAP first (skip Wi‑Fi Direct)",
                )
            } else {
                if (!isDirect) {
                    log(
                        "→ QR says P2P-only; SSID '${qr.ssid}' is not DIRECT-* — " +
                            "trying Wi‑Fi Direct by MAC (then SoftAP fallback)",
                    )
                }
                joinWifiP2p(qr, gateOnAaSteady)
                return
            }
        }
        // Wi‑Fi Direct dash whose group we join as a normal network (Zontes T350X: QR action=8 with
        // ssid + password). Its network rarely appears in plain scans: probe for it by name and keep
        // Wi‑Fi Direct discovery running alongside (see [P2pWarmUp]).
        val p2pGroupAsAp = qr.supportsP2p && !qr.supportsAp && qr.pwd.isNotEmpty() &&
            !qr.ssid.startsWith("DIRECT-", ignoreCase = true)
        BikeWifiP2p.stop(LogBus::log)   // another bike's group, or the wait for it
        if (p2pGroupAsAp) P2pWarmUp.start(applicationContext, qr, LogBus::log) {
            // It is there. A dash that can be joined as a normal network shows it in the scans within seconds of this
            // (T350X); one that does not is only reached over Wi‑Fi Direct, and waiting on cost 30 to 40 s.
            val joinedBefore = BikeMemory.winningTransport(this, qr.ssid) == "AP"
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (!joinedBefore && BikeWifi.isActive && BikeWifi.currentNetwork == null && !BikeWifiP2p.isConnected &&
                    P2pWarmUp.matchingScanResults(applicationContext, qr.ssid, null).isEmpty()
                ) p2pFallback("the dash answers over Wi‑Fi Direct and its network is on no scan")
            }, DIRECT_GRACE_MS)
        }
        // Zontes T350X on a Samsung A56 / Android 16 (Inky, 21 Oct 2026): the dash was in the scan cache at
        // -40 dBm yet the "hidden SSID" request never matched it (picker: "no device found"), 90 s at a
        // time. When the scan cache has it, ask for that exact access point as a normal visible network.
        @Suppress("DEPRECATION")
        val knownAp = if (p2pGroupAsAp) {
            P2pWarmUp.matchingScanResults(applicationContext, qr.ssid, null).firstOrNull()?.BSSID
        } else null
        if (p2pGroupAsAp) {
            LogBus.log(
                if (knownAp != null) "→ T350X-style dash: '${qr.ssid}' is in the scan cache — asking for that exact access point ($knownAp)"
                else "→ T350X-style dash: '${qr.ssid}' not in the scan cache yet — probing by name",
            )
            // If the SoftAP request has not produced a network after 30 s, try Wi‑Fi Direct by the QR address.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (BikeWifi.isActive && BikeWifi.currentNetwork == null && !BikeWifiP2p.isConnected) {
                    p2pFallback("SoftAP request produced no network in 30 s")
                }
            }, 30_000L)
        }
        p2pFallbackDone.set(false)
        p2pFallback = { why ->
            if (p2pFallbackDone.compareAndSet(false, true)) {
                LogBus.log("→ $why — trying Wi‑Fi Direct by the QR address")
                BikeWifi.leave(applicationContext, LogBus::log)
                P2pWarmUp.stop("handing over to Wi‑Fi Direct")
                joinWifiP2p(qr, gateOnAaSteady)
            }
        }
        BikeWifi.reuseOrJoin(
            context = applicationContext,
            ssid = qr.ssid,
            psk = qr.pwd,
            hidden = p2pGroupAsAp && knownAp == null,
            bssid = knownAp,
            onFirstJoinFailed = if (p2pGroupAsAp) ({ p2pFallback("the phone refused the dash's access point") }) else null,
            onAvailable = { network ->
                WifiGate.cancelNotification(applicationContext)
                P2pWarmUp.stop("bike Wi‑Fi joined")
                // SoftAP got Wi-Fi up for this bike → remember it so AUTO skips P2P next time.
                BikeMemory.setWinningTransport(applicationContext, qr.ssid, "AP")
                if (gateOnAaSteady) {
                    LogBus.log("→ bike Wi-Fi bound (waiting for AA video to go steady)")
                    BikeLink.markWifiReady(network)
                } else {
                    // Map / Mirror: no AA gating — rebuild PXC immediately on the bound network.
                    ConnectionState.set(Phase.PXC_CONNECTING)
                    LogBus.log("→ Wi-Fi bound; starting EasyConn PXC flow …")
                    try {
                        (BikeLink.prober ?: prober).start(network ?: BikeWifi.currentNetwork)
                    } catch (e: Exception) {
                        LogBus.log("prober start failed: $e")
                    }
                }
            },
            onLost = { LogBus.log("bike network lost") },
            log = LogBus::log,
        )
    }

    /**
     * Dash is the Wi‑Fi client (Carbit `action=128`). Android cannot create a hotspot with the
     * dash SSID/password for us — show assist dialog, open tether settings, then poll for EasyConn.
     */
    private fun joinPhoneHotspot(qr: QrData, gateOnAaSteady: Boolean) {
        LogBus.log(
            "→ phone-hotspot mode (action=${qr.action} mac=${qr.mac}) — " +
                "assist dialog (app cannot create AP; set dash SSID/pwd in system hotspot)",
        )
        ConnectionState.set(Phase.JOINING_WIFI, getString(R.string.main_phone_hotspot_status))
        // v2.3: do what Carbit Ride does — our own hotspot + its details to the dash over Bluetooth.
        if (CarbitBtNet.findDash(this, qr.mac) != null) {
            Thread({
                val ok = CarbitBtNet.run(applicationContext, qr.mac)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (ok) startPhoneHotspotScan(gateOnAaSteady) else showHotspotAssist(qr, gateOnAaSteady)
                }
            }, "carbit-btnet").start()
            return
        }
        showHotspotAssist(qr, gateOnAaSteady)
    }

    private fun showHotspotAssist(qr: QrData, gateOnAaSteady: Boolean) {
        PhoneHotspotAssist.showSetupDialog(
            activity = this,
            qr = qr,
            onContinue = { startPhoneHotspotScan(gateOnAaSteady) },
            onCancel = {
                ConnectionState.fail(Cause.HOTSPOT_SETUP, getString(R.string.main_phone_hotspot_cancelled))
            },
        )
    }

    /** Poll for tether iface (~45s) then NSD / subnet EasyConn scan. */
    private fun startPhoneHotspotScan(gateOnAaSteady: Boolean) {
        // 125M (18 Oct): the dash told us over BLE that it joined OUR hotspot and gave its address —
        // go straight there. Scanning for a "tether interface" missed the local-only hotspot.
        CarbitBleNet.takeJoined()?.let { (us, dash) ->
            ConnectionState.set(Phase.JOINING_WIFI, getString(R.string.main_phone_hotspot_status))
            Thread({
                try {
                    val bind = java.net.InetAddress.getByName(us) as java.net.Inet4Address
                    val peer = java.net.InetAddress.getByName(dash) as java.net.Inet4Address
                    LogBus.log("[HOTSPOT] dash is on our own hotspot at $dash (we are $us) — no scan needed")
                    hotspotHandOff(bind, peer, gateOnAaSteady)
                } catch (e: Exception) {
                    LogBus.log("[HOTSPOT] direct hand-off failed: $e")
                    runOnUiThread {
                        ConnectionState.fail(Cause.HOTSPOT_NO_DASH, getString(R.string.conn_detail_hotspot_handoff), "hotspot hand-off failed")
                    }
                }
            }, "phone-hotspot-direct").apply { isDaemon = true }.start()
            return
        }
        val creds = PhoneHotspotAssist.loadCreds(this)
        if (creds.ssid.isNotEmpty()) {
            Toast.makeText(
                this,
                getString(R.string.main_phone_hotspot_waiting_named, creds.ssid),
                Toast.LENGTH_LONG,
            ).show()
        } else {
            Toast.makeText(this, R.string.main_phone_hotspot_hint, Toast.LENGTH_LONG).show()
        }
        ConnectionState.set(Phase.JOINING_WIFI, getString(R.string.main_phone_hotspot_status))
        Thread({
            try {
                var subnets = emptyList<PhoneHotspotScan.Subnet>()
                val pollRounds = 30 // ~45s at 1.5s
                for (i in 0 until pollRounds) {
                    if (ConnectionState.phase == Phase.STOPPED) return@Thread
                    // Addresses the phone has as a CLIENT (mobile data, home Wi‑Fi…) are never the
                    // hotspot: the 125M log (15 Oct) "found" rmnet_data3 / home wlan0 and then
                    // claimed the hotspot was on. Tethering interfaces aren't client networks.
                    val clientAddrs = try {
                        val cm = getSystemService(android.net.ConnectivityManager::class.java)
                        @Suppress("DEPRECATION")
                        cm.allNetworks.flatMap { n -> cm.getLinkProperties(n)?.linkAddresses?.map { it.address }.orEmpty() }.toSet()
                    } catch (_: Exception) { emptySet() }
                    subnets = PhoneHotspotScan.tetheringSubnets(excluding = clientAddrs)
                        .filterNot { sn -> listOf("rmnet", "ccmni", "v4-", "clat", "tun", "ppp", "dummy").any { sn.interfaceName.lowercase().startsWith(it) } }
                    if (subnets.isNotEmpty()) break
                    if (i == 0 || i % 5 == 0) {
                        LogBus.log(
                            "[HOTSPOT] waiting for tether interface… " +
                                "(${i + 1}/$pollRounds) set Android hotspot" +
                                creds.ssid.takeIf { it.isNotEmpty() }?.let { " SSID='$it'" }.orEmpty(),
                        )
                    }
                    try {
                        Thread.sleep(1_500)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
                if (subnets.isEmpty()) {
                    // What the phone does have, so a log tells "hotspot off" from "hotspot not recognised".
                    LogBus.log("[HOTSPOT] interfaces: " + PhoneHotspotScan.snapshotInterfaces()
                        .filter { it.isUp && !it.isLoopback }
                        .joinToString(" · ") { i -> i.name + " " + i.addresses.filter { it.first is java.net.Inet4Address }.joinToString(",") { "${it.first.hostAddress}/${it.second}" } })
                    LogBus.log(
                        "[HOTSPOT] no tether interface after wait — open hotspot settings " +
                            "and set the dash SSID/password, then Connect again",
                    )
                    runOnUiThread {
                        ConnectionState.fail(Cause.HOTSPOT_SETUP, getString(R.string.main_phone_hotspot_no_iface))
                        // The scan runs ~45 s; the screen may be gone by now (BadTokenException in 2.3 and, with only
                        // the isFinishing check, still in 2.4.1).
                        showSafely("hotspot dialog") {
                            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                                .setTitle(R.string.main_phone_hotspot_dialog_title)
                                .setMessage(R.string.main_phone_hotspot_no_iface)
                                .setPositiveButton(R.string.main_phone_hotspot_open_settings) { _, _ ->
                                    PhoneHotspotAssist.openHotspotSettings(this)
                                }
                                .setNegativeButton(android.R.string.ok, null)
                                .show()
                        }
                    }
                    return@Thread
                }
                val subnet = subnets.first()
                LogBus.log(
                    "[HOTSPOT] using ${subnet.interfaceName} " +
                        "${subnet.localAddress.hostAddress}/${subnet.prefixLength}",
                )
                // Prefer NSD first (works when multicast reaches the tether iface).
                val nsd = EasyConnDiscovery.discoverNsd(applicationContext, LogBus::log)
                val peer = nsd?.host
                    ?: PhoneHotspotScan.findEasyConnPeer(subnet, LogBus::log)
                if (peer == null) {
                    runOnUiThread {
                        ConnectionState.fail(Cause.HOTSPOT_NO_DASH, getString(R.string.main_phone_hotspot_no_peer))
                        Toast.makeText(
                            this,
                            getString(R.string.main_phone_hotspot_no_peer),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    return@Thread
                }
                hotspotHandOff(subnet.localAddress, peer, gateOnAaSteady)
            } catch (e: Exception) {
                LogBus.log("[HOTSPOT] failed: $e")
                runOnUiThread {
                    ConnectionState.fail(Cause.HOTSPOT_NO_DASH, getString(R.string.main_phone_hotspot_no_peer), "hotspot scan failed")
                }
            }
        }, "phone-hotspot-scan").apply { isDaemon = true }.start()
    }

    /** Dash found on the phone's hotspot: hand the link to EasyConn (now, or once AA is steady). */
    private fun hotspotHandOff(bindIp: java.net.Inet4Address, peer: java.net.Inet4Address, gateOnAaSteady: Boolean) {
        runOnUiThread {
            WifiGate.cancelNotification(applicationContext)
            if (gateOnAaSteady) {
                LogBus.log(
                    "→ hotspot peer ${peer.hostAddress} (waiting for AA); " +
                        "bind=${bindIp.hostAddress}",
                )
                BikeLink.markP2pReady(bindIp, peer)
            } else {
                ConnectionState.set(Phase.PXC_CONNECTING)
                LogBus.log("→ hotspot peer ${peer.hostAddress}; starting EasyConn PXC …")
                try {
                    (BikeLink.prober ?: prober).start(
                        network = null,
                        gatewayOverride = peer,
                        bindIpOverride = bindIp,
                    )
                } catch (e: Exception) {
                    LogBus.log("prober start failed: $e")
                }
            }
        }
    }

    /** Wi‑Fi Direct Group Owner path (CL‑C450 / some DIRECT- SSIDs / Zontes MAC join). */
    /** A Wi‑Fi Direct join waiting for its permission answer. */
    private var pendingP2p: Pair<QrData, Boolean>? = null

    private fun joinWifiP2p(qr: QrData, gateOnAaSteady: Boolean) {
        if (!WifiGate.ensureEnabledOrPrompt(this)) return
        if (!BikeWifiP2p.hasPermission(this)) {
            // Without it every Wi‑Fi Direct call fails with a bare ERROR (350D, 20 Oct 2026).
            LogBus.log("→ Wi‑Fi Direct needs ${BikeWifiP2p.permissionName().substringAfterLast('.')} — asking")
            pendingP2p = qr to gateOnAaSteady
            ActivityCompat.requestPermissions(this, arrayOf(BikeWifiP2p.permissionName()), REQ_P2P_PERM)
            return
        }
        LogBus.log("→ joining via Wi‑Fi Direct (P2P)")
        // How long to wait for a P2P group before failing over to SoftAP:
        //  - "P2P" remembered  → proven P2P device on this phone; give it the full window.
        //  - SoftAP advertised → a working fallback exists, so bail (12s) when P2P is hopeless
        //    (some phones ERROR on every join attempt in <1s but the group never forms).
        //  - otherwise (P2P-only) → full window; there is nothing to fall back to.
        val known = BikeMemory.winningTransport(this, qr.ssid)
        val p2pTimeout = when {
            known == "P2P" -> BikeWifiP2p.CONNECT_TIMEOUT_MS
            qr.supportsAp && qr.pwd.isNotEmpty() -> 12_000L
            else -> BikeWifiP2p.CONNECT_TIMEOUT_MS
        }
        val keepGroup = MapSwitch.keepGroup(phaseBeforeSwitch ?: Phase.IDLE, BikeWifiP2p.isConnected, gateOnAaSteady)
        phaseBeforeSwitch = null
        BikeWifiP2p.connect(
            context = applicationContext,
            qr = qr,
            timeoutMs = p2pTimeout,
            keepGroup = keepGroup,
            dashAnswered = { (BikeLink.prober ?: prober).dashSeen },
            onConnected = { bindIp, gatewayIp ->
                WifiGate.cancelNotification(applicationContext)
                // P2P actually formed a group for this bike → remember it (some DIRECT-* bikes need P2P).
                BikeMemory.setWinningTransport(applicationContext, qr.ssid, "P2P")
                P2pClientDiscovery.startFor(applicationContext, qr, bindIp, gatewayIp)
                if (gateOnAaSteady) {
                    LogBus.log("→ P2P bound (waiting for AA video); bike=${gatewayIp.hostAddress}")
                    BikeLink.markP2pReady(bindIp, gatewayIp)
                } else {
                    ConnectionState.set(Phase.PXC_CONNECTING)
                    LogBus.log("→ P2P bound; starting EasyConn PXC flow …")
                    try {
                        (BikeLink.prober ?: prober).start(
                            network = null,
                            gatewayOverride = gatewayIp,
                            bindIpOverride = bindIp,
                        )
                    } catch (e: Exception) {
                        LogBus.log("prober start failed: $e")
                    }
                }
            },
            onFailed = { reason ->
                if (qr.pwd.isEmpty() || qr.ssid.startsWith("PHONE-HOTSPOT", ignoreCase = true)) {
                    // v2.3 · Zontes 350D (QR with only mac + name): Wi‑Fi Direct never formed a group.
                    // If the dash's own group shows up in the scan cache (same name, or the QR address
                    // apart from the first octet), join it like a normal network instead: open if it
                    // is open, else with the Carbit default password seen on other Carbit dashes.
                    val seen = P2pWarmUp.matchingScanResults(applicationContext, qr.name ?: qr.ssid, qr.mac)
                    seen.take(3).forEach {
                        @Suppress("DEPRECATION")
                        LogBus.log("[P2P] dash network in the scan cache: '${it.SSID}' ${it.BSSID} ${it.frequency} MHz ${it.level} dBm ${it.capabilities}")
                    }
                    val legacy = seen.firstOrNull()
                    @Suppress("DEPRECATION")
                    val legacySsid = legacy?.SSID?.takeIf { it.isNotBlank() }
                    if (legacy != null && legacySsid != null && !qr.ssid.startsWith("PHONE-HOTSPOT", ignoreCase = true)) {
                        val caps = legacy.capabilities.orEmpty()
                        val open = !caps.contains("WPA") && !caps.contains("SAE") && !caps.contains("WEP") && !caps.contains("PSK")
                        val psk = if (open) "" else CARBIT_DEFAULT_PSK
                        LogBus.log("P2P join failed: $reason — trying the dash's network '$legacySsid' as normal Wi‑Fi (${if (open) "open" else "Carbit default password"})")
                        if (!WifiGate.ensureEnabledOrNotify(applicationContext)) return@connect
                        BikeWifi.join(
                            context = applicationContext,
                            ssid = legacySsid,
                            psk = psk,
                            onAvailable = { network ->
                                WifiGate.cancelNotification(applicationContext)
                                LogBus.log("[P2P] joined the dash's network '$legacySsid' as normal Wi‑Fi")
                                if (gateOnAaSteady) BikeLink.markWifiReady(network)
                                else {
                                    ConnectionState.set(Phase.PXC_CONNECTING)
                                    try { (BikeLink.prober ?: prober).start(network) } catch (e: Exception) { LogBus.log("prober start failed: $e") }
                                }
                            },
                            onLost = { LogBus.log("bike network lost") },
                            log = LogBus::log,
                        )
                        return@connect
                    }
                    if (seen.isEmpty()) LogBus.log("[P2P] no network from the dash in the scan cache (name '${qr.name ?: qr.ssid}', address ${qr.mac})")
                    LogBus.log("P2P join failed: $reason — no SoftAP credentials to fall back to")
                    ConnectionState.fail(Cause.WIFI_DIRECT, getString(R.string.conn_detail_wifi_direct_failed))
                    return@connect
                }
                LogBus.log("P2P join failed: $reason — falling back to AP join")
                if (!WifiGate.ensureEnabledOrNotify(applicationContext)) return@connect
                BikeWifi.join(
                    context = applicationContext,
                    ssid = qr.ssid,
                    psk = qr.pwd,
                    onAvailable = { network ->
                        WifiGate.cancelNotification(applicationContext)
                        // SoftAP fallback connected → remember AP so AUTO goes straight here next time.
                        BikeMemory.setWinningTransport(applicationContext, qr.ssid, "AP")
                        if (gateOnAaSteady) BikeLink.markWifiReady(network)
                        else {
                            ConnectionState.set(Phase.PXC_CONNECTING)
                            try {
                                (BikeLink.prober ?: prober).start(network)
                            } catch (e: Exception) {
                                LogBus.log("prober start failed: $e")
                            }
                        }
                    },
                    onLost = { LogBus.log("bike network lost") },
                    log = LogBus::log,
                )
            },
            log = LogBus::log,
        )
    }

    private fun runBleWakeUpThenProber() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN,
                ), 2,
            )
            // The user will need to tap Scan again after granting; keeping it simple for PoC.
            return
        }
        bleWakeUp?.stop()
        bleWakeUp = BleWakeUp(
            context = this,
            log = ::log,
            onUnlocked = {
                log("→ BLE wake-up OK; starting EasyConn prober …")
                try {
                    prober.start(BikeWifi.currentNetwork)
                } catch (e: Exception) {
                    log("prober start failed: $e")
                }
            },
            onFailed = { reason ->
                log("BLE wake-up failed: $reason — TCP probe likely useless, starting anyway")
                try {
                    prober.start(BikeWifi.currentNetwork)
                } catch (e: Exception) {
                    log("prober start failed: $e")
                }
            },
        ).also { it.start() }
    }

    private fun locationAllowed(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun ensureLocationPermission(later: () -> Unit = {}, dropped: () -> Unit = {}) {
        // Some OEMs require fine location to associate via WifiNetworkSpecifier.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            LocationWhy.before(this, later, dropped) {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQ_LOCATION,
                )
            }
        }
    }

    /** Destination typed on Home (the field is hidden since 3.1; the Routes tab owns the flow): see [DestinationFlow]. */
    private fun navigateToTyped() {
        val field = findViewById<android.widget.EditText?>(R.id.et_destination) ?: return
        DestinationFlow.go(this, field.text?.toString().orEmpty()) { field.setText("") }
    }

    private fun stopEverything() {
        DashboardMode.reset()
        log("→ stopping everything (Android Auto + bike)")
        AaStartTimers.clear()
        cancelLaterConnect()
        try { AaVideoBridge.onSteadyVideo = null } catch (_: Exception) {}
        try { AndroidAutoService.stop(this) } catch (e: Exception) { log("AA stop: $e") }
        try { if (::prober.isInitialized) prober.stop() } catch (e: Exception) { log("prober stop: $e") }
        try { bleWakeUp?.stop() } catch (e: Exception) { LogBus.log("[BLE] wake-up stop failed: $e") } finally { bleWakeUp = null }
        ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
        ProjectionHolder.projection = null
        try { GpxSession.clear() } catch (_: Exception) {}
        try { ProjectionService.stop(this) } catch (e: Exception) { log("projection stop: $e") }
        // Mirror locked the screen to the dash's shape (MirrorOrientationLock): give the phone its rotation back.
        MirrorOrientationLock.clear(this)
        try { DashClockBle.stop() } catch (e: Exception) { LogBus.log("[BLE] dash clock stop failed: $e") }
        try { BikeWifi.releaseSession(this, ::log) } catch (e: Exception) { log("wifi leave: $e") }
        ConnectionState.set(Phase.STOPPED, "")
    }

    /**
     * Map button always opens the Hub — pick free ride / route / search / offline there.
     * Starting a ride projects to the bike (no AA); a "See map on phone" button covers
     * off-bike navigation (e.g. walking back to a parked bike).
     */
    private fun onMapPressed() {
        // Don't carry a killed Campina/etc. NAV_TO into the hub → phone map.
        if (ConnectionState.phase != Phase.STREAMING && ConnectionState.phase != Phase.MIRRORING) {
            GpxSession.abandonStaleNavigation("map hub")
        }
        log("→ Map: open Hub")
        GpxActivity.start(this)
    }

    /**
     * Mirror button: if already projecting, arm screen capture and re-link as mirror;
     * otherwise start mirror flow (consent then connect).
     */
    private fun onMirrorPressed() {
        // parsec82 TRK 702 X (2026-07-30): tapping Mirror again while frames were still flowing
        // tore down a live PXC session (freeze → second tap recovery). Ignore duplicate taps
        // when mirroring and we sent a frame recently; allow retry when stalled/frozen.
        val mirroring = ProjectionHolder.projection != null &&
            (ConnectionState.phase == Phase.STREAMING || ConnectionState.phase == Phase.RECONNECTING)
        val ms = BikeLink.prober?.msSinceLastFrame() ?: Long.MAX_VALUE
        if (mirroring && ms < 15_000L) {
            log("→ Mirror: already mirroring (last frame ${ms}ms ago) — ignore duplicate tap")
            Toast.makeText(
                this,
                getString(R.string.main_mirror_already),
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        log("→ Mirror: cast phone screen to dash")
        pendingAaStart = false
        // The screen is turned once linked ([startMirrorLink]), not under Android's permission notice.
        ensureLocationPermission()
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
            } else {
                mpm.createScreenCaptureIntent()
            }
            projectionLauncher.launch(intent)
        } catch (e: Exception) {
            log("mirror start failed ($e)")
        }
    }

    private fun shareLog() {
        // Building the file reads up to ~8 MB of disk log: off the main thread, then share on it.
        Thread({ shareLogInBackground() }, "share-log").start()
    }

    private fun shareLogInBackground() {
        val notes = ArrayList<String>()
        try {
            CrashGuard.persistSession(this)
            val dir = File(cacheDir, "logs").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            // .txt, not .log: some apps (Claude among them) only accept known document extensions.
            val file = File(dir, "ridescreen-log-$stamp.txt")
            // ONE text file: this session first (what we almost always need), then the crash report
            // and earlier sessions below clear separators. Separate attachments confused which one
            // was "the" log (field feedback, 8 Oct 2026).
            file.bufferedWriter().use { w ->
                w.write(LogBus.snapshot())
                val crash = CrashGuard.crashFile(this)
                if (crash.exists() && crash.length() > 0L) {
                    w.write("\n\n===== CRASH REPORT (${crash.name}) =====\n")
                    w.write(crash.readText())
                    notes += "including crash report: ${crash.name} (${crash.length()} bytes)"
                }
                // Disk log (today + previous day, full): survives kills and app updates. Total cap ~8 MB;
                // the in-memory part and crash report count against it, the oldest disk data is dropped first.
                val used = LogBus.snapshot().length.toLong() + (if (crash.exists()) crash.length() else 0L)
                DiskLog.writeShare(w, LogStoreLogic.SHARE_CAP_BYTES - used)
            }
            val uris = ArrayList<Uri>()
            uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", file))

            // Attach any diagnostic H.264 dumps (VideoPipeline writes these to <externalFiles>/video).
            val videoDir = File(getExternalFilesDir(null), "video")
            val dumps = videoDir.listFiles { f -> f.name.endsWith(".h264") }?.sortedBy { it.name } ?: emptyList()
            for (d in dumps) {
                uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", d))
                notes += "attaching video dump: ${d.name} (${d.length()} bytes)"
            }

            val send = Intent(if (uris.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
                type = if (uris.size > 1) "*/*" else "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "RideScreen log $stamp")
                if (uris.size > 1) putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                else putExtra(Intent.EXTRA_STREAM, uris[0])
                // Some apps (Claude among them) only read the shared file through ClipData; without it
                // they open with nothing attached. ClipData also carries the read grant.
                clipData = android.content.ClipData.newRawUri(file.name, uris[0]).also { c ->
                    uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            notes += "log saved: ${file.absolutePath} (${file.length()} bytes)"
            runOnUiThread {
                notes.forEach { log(it) }
                if (isFinishing || isDestroyed) return@runOnUiThread
                try {
                    startActivity(Intent.createChooser(send, getString(R.string.main_share)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (e: Exception) { log("share failed: $e") }
            }
        } catch (e: Exception) {
            runOnUiThread { notes.forEach { log(it) }; log("share failed: $e") }
        }
    }

    private fun maybeCheckUpdate() {
        if (!BuildConfig.SELF_UPDATE) return
        Thread {
            val release = try {
                UpdateChecker.check(this, manual = false)
            } catch (_: Exception) {
                null
            } ?: return@Thread
            runOnUiThread { showUpdateDialog(release) }
        }.start()
    }

    private fun checkUpdateManual() {
        Toast.makeText(this, R.string.main_checking_update, Toast.LENGTH_SHORT).show()
        Thread {
            val release = UpdateChecker.check(this, manual = true)
            runOnUiThread {
                if (release == null) {
                    Toast.makeText(this, R.string.main_up_to_date, Toast.LENGTH_SHORT).show()
                } else {
                    showUpdateDialog(release)
                }
            }
        }.start()
    }

    /**
     * 2.6.1 · a dialog asked for from a background thread (update check, hotspot scan) can arrive when the screen is
     * already gone or going: BadTokenException in 2.3–2.5 (update dialog and hotspot scan, telemetry 6 Dec 2026).
     */
    private fun canShowDialog(): Boolean =
        !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    private inline fun showSafely(what: String, show: () -> Unit) {
        if (!canShowDialog()) { LogBus.log("[UI] $what not shown — the screen is not in front"); return }
        try { show() } catch (e: android.view.WindowManager.BadTokenException) { LogBus.log("[UI] $what not shown: $e") }
    }

    private fun showUpdateDialog(release: UpdateChecker.Release) = showSafely("update dialog") {
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_dialog_title, release.version))
            .setMessage(ReleaseNotes.toSpanned(release.notes))
            .setPositiveButton(R.string.update_dialog_download) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl)))
                } catch (_: Exception) {
                    Toast.makeText(this, R.string.main_download_failed, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.update_dialog_skip) { _, _ -> UpdateChecker.skip(this, release.version) }
            .setNeutralButton(R.string.dep_btn_later, null)
            .show()
        // Headings/bullets/bold come from [ReleaseNotes]; make markdown links tappable too.
        dialog.findViewById<TextView>(android.R.id.message)?.movementMethod =
            LinkMovementMethod.getInstance()
    }

    private fun reportProblem() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val problem = android.widget.EditText(this).apply {
            hint = context.getString(R.string.main_report_hint_problem)
            minLines = 3
            setPadding(pad, pad, pad, pad)
        }
        val model = android.widget.EditText(this).apply {
            hint = context.getString(R.string.main_report_hint_bike_model)
            setText(BikeMemory.lastBikeName(this@MainActivity).orEmpty())
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val year = android.widget.EditText(this).apply {
            hint = context.getString(R.string.main_report_hint_year)
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(problem)
            addView(model)
            addView(year)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.main_report_a_problem)
            .setMessage(R.string.main_report_problem_message)
            .setView(box)
            .setPositiveButton(R.string.main_share) { _, _ ->
                shareProblemReport(
                    problem.text.toString(),
                    model.text.toString(),
                    year.text.toString(),
                )
            }
            .setNegativeButton(R.string.dash_cancel, null)
            .show()
    }

    private fun shareProblemReport(problem: String, model: String, year: String) {
        try {
            val diagnostics = buildString {
                appendLine(
                    "app=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) " +
                        "git=${BuildConfig.GIT_HASH}",
                )
                appendLine("profile=${BikeProfileHolder.active.name}")
                appendLine("override=${BikeProfileHolder.profileOverride}")
                appendLine("transport=${AppSettings.transport(this@MainActivity).label}")
                appendLine("margins=${ScreenMargins.summary()}")
                appendLine("forceNonTouch=${BikeProfileHolder.forceNonTouch}")
                appendLine("forceTouch=${BikeProfileHolder.forceTouch}")
                appendLine("ssid=${BikeMemory.lastQr(this@MainActivity)?.ssid ?: "—"}")
                appendLine("phase=${ConnectionState.phase} ${ConnectionState.logDetail}")
            }
            val text = ProblemReport.file(
                problem = problem.ifBlank { "(not specified)" },
                model = model,
                year = year,
                diagnostics = diagnostics,
                log = LogBus.snapshot(),
            )
            val dir = File(cacheDir, "logs").apply { mkdirs() }
            val file = File(dir, "ridescreen-report.txt")
            file.writeText(text)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, ProblemReport.subject(model, BuildConfig.VERSION_NAME))
                putExtra(Intent.EXTRA_TEXT, ProblemReport.body(problem, model, year, diagnostics))
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.main_share_problem_report)))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.main_share_report_failed, e.toString()), Toast.LENGTH_LONG).show()
        }
    }

    private fun log(msg: String) = LogBus.log(msg)

    /** After screen-capture consent: connect using saved bike or scan. */
    private fun startMirrorLink() {
        val saved = BikeMemory.lastQr(this)
        if (saved != null) {
            log("→ Mirror: reusing saved bike '${BikeMemory.lastBikeName(this)}'")
            // Drop AA / Map / old PXC; keep the MediaProjection token we just armed.
            tearDownForModeSwitch(clearMap = true, clearMirror = false)
            applyProfile(saved)
            MirrorOrientationLock.apply(this)
            ConnectionState.set(Phase.JOINING_WIFI, BikeMemory.lastBikeName(this) ?: saved.ssid)
            joinWifi(saved, gateOnAaSteady = false)
            // Single-app MediaProjection only emits while the shared app is visible. Leaving this
            // Activity on top → capture visible=false → black dash / framesSent=0.
            moveTaskToBack(true)
            Toast.makeText(
                this,
                getString(R.string.main_mirror_leave_shared_app),
                Toast.LENGTH_LONG,
            ).show()
        } else {
            log("→ Mirror: scan the dash QR…")
            scanLauncher.launch(Intent(this, QrScanActivity::class.java))
        }
    }

    /**
     * Map / GPX session ready.
     * With the map already on the dash only the map changes ([VideoPipeline.changeMap]). From anything else it
     * hard-switches: stop previous projection, reopen PXC with Map video (keep Wi‑Fi). [restart]: always the second.
     * Phone Dash preview only when not sending to the bike.
     */
    private fun beginGpxProjection(toBike: Boolean = false, restart: Boolean = false) {
        if (!GpxSession.active) {
            log("→ Map: nothing prepared — open Map / GPX first")
            GpxActivity.start(this)
            return
        }
        pendingAaStart = false
        ensureLocationPermission()
        val live = ConnectionState.phase == Phase.STREAMING ||
            ConnectionState.phase == Phase.MIRRORING ||
            ConnectionState.phase == Phase.RECONNECTING ||
            ConnectionState.phase == Phase.PXC_CONNECTING ||
            ConnectionState.phase == Phase.STARTING_AA ||
            ConnectionState.phase == Phase.AA_VIDEO_LIVE ||
            ConnectionState.phase == Phase.JOINING_WIFI
        val wantBike = toBike || intent?.getBooleanExtra(EXTRA_GPX_TO_BIKE, false) == true || live
        if (wantBike) intent?.removeExtra(EXTRA_GPX_TO_BIKE)
        val saved = BikeMemory.lastQr(this)
        val onDash = VideoPipeline.liveMap
        if (MapSwitch.inPlace(ConnectionState.phase, onDash != null, restart) && onDash?.changeMap() == true) {
            log("→ Map: ${GpxSession.logName} on the map already on the dash (same connection)")
            return
        }
        if (wantBike && saved != null) {
            log(
                "→ Map: ${GpxSession.mode} '${GpxSession.trackName}' → " +
                    "'${BikeMemory.lastBikeName(this)}' (hard switch)",
            )
            // Stop AA / mirror / old sockets, keep Wi‑Fi + GpxSession, then fresh PXC.
            tearDownForModeSwitch(clearMap = false, clearMirror = true)
            applyProfile(saved)
            if (!WifiGate.ensureEnabledOrPrompt(this)) return
            ConnectionState.set(Phase.JOINING_WIFI, BikeMemory.lastBikeName(this) ?: saved.ssid)
            LiftOff.expect(this)
            AndroidAutoService.startForMap(this) {
                try {
                    joinWifi(saved, gateOnAaSteady = false)
                } catch (e: Exception) {
                    log("Connect failed (app stays open): $e")
                    CrashGuard.persistSession(this)
                    ConnectionState.fail(Cause.NOT_STARTED, getString(R.string.conn_detail_connect_failed))
                }
            }
            return
        }
        log("→ Map: phone Dash preview, ${GpxSession.logName}")
        HudViewActivity.startGpxPreview(this)
    }

    companion object {
        const val EXTRA_START_GPX = "start_gpx"
        const val EXTRA_BT_TRIGGER = "bt_trigger"
        const val EXTRA_WIDGET_CONNECT = "widget_connect"
        private const val CANCEL_LOCK_MS = 3_000L
        private const val DIRECT_GRACE_MS = 6_000L
        @Volatile private var connectStartedAt = 0L
        /** From "Fit to dash": restart Android Auto so a new panel shape takes effect. */
        const val EXTRA_RECONNECT = "fit_reconnect"
        /** When set with [EXTRA_START_GPX], join the bike even if not already live. */
        const val EXTRA_GPX_TO_BIKE = "gpx_to_bike"
        private const val REQ_LOCATION = 1
        private const val REQ_BT_FOR_AA = 4
        private const val REQ_NEARBY_UPFRONT = 7343
        private const val REQ_P2P_PERM = 7344
        /** Group password of the Carbit Wi‑Fi Direct dashes we know (CFMoto 800MT "DIRECT-CF-…" QR). */
        private const val CARBIT_DEFAULT_PSK = "12345678"
        private const val REQ_LOCAL_NET = 7345
        /** Android 17 (API 37); spelled out while compileSdk is older. */
        private const val PERM_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val KEY_XIAOMI_AUTOSTART_ASKED = "xiaomi_autostart_asked"
        private const val PREFS_PERMS = "perm_flow"
        /** Until 3.1: set by our explanation as well as by Android's question, so it only says we explained. Not written any more. */
        private const val KEY_BT_ASKED = "bt_asked"
        private const val KEY_BT_EXPLAINED = "bt_explained"
        private const val KEY_BT_SYSTEM_ASKED = "bt_system_asked"
        private const val KEY_MIC_ASKED = "mic_asked"
        private const val KEY_MIC_DECLINED = "mic_declined_at"
        private const val REQ_MIC_FOR_AA = 7342
        /** Latched once an auto-connect attempt actually starts, so it fires only once per process. */
        @Volatile private var autoConnectStarted = false
        /** Once per process: somebody who says no gets the connect without knowing whether the bike is near, as before. */
        @Volatile private var locationAskedForAuto = false
        @Volatile private var locationAnswered = false
        /** The last "idle" reason written to the log, so that it is not written again on every onResume retry. */
        @Volatile private var autoConnectSkipLogged: String? = null
    }
}
