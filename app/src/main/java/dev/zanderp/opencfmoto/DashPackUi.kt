// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** UI bits for imported designs ([DashPack]), shared by the style sheet and the import screen. */
object DashPackUi {

    /** Selects a freshly imported pack, unless it is outside its dates today. */
    fun useIfAvailable(ctx: Context, inst: DashPackStore.Installed) {
        if (availableToday(inst)) DashboardMode.setPack(ctx, inst.pack.id)
    }

    fun availableToday(inst: DashPackStore.Installed): Boolean {
        val cal = Calendar.getInstance()
        return inst.pack.availableOn(cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    }

    fun name(ctx: Context, inst: DashPackStore.Installed): String =
        inst.pack.displayName(ctx.resources.configuration.locales[0].language)

    /** "1 dic – 6 ene" in the rider's language. */
    fun windowText(w: DashPack.Window): String {
        val loc = Locale.getDefault()
        val fmt = SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(loc, "dMMM"), loc)
        fun day(m: Int, d: Int) = fmt.format(Calendar.getInstance().apply { set(2024, m - 1, d) }.time)
        return "${day(w.fromMonth, w.fromDay)} – ${day(w.untilMonth, w.untilDay)}"
    }

    fun resultText(ctx: Context, r: DashPackStore.Result): String = when (r) {
        is DashPackStore.Result.Ok -> {
            val n = name(ctx, r.installed)
            val base = ctx.getString(if (r.replaced) R.string.dash_pack_updated else R.string.dash_pack_imported, n)
            val w = r.installed.pack.window
            if (w != null && !availableToday(r.installed)) base + "\n" + ctx.getString(R.string.dash_pack_unavailable, windowText(w)) else base
        }
        is DashPackStore.Result.Failed ->
            if (r.existing != null) ctx.getString(R.string.dash_pack_exists, r.existing.pack.name)
            else ctx.getString(R.string.dash_pack_failed, r.reason)
    }

    /** The copy (up to 16 MB) is made off the main thread; the chooser opens when it is ready. */
    fun share(ctx: Context, inst: DashPackStore.Installed) {
        val app = ctx.applicationContext
        val id = inst.pack.id
        val text = ctx.getString(R.string.dash_pack_share_text, name(ctx, inst))
        val title = ctx.getString(R.string.dash_pack_share)
        Thread({
            val f = try { DashPackStore.shareCopy(app, id) } catch (_: Exception) { null } ?: return@Thread
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", f)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_TEXT, text)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(send, title)
                    if (ctx !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(chooser)
                } catch (_: Exception) {}
            }
        }, "dash-pack-share").start()
    }
}
