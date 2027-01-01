// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import com.google.android.material.materialswitch.MaterialSwitch

/** What one entry looks like. [on]: it is the one in use. [switch]: it is a setting by itself. */
class HubRow(@DrawableRes val icon: Int, val color: Int, val title: String, val sub: String = "", val on: Boolean = false, val switch: Boolean? = null)

/** The title, the groups and the entries of the tabs and of the gear. */
internal object HubViews {
    private fun AppCompatActivity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** The name of the tab with the magnifier and, in the new menus, the gear: they are in every tab. */
    fun head(a: AppCompatActivity, title: Int): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, a.dp(14))
        addView(TextView(a).apply {
            setText(title)
            textSize = 28f
            setTextColor(RideColors.of(a, R.color.text_primary))
            typeface = ResourcesCompat.getFont(a, R.font.archivo_black)
            ViewCompat.setAccessibilityHeading(this, true)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        fun round(icon: Int, name: Int, go: () -> Unit) = addView(ImageView(a).apply {
            setImageResource(icon)
            setColorFilter(RideColors.of(a, R.color.text_primary))
            setBackgroundResource(R.drawable.bg_round_glass)
            setPadding(a.dp(11), a.dp(11), a.dp(11), a.dp(11))
            contentDescription = a.getString(name)
            isClickable = true
            isFocusable = true
            setOnClickListener { go() }
        }, LinearLayout.LayoutParams(a.dp(44), a.dp(44)).apply { marginStart = a.dp(8) })
        round(R.drawable.ic_search, R.string.fs_title) { FeatureSearchActivity.start(a) }
        if (!MenuLayout.classic(a)) round(R.drawable.ic_line_gear, R.string.tab_settings) { a.startActivity(BottomNav.settingsIntent(a)) }
    }

    fun title(a: AppCompatActivity, text: Int): View = TextView(a).apply {
        setText(text)
        textSize = 15f
        setTextColor(RideColors.of(a, R.color.text_secondary))
        typeface = ResourcesCompat.getFont(a, R.font.archivo_semibold)
        setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(8))
        ViewCompat.setAccessibilityHeading(this, true)
    }

    /** The entries of a group together in one card. */
    fun group(a: AppCompatActivity, slots: List<HubSlot>, again: () -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_stat_tile)
        clipToOutline = true
        slots.forEachIndexed { i, slot ->
            if (i > 0) addView(View(a).apply { setBackgroundColor(RideColors.of(a, R.color.outline)) }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(1)).apply { marginStart = a.dp(68) })
            addView(row(a, slot, 38, 60, again))
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = a.dp(10) }
    }

    /** An entry in a card of its own, as the menus before 3.2 have them. */
    fun card(a: AppCompatActivity, slot: HubSlot, again: () -> Unit): View = row(a, slot, 46, 72, again).apply {
        setBackgroundResource(R.drawable.bg_stat_tile)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = a.dp(10) }
    }

    private fun row(a: AppCompatActivity, slot: HubSlot, icon: Int, height: Int, again: () -> Unit): View {
        val d = HubRows.describe(a, slot.item)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = a.dp(height)
            setPadding(a.dp(16), a.dp(if (height < 72) 9 else 12), a.dp(14), a.dp(if (height < 72) 9 else 12))
            val tv = TypedValue()
            if (a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) foreground = ContextCompat.getDrawable(a, tv.resourceId)
            isClickable = true
            isFocusable = true
            tag = slot.item
            alpha = if (slot.enabled) 1f else 0.4f
            if (slot.enabled) {
                setOnClickListener { HubRows.open(a, slot.item, again) }
                if (slot.item == HubItem.LIVE) setOnLongClickListener { HubRows.openLong(a, slot.item) }
            }
        }
        box.addView(ImageView(a).apply {
            setImageResource(d.icon)
            setColorFilter((d.color and 0x00FFFFFF) or 0xFF000000.toInt())
            scaleType = ImageView.ScaleType.FIT_CENTER
            val p = a.dp(if (icon < 46) 9 else 11)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((d.color and 0x00FFFFFF) or 0x33000000) }
        }, LinearLayout.LayoutParams(a.dp(icon), a.dp(icon)))
        val texts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(a).apply {
            text = d.title
            textSize = 16f
            setTextColor(RideColors.of(a, R.color.text_primary))
            typeface = ResourcesCompat.getFont(a, R.font.archivo_medium)
            maxLines = 2
        })
        if (d.sub.isNotBlank()) texts.addView(TextView(a).apply {
            text = d.sub
            textSize = if (d.on) 13f else 12f
            setTextColor(RideColors.of(a, if (d.on) R.color.brand_gold else R.color.text_secondary))
            if (d.on) typeface = ResourcesCompat.getFont(a, R.font.archivo_semibold)
            maxLines = 2
        })
        box.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = a.dp(14) })
        if (d.on) box.addView(ImageView(a).apply {
            setImageResource(R.drawable.ic_line_check)
            setColorFilter(RideColors.of(a, R.color.brand_gold))
        }, LinearLayout.LayoutParams(a.dp(22), a.dp(22)).apply { marginStart = a.dp(8) })
        d.switch?.let { on ->
            // The whole entry is the switch: this only shows how it is.
            box.addView(MaterialSwitch(a).apply { isChecked = on; isClickable = false; isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = a.dp(8) })
            ViewCompat.setStateDescription(box, a.getString(if (on) R.string.gpx_on else R.string.res_off))
        }
        return box
    }
}
