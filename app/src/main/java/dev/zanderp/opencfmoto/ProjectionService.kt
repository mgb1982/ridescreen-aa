package dev.zanderp.opencfmoto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Minimal foreground service of type `mediaProjection`. Android 14+ requires an FGS of this
 * type to be running before MediaProjectionManager.getMediaProjection() is called.
 *
 * While mirroring, [setKeepScreenOn] holds a dim wake lock so Entire-screen capture does not go
 * black the moment the phone times out (single-app still needs that app visible).
 *
 * 3.2 · While it is up and Android Auto's service is not, it also does the ride's work: the trip, the watch and the crash
 * detector ([tick]). Only [AndroidAutoService] did it, so mirroring the phone left the rider without them. It needs the
 * GPS in the background, hence the second type, "location".
 */
class ProjectionService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            main.postDelayed(this, TICK_MS)
        }
    }

    /** Since when there has been no capture (the phone ended it), 0 while there is. */
    private var endedAt = 0L

    /** The same calls as [AndroidAutoService]'s own tick; that one has them when it is up. */
    private fun tick() {
        // Ended by the phone, not from the app: up a little longer, for the crash detector's minutes after a ride.
        val now = android.os.SystemClock.elapsedRealtime()
        endedAt = if (ProjectionHolder.projection != null) 0L else if (endedAt == 0L) now else endedAt
        if (endedAt != 0L && now - endedAt > CrashDetector.AFTER_SESSION_MS + 30_000L) { stopSelf(); return }
        if (!AndroidAutoService.isRunning) syncRide()
    }

    private fun syncRide() {
        try { TripAutoLog.sync(this) } catch (e: Exception) { LogBus.log("[MIRROR] trip: $e") }
        try { WearBridge.sync(this) } catch (e: Exception) { LogBus.log("[MIRROR] watch / crash detector: $e") }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_KEEP_SCREEN) {
            // Only a live mirror may take the wake lock. If the mirror already stopped (the keep-screen
            // intent raced the teardown), going foreground as mediaProjection without a projection
            // throws SecurityException on Android 14+ (2.3: 5 crashes in a week). Just leave.
            if (!isForeground) { stopSelf(startId); return START_NOT_STICKY }
            applyKeepScreen(intent.getBooleanExtra(EXTRA_KEEP, false))
            return START_NOT_STICKY
        }
        try {
            ensureForeground()
        } catch (e: Exception) {   // SecurityException / ForegroundServiceStartNotAllowedException
            LogBus.log("[MIRROR] could not go foreground (no screen-capture permission?): ${e.message}")
            stopSelf()
        }
        if (gate.arrived()) {
            LogBus.log("[MIRROR] it was stopped while it was starting — leaving now that it is up")
            isForeground = false
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun ensureForeground() {
        if (isForeground) return
        val channelId = "opencfmoto_projection"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(channelId, getString(R.string.notif_mirror_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = Notification.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_mirror_title))
            .setContentText(getString(R.string.notif_mirror_text))
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val capture = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            val gps = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            try {
                startForeground(1, notification, if (gps) capture or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else capture)
            } catch (e: SecurityException) {
                if (!gps) throw e
                LogBus.log("[MIRROR] no GPS in the background: ${e.message}")
                startForeground(1, notification, capture)   // the mirror itself does not depend on it
            }
        } else {
            startForeground(1, notification)
        }
        isForeground = true
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, TICK_MS)
    }

    override fun onDestroy() {
        main.removeCallbacks(ticker)
        if (!AndroidAutoService.isRunning) syncRide()   // saves the trip and tells the watch if the ride is over
        applyKeepScreen(false)
        isForeground = false
        super.onDestroy()
    }

    private fun applyKeepScreen(on: Boolean) {
        try {
            if (on) {
                if (wakeLock?.isHeld == true) return
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "opencfmoto:mirror",
                )
                wl.setReferenceCounted(false)
                wl.acquire(4 * 60 * 60 * 1000L) // 4h ride ceiling
                wakeLock = wl
                LogBus.log("[MIRROR] keep-screen-on wake lock held")
            } else {
                wakeLock?.let { if (it.isHeld) it.release() }
                wakeLock = null
            }
        } catch (e: Exception) {
            LogBus.log("[MIRROR] keep-screen-on failed: $e")
        }
    }

    companion object {
        private const val ACTION_KEEP_SCREEN = "dev.zanderp.opencfmoto.KEEP_SCREEN"
        private const val EXTRA_KEEP = "keep"
        private const val TICK_MS = 5_000L

        /** True once startForeground() has completed — poll this before getMediaProjection(). */
        @Volatile var isForeground = false
            private set

        private val gate = StartGate()

        fun start(ctx: Context) {
            isForeground = false
            gate.starting(android.os.SystemClock.elapsedRealtime())
            try {
                ctx.startForegroundService(Intent(ctx, ProjectionService::class.java))
            } catch (e: Exception) {
                gate.startFailed()
                throw e
            }
        }

        fun stop(ctx: Context) {
            // Do NOT startService(KEEP_SCREEN) here — on API 34+ that re-enters this FGS with type
            // mediaProjection after teardown and crashes (no active MediaProjection). onDestroy
            // already releases the wake lock.
            isForeground = false
            if (!gate.mayStop(android.os.SystemClock.elapsedRealtime())) return   // it leaves as soon as it is up ([StartGate])
            try {
                ctx.stopService(Intent(ctx, ProjectionService::class.java))
            } catch (_: Exception) {
            }
        }

        fun setKeepScreenOn(ctx: Context, on: Boolean) {
            // Never start a new ProjectionService just for the wake lock — only poke a live FGS.
            if (!isForeground) return
            val i = Intent(ctx, ProjectionService::class.java).apply {
                action = ACTION_KEEP_SCREEN
                putExtra(EXTRA_KEEP, on)
            }
            try {
                ctx.startService(i)
            } catch (_: Exception) {
                // Service may already be stopping.
            }
        }
    }
}
