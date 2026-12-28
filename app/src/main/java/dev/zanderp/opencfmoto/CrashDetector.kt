// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

/**
 * 🆘 Crash detection (v2.2, opt-in).
 *
 * Armed only around a ride: while projecting to the bike and for [AFTER_SESSION_MS] after the session
 * ends (a crash usually kills the engine → the dash → the session, so ending must not disarm us), and
 * only if the phone saw ≥ [ARM_SPEED_KMH] in the last [ARM_WINDOW_MS]. A crash is a hard impact
 * (≥ [IMPACT_G]) followed, within [CONFIRM_WINDOW_MS], by the phone lying still for [STILL_MS] (also with the
 * engine still shaking it, see [StillWindow]) with the GPS speed near zero and tilted ≥ [MIN_TILT_DEG] from how it sat while riding (bike or rider down). Then a [COUNTDOWN_S] alarm (phone + watch) the rider can cancel; if nobody does,
 * an SMS with a map link goes to up to 3 contacts, and a second one with a fresh position after
 * [FOLLOW_UP_MS]. It then also rings the first contact (speaker on) when CALL_PHONE is granted, once. Never calls emergency services by itself (a false positive there is serious).
 * On Google Play the SMS needs an exception that has to be asked for: until then ([callOnly]) that build only calls, and
 * every text (alarm, dash, watch, settings) says so. Up to 3.1-2 they promised an SMS that never went out.
 */
object CrashDetector : SensorEventListener {
    private const val PREFS = "crash_detector"
    const val MAX_CONTACTS = 3
    const val COUNTDOWN_S = 60
    private const val FOLLOW_UP_MS = 5 * 60_000L
    internal const val AFTER_SESSION_MS = 3 * 60_000L
    private const val ARM_SPEED_KMH = 15f
    private const val ARM_WINDOW_MS = 30_000L
    private const val IMPACT_G = 4.0f
    private const val CONFIRM_WINDOW_MS = 30_000L
    private const val STILL_MS = 10_000L
    private const val STILL_TOLERANCE = 0.6f          // m/s² deviation from 1 g
    private const val STOPPED_KMH = 5f
    /** After an impact, riding on at ≥ [ARM_SPEED_KMH] this long, sitting as before, means it was a bump ([RideOnWatch]). */
    internal const val KEEP_RIDING_MS = 5_000L
    /**
     * v2.2 field test: two false alarms in one day, both a pothole/kerb bump (4–5 g, which a phone on
     * a handlebar mount sees all the time) followed by a red light (still + stopped). What a red light
     * doesn't have is the bike (or the rider) ending up on its side: require the resting gravity
     * direction to differ from the riding one by at least this much.
     */
    private const val MIN_TILT_DEG = 40.0
    private const val GRAV_ALPHA = 0.97f                // low-pass ≈ 0.6 s at SENSOR_DELAY_GAME
    private const val CHANNEL = "crash_alert"
    const val NOTIF_ID = 4501   // the alarm's own: nothing else may use it, or it would replace the alarm

    data class Contact(val name: String, val number: String)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var sensorOn = false
    private var sessionActive = false
    private var disarmAt = 0L
    private var lastFastAt = 0L
    private var impactAt = 0L
    /** Speed when the last real impact was detected; added to the SMS (v2.3). */
    @Volatile private var lastImpactKmh: Float? = null
    private var stillSince = 0L
    private val rideOn = RideOnWatch(ARM_SPEED_KMH, KEEP_RIDING_MS, MIN_TILT_DEG)
    private val stillWindow = StillWindow(STILL_MS)
    private val presses = CancelPresses()
    /** Set while watching after the ride. */
    private var afterRide: SensorGaps? = null
    private val grav = FloatArray(3)
    private var gravReady = false
    private val ridingGrav = FloatArray(3)
    private var ridingGravReady = false
    private var ridingGravAt = 0L
    @Volatile var alarmActive = false
        private set
    @Volatile var alarmTest = false
        private set
    private var alarmEndsAt = 0L
    private val flow = CrashFlow(COUNTDOWN_S)
    private val dashTick = object : Runnable {
        override fun run() {
            if (!flow.counting) return
            DashCards.crashCountdown(app, secondsLeft(), alarmTest)
            main.postDelayed(this, 1000L)
        }
    }
    private var ringtone: Ringtone? = null

