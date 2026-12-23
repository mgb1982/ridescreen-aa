// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Google Play build only. Play signs with its own key, so it installs next to the copy from ridescreen.app instead of
 * updating it, and both would grab the same ports and the bike's Bluetooth. Tells the rider how to bring everything over
 * and to uninstall the other one.
 */
object OtherCopy {
    private const val OTHER = "dev.zanderp.opencfmoto"
    private const val PREFS = "other_copy"
    private const val KEY = "shown_at"
    internal const val AGAIN_MS = 7L * 24 * 60 * 60 * 1000

    internal fun due(nowMs: Long, shownMs: Long): Boolean = shownMs <= 0L || nowMs < shownMs || nowMs - shownMs >= AGAIN_MS

    /** Name of the other copy, or null if there is none (always null outside the Play build). */
    fun installed(ctx: Context): String? {
        if (BuildConfig.STORE != "play") return null
        return try {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(OTHER, 0)).toString()
        } catch (_: Exception) { null }
    }

    /** True if the notice is on screen; [then] runs when it closes, unless the rider goes to restore the backup. */
    fun maybeShow(a: Activity, then: () -> Unit): Boolean {
        val name = installed(a) ?: return false
        LogBus.log("[APP] another copy is installed: $OTHER")
        val p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!due(now, p.getLong(KEY, 0L)) || a.isFinishing || a.isDestroyed) return false
        var restoring = false
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.other_copy_title)
            .setMessage(a.getString(R.string.other_copy_body, name, a.getString(R.string.settings_sec_privacy),
                a.getString(R.string.backup_full_save), a.getString(R.string.backup_full_restore)))
            .setPositiveButton(R.string.other_copy_ok, null)
            .setNeutralButton(R.string.backup_full_restore) { _, _ ->
                restoring = true
                a.startActivity(Intent(a, SetupActivity::class.java).putExtra(SettingsSection.EXTRA, SettingsSection.PRIVACY.key)
                    .putExtra(SetupActivity.EXTRA_RESTORE, true))
            }
            .setOnDismissListener { if (!restoring && !a.isFinishing && !a.isDestroyed) then() }
            .show()
        p.edit().putLong(KEY, now).apply()
        return true
    }
}
