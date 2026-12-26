// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 3.2 · Some phones close apps to save battery or memory, also with a ride on the dash. Android says why the last process
 * ended ([LastExit]); the mark kept here says whether the dash was live then, so a night of waiting for the bike or an app
 * swiped away does not count. The rider is told once how to avoid it, later and with nothing connected; and if Android
 * brings the ride service back on its own, a notice offers to go on.
 */
object ClosedByPhone {
    private const val PREFS = "closed_by_phone"
    private const val KEY_LIVE = "live"
    private const val KEY_AT = "at"
    private const val KEY_TOLD = "told"
    private const val CHANNEL = "bike_detected"
    private const val NOTIF_ID = 4313
    /** Right after it happens the rider is on the road and wants the dash back, not an explanation. */
    private const val WAIT_MS = 10 * 60_000L

    @Volatile private var app: Context? = null
    @Volatile private var live = false
    /** This process follows one the phone closed in the middle of a ride. */
    @Volatile private var follows = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** At start, before anything connects: was the dash live when the last process ended? The mark goes. */
    fun atStart(ctx: Context): Boolean {
        app = ctx.applicationContext
        val was = prefs(ctx).getBoolean(KEY_LIVE, false)
        if (was) prefs(ctx).edit().putBoolean(KEY_LIVE, false).apply()
        return was
    }

    /** From [ConnectionState], any thread. */
    fun onPhase(p: Phase) {
        val ctx = app ?: return
        val now = p == Phase.STREAMING || p == Phase.MIRRORING
        if (now == live) return
        live = now
        prefs(ctx).edit().putBoolean(KEY_LIVE, now).apply()
        if (now) {
            follows = false
            try { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) } catch (_: Exception) {}
        }
    }

    /** From [LastExit]: it was that. */
    fun note(ctx: Context, at: Long) {
        follows = true
        if (!prefs(ctx).getBoolean(KEY_TOLD, false)) prefs(ctx).edit().putLong(KEY_AT, at).apply()
    }

    /** Android restarted the ride service by itself: there is no session to resume, but the rider can start it with a tap. */
    fun offerToCarryOn(ctx: Context) {
        if (!follows || BikeMemory.lastQr(ctx) == null) return
        follows = false
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.bt_trigger_channel), NotificationManager.IMPORTANCE_HIGH))
            val open = Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_WIDGET_CONNECT, true)
            nm.notify(NOTIF_ID, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(ctx.getString(R.string.closed_notif_title))
                .setContentText(ctx.getString(R.string.closed_notif_text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, NOTIF_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build())
            LogBus.log("[EXIT] the phone closed the app in the middle of a ride — offering to go on")
        } catch (e: Exception) {
            LogBus.log("[EXIT] could not offer to go on: $e")
        }
    }

    /** From the main screen: the explanation, once ever. Returns whether it was shown. */
    fun maybeExplain(a: Activity): Boolean {
        val at = prefs(a).getLong(KEY_AT, 0L)
        if (!due(at, System.currentTimeMillis(), ConnectionState.phase.inUse) || a.isFinishing || a.isDestroyed) return false
        prefs(a).edit().remove(KEY_AT).putBoolean(KEY_TOLD, true).apply()
        if (a.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(a.packageName) == true) {
            LogBus.log("[EXIT] closed by the phone although it has no battery restrictions — nothing to explain")
            return false
        }
        LogBus.log("[EXIT] explaining how to keep the phone from closing the app")
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.closed_title)
            .setMessage(R.string.closed_body)
            .setPositiveButton(R.string.xiaomi_autostart_open) { _, _ ->
                try {
                    a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.packageName, null)))
                } catch (e: Exception) {
                    LogBus.log("[EXIT] could not open the app's settings: $e")
                }
            }
            .setNegativeButton(R.string.nearby_upfront_later, null)
            .show()
        return true
    }

    internal fun due(at: Long, now: Long, inUse: Boolean): Boolean = at > 0L && !inUse && (now < at || now - at >= WAIT_MS)
}
