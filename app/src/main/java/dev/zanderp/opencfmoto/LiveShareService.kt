// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast

/** When [LiveShareService] starts and stops. Pure Kotlin, same rules as [GroupKeepAlive]. */
internal object LiveKeepAlive {
    /**
     * Started only with the app visible (Android refuses a location service from the background) and never for a link
     * that a bike session already keeps alive: that session has its own service and notification, and the link ends
     * 3 min after it. Once started it stays until the link is over. A group ride does not replace it: the group can
     * end with the phone in a pocket, where this service could not be started any more.
     */
    fun serviceAction(
        sharing: Boolean, serviceRunning: Boolean, appVisible: Boolean, hasLocationPermission: Boolean, bikeSession: Boolean,
    ): GroupKeepAlive.ServiceAction = when {
        sharing && !serviceRunning && bikeSession -> GroupKeepAlive.ServiceAction.NONE
        else -> GroupKeepAlive.serviceAction(sharing, serviceRunning, appVisible, hasLocationPermission)
    }
}

/**
 * Keeps [LiveShare] sending with the screen off and no bike connected: a foreground service of type "location" with a
 * fixed notification (action "Stop") and a partial wake lock, as [GroupRideService] does for groups. It sends nothing
 * itself. Not sticky: if Android closes the app, the link goes on as before and the service starts again when the
 * rider opens it.
 */
class LiveShareService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.live_title), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            LogBus.log("[LIVE] stop tapped in the notification")
            val app = applicationContext
            // Stops this service too, through LiveShare.syncService().
            LiveShare.stop { confirmed ->
                if (confirmed) Toast.makeText(app, R.string.live_stopped, Toast.LENGTH_SHORT).show()
            }
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // The app is no longer visible, or the location permission is gone: the link goes on without the service.
            LogBus.log("[LIVE] foreground service refused: ${e.javaClass.simpleName}")
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (!LiveShare.active) { stopNow(); return START_NOT_STICKY }
        if (!running) {
            running = true
            acquireWake()
            LogBus.log("[LIVE] foreground service up (location)")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) {}
        wake = null
        LogBus.log("[LIVE] foreground service down")
        super.onDestroy()
    }

    private fun stopNow() {
        running = false
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    private fun acquireWake() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wake == null) wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ridescreen:live-share").apply { setReferenceCounted(false) }
            wake?.acquire(WAKE_MAX_MS)   // a link lives 12 h at most
        } catch (e: Exception) {
            LogBus.log("[LIVE] wake lock failed: ${e.javaClass.simpleName}")
        }
    }

    private fun build(): Notification {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPi = PendingIntent.getActivity(this, REQ_OPEN, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = Intent(this, LiveShareService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.live_notif_title))
            .setContentText(getString(R.string.live_notif_text))
            .setSmallIcon(R.drawable.ic_line_live)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            // Android 12+ only: calling it on 10 or 11 closed the app.
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop), getString(R.string.live_notif_stop), stopPi,
                ).build(),
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "live_share"
        private const val NOTIF_ID = 4621
        private const val REQ_OPEN = 4621
        private const val ACTION_STOP = "dev.zanderp.opencfmoto.LIVE_STOP"
        private const val WAKE_MAX_MS = 12L * 60 * 60 * 1000 + 10 * 60 * 1000

        /** True from a successful startForeground() until the service stops. */
        @Volatile var running = false
            private set

        /** Only call with the app visible (see [LiveKeepAlive]). */
        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, LiveShareService::class.java))
            } catch (e: Exception) {
                LogBus.log("[LIVE] could not start the foreground service: ${e.javaClass.simpleName}")
            }
        }

        /** Leaves alone one that has not reached startForeground() yet (stopping it there kills the app): it stops by itself. */
        fun stop(ctx: Context) {
            if (!running) return
            running = false
            try { ctx.stopService(Intent(ctx, LiveShareService::class.java)) } catch (_: Exception) {}
        }
    }
}
