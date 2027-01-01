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
    private const val OTHER = MoveRules.OUTSIDE
    private const val PREFS = "other_copy"
    private const val KEY = "shown_at"
    private const val MOVED = "moved"
    internal const val AGAIN_MS = 7L * 24 * 60 * 60 * 1000

    internal fun due(nowMs: Long, shownMs: Long): Boolean = shownMs <= 0L || nowMs < shownMs || nowMs - shownMs >= AGAIN_MS

    /** Name of the other copy, or null if there is none (always null outside the Play build). */
    fun installed(ctx: Context): String? {
        if (BuildConfig.STORE != "play") return null
        return try {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(OTHER, 0)).toString()
        } catch (_: Exception) { null }
    }

    @Volatile private var saidStandsBack = false

    /** Asked before anything that would connect by itself ([MoveRules.standsBack]); says why once in the log. */
    fun holdsBack(ctx: Context): Boolean {
        // A disabled copy grabs nothing.
        val other = installed(ctx) != null && runCatching { ctx.packageManager.getApplicationInfo(OTHER, 0).enabled }.getOrDefault(true)
        if (!MoveRules.standsBack(BuildConfig.STORE, other, byItself = true)) return false
        if (!saidStandsBack) {
            saidStandsBack = true
            LogBus.log("[APP] not connecting by itself: $OTHER is installed too — tap Connect or uninstall it")
        }
        return true
    }

    /** Everything was brought from the other copy: from now on this one is newer, so the notice only asks to uninstall that one. */
    fun moved(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(MOVED, true).apply()

    /** True if the notice is on screen; [then] runs when it closes, unless the rider goes to restore the backup. */
    fun maybeShow(a: Activity, then: () -> Unit): Boolean {
        val name = installed(a) ?: return false
        LogBus.log("[APP] another copy is installed: $OTHER")
        val p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!due(now, p.getLong(KEY, 0L)) || a.isFinishing || a.isDestroyed) return false
        p.edit().putLong(KEY, now).apply()
        if (p.getBoolean(MOVED, false)) {
            MaterialAlertDialogBuilder(a)
                .setTitle(R.string.other_copy_title)
                .setMessage(a.getString(R.string.move_done_uninstall, name))
                .setPositiveButton(R.string.move_uninstall) { _, _ ->
                    runCatching { a.startActivity(Intent(Intent.ACTION_DELETE, android.net.Uri.fromParts("package", OTHER, null))) }
                }
                .setNegativeButton(R.string.move_not_now, null)
                .setOnDismissListener { if (!a.isFinishing && !a.isDestroyed) then() }
                .show()
            return true
        }
        // From 3.2 on the other copy hands everything over by itself; an older one needs its backup.
        if (MoveInActivity.possible(a)) {
            a.startActivity(Intent(a, MoveInActivity::class.java))
            return true
        }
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
        return true
    }
}
