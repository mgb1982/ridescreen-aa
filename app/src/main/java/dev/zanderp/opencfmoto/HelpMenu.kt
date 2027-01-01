// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** ❓ Help pill on the main screen: install guide, share logs, what's new, report a problem. */
object HelpMenu {
    const val GUIDE_URL = "https://ridescreen.app/guia/"
    const val WATCH_GUIDE_URL = "https://ridescreen.app/reloj/"

    private fun items(activity: Activity, shareLogs: () -> Unit, reportProblem: () -> Unit, extras: List<Pair<String, () -> Unit>>): List<Pair<String, () -> Unit>> =
        listOf(
            activity.getString(R.string.help_guide) to { openGuide(activity) },
            activity.getString(R.string.help_interfaces) to { showInterfacesTip(activity) },
            activity.getString(R.string.help_watch_guide) to { openUrl(activity, WATCH_GUIDE_URL) },
            activity.getString(R.string.help_share_logs) to shareLogs,
            activity.getString(R.string.help_whats_new) to { WhatsNew.show(activity) },
            activity.getString(R.string.help_report) to reportProblem,
        ) + extras

    /** One of its entries, found by the search of the app's functions ([FeatureSearchActivity]): the same as tapping it in the menu. */
    fun run(activity: Activity, title: Int, shareLogs: () -> Unit, reportProblem: () -> Unit, extras: List<Pair<String, () -> Unit>> = emptyList()): Boolean {
        val name = activity.getString(title)
        return items(activity, shareLogs, reportProblem, extras).firstOrNull { it.first == name }?.second?.invoke() != null
    }

    fun show(activity: Activity, shareLogs: () -> Unit, reportProblem: () -> Unit, extras: List<Pair<String, () -> Unit>> = emptyList()) {
        val items = listOf("🔎 " + activity.getString(R.string.fs_title) to { FeatureSearchActivity.start(activity) }) + items(activity, shareLogs, reportProblem, extras)
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.help_title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    fun openGuide(ctx: Context) = openUrl(ctx, GUIDE_URL)

    /** v2.3 · Riders found the link survives switching the dash to screen 1/2 (19 Oct). */
    fun showInterfacesTip(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.help_interfaces_title)
            .setMessage(DashScreenHint.text(activity, R.string.help_interfaces_body))
            .setPositiveButton(R.string.whats_new_ok, null)
            .show()
    }

    fun openUrl(ctx: Context, url: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(ctx, R.string.open_failed, Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * "What's new" sheet, shown once after updating to a version with new [RELEASE] notes. A fresh
 * install doesn't get it (everything is new); it's always reachable from Help.
 */
object WhatsNew {
    /** Bump together with whats_new_body / whats_new_title for the next feature release. */
    private const val RELEASE = "3.2"
    private const val PREFS = "whats_new"
    private const val KEY_SEEN = "seen"

    /** True when the sheet was shown (so other one-time notices can wait for the next launch). */
    fun maybeShow(activity: Activity): Boolean {
        val p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = p.getString(KEY_SEEN, null)
        if (seen == RELEASE) return false
        val freshInstall = try {
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            info.firstInstallTime == info.lastUpdateTime
        } catch (_: Exception) { false }
        p.edit().putString(KEY_SEEN, RELEASE).apply()
        if (!freshInstall) show(activity)
        return !freshInstall
    }

    private fun older(activity: Activity, dp: (Int) -> Int, title: Int, news: Int): List<View> {
        val header = TextView(activity).apply {
            text = "▸ " + activity.getString(title)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(16), 0, 0)
        }
        val old = TextView(activity).apply {
            text = activity.getString(news)
            textSize = 14f
            setLineSpacing(0f, 1.15f)
            visibility = View.GONE
        }
        header.setOnClickListener {
            val expand = old.visibility == View.GONE
            old.visibility = if (expand) View.VISIBLE else View.GONE
            header.text = (if (expand) "▾ " else "▸ ") + activity.getString(title)
        }
        return listOf(header, old)
    }

    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        // 3.2 news (expanded), then each older release collapsed behind a tap-to-expand header.
        val body = TextView(activity).apply {
            text = activity.getString(R.string.whats_new_body_32)
            textSize = 15f
            setLineSpacing(0f, 1.15f)
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(body)
            older(activity, ::dp, R.string.whats_new_title_31, R.string.whats_new_body_31).forEach(::addView)
            older(activity, ::dp, R.string.whats_new_title_30, R.string.whats_new_body_30).forEach(::addView)
        }
        val scroll = ScrollView(activity).apply { addView(content) }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.whats_new_title_32)
            .setView(scroll)
            .setPositiveButton(R.string.whats_new_ok, null)
            // v2.5: a quiet second button; the sheet only shows once per release.
            .apply { if (Support.available) setNeutralButton(R.string.help_support) { _, _ -> Support.open(activity) } }
            .show()
    }
}

/**
 * v2.3 · One-time notice about the anonymous reports, with a one-tap way to turn them off (the
 * same switch as Setup → Privacy). Shown once, on a launch where nothing else popped up.
 */
object TelemetryNotice {
    private const val PREFS = "whats_new"
    private const val KEY = "telemetry_notice_seen"
    /** 3.2: the notice that also names the dash. Shown once to those who had read the first one. */
    private const val KEY_DASH = "telemetry_notice_dash_seen"
    /** The one that also says that installed gallery designs are counted. */
    private const val KEY_DESIGNS = "telemetry_notice_designs_seen"

    fun seen(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** Nothing about the dash leaves the phone before this. */
    fun dashSeen(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DASH, false)

    /** No design is counted before this. */
    fun designsSeen(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DESIGNS, false)

    fun maybeShow(activity: Activity) {
        val p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Whoever turned the reports off is not asked again; the notice comes if they turn them back on.
        val off = seen(activity) && !AppSettings.anonymousTelemetry(activity)
        if (designsSeen(activity) || off || activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setOnDismissListener {
                // Read and answered (after the button's own action): from now on the reports may go, if still on.
                p.edit().putBoolean(KEY, true).putBoolean(KEY_DASH, true).putBoolean(KEY_DESIGNS, true).apply()
                AnonymousTelemetry.onAppStart(activity.applicationContext)
            }
            .setTitle(R.string.telemetry_notice_title)
            .setMessage(R.string.telemetry_notice_body)
            .setPositiveButton(R.string.telemetry_notice_ok, null)
            .setNegativeButton(R.string.telemetry_notice_off) { _, _ ->
                AppSettings.setAnonymousTelemetry(activity, false)
                android.widget.Toast.makeText(activity, R.string.telemetry_notice_off_done, android.widget.Toast.LENGTH_LONG).show()
            }
            .show()
    }
}
