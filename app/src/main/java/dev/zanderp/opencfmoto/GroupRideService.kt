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

/**
 * Keeps a group ride posting with the screen off and no bike connected: a foreground service of type "location" with a
 * fixed notification ("Riding as a group · 4 in the group", action "Leave") and a partial wake lock, so the loop of
 * [GroupRide] and its GPS keep running. It sends nothing itself.
 *
 * It is started only while the app is visible ([GroupKeepAlive.serviceAction]): Android 14 refuses a location service
 * started from the background. It stops when the group is over on this phone. Not sticky: after the process is killed
 * the group resumes when the rider opens the app.
 */
class GroupRideService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var shownCount = -1
    private val listener: () -> Unit = { refreshNotification() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.grp_entry), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_LEAVE) {
            LogBus.log("[GROUP] leave tapped in the notification")
            // A start by startForegroundService() must still reach startForeground(); this one comes from the
            // notification of the running service, so it already did.
            GroupRide.leave()      // stops this service through GroupRide.syncService()
            if (!GroupRide.active) stopNow()
            return START_NOT_STICKY
        }
        val count = GroupRide.activeCount()
        try {
            startForeground(NOTIF_ID, build(count), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // No location permission at this instant, or the app is no longer visible: the loop falls back to pausing.
            LogBus.log("[GROUP] foreground service refused: ${e.javaClass.simpleName}")
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (!GroupRide.active) { stopNow(); return START_NOT_STICKY }
        if (!running) {
            running = true
            shownCount = count
            acquireWake()
            GroupRide.addListener(listener)
            LogBus.log("[GROUP] foreground service up (location)")
            GroupRide.kick()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        GroupRide.removeListener(listener)
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) {}
        wake = null
        LogBus.log("[GROUP] foreground service down")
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
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ridescreen:group-ride").apply {
                setReferenceCounted(false)
                acquire(WAKE_MAX_MS)   // a group lives 12 h at most
            }
        } catch (e: Exception) {
            LogBus.log("[GROUP] wake lock failed: ${e.javaClass.simpleName}")
        }
    }

    private fun refreshNotification() {
        if (!GroupRide.active) { stopNow(); return }
        val count = GroupRide.activeCount()
        if (count == shownCount) return
        shownCount = count
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, build(count))
        } catch (_: Exception) {
        }
    }

    private fun build(count: Int): Notification {
        val open = Intent(this, GroupRideActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val leave = Intent(this, GroupRideService::class.java).setAction(ACTION_LEAVE)
        val leavePi = PendingIntent.getService(this, 1, leave, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = getString(R.string.grp_notif_title)
        val text = if (count > 0) "$title · ${getString(R.string.grp_members_count, count)}" else title
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.grp_entry))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_line_people)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            // Android 12+ only: calling it on 10 or 11 closed the app.
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop), getString(R.string.grp_leave_action), leavePi,
                ).build(),
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "group_ride"
        private const val NOTIF_ID = 4601
        private const val ACTION_LEAVE = "dev.zanderp.opencfmoto.GROUP_LEAVE"
        private const val WAKE_MAX_MS = 12L * 60 * 60 * 1000 + 10 * 60 * 1000

        /** True from a successful startForeground() until the service stops. */
        @Volatile var running = false
            private set

        /** Only call with the app visible (see [GroupKeepAlive.serviceAction]). */
        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, GroupRideService::class.java))
            } catch (e: Exception) {
                LogBus.log("[GROUP] could not start the foreground service: ${e.javaClass.simpleName}")
            }
        }

        /**
         * Stops a running service. One that was asked to start and has not reached startForeground() yet is left alone:
         * stopping it there makes Android kill the app; its onStartCommand sees the group is over and stops by itself.
         */
        fun stop(ctx: Context) {
            if (!running) return
            running = false
            try { ctx.stopService(Intent(ctx, GroupRideService::class.java)) } catch (_: Exception) {}
        }
    }
}
