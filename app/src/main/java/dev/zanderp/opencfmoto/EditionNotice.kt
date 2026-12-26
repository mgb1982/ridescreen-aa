// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.atomic.AtomicReference

/**
 * Whoever installs the edition without Google ([Edition]) on a phone that has Android Auto took the wrong download: it says
 * so on opening and leads to the normal app, which installs over this one. It comes back until it is answered; keeping this
 * one is for good.
 */
object EditionNotice {
    private const val PREFS = "edition"
    private const val KEY_KEEPS_IT = "keeps_it"

    internal fun due(noGoogle: Boolean, canRunAndroidAuto: Boolean, keepsIt: Boolean): Boolean = noGoogle && canRunAndroidAuto && !keepsIt

    /** True when it was shown (so other one-time notices can wait for the next launch). */
    fun maybeShow(activity: Activity): Boolean {
        if (!Edition.noGoogle || activity.isFinishing || activity.isDestroyed) return false
        val p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!due(true, SetupHelper.canRunAndroidAuto(activity), p.getBoolean(KEY_KEEPS_IT, false))) return false
        // Looked up while the notice is being read, so the button goes straight to the file.
        val normal = AtomicReference<String>(null)
        Thread { normal.set(UpdateChecker.normalApp()) }.start()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.edition_has_aa_title)
            .setMessage(R.string.edition_has_aa_body)
            .setPositiveButton(R.string.edition_has_aa_get) { _, _ ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(normal.get() ?: UpdateChecker.PAGE)))
                } catch (_: Exception) {
                    Toast.makeText(activity, R.string.main_download_failed, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.edition_has_aa_keep) { _, _ -> p.edit().putBoolean(KEY_KEEPS_IT, true).apply() }
            .show()
        return true
    }
}