    // ── Settings

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("on", on).apply()
        app = ctx.applicationContext
        // Mid-ride too: before, it waited for the next connection to the bike.
        main.post { if (on && sessionActive) startSensor() else if (!on && !alarmActive) stopSensor() }
    }

    /** Without location there is no speed, and without speed no fall is ever detected. */
    fun locationReady(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            try {
                (ctx.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager)
                    ?.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) == true
            } catch (_: Exception) { false }
    fun riderName(ctx: Context): String = prefs(ctx).getString("name", "").orEmpty()
    fun setRiderName(ctx: Context, name: String) = prefs(ctx).edit().putString("name", name.trim()).apply()

    fun contacts(ctx: Context): List<Contact> = try {
        val a = JSONArray(prefs(ctx).getString("contacts", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Contact(o.optString("n"), o.optString("p")) } }
    } catch (_: Exception) { emptyList() }

    fun setContacts(ctx: Context, list: List<Contact>) {
        val a = JSONArray()
        list.take(MAX_CONTACTS).forEach { a.put(JSONObject().put("n", it.name).put("p", it.number)) }
        prefs(ctx).edit().putString("contacts", a.toString()).apply()
    }

    val smsSupported: Boolean get() = BuildConfig.CRASH_SMS

    /** No SMS in this build: the call to the first contact is the only notice anybody gets. */
    val callOnly: Boolean get() = !smsSupported

    fun canSms(ctx: Context) = smsSupported &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun canCall(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    /** Who would be called after the count, as the rider knows them; null when nobody can be. */
    fun callee(ctx: Context): String? =
        if (!canCall(ctx)) null else contacts(ctx).firstOrNull()?.let { it.name.ifBlank { it.number } }

    // ── Arming (called from RideExtras.onSession)

    fun onSession(ctx: Context, active: Boolean) {
        app = ctx.applicationContext
        main.post {
            sessionActive = active
            if (active) {
                disarmAt = 0L
                afterRide = null
                if (enabled(app)) startSensor()
            } else if (sensorOn) {
                disarmAt = SystemClock.elapsedRealtime() + AFTER_SESSION_MS
                stayAwake(AFTER_SESSION_MS + 5_000L)   // the ride's own wake lock may be gone by now
                // Android only hands the accelerometer to an app with a foreground service. When the bike dies or drops
                // the link, [AndroidAutoService] stays up waiting for it, for longer than this watch; it stops at once
                // only when the rider ends the ride by hand. So no service of our own: one of type "location" can't be
                // started from the background (Android 14+). The log says whether the samples kept coming.
                afterRide = SensorGaps(SystemClock.elapsedRealtime())
                main.postDelayed(::maybeDisarm, AFTER_SESSION_MS + 1000)
            }
        }
    }

    private fun maybeDisarm() {
        if (sessionActive || alarmActive) return
        if (disarmAt != 0L && SystemClock.elapsedRealtime() >= disarmAt) stopSensor()
    }

    private fun startSensor() {
        if (sensorOn) return
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorOn = sm.registerListener(this, acc, SensorManager.SENSOR_DELAY_GAME, main)
        impactAt = 0L; stillSince = 0L; gravReady = false; ridingGravReady = false
        BlackBox.reset()
        ownFix = null
        listenGps()
        LogBus.log("[CRASH] detector armed (${contacts(app).size} contact(s), sms=${canSms(app)}, location=${locationReady(app)})")
    }

    private fun stopSensor() {
        if (!sensorOn) return
        (app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(this)
        sensorOn = false
        if (gpsOn) { gpsOn = false; LocationHub.unsubscribe(gpsOwner) }
        val after = afterRide?.let { " (after the ride: ${it.text(SystemClock.elapsedRealtime())}, service ${if (AndroidAutoService.isRunning || ProjectionService.isForeground) "up" else "gone"})" } ?: ""
        afterRide = null
        LogBus.log("[CRASH] detector disarmed$after")
    }

    // The detector's own GPS: it used to read the trip recorder's, so with trip logging off it was blind.
    private val gpsOwner = Any()
    private var gpsOn = false
    private var gpsTriedAt = 0L
    @Volatile private var ownFix: Location? = null

    private fun listenGps() {
        if (gpsOn) return
        gpsTriedAt = SystemClock.elapsedRealtime()
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        gpsOn = LocationHub.subscribe(
            app, gpsOwner,
            listOf(LocationFanout.Spec(android.location.LocationManager.GPS_PROVIDER, 1000L, 0f)),
            android.location.LocationListener { l -> ownFix = l },
        )
    }

    private fun fix(): Location? = listOfNotNull(ownFix, TripRecorder.lastSeen).maxByOrNull { it.elapsedRealtimeNanos }

    // The alarm, its SMS and the second one must not wait for the phone to wake up by itself.
    private var wake: android.os.PowerManager.WakeLock? = null

    private fun stayAwake(ms: Long) {
        try {
            val wl = wake ?: (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "RideScreen:crash")
                .apply { setReferenceCounted(false) }.also { wake = it }
            wl.acquire(ms)
        } catch (e: Exception) { LogBus.log("[CRASH] wake lock failed: $e") }
    }

    private fun letSleep() { try { wake?.let { if (it.isHeld) it.release() } } catch (_: Exception) {} }

    // ── Detection

    private fun speedKmh(l: Location?): Float? {
        if (l == null) return null
        val age = System.currentTimeMillis() - l.time
        if (age > 15_000L || !l.hasSpeed()) return null
        return l.speed * 3.6f
    }

    private fun speedSinceImpact(l: Location?, now: Long): Float? {
        if (l == null) return null
        return CrashRules.speedSince(impactAt, l.elapsedRealtimeNanos / 1_000_000L, if (l.hasSpeed()) l.speed * 3.6f else null, now)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        if (!gpsOn && now - gpsTriedAt > 30_000L) listenGps()   // permission given during the ride
        afterRide?.add(now)
        val here = fix()
        val mag = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        if (!gravReady) { e.values.copyInto(grav, endIndex = 3); gravReady = true }
        else for (i in 0..2) grav[i] = GRAV_ALPHA * grav[i] + (1 - GRAV_ALPHA) * e.values[i]
        // 🎥 Black box (v2.3): rolling 60 s of g-force, lean and GPS, only kept in memory.
        // Also while the alarm runs: what comes after the blow is part of the record.
        val tilt = if (ridingGravReady) CrashRules.angleDeg(ridingGrav, grav) else null
        BlackBox.onAccel(System.currentTimeMillis(), mag / SensorManager.GRAVITY_EARTH, tilt?.toFloat(), here)
        if (alarmActive) return
        val v = speedKmh(here)
        if (v != null && v >= ARM_SPEED_KMH) lastFastAt = now

        if (impactAt == 0L) {
            // Remember which way "down" is while riding normally; frozen once an impact is being watched.
            if (v != null && v >= ARM_SPEED_KMH) {
                if (ridingGravReady) CrashRules.follow(ridingGrav, grav, now - ridingGravAt)
                else { grav.copyInto(ridingGrav); ridingGravReady = true }
                ridingGravAt = now
            }
            if (mag >= IMPACT_G * SensorManager.GRAVITY_EARTH && now - lastFastAt <= ARM_WINDOW_MS) {
                impactAt = now
                stillSince = 0L
                rideOn.reset()
                stillWindow.reset()
                stillStats.reset()
                lastImpactKmh = v
                BlackBox.onImpact(app, mag / SensorManager.GRAVITY_EARTH, v)
                LogBus.log("[CRASH] impact ${"%.1f".format(mag / SensorManager.GRAVITY_EARTH)} g at ${v?.toInt() ?: "?"} km/h — watching for stillness")
            }
            return
        }
        // Field logs (21 and 25 Nov 2026): most "impacts" are bumps at 20-50 km/h and the rider just rides
        // on, yet each one kept the detector watching for 30 s. Riding on ends the watch at once, so a later
        // stop right after a bump can't be taken for a crash. A slide is not riding on: see [RideOnWatch].
        val vNow = speedSinceImpact(here, now)
        if (rideOn.add(now, vNow, tilt)) {
            LogBus.log("[CRASH] impact dismissed: still riding at ${vNow?.toInt() ?: "?"} km/h after ${(now - impactAt) / 1000} s (tilt ${tilt?.toInt() ?: "?"}°)")
            BlackBox.discard()
            impactAt = 0L
            return
        }
        if (now - impactAt > CONFIRM_WINDOW_MS) {
            LogBus.log("[CRASH] impact not confirmed — ignored (${stillStats.text()}, ${stillWindow.text()}, tilt ${tilt?.toInt() ?: "?"}°, speed ${vNow?.toInt() ?: "?"} km/h)")
            // No alarm, but if the phone ended up on its side the record stays ("no conclusion"): it may have been one.
            if (tilt != null && tilt < MIN_TILT_DEG) BlackBox.discard()
            impactAt = 0L
            return
        }
        // Still in either of two ways: sample by sample, or with the engine's shaking averaged out.
        val calm = kotlin.math.abs(mag - SensorManager.GRAVITY_EARTH) < STILL_TOLERANCE
        stillStats.add(now, mag - SensorManager.GRAVITY_EARTH, STILL_TOLERANCE)
        stillWindow.add(e.timestamp / 1_000_000L, e.values[0], e.values[1], e.values[2])
        stillSince = if (!calm) 0L else if (stillSince == 0L) now else stillSince
        val still = (stillSince != 0L && now - stillSince >= STILL_MS) || stillWindow.still
        val stopped = (vNow ?: 0f) < STOPPED_KMH
        if (still && stopped) {
            impactAt = 0L
            if (tilt != null && tilt < MIN_TILT_DEG) {
                LogBus.log("[CRASH] impact + still + stopped, but upright (tilt ${tilt.toInt()}°, ${stillStats.text()}, ${stillWindow.text()}) — red light, not a crash")
                BlackBox.onOutcome("upright")
                return
            }
            LogBus.log("[CRASH] impact + ${STILL_MS / 1000}s still + stopped + tilt ${tilt?.toInt() ?: "?"}° → alarm (${stillStats.text()}, ${stillWindow.text()})")
            BlackBox.onOutcome("alarm")
            startAlarm(app, test = false)
        }
    }

    /** Only for the log: does the engine's vibration keep a stopped bike from counting as still? */
    private val stillStats = StillStats()

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ── Alarm

    /** Also used by "Simulate a crash" in settings ([test] = nothing is sent, only shown). */
    fun startAlarm(ctx: Context, test: Boolean) {
        app = ctx.applicationContext
        main.post {
            if (alarmActive) return@post
            if (!flow.start(SystemClock.elapsedRealtime(), test)) return@post
            alarmActive = true
            alarmTest = test
            presses.reset()
            if (test) { LogBus.log("[CRASH] simulated alarm"); BlackBox.onSimulation(app) }
            alarmEndsAt = SystemClock.elapsedRealtime() + COUNTDOWN_S * 1000L
            stayAwake(COUNTDOWN_S * 1000L + 10_000L)
            playAlarm()
            showAlarmUi()
            main.post(dashTick)
            WearBridge.sendToWatches(app, WearBridge.PATH_CRASH, "start:$COUNTDOWN_S")
            main.postDelayed(countdownEnd, COUNTDOWN_S * 1000L)
        }
    }

    fun secondsLeft(): Int =
        if (!alarmActive) 0 else ((alarmEndsAt - SystemClock.elapsedRealtime()) / 1000L).toInt().coerceAtLeast(0)

    /** "I'm OK" — from the alert screen, the notification or the watch. */
    fun cancelAlarm(ctx: Context, from: String) {
        main.post {
            if (!alarmActive) return@post
            alarmActive = false
            main.removeCallbacks(countdownEnd)
            flow.cancel()
            main.removeCallbacks(dashTick)
            DashCards.crashClear()
            stopAlarmSound()
            dismissNotification(ctx)
            WearBridge.sendToWatches(ctx.applicationContext, WearBridge.PATH_CRASH, "stop")
            LogBus.log("[CRASH] alarm cancelled ($from)")
            CrashAlertActivity.close()
            letSleep()
            // Still armed for what is left of the minutes after the ride.
            val rest = disarmAt - SystemClock.elapsedRealtime()
            if (sensorOn && !sessionActive && rest > 0) stayAwake(rest + 5_000L)
            maybeDisarm()
        }
    }

    /** "I'm OK" from the watch: it waits for an answer, so it always gets one, also when it asks twice. */
    fun okFromWatch(ctx: Context) {
        app = ctx.applicationContext
        main.post {
            if (alarmActive) cancelAlarm(ctx, "watch")
            else sayToWatch(if (flow.phase == CrashFlow.Phase.SENT) watchState else "stop")
        }
    }

    /** What the watch was last told after the count: "sending", "sent" or "failed"; without SMS, "calling" or "nocall". */
    private var watchState = "sending"

    private fun tellWatch(s: String) {
        watchState = s
        sayToWatch(s)
    }

    private fun sayToWatch(s: String) {
        WearBridge.sendToWatches(app, WearBridge.PATH_CRASH, s)
        // An older watch app doesn't know these and would go on buzzing; the new one keeps its text.
        if (s == "failed" || s == "calling" || s == "nocall") WearBridge.sendToWatches(app, WearBridge.PATH_CRASH, "stop")
    }

    /**
     * A bike button pressed several times in a row cancels a running countdown (called by [MediaButtonBridge]). One press
     * does not: it can come from the helmet's intercom ([CancelPresses]). True if it did. Main thread.
     */
    fun cancelFromButton(ctx: Context, button: String): Boolean {
        if (!alarmActive || !presses.press(button, SystemClock.elapsedRealtime())) return false
        cancelAlarm(ctx, "$button pressed ${CancelPresses.NEEDED} times")
        return true
    }

    /** "Send now" from the alert screen. */
    fun sendNow(ctx: Context) {
        main.post {
            if (!alarmActive) return@post
            main.removeCallbacks(countdownEnd)
            countdownEnd.run()
        }
    }

    private val countdownEnd = Runnable {
        if (!alarmActive) return@Runnable
        if (!flow.send()) return@Runnable
        main.removeCallbacks(dashTick)
        DashCards.crashClear()
        alarmActive = false
        stopAlarmSound()
        val test = alarmTest
        dismissNotification(app)
        if (test) {
            if (callOnly) {
                CrashAlertActivity.showStatus(callee(app)?.let { app.getString(R.string.crash_call_sim, it) } ?: app.getString(R.string.crash_call_none))
                tellWatch("stop")
            } else {
                CrashAlertActivity.showTest(sendAlerts(app, followUp = false, test = true) {})
                tellWatch("sent")
            }
            letSleep()
            maybeDisarm()
            return@Runnable
        }
        if (callOnly) {
            val who = callee(app)
            val calling = flow.takeCall(who != null, canCall(app)) && callFirstContact(app)
            val text = if (calling) app.getString(R.string.crash_calling, who) else app.getString(R.string.crash_call_failed)
            CrashAlertActivity.showStatus(text)
            postSentNotification(app, text)
            tellWatch(if (calling) "calling" else "nocall")
            letSleep()
            maybeDisarm()
            return@Runnable
        }
        stayAwake(FOLLOW_UP_MS + 10 * 60_000L)   // the retries and the second SMS
        tellWatch("sending")
        scheduleFollowUp(app)   // before the screen is drawn: it offers to call it off
        val list = sendAlerts(app, followUp = false, test = false) { showSending(it) }
        if (list.isEmpty()) {
            prefs(app).edit().remove(KEY_FOLLOW_UP).commit()
            val text = app.getString(R.string.crash_sent_none)
            CrashAlertActivity.showStatus(text)
            postSentNotification(app, text)
            tellWatch("failed")
            letSleep()
        }
        if (flow.takeCall(contacts(app).isNotEmpty(), canCall(app))) callFirstContact(app)
        maybeDisarm()
    }

    /** Only what the network has confirmed is called "sent". */
    private fun showSending(b: CrashSmsBatch) {
        val lines = ArrayList<String>()
        if (b.sent.isNotEmpty()) lines += app.getString(R.string.crash_sent_to, b.sent.joinToString(", "))
        if (b.failed.isNotEmpty()) lines += app.getString(R.string.crash_send_failed, b.failed.joinToString(", "))
        if (b.waiting.isNotEmpty()) {
            lines += app.getString(if (b.retrying) R.string.crash_send_retry else R.string.crash_sending, b.waiting.joinToString(", "))
        }
        val text = lines.joinToString("\n")
        CrashAlertActivity.showStatus(text)
        postSentNotification(app, text)
        if (b.sent.isNotEmpty()) { if (watchState != "sent") tellWatch("sent") }
        else if (b.done) tellWatch("failed")
    }

    // The second SMS, by two ways: the handler, and an alarm in case Android has frozen the app meanwhile. The due time
    // is on disk, so it goes out once, also if the process died.
    private fun scheduleFollowUp(ctx: Context) {
        prefs(ctx).edit().putLong(KEY_FOLLOW_UP, System.currentTimeMillis() + FOLLOW_UP_MS).commit()
        main.postDelayed({ runFollowUp(app) }, FOLLOW_UP_MS)
        try {
            (ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).setAndAllowWhileIdle(
                android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + FOLLOW_UP_MS + 5_000L,
                PendingIntent.getBroadcast(
                    ctx, 3, Intent(ctx, CrashActionReceiver::class.java).setAction(CrashActionReceiver.ACTION_FOLLOW_UP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        } catch (e: Exception) { LogBus.log("[CRASH] second SMS alarm not set: $e") }
    }

    private const val KEY_FOLLOW_UP = "follow_up_due"

    /** The alert went out and the second SMS is still to come: the rider can call it off with [imFine]. */
    fun followUpPending(ctx: Context): Boolean = prefs(ctx).getLong(KEY_FOLLOW_UP, 0L) != 0L

    /** After the alert: the rider is fine. No second SMS, and the contacts are told. */
    fun imFine(ctx: Context) {
        app = ctx.applicationContext
        main.post {
            if (!followUpPending(app)) return@post
            prefs(app).edit().remove(KEY_FOLLOW_UP).commit()
            LogBus.log("[CRASH] the rider is fine — second SMS called off")
            stayAwake(6 * 60_000L)
            val list = sendAlerts(app, followUp = false, test = false, fine = true) { showSending(it); if (it.done) letSleep() }
            if (list.isEmpty()) letSleep()
        }
    }

    private fun fineText(ctx: Context): String = ctx.getString(
        R.string.crash_sms_fine, riderName(ctx).ifBlank { ctx.getString(R.string.crash_sms_someone) },
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()),
    )

    fun runFollowUp(ctx: Context) {
        app = ctx.applicationContext
        main.post {
            if (prefs(app).getLong(KEY_FOLLOW_UP, 0L) == 0L) return@post
            prefs(app).edit().remove(KEY_FOLLOW_UP).commit()
            stayAwake(6 * 60_000L)
            val list = sendAlerts(app, followUp = true, test = false) { if (it.done) letSleep() }
            if (list.isEmpty()) letSleep()
        }
    }

    /**
     * Rings the first contact once the SMS are out, speaker on, through the dialer (public API only).
     * Needs CALL_PHONE; false without it, or if the system refuses.
     */
    private fun callFirstContact(ctx: Context): Boolean {
        val c = contacts(ctx).firstOrNull() ?: return false
        if (!canCall(ctx)) return false
        try {
            val tm = ctx.getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager ?: return false
            val extras = android.os.Bundle().apply { putBoolean(android.telecom.TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true) }
            tm.placeCall(android.net.Uri.fromParts("tel", c.number, null), extras)
            LogBus.log("[CRASH] calling first contact (speaker on)")
            return true
        } catch (e: SecurityException) {
            LogBus.log("[CRASH] call not allowed: $e")
        } catch (e: Exception) {
            LogBus.log("[CRASH] call failed: $e")
        }
        return false
    }

    private fun playAlarm() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(app, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= 28) isLooping = true
                play()
            }
        } catch (e: Exception) {
            LogBus.log("[CRASH] alarm sound failed: $e")
        }
        try {
            vibrator(app)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0))
        } catch (_: Exception) {}
    }

    private fun stopAlarmSound() {
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
        try { vibrator(app)?.cancel() } catch (_: Exception) {}
    }

    private fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)

    private fun ensureChannel(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.crash_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null) // the alarm plays on its own, on the alarm stream
                },
            )
        }
        return nm
    }

    /** Full-screen alert (works over the lock screen) + "I'm OK" action. */
    private fun showAlarmUi() {
        val nm = ensureChannel(app)
        val open = PendingIntent.getActivity(
            app, 1, Intent(app, CrashAlertActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val ok = PendingIntent.getBroadcast(
            app, 2, Intent(app, CrashActionReceiver::class.java).setAction(CrashActionReceiver.ACTION_OK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_power)
            .setContentTitle(app.getString(R.string.crash_alert_title))
            .setContentText(when {
                smsSupported -> app.getString(R.string.crash_alert_text, COUNTDOWN_S)
                else -> callee(app)?.let { app.getString(R.string.crash_call_text, it, COUNTDOWN_S) } ?: app.getString(R.string.crash_call_none)
            })
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setFullScreenIntent(open, true)
            .setContentIntent(open)
            .addAction(0, app.getString(R.string.crash_im_ok), ok)
            .build()
        try { nm.notify(NOTIF_ID, n) } catch (e: Exception) { LogBus.log("[CRASH] notify failed: $e") }
        try { app.startActivity(Intent(app, CrashAlertActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    private fun dismissNotification(ctx: Context) {
        try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID) } catch (_: Exception) {}
    }

    private fun postSentNotification(ctx: Context, text: String) {
        try {
            val nm = ensureChannel(ctx)
            nm.notify(NOTIF_ID + 1, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_power)
                .setContentTitle(ctx.getString(R.string.crash_channel))
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .apply {
                    if (followUpPending(ctx)) addAction(0, ctx.getString(R.string.crash_fine_button), PendingIntent.getBroadcast(
                        ctx, 4, Intent(ctx, CrashActionReceiver::class.java).setAction(CrashActionReceiver.ACTION_FINE),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ))
                }
                .build())
        } catch (_: Exception) {}
    }

    // ── Messages

    fun messageText(ctx: Context, here: Location?, followUp: Boolean, test: Boolean): String {
        val name = riderName(ctx).ifBlank { ctx.getString(R.string.crash_sms_someone) }
        val where = if (here != null) {
            val china = try {
                (ctx.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager)?.networkCountryIso.equals("cn", true)
            } catch (_: Exception) { false }
            CrashPlace.text(here.latitude, here.longitude, if (here.hasAccuracy()) here.accuracy.toInt() else null, china) +
                (CrashPlace.ageMinutes(here.time, System.currentTimeMillis())?.let { ", " + ctx.getString(R.string.crash_sms_age, it) } ?: "")
        } else ctx.getString(R.string.crash_sms_no_location)
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val body = ctx.getString(
            if (followUp) R.string.crash_sms_followup else R.string.crash_sms_body, name, COUNTDOWN_S, where, time,
        )
        val speed = lastImpactKmh?.takeIf { !test && !followUp }?.let { " " + ctx.getString(R.string.crash_sms_speed, it.toInt()) } ?: ""
        return if (test) ctx.getString(R.string.crash_sms_test_prefix) + " " + body else body + speed
    }

    // Takes a context: the "send a test SMS" button runs before start() has set [app] when the detector
    // is off (2.3 crash: "lateinit property app has not been initialized").
    private fun currentLocation(ctx: Context = app): Location? = RideExtras.lastLocation(ctx.applicationContext, 10 * 60_000L)

    /**
     * Hands the SMS to Android and follows each one: [onChange] tells what the network has confirmed so far.
     * @return the contacts being texted (empty if none / not possible). Main thread.
     */
    internal fun sendAlerts(
        ctx: Context, followUp: Boolean, test: Boolean, forceSend: Boolean = false, fine: Boolean = false, onChange: (CrashSmsBatch) -> Unit,
    ): List<String> {
        val list = contacts(ctx)
        val names = list.map { it.name.ifBlank { it.number } }
        if (test && !forceSend) {
            LogBus.log("[CRASH] simulation — would send to ${list.size} contact(s)")
            return names
        }
        if (!canSms(ctx)) {
            LogBus.log("[CRASH] SMS not possible (store=${BuildConfig.STORE}, permission=${ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED})")
            return emptyList()
        }
        if (list.isEmpty()) return emptyList()
        LogBus.log("[CRASH] ${if (fine) "all-clear " else if (followUp) "second " else ""}SMS to ${list.size} contact(s)")
        val text = if (fine) fineText(ctx) else messageText(ctx, currentLocation(ctx), followUp, test)
        CrashSmsSender(ctx.applicationContext, list, text, onChange).start()
        return names
    }
}

/** Notification action "I'm OK". */
class CrashActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_OK -> CrashDetector.cancelAlarm(context, "notification")
            ACTION_FOLLOW_UP -> CrashDetector.runFollowUp(context)
            ACTION_FINE -> CrashDetector.imFine(context)
        }
    }

    companion object {
        const val ACTION_OK = "dev.zanderp.opencfmoto.CRASH_OK"
        const val ACTION_FINE = "dev.zanderp.opencfmoto.CRASH_FINE"
        const val ACTION_FOLLOW_UP = "dev.zanderp.opencfmoto.CRASH_FOLLOW_UP"
    }
}
