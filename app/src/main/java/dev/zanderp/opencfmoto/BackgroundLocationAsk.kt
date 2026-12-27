// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * "Allow all the time" location. With it, Android lets the ride service claim the location type
 * even when it starts from the background (Bluetooth auto-start, phone in the pocket), so trips
 * keep full GPS. Asked after fine location is granted, with an explanation first; if it is still missing and the
 * rider uses the Bluetooth trigger it is offered again at most once a month, and [showFromSettings] is always there.
 */
object BackgroundLocationAsk {
    const val REQ = 4711
    private const val PREFS = "bg_location"
    private const val KEY_ASKED = "asked_v1"          // legacy: asked once, ever
    private const val KEY_ASKED_AT = "asked_at_v2"    // when the explanation was last SHOWN
    internal const val REASK_MS = 30L * 24 * 60 * 60 * 1000

    /** First time ever, or at least a month since the last time the explanation was shown. */
    internal fun dueAgain(nowMs: Long, lastShownMs: Long): Boolean =
        lastShownMs <= 0L || nowMs < lastShownMs || nowMs - lastShownMs >= REASK_MS

    fun granted(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Location is allowed, but only with the app on screen. */
    fun missing(ctx: Context): Boolean = !granted(ctx) &&
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun maybeAsk(a: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(a)) return
        if (a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = p.getLong(KEY_ASKED_AT, 0L)
        if (last == 0L && p.getBoolean(KEY_ASKED, false)) {
            // Asked once by an older version: count that as "now" so nobody is nagged the day they update.
            p.edit().putLong(KEY_ASKED_AT, now).apply(); return
        }
        if (!dueAgain(now, last)) return
        // Later reminders only for riders who actually rely on the phone starting by itself over Bluetooth.
        if (last != 0L && AppSettings.btTriggerMac(a) == null) return
        explain(a, remember = true)
    }

    /** Settings entry: always available while the permission is missing, ignores the monthly limit. */
    fun showFromSettings(a: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(a)) {
            android.widget.Toast.makeText(a, R.string.bgloc_already, android.widget.Toast.LENGTH_SHORT).show(); return
        }
        explain(a, remember = false)
    }

    /** What the phone itself calls "Allow all the time" (Android 11+ tells; before, our translation). */
    private fun optionLabel(a: Activity): String =
        (if (Build.VERSION.SDK_INT >= 30) a.packageManager.backgroundPermissionOptionLabel.toString().ifBlank { null } else null)
            ?: a.getString(R.string.bgloc_option)

    private fun explain(a: Activity, remember: Boolean) {
        val p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = com.google.android.material.dialog.MaterialAlertDialogBuilder(a)
            .setTitle(R.string.bgloc_title)
            .setMessage(a.getString(R.string.bgloc_body, optionLabel(a)))
            .setPositiveButton(R.string.bgloc_allow) { _, _ ->
                LogBus.log("[trip] asking for 'allow all the time' location")
                a.requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ)
            }
            .setNeutralButton(R.string.bgloc_settings) { _, _ ->
                // The system screen of this app, for when Android no longer shows its own question.
                try {
                    a.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", a.packageName, null)))
                } catch (_: Exception) {}
            }
            .setNegativeButton(R.string.bgloc_later) { _, _ -> LogBus.log("[trip] rider declined background location") }
            .create()
        d.show()
        // Remembered only once the explanation has really been put on screen.
        if (remember) p.edit().putLong(KEY_ASKED_AT, System.currentTimeMillis()).apply()
    }
}
