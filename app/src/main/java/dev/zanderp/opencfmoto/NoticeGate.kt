// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Notification
import android.app.NotificationManager
import android.content.Context

/**
 * Posts a notice and says whether it really went out, so "already announced" is only remembered
 * when the rider could have seen it (3.2: with notifications off the maintenance, trophy, record
 * and pass notices were marked as sent and never came back).
 */
object NoticeGate {
    /** Pure rule: app-level switch on, and the channel not set to "no notifications" (importance 0). */
    fun allowed(appEnabled: Boolean, channelImportance: Int?): Boolean =
        appEnabled && channelImportance != NotificationManager.IMPORTANCE_NONE

    /** True when the notification was handed to the system. The channel must already exist. */
    fun post(ctx: Context, nm: NotificationManager, channelId: String, id: Int, n: Notification): Boolean {
        val enabled = try { nm.areNotificationsEnabled() } catch (_: Exception) { true }
        val importance = try { nm.getNotificationChannel(channelId)?.importance } catch (_: Exception) { null }
        if (!allowed(enabled, importance)) {
            LogBus.log("[notice] $channelId not shown: notifications are off")
            return false
        }
        return try {
            nm.notify(id, n)
            true
        } catch (_: SecurityException) {
            false
        } catch (e: Exception) {
            LogBus.log("[notice] $channelId failed: ${e.message}")
            false
        }
    }
}
