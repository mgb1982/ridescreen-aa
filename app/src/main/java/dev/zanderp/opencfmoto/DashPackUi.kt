// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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

    /** The "Imported designs" part of the style sheet. */
    fun renderSection(
        f: Fragment, host: LinearLayout, active: DashPackStore.Installed?,
        onChanged: () -> Unit, onImport: () -> Unit,
    ) {
        val ctx = f.requireContext()
        val density = ctx.resources.displayMetrics.density
        fun dp(n: Int) = (n * density).toInt()
        host.removeAllViews()
        val ink = ContextCompat.getColor(ctx, R.color.text_secondary)
        val primary = ContextCompat.getColor(ctx, R.color.text_primary)
        host.addView(TextView(ctx).apply {
            setText(R.string.dash_packs_title); textSize = 13f; setTextColor(ink)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val packs = DashPackStore.list(ctx)
        if (packs.isEmpty()) host.addView(TextView(ctx).apply {
            setText(R.string.dash_packs_hint); textSize = 11f; setTextColor(ink)
        })
        for (inst in packs) {
            val selected = active?.pack?.id == inst.pack.id
            val available = availableToday(inst)
            val label = buildString {
                append(DashStyleRows.label(name(ctx, inst), selected))
                if (inst.pack.author.isNotEmpty()) append("  ·  ").append(inst.pack.author)
                inst.pack.window?.let { if (!available) append("\n").append(ctx.getString(R.string.dash_pack_unavailable, windowText(it))) }
            }
            host.addView(TextView(ctx).apply {
                text = label
                textSize = 16f
                setTextColor(if (available) primary else ink)
                if (selected) setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(RideColors.of(ctx, if (selected) R.color.surface_high else R.color.surface))
                }
                isClickable = true
                setOnClickListener {
                    if (!available) {
                        Toast.makeText(ctx, ctx.getString(R.string.dash_pack_unavailable, inst.pack.window?.let(::windowText) ?: ""), Toast.LENGTH_SHORT).show()
                    } else {
                        DashboardMode.setPack(ctx, inst.pack.id)
                        onChanged()
                    }
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        val offColor = RideColors.of(ctx, R.color.surface_high)
        fun button(label: Int, click: () -> Unit) = MaterialButton(ctx).apply {
            setText(label); isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(offColor)
            setTextColor(primary)
            setOnClickListener { click() }
        }
        fun addRow(buttons: List<MaterialButton>) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            buttons.forEachIndexed { i, b -> row.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(8) }) }
            host.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        addRow(listOf(button(R.string.gallery_open) { DashGalleryActivity.open(ctx) }))
        addRow(listOf(button(R.string.dash_pack_create) { DashEditorActivity.open(ctx) }, button(R.string.dash_pack_import) { onImport() }))
        if (active != null) {
            val buttons = mutableListOf<MaterialButton>()
            buttons += button(R.string.dash_pack_edit) { DashEditorActivity.open(ctx, active.pack.id) }
            buttons += button(R.string.dash_pack_share) { share(ctx, active) }
            buttons += button(R.string.dash_pack_delete) {
                MaterialAlertDialogBuilder(ctx)
                    .setMessage(ctx.getString(R.string.dash_pack_delete_confirm, name(ctx, active)))
                    .setPositiveButton(R.string.dash_pack_delete) { _, _ ->
                        DashboardMode.setDesign(ctx, DashboardMode.design(ctx))   // back to the built-in design
                        DashPackStore.delete(ctx, active.pack.id)
                        DashboardMode.packsChanged()
                        onChanged()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            addRow(buttons)
        }
    }
}
