// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat

/** The grouped lists of the iPhone app, added to [host]: a caption, a rounded card of rows with a thin line between them, a note. */
internal class RideList(private val ctx: Context, private val host: LinearLayout) {
    val primary = RideColors.of(ctx, R.color.text_primary)
    val secondary = RideColors.of(ctx, R.color.text_secondary)
    val accent = RideColors.of(ctx, R.color.brand_orange)
    val danger = RideColors.of(ctx, R.color.status_error)
    private val surface = RideColors.of(ctx, R.color.surface_high)
    private val line = ColorUtils.blendARGB(surface, 0xFFFFFFFF.toInt(), 0.14f)
    private val semibold = ResourcesCompat.getFont(ctx, R.font.archivo_semibold)
    private var card: LinearLayout? = null

    fun dp(n: Int): Int = (n * ctx.resources.displayMetrics.density).toInt()

    fun rounded(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat(); setColor(fill); if (stroke != null) setStroke(dp(1), stroke)
    }

    fun caption(text: Int): TextView = words(ctx.getString(text), 14f, secondary, true).also {
        ViewCompat.setAccessibilityHeading(it, true)
        host.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20); bottomMargin = dp(8); marginStart = dp(14); marginEnd = dp(14) })
        card = null
    }

    fun note(text: Int) {
        host.addView(words(ctx.getString(text), 13f, secondary, false), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); marginStart = dp(14); marginEnd = dp(14) })
        card = null
    }

    /** What is added from here on goes in a card of its own, without a caption. */
    fun newCard() { card = null }

    /** Adds [v] to the card of this section, with the line that parts it from the one before. */
    fun add(v: View, indent: Int = 14) {
        val c = card ?: LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(surface, 14); clipToOutline = true
            host.addView(this, LinearLayout.LayoutParams(-1, -2).apply { if (host.childCount > 0 && host.getChildAt(host.childCount - 1) is LinearLayout) topMargin = dp(20) })
            card = this
        }
        if (c.childCount > 0) c.addView(View(ctx).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)).apply { marginStart = dp(indent) })
        c.addView(v, LinearLayout.LayoutParams(-1, -2))
    }

    fun words(text: CharSequence, size: Float, color: Int, bold: Boolean) = TextView(ctx).apply {
        this.text = text; textSize = size; setTextColor(color); if (bold) typeface = semibold
    }

    fun icon(id: Int, color: Int, size: Int = 24) = ImageView(ctx).apply {
        setImageResource(id); imageTintList = ColorStateList.valueOf(color); layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** A row: name, small line under it, what goes at its left and right end. [selected] null: it is not one of a choice. */
    fun row(
        title: CharSequence, subtitle: CharSequence? = null, warning: CharSequence? = null, selected: Boolean? = null, dim: Boolean = false,
        color: Int = primary, start: View? = null, end: View? = null, click: (() -> Unit)? = null,
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52)
        setPadding(dp(14), dp(8), if (end?.isClickable == true) dp(2) else dp(14), dp(8))
        if (start != null) addView(start, (start.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(-2, -2)).apply { marginEnd = dp(12) })
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(words(title, 16f, if (dim) secondary else color, true))
            if (!subtitle.isNullOrEmpty()) addView(words(subtitle, 13f, secondary, false))
            if (!warning.isNullOrEmpty()) addView(words(warning, 13f, ctx.getColor(R.color.status_busy), false))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (selected == true) addView(icon(R.drawable.ic_line_check, accent), LinearLayout.LayoutParams(dp(26), dp(26)))
        if (end != null) addView(end)
        if (click != null) { ripple(this); setOnClickListener { click() } }
        if (selected != null) {
            isSelected = selected
            ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.RadioButton::class.java.name; info.isCheckable = true; info.isChecked = selected
                }
            })
        }
    }

    /** A word with its icon that does something ("Create…"). */
    fun action(icon: Int, text: Int, click: () -> Unit) = TextView(ctx).apply {
        setText(text); textSize = 16f; setTextColor(accent); typeface = semibold
        gravity = Gravity.CENTER_VERTICAL; minHeight = dp(52); setPadding(dp(14), dp(6), dp(14), dp(6))
        val d = ctx.getDrawable(icon)?.mutate()?.apply { setTint(accent); setBounds(0, 0, dp(22), dp(22)) }
        setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(10)
        ripple(this); setOnClickListener { click() }
    }

    /** The options of a value, one of them on: a strip with the chosen one lifted. */
    fun segments(into: LinearLayout, options: List<Pair<CharSequence, Boolean>>, pick: (Int) -> Unit) {
        into.removeAllViews()
        into.background = rounded(surface, 10); into.setPadding(dp(2), dp(2), dp(2), dp(2))
        options.forEachIndexed { i, (text, on) ->
            into.addView(words(text, 14f, primary, on).apply {
                gravity = Gravity.CENTER; minHeight = dp(40); maxLines = 2; setPadding(dp(4), dp(4), dp(4), dp(4))
                if (on) background = rounded(ColorUtils.blendARGB(surface, 0xFFFFFFFF.toInt(), 0.28f), 8)
                isSelected = on
                setOnClickListener { pick(i) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
    }

    /** Name on the left, value on the right, and the bar under them. [stop] when the finger leaves it. */
    fun slider(title: CharSequence, max: Int, at: Int, value: (Int) -> CharSequence, stop: () -> Unit = {}, move: (Int) -> Unit): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(8))
        val now = words(value(at), 16f, accent, true)
        addView(LinearLayout(ctx).apply { addView(words(title, 15f, primary, false), LinearLayout.LayoutParams(0, -2, 1f)); addView(now) })
        addView(SeekBar(ctx).apply {
            this.max = max; progress = at; contentDescription = title.ifEmpty { value(at) }; setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) { now.text = value(p); move(p) } }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) { stop() }
            })
        }, LinearLayout.LayoutParams(-1, -2))
    }

    fun ripple(v: View) {
        val t = TypedValue()
        if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, t, true)) v.foreground = ctx.getDrawable(t.resourceId)
        v.isClickable = true; v.isFocusable = true
    }
}
