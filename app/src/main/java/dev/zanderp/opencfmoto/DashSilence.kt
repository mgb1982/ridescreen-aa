// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.net.SocketTimeoutException

/**
 * 3.2 · A dash that hangs: its Wi-Fi stays up, but it asks for no more pictures and answers no call (27 Dec 2026, twice on
 * a Zontes 125X: once it came back by itself after 14 s, once only when the ignition was switched off and on). The
 * screen said "reconnecting" and nothing else, so the rider feared the dash was broken. Now it says what to do.
 *
 * Told apart from a bike that was switched off (its Wi-Fi goes) and from a dash restarting its program (it refuses the
 * call instead of leaving it unanswered). In the riders' logs that note the state of the Wi-Fi, only the hang fits.
 */
internal object DashSilence {
    /** What the log keeps; the rider reads [R.string.dash_silent_text]. */
    const val ENGLISH = "the dash answers nothing"
    /** Calls in a row without any answer. Two take about 20 s from the freeze: most short ones are over by then. */
    const val TELL_AFTER = 2
    private const val CHANNEL = "bike_detected"
    private const val NOTIF_ID = 4315

    @Volatile private var shownBy: Context? = null

    /** Unanswered calls after one that ended in [error]. [linkUp]: the phone is still on the bike's Wi-Fi. */
    fun after(before: Int, error: Exception, linkUp: Boolean): Int =
        if (linkUp && error is SocketTimeoutException) before + 1 else 0

    /** [pictured]: there was a picture on the dash before. Without one it may just not be on its projection screen. */
    fun tell(unanswered: Int, pictured: Boolean): Boolean = pictured && unanswered >= TELL_AFTER

    /** On the Home screen and as a notice: the phone may be in a pocket or showing another app. */
    fun show(ctx: Context) {
        ConnectionState.set(Phase.RECONNECTING, ctx.getString(R.string.dash_silent_text), ENGLISH, passing = true)
        if (shownBy != null) return
        shownBy = ctx.applicationContext
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.bt_trigger_channel), NotificationManager.IMPORTANCE_HIGH))
            val text = ctx.getString(R.string.dash_silent_text)
            val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            NoticeGate.post(ctx, nm, CHANNEL, NOTIF_ID, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(ctx.getString(R.string.dash_silent_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, NOTIF_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build())
        } catch (e: Exception) {
            LogBus.log("[link] could not show the notice of a silent dash: $e")
        }
    }

    /** From [ConnectionState], any thread: as soon as it is something else (the picture is back, the Wi-Fi went, stopped) the notice goes. */
    fun onState(english: String) {
        val ctx = shownBy ?: return
        if (english == ENGLISH) return
        shownBy = null
        try { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) } catch (_: Exception) {}
    }
}
