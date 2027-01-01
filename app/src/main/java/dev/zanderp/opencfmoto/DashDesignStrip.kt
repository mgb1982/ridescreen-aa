// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.LruCache
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat

/** The designs one beside another, in the order of the swipe. Tapping one puts it on the dash. */
internal class DashDesignStrip(private val activity: AppCompatActivity, private val onChosen: () -> Unit) {
    private class Item(val choice: DashStyleChoices.Choice, val key: String, val box: LinearLayout, val picture: ImageView, val name: TextView)

    private val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    val view = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    private var items: List<Item> = emptyList()
    private var shown = ""
    /** Bumped when the list changes or the screen is left: a worker of before stops at its next picture. */
    @Volatile private var turn = 0

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    fun refresh() {
        val list = DashStyleChoices.list(activity)
        val look = "${DashboardMode.isLight(activity)}|${DashboardMode.accent(activity)}|${DashboardMode.background(activity).key()}|${DashPhone.adapterConfigured(activity)}|${DashboardMode.visibleFields(activity).sorted()}|${DashboardMode.cardOrder(activity)}|${DashboardMode.previewSize(activity)}"
        val keys = list.map { id(it) + "|" + look }
        if (keys.joinToString() != shown) {
            shown = keys.joinToString()
            row.removeAllViews()
            items = list.mapIndexed { i, c -> item(c, keys[i], i == 0) }
        }
        mark(DashStyleChoices.currentIndex(activity, list))
        load()
    }

    fun stop() { turn++ }

    private fun id(c: DashStyleChoices.Choice) = when (c) {
        is DashStyleChoices.Choice.Builtin -> "own ${c.design.id}"
        is DashStyleChoices.Choice.Imported -> "pack ${c.inst.pack.id} ${c.inst.pack.version}"
    }

    private fun item(c: DashStyleChoices.Choice, key: String, first: Boolean): Item {
        val picture = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(3), dp(3), dp(3), dp(3))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val name = TextView(activity).apply {
            text = DashStyleChoices.name(activity, c)
            textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            typeface = ResourcesCompat.getFont(activity, R.font.archivo_semibold)
            setPadding(dp(3), dp(5), 0, 0)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true; isFocusable = true
            addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, dp(WIDTH * 416 / 800 + 4)))
            addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            setOnClickListener {
                when (c) {
                    is DashStyleChoices.Choice.Builtin -> DashboardMode.setDesign(activity, c.design)
                    is DashStyleChoices.Choice.Imported -> DashboardMode.setPack(activity, c.inst.pack.id)
                }
                mark(items.indexOfFirst { it.choice == c })
                onChosen()
            }
        }
        row.addView(box, LinearLayout.LayoutParams(dp(WIDTH), WRAP_CONTENT).apply { if (!first) marginStart = dp(10) })
        return Item(c, key, box, picture, name)
    }

    private fun mark(current: Int) {
        val gold = RideColors.of(activity, R.color.brand_gold)
        items.forEachIndexed { i, it ->
            val on = i == current
            it.picture.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat(); setColor(Color.BLACK)
                setStroke(dp(if (on) 3 else 1), if (on) gold else RideColors.of(activity, R.color.outline))
            }
            it.name.setTextColor(if (on) gold else RideColors.of(activity, R.color.text_primary))
            ViewCompat.setStateDescription(it.box, if (on) activity.getString(R.string.menus_current) else null)
        }
        val at = items.getOrNull(current)?.box ?: return
        view.post { view.smoothScrollTo(at.left - (view.width - at.width) / 2, 0) }
    }

    /** One at a time and off the main thread. They are drawn with the same brush as the dash: with the bike on, it goes first. */
    private fun load() {
        val mine = ++turn
        val left = items.filter { item -> made.get(item.key)?.also { item.picture.setImageBitmap(it) } == null }
        if (left.isEmpty()) return
        val app: Context = activity.applicationContext
        val (w, h) = DashboardMode.previewSize(app)
        val scale = minOf(dp(WIDTH).toFloat() / w, dp(WIDTH).toFloat() * 416 / 800 / h)
        Thread({
            for (item in left) {
                if (DashHubActivity.dashUp) SystemClock.sleep(LET_THROUGH_MS)
                if (mine != turn) return@Thread
                val small = try {
                    val pack = (item.choice as? DashStyleChoices.Choice.Imported)?.inst
                    val design = (item.choice as? DashStyleChoices.Choice.Builtin)?.design ?: DashboardMode.design(app)
                    val full = DashboardMode.preview(app, design, w, h, null, pack)
                    Bitmap.createScaledBitmap(full, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true)
                } catch (_: Throwable) { null } ?: continue
                made.put(item.key, small)
                activity.runOnUiThread { if (!activity.isDestroyed) item.picture.setImageBitmap(small) }
            }
        }, "dash-strip").start()
    }

    companion object {
        private const val WIDTH = 148
        private const val LET_THROUGH_MS = 600L
        /** Kept between visits to the tab: some 550 KB each on a sharp screen, so all of ours and a dozen more fit. */
        private val made = object : LruCache<String, Bitmap>(20 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }

        /** Memory warning ([MemWatch]). */
        fun trimMemory() = made.evictAll()
    }
}
