// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.wear.ambient.AmbientLifecycleObserver
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import java.util.Locale

/**
 * Page 0 (default): current ride — speed, distance, moving time, max and average.
 * Page 1: Android Auto D-pad. Page 2: clock, total ride time, altitude, heading, GPS accuracy,
 * phone battery and media volume. Page 3: recent trips (tap one for its map). The bezel/crown
 * drives the Android Auto knob, except on the trips page where it scrolls the list.
 * The screens are Compose for Wear OS (see MainPages.kt); this class keeps the Data Layer,
 * sensor, lock and ambient logic and feeds [MainUi].
 */
class WearMainActivity : ComponentActivity(), MessageClient.OnMessageReceivedListener, SensorEventListener {

    private val handler = Handler(Looper.getMainLooper())
    private val sensorManager by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private var lastHeartSent = 0L
    private val ui = MainUi()
    private var currentPage = "route"

    // v2.5 · lock from the watch: first tap arms, a second tap within LOCK_CONFIRM_MS sends.
    private val lockReset = Runnable { setLockStep(LockStep.IDLE) }
    private val lockTimeout = Runnable {
        if (ui.lockStep == LockStep.SENDING) {
            setLockStep(LockStep.IDLE)
            android.widget.Toast.makeText(this, R.string.lock_no_answer, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private var stats: RideStats? = null
    private var statsAt = 0L
    private var ambient = false
    private var photoShown: Boolean? = null
    private var rotaryAcc = 0f
    private var notificationPermissionRequested = false
    private var tripsRequestedAt = 0L

    private fun registerHeartRateSensor() {
        sensorManager.getDefaultSensor(Sensor.TYPE_HEART_RATE)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    private fun heartRatePermission(): String = if (Build.VERSION.SDK_INT >= 36) {
        "android.permission.health.READ_HEART_RATE"
    } else Manifest.permission.BODY_SENSORS

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationPermissionRequested &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequested = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private val ambientObserver = AmbientLifecycleObserver(
        this,
        object : AmbientLifecycleObserver.AmbientLifecycleCallback {
            override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                ambient = true
                ui.ambient = true
                // Ambient redraws about once a minute: stop the 1 Hz stream (watch + phone battery)
                // and ask for a single snapshot on each ambient update instead.
                handler.removeCallbacks(subscribeTick)
                ui.resetTick++   // back to page 0
                render()
            }

            override fun onExitAmbient() {
                ambient = false
                ui.ambient = false
                handler.removeCallbacks(subscribeTick)
                handler.post(subscribeTick)
                render()
            }

            override fun onUpdateAmbient() {
                PhoneLink.send(this@WearMainActivity, PhoneLink.PATH_SUB, "once")
                render()
            }
        },
    )

    /** Keep the phone streaming while we are on screen (lease is renewed every few seconds). */
    private val subscribeTick = object : Runnable {
        override fun run() {
            // ";np" = no bike photo here yet: the phone (re)sends it.
            val np = if (PhoneLink.bikePhotoFile(this@WearMainActivity).exists()) "" else ";np"
            PhoneLink.send(this@WearMainActivity, PhoneLink.PATH_SUB, "1$np")
            render()   // also ages the "no data" state
            handler.postDelayed(this, SUBSCRIBE_EVERY_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(ambientObserver)
        Units.load(this)
        val actions = MainActions(
            key = { code -> PhoneLink.send(this, PhoneLink.PATH_KEY, code.toString()) },
            scroll = { step -> PhoneLink.send(this, PhoneLink.PATH_SCROLL, step.toString()) },
            lock = { onLockTap() },
            openFind = { startActivity(Intent(this, FindBikeActivity::class.java)) },
            openTrip = { t -> startActivity(TripMapActivity.intent(this, t)) },
            quick = { k -> onQuickTap(k) },
            mark = { markSpot() },
        )
        // Debug builds only: a sample group for screenshots and design reviews (adb: --ez demo_group true).
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            intent?.getBooleanExtra("demo_group", false) == true) { ui.group = demoGroup(); demoGroup = true }
        setContent {
            WatchTheme {
                MainScreen(ui, actions) { page ->
                    currentPage = page
                    if (page == "trips") requestTrips()
                }
            }
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        photoShown = null // the photo may have arrived while we were away
        Wearable.getMessageClient(this).addListener(this)
        val permission = heartRatePermission()
        val prefs = getSharedPreferences("wear_prefs", MODE_PRIVATE)
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            registerHeartRateSensor()
            HeartRateService.startIfWanted(this)   // visible now: Android accepts the health service
            requestNotificationPermissionIfNeeded()
        } else if (!prefs.getBoolean(KEY_HEART_ASKED, false)) {
            // Ask once: onResume runs on every wrist raise, and a denied prompt must not come back each time.
            prefs.edit().putBoolean(KEY_HEART_ASKED, true).apply()
            requestPermissions(arrayOf(permission), 73)
        } else {
            requestNotificationPermissionIfNeeded()
        }
        handler.removeCallbacks(subscribeTick)
        if (!ambient) handler.post(subscribeTick)
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        handler.removeCallbacks(subscribeTick)
        Wearable.getMessageClient(this).removeListener(this)
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_HEART_RATE || event.values.isEmpty()) return
        val bpm = event.values[0].toInt()
        val now = SystemClock.elapsedRealtime()
        if (bpm in 30..240 && now - lastHeartSent >= 5_000L) {
            lastHeartSent = now
            PhoneLink.send(this, PhoneLink.PATH_HEART, "$bpm;${System.currentTimeMillis()}")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 73) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) registerHeartRateSensor()
            requestNotificationPermissionIfNeeded()
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == PhoneLink.PATH_TRIPS) {
            val list = TripSummary.parseList(String(event.data, Charsets.UTF_8))
            runOnUiThread { showTrips(list) }
            return
        }
        if (event.path == PhoneLink.PATH_LOCK_RESULT) {
            val o = try { org.json.JSONObject(String(event.data, Charsets.UTF_8)) } catch (_: Exception) { return }
            runOnUiThread { onLockResult(o.optBoolean("ok"), o.optString("text")) }
            return
        }
        if (event.path == PhoneLink.PATH_MSG_RES) {
            val (k, answer) = String(event.data, Charsets.UTF_8).split(';', limit = 2).let { it[0] to it.getOrElse(1) { "failed" } }
            runOnUiThread { if (ui.quick.kind == k && ui.quick.step in setOf("sending", "unconfirmed")) showQuick(k, answer) }
            return
        }
        if (event.path == PhoneLink.PATH_MARK_RES) {
            val ok = String(event.data, Charsets.UTF_8).trim() == "ok"
            runOnUiThread { if (marking) markDone(if (ok) R.string.mark_ok else R.string.msg_nofix, ok) }
            return
        }
        if (event.path != PhoneLink.PATH_STATS) return
        PhoneLink.rememberPhone(event.sourceNodeId)
        val raw = String(event.data, Charsets.UTF_8)
        // The phone puts the parking spot in every idle snapshot: always in sync, even if the
        // one-off /ocm/parked message was missed.
        try {
            val o = org.json.JSONObject(raw)
            Units.take(this, o)
            // Every snapshot (ride or idle) says whether the phone has the keyless lock set up; keep the last answer.
            if (o.has("lock")) {
                val avail = o.optBoolean("lock")
                if (avail != lockAvailable()) {
                    getSharedPreferences(LOCK_PREFS, MODE_PRIVATE).edit().putBoolean("available", avail).apply()
                    runOnUiThread { render() }
                }
            }
            if (o.has("park")) {
                val park = o.optString("park")
                if (park != (PhoneLink.parkedRaw(this))) {
                    PhoneLink.saveParked(this, park)
                    RideGlance.refresh(this)
                }
            }
        } catch (_: Exception) {}
        val s = RideStats.parse(raw) ?: return
        runOnUiThread {
            stats = s
            statsAt = SystemClock.elapsedRealtime()
            render()
        }
    }

    // ---- Bezel / crown → Android Auto knob ----

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            // On the trips page Compose scrolls the list itself.
            if (currentPage in SCROLLING_PAGES) return super.dispatchGenericMotionEvent(ev)
            // Clockwise reports a negative AXIS_SCROLL; clockwise = knob forward (+1).
            rotaryAcc += -ev.getAxisValue(MotionEvent.AXIS_SCROLL)
            val steps = rotaryAcc.toInt()
            if (steps != 0) {
                rotaryAcc -= steps
                window.decorView.performHapticFeedback(
                    HapticFeedbackConstants.CLOCK_TICK,
                )
                PhoneLink.send(this, PhoneLink.PATH_SCROLL, steps.toString())
            }
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    // ---- Rendering: the numbers are worked out here, the pages only draw them ----

    private fun ago(ms: Long): String = android.text.format.DateUtils.getRelativeTimeSpanString(
        ms, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
    ).toString()

    private fun renderParked(riding: Boolean) {
        // Shown on the main page (where you look) and on the info page.
        val spot = PhoneLink.parked(this)
        val show = spot != null && !riding && !ambient
        ui.park = ParkView(
            spot = spot != null,
            ago = if (spot == null) getString(R.string.find_none) else getString(R.string.find_parked_ago, ago(spot.third)),
            // D-pad page: useless without the bike, so it turns into "find my bike" until a ride starts.
            connected = riding,
            // Lock ends the trip, so the button is for the ride only (info page); hidden when there is no ride.
            lockVisible = riding && lockAvailable(),
            pill = if (show && spot != null) getString(R.string.parked_line, ago(spot.third)) else null,
        )
    }

    private fun render() {
        val s = stats
        val fresh = s != null && SystemClock.elapsedRealtime() - statsAt < (if (ambient) AMBIENT_STALE_MS else STALE_MS)
        renderInfo(if (fresh) s else null)
        if (!demoGroup) renderGroup(if (fresh) s?.grp else null)

        // Not riding (and not ambient): the Garage bike photo behind, dimmed. Riding: plain black.
        val idlePhoto = !ambient && !(fresh && s != null && s.session)
        if (idlePhoto != photoShown) {
            photoShown = idlePhoto
            ui.photo = if (idlePhoto) {
                val f = PhoneLink.bikePhotoFile(this)
                if (f.exists()) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
            } else null
        }

        val ridingNow = fresh && s != null && s.session
        // Ride over (or no phone): the last ride's summary card, from the numbers the watch kept.
        val last = if (ridingNow || ambient) null else RideGlance.lastRide(this)
        if (last != null && System.currentTimeMillis() - last.endMs < SUMMARY_MAX_AGE_MS) {
            ui.trip = summaryView(last)
            return
        }
        ui.trip = tripView(fresh, s, ridingNow)
    }

    private var demoGroup = false
    private val seenAlerts = HashSet<String>()

    // ---- Quick messages: two taps, and what the phone says became of it ----

    private val quickReset = Runnable { ui.quick = QuickState() }
    private val quickTimeout = Runnable { if (ui.quick.step == "sending") showQuick(ui.quick.kind, "unconfirmed") }

    private fun onQuickTap(k: String) {
        val q = ui.quick
        if (q.step == "sending") return   // one at a time
        handler.removeCallbacks(quickReset)
        if (q.kind == k && q.step == "armed") {
            tick(HapticFeedbackConstants.LONG_PRESS)
            ui.quick = QuickState(k, "sending")
            PhoneLink.send(this, PhoneLink.PATH_MSG, k)
            handler.removeCallbacks(quickTimeout)
            handler.postDelayed(quickTimeout, ANSWER_MS)
        } else {
            tick(HapticFeedbackConstants.VIRTUAL_KEY)
            ui.quick = QuickState(k, "armed")
            handler.postDelayed(quickReset, LOCK_CONFIRM_MS)
        }
    }

    private fun showQuick(k: String, step: String) {
        handler.removeCallbacks(quickTimeout)
        ui.quick = QuickState(k, step)
        tick(if (step == "sent") HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
        handler.removeCallbacks(quickReset)
        handler.postDelayed(quickReset, 5_000L)
    }

    // ---- Mark this spot: button, long press on the ride page, or the watch's second button ----

    private var marking = false
    private val markTimeout = Runnable { if (marking) markDone(R.string.msg_unconfirmed, false) }

    private fun markSpot() {
        if (marking || stats?.session != true) return
        marking = true
        tick(HapticFeedbackConstants.LONG_PRESS)
        PhoneLink.send(this, PhoneLink.PATH_MARK, "mark")
        handler.postDelayed(markTimeout, ANSWER_MS)
    }

    private fun markDone(text: Int, ok: Boolean) {
        marking = false
        handler.removeCallbacks(markTimeout)
        tick(if (ok) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Watches that give apps their extra button (many keep it for the system): it marks the spot during a ride. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode in android.view.KeyEvent.KEYCODE_STEM_1..android.view.KeyEvent.KEYCODE_STEM_3 && stats?.session == true) {
            if (event?.repeatCount == 0) markSpot()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** 3.2 · The group page from the phone's snapshot; a new quick message from someone else buzzes the wrist. */
    private fun renderGroup(o: org.json.JSONObject?) {
        val g = groupFrom(o)
        ui.group = g
        if (!g.active) { seenAlerts.clear(); return }
        val news = newsKind(g, seenAlerts)
        g.alertIds.forEach { seenAlerts.add(it.first) }
        news?.let { buzzGroup(it) }   // never over the crash alarm
    }

    private fun buzzGroup(k: String) {
        if (CrashAlert.state != "idle") return
        PhoneLink.buzz(this, if (k == "help") longArrayOf(0, 300, 120, 300, 120, 300) else longArrayOf(0, 120, 100, 120))
    }

    private fun tripView(fresh: Boolean, s: RideStats?, ridingNow: Boolean): TripView {
        val white = Color.White
        val pill = if (ambient) white else COLOR_PILL
        val unitColor = if (ambient) white else COLOR_GREY
        var status: String
        var statusColor: Color
        when {
            !fresh || s == null -> {
                status = getString(R.string.status_no_phone); statusColor = if (ambient) white else COLOR_GREY
            }
            s.clockResync -> {
                status = getString(R.string.status_clock_resync); statusColor = if (ambient) white else COLOR_AMBER
            }
            s.phase == "STREAMING" -> {
                status = getString(R.string.status_streaming); statusColor = if (ambient) white else COLOR_GREEN
            }
            s.session -> {
                status = getString(R.string.status_reconnecting); statusColor = if (ambient) white else COLOR_AMBER
            }
            s.husOff -> {
                status = getString(R.string.status_hus_off); statusColor = if (ambient) white else COLOR_AMBER
            }
            else -> {
                status = getString(R.string.status_idle); statusColor = if (ambient) white else COLOR_GREY
            }
        }
        // Android Auto guiding: the status line becomes the next manoeuvre ("↱ 120 m").
        if (fresh && s != null && s.session) {
            PhoneLink.turnText(s.turn)?.let {
                status = it
                statusColor = if (ambient) white else COLOR_ACCENT
            }
        }
        // A speed camera close ahead goes before the turn.
        if (fresh && s != null && s.session) s.cameraM?.takeIf { it in 1..CAMERA_SHOW_M }?.let {
            status = "📷 " + Units.short(it)
            statusColor = if (ambient) white else COLOR_AMBER
        }
        val speedUnit = if (Units.imperial) "mph" else getString(R.string.unit_kmh)
        if (!fresh || s == null) {
            return TripView(status, statusColor, "--", speedUnit, unitColor, "--", "--", "--", "--", pill,
                ring = if (ambient) Ring.None else Ring.Speed(0, 0))
        }
        // Speed ring (not in ambient: always-on draws should stay minimal).
        // Design review 21 Dec: the empty ring stays as a frame for the speed (only ambient draws none).
        val ring = when {
            ambient -> Ring.None
            ridingNow && s.fix -> Ring.Speed(s.speedKmh, s.maxKmh.toInt())
            else -> Ring.Speed(0, 0)
        }
        return TripView(
            status = status,
            statusColor = statusColor,
            speed = if (s.fix) Units.speed(s.speedKmh.toDouble()).toString() else "--",
            unit = speedUnit,
            unitColor = unitColor,
            dist = Units.long(s.distanceM),
            time = formatDuration(s.movingMs),
            max = getString(R.string.pill_max, Units.speed(s.maxKmh)),
            avg = getString(R.string.pill_avg, Units.speed(s.avgKmh)),
            pillColor = pill,
            hint = s.session && !s.recording && !ambient,
            ring = ring,
            limit = s.limitKmh?.takeIf { ridingNow && !ambient }?.let { if (Units.imperial) Math.round(it * 0.621371).toInt() else it },
            over = s.over && ridingNow && !ambient,
        )
    }

    /** Idle main page after a ride: km big, then time / average / top speed and how long ago. */
    private fun summaryView(last: RideGlance.LastRide): TripView {
        return TripView(
            status = last.headline ?: getString(R.string.summary_title),
            statusColor = COLOR_ACCENT,
            speed = RideGlance.km(last.distanceM),
            unit = if (Units.imperial) "mi · ${ago(last.endMs)}" else getString(R.string.summary_unit, ago(last.endMs)),
            unitColor = COLOR_GREY,
            dist = formatDuration(last.movingMs),
            time = getString(R.string.pill_avg, Units.speed(last.avgKmh)),
            max = getString(R.string.pill_max, Units.speed(last.maxKmh)),
            avg = null,
            pillColor = COLOR_PILL,
            hint = false,
            ring = Ring.Summary,
        )
    }

    private fun renderInfo(s: RideStats?) {
        val loc = Locale.getDefault()
        renderParked(s?.session == true)
        // Hot phone (AA + GPS + sun on the mount): flag it.
        val hot = (s?.batteryTempC ?: 0.0) >= 42.0
        // Design review 21 Dec: values in white (gold is for actions); a hot phone battery stays amber.
        val value = Color.White
        val batteryColor = if (ambient) Color.White else if (hot) COLOR_AMBER else Color.White
        if (s == null) {
            ui.info = InfoView(batteryColor = batteryColor, valueColor = value)
            return
        }
        val alt = s.altitudeM
        val brg = s.bearing
        val pct = s.batteryPct
        val temp = s.batteryTempC
        val vol = s.volume
        val volMax = s.volumeMax
        ui.info = InfoView(
            total = if (s.session) formatDuration(s.elapsedMs) else "--",
            alt = if (alt == null) "--"
                else String.format(loc, "%d", Math.round(alt).toInt()) + if (s.altitudeRaw) "*" else "",
            heading = if (brg == null) "--" else compass(brg),
            gps = if (s.fix && s.accuracyM > 0) s.accuracyM.toString() else "--",
            battery = if (pct == null) "--" else
                (if (s.charging) "⚡" else "") + "$pct%" +
                    (if (temp != null) String.format(loc, " · %.0f°", temp) else ""),
            volume = if (vol == null || volMax == null) "--" else
                "$vol/$volMax" + if (s.boost > 0) " +${s.boost}" else "",
            batteryColor = batteryColor,
            valueColor = value,
        )
    }

    private fun compass(deg: Double): String {
        val names = resources.getStringArray(R.array.compass_points)
        val i = (((deg % 360 + 360) % 360 + 22.5) / 45.0).toInt() % 8
        return names[i]
    }

    private fun formatDuration(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val sec = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.ROOT, "%d:%02d", m, sec)
    }

    // ---- Trips page ----

    private var tripsTry = 0
    private val tripsTimeout = Runnable {
        // The first message is lost when the phone was out of reach for a moment: three tries before giving up.
        if (ui.trips.isEmpty() && currentPage == "trips" && tripsTry < 3) { tripsTry++; askTrips() }
        else if (ui.trips.isEmpty()) ui.tripsMsg = R.string.trips_no_phone
    }

    private fun requestTrips() { tripsTry = 1; askTrips() }

    private fun askTrips() {
        if (ui.trips.isEmpty()) ui.tripsMsg = R.string.trips_loading
        // Screen size lets the phone pre-render the newest trips' overview maps right away.
        PhoneLink.send(
            this, PhoneLink.PATH_TRIPS,
            org.json.JSONObject()
                .put("px", resources.displayMetrics.widthPixels)
                .put("density", resources.displayMetrics.density.toDouble())
                // Overviews already cached here: the phone won't render and send them again.
                .put("have", org.json.JSONArray().apply {
                    cacheDir.listFiles { f -> f.name.startsWith("tripmap3_") && f.name.endsWith("_overview.img") }
                        ?.forEach { put(it.name.removePrefix("tripmap3_").removeSuffix("_overview.img")) }
                })
                .toString(),
        )
        handler.removeCallbacks(tripsTimeout)
        handler.postDelayed(tripsTimeout, 4_000L)
    }

    private fun showTrips(list: List<TripSummary>) {
        handler.removeCallbacks(tripsTimeout)
        ui.trips = list
        if (list.isEmpty()) ui.tripsMsg = R.string.trips_none
    }

    // ---- Lock from the watch (v2.5) ----

    private fun lockAvailable(): Boolean = getSharedPreferences(LOCK_PREFS, MODE_PRIVATE).getBoolean("available", false)

    private fun tick(kind: Int) = window.decorView.performHapticFeedback(kind)

    private fun onLockTap() {
        when (ui.lockStep) {
            LockStep.IDLE -> {
                tick(HapticFeedbackConstants.VIRTUAL_KEY)
                setLockStep(LockStep.CONFIRM)
                handler.removeCallbacks(lockReset)
                handler.postDelayed(lockReset, LOCK_CONFIRM_MS)
            }
            LockStep.CONFIRM -> {
                handler.removeCallbacks(lockReset)
                tick(HapticFeedbackConstants.LONG_PRESS)
                setLockStep(LockStep.SENDING)
                PhoneLink.send(this, PhoneLink.PATH_LOCK, "lock")
                handler.removeCallbacks(lockTimeout)
                handler.postDelayed(lockTimeout, LOCK_ANSWER_MS)
            }
            LockStep.SENDING -> Unit   // one at a time
        }
    }

    private fun setLockStep(step: LockStep) {
        ui.lockStep = step
    }

    private fun onLockResult(ok: Boolean, text: String) {
        handler.removeCallbacks(lockTimeout)
        setLockStep(LockStep.IDLE)
        tick(if (ok) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
        if (text.isNotBlank()) android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val LOCK_PREFS = "wear_lock"
        /** Second tap must come within this, or the Lock button goes back to normal. */
        private const val LOCK_CONFIRM_MS = 3_000L
        /** The phone can take about 35 s to find the box and confirm the lock. */
        private const val LOCK_ANSWER_MS = 40_000L
        /** A quick message or a marked spot without an answer from the phone by then: "not confirmed". */
        private const val ANSWER_MS = 10_000L
        private const val CAMERA_SHOW_M = 1_000
        /** How long the last-ride card stays up after the ride ended. */
        private const val SUMMARY_MAX_AGE_MS = 3 * 3_600_000L
        private const val SUBSCRIBE_EVERY_MS = 4_000L
        private const val STALE_MS = 6_000L
        /** In ambient we only get a snapshot per minute, so data stays "fresh" longer. */
        private const val AMBIENT_STALE_MS = 90_000L
        private const val KEY_HEART_ASKED = "heart_permission_asked"
        private val COLOR_GREEN = Color(0xFF66BB6A)
        private val COLOR_AMBER = Color(0xFFFFB300)
        private val COLOR_GREY = Color(0x99FFFFFF)
        private val COLOR_PILL = Color(0xFFF1F4EC)
        private val COLOR_ACCENT = Color(0xFFD1A955)
    }
}
