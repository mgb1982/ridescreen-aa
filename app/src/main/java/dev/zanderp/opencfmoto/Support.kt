// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Tips through a Ko-fi link: voluntary, and they unlock nothing. Not in the Google Play build unless it is built with
 * -PplayTips=true (see docs/PLAY-STORE.md); every entry point hides while [available] is false.
 */
object Support {
    const val KOFI_URL = "https://ko-fi.com/mgb1982"

    val available: Boolean get() = BuildConfig.TIPS

    fun open(activity: Activity) {
        if (!BuildConfig.TIPS) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.support_title)
            .setMessage(R.string.support_body)
            .setPositiveButton(R.string.support_kofi) { _, _ -> openUrl(activity, KOFI_URL) }
            .apply {
                if (BuildConfig.EXTERNAL_DONATIONS) {
                    setNeutralButton(R.string.support_original) { _, _ -> openUrl(activity, AboutActivity.URL_KOFI) }
                }
            }
            .setNegativeButton(R.string.support_later, null)
            .show()
    }

    private fun openUrl(activity: Activity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.main_donate_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
