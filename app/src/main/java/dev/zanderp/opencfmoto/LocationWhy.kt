// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference

/**
 * What the location is used for and who gets it, said right before Android asks for the permission. Installed from
 * Google Play, Android 14+ adds to its own question that the app may share the location: this tells what that means.
 * Shown until the rider presses Continue once.
 */
object LocationWhy {
    private const val PREFS = "location_why"
    private const val KEY_READ = "read_v1"
    private var open = WeakReference<AlertDialog>(null)

    /** The text comes first: the permission is missing and nobody has read it through yet. */
    internal fun due(granted: Boolean, read: Boolean): Boolean = !granted && !read

    /** Android names the sharing in its question only for what comes from Google Play, and only since Android 14. */
    internal fun storeWarns(store: String, sdk: Int): Boolean = store == "play" && sdk >= 34

    /**
     * Runs [ask] (Android's own question), after the text if it is [due]. [later]: "Not now", or closed with Back.
     * [dropped]: the screen went away with the text still on it, so nobody has answered.
     */
    fun before(a: Activity, later: () -> Unit = {}, dropped: () -> Unit = {}, ask: () -> Unit) {
        val p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val granted = a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!due(granted, p.getBoolean(KEY_READ, false)) || a.isFinishing || a.isDestroyed) { ask(); return }
        // Several places ask at once: one text is enough, and its Continue asks for all of them.
        if (open.get()?.isShowing == true) return
        val body = a.getString(R.string.location_why_body)
        val d = com.google.android.material.dialog.MaterialAlertDialogBuilder(a)
            .setTitle(R.string.location_why_title)
            .setMessage(if (storeWarns(BuildConfig.STORE, Build.VERSION.SDK_INT)) a.getString(R.string.location_why_store) + "\n\n" + body else body)
            .setPositiveButton(R.string.bgloc_allow) { _, _ -> p.edit().putBoolean(KEY_READ, true).apply(); ask() }
            .setNegativeButton(R.string.bgloc_later) { _, _ -> later() }
            .setOnCancelListener { later() }
            .create()
        val gone = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) { if (d.isShowing) { d.dismiss(); dropped() } }
        }
        val screen = (a as? LifecycleOwner)?.lifecycle
        d.setOnDismissListener { screen?.removeObserver(gone) }
        screen?.addObserver(gone)
        open = WeakReference(d)
        d.show()
    }
}
