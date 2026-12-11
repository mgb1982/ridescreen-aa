// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * "App colours": the picker. It is painted with the draft, not with the theme in use, so the rider sees the result
 * before applying it. Nothing is kept until "Apply"; closing the screen leaves the colours as they were.
 */
class ThemeActivity : AppCompatActivity() {
    private var draft = RideThemeStore.current
    private lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        draft = RideThemeStore.read(savedInstanceState?.getString(KEY_BODY) ?: draft.body.id, savedInstanceState?.getString(KEY_ACCENT) ?: draft.accent.id)
        root = FrameLayout(this)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_BODY, draft.body.id)
        outState.putString(KEY_ACCENT, draft.accent.id)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rgb(v: Int) = v or 0xFF000000.toInt()
    private fun font(res: Int): Typeface? = runCatching { ResourcesCompat.getFont(this, res) }.getOrNull()
    private fun box(color: Int, radius: Int, stroke: Int? = null, strokeDp: Int = 1) = GradientDrawable().apply {
        setColor(rgb(color)); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(strokeDp), rgb(stroke))
    }
    private fun label(text: CharSequence, sp: Float, color: Int, fontRes: Int = R.font.archivo) = TextView(this).apply {
        this.text = text; textSize = sp; setTextColor(rgb(color)); typeface = font(fontRes)
    }
    private fun pairName(t: RideTheme) = "${getString(t.body.nameRes)} · ${getString(t.accent.nameRes)}"

    private fun render() {
        val b = draft.body
        val a = draft.accent
        window.statusBarColor = rgb(b.ground)
        window.navigationBarColor = rgb(b.ground)
        root.setBackgroundColor(rgb(b.ground))
        root.removeAllViews()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(18), dp(16), dp(96)) }

        column.addView(label(getString(R.string.theme_title), 30f, RideTheme.TEXT, R.font.archivo_black))

        // Preview: a small home header in the draft's colours.
        val preview = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(b.surface, 20, b.outline); clipToOutline = true }
        val band = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { setColor(rgb(a.color)); cornerRadii = floatArrayOf(dp(20f), dp(20f), dp(20f), dp(20f), 0f, 0f, 0f, 0f) }
        }
        band.addView(label(getString(R.string.theme_preview), 12f, a.on, R.font.archivo_semibold))
        band.addView(label(getString(R.string.app_name), 26f, a.on, R.font.archivo_black))
        preview.addView(band)
        val below = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }
        below.addView(label(pairName(draft), 16f, RideTheme.TEXT, R.font.archivo_semibold))
        below.addView(label(getString(R.string.theme_preview_ready), 13f, RideTheme.SECONDARY))
        below.addView(
            label(getString(R.string.theme_preview_connect), 15f, a.on, R.font.archivo_semibold).apply {
                gravity = Gravity.CENTER; background = box(a.color, 12); minHeight = dp(40)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)).apply { topMargin = dp(10) }.also { },
        )
        (below.getChildAt(2) as TextView).setPadding(dp(18), 0, dp(18), 0)
        preview.addView(below)
        column.addView(preview, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // The six ready-made pairs.
        column.addView(label(getString(R.string.theme_presets), 13f, RideTheme.SECONDARY, R.font.archivo_semibold), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18); bottomMargin = dp(8) })
        for (rowOf in RideTheme.presets.chunked(3)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowOf.forEachIndexed { i, t ->
                val chosen = t == draft
                val pill = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(6), dp(10), dp(6), dp(10)); minimumHeight = dp(88)
                    background = box(b.surface, 16, if (chosen) a.color else b.outline, if (chosen) 2 else 1)
                    isClickable = true; contentDescription = pairName(t); isSelected = chosen
                    setOnClickListener { draft = t; render() }
                }
                pill.addView(PairDot(this, rgb(t.body.swatch), rgb(t.accent.color)), LinearLayout.LayoutParams(dp(34), dp(34)))
                pill.addView(label("${getString(t.body.nameRes)}\n${getString(t.accent.nameRes)}", 12f, RideTheme.TEXT, R.font.archivo_semibold).apply { gravity = Gravity.CENTER; maxLines = 2 },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                row.addView(pill, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(10) })
            }
            column.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }

        // Free mix: one of five paints and one of five detail colours.
        column.addView(label(getString(R.string.theme_custom), 13f, RideTheme.SECONDARY, R.font.archivo_semibold), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(8) })
        val mix = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(b.surface, 20, b.outline) }
        mix.addView(swatchRow(getString(R.string.theme_body), RideBody.entries.map { Triple(it.swatch, getString(it.nameRes), it == b) }) { i -> draft = draft.copy(body = RideBody.entries[i]); render() })
        mix.addView(View(this).apply { setBackgroundColor(rgb(b.outline)) }, LinearLayout.LayoutParams(-1, dp(1)))
        mix.addView(swatchRow(getString(R.string.theme_accent), RideAccent.entries.map { Triple(it.color, getString(it.nameRes), it == a) }) { i -> draft = draft.copy(accent = RideAccent.entries[i]); render() })
        column.addView(mix)

        root.addView(ScrollView(this).apply { addView(column) }, FrameLayout.LayoutParams(-1, -1))

        // Fixed at the bottom, painted with the draft.
        val apply = label(getString(R.string.theme_apply), 17f, a.on, R.font.archivo_black).apply {
            gravity = Gravity.CENTER; background = box(a.color, 16); isClickable = true
            setOnClickListener {
                RideThemeStore.apply(this@ThemeActivity, draft)
                LogBus.log("[THEME] ${draft.body.id} + ${draft.accent.id}")
                finish()   // the screens behind are created again with the new colours when they come back
            }
        }
        val bar = FrameLayout(this).apply { setBackgroundColor(rgb(b.ground)); setPadding(dp(16), dp(8), dp(16), dp(12)) }
        bar.addView(apply, FrameLayout.LayoutParams(-1, dp(54)))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun swatchRow(title: String, items: List<Triple<Int, String, Boolean>>, pick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(8), dp(10), dp(8)) }
        row.addView(label(title, 14f, RideTheme.TEXT, R.font.archivo_semibold).apply { maxLines = 1 }, LinearLayout.LayoutParams(dp(92), -2))
        items.forEachIndexed { i, (color, name, chosen) ->
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(rgb(color))
                    setStroke(dp(2), if (chosen) rgb(RideTheme.TEXT) else 0x40FFFFFF)
                }
            }
            val cell = FrameLayout(this).apply {
                minimumHeight = dp(44); isClickable = true; contentDescription = name; isSelected = chosen
                setOnClickListener { pick(i) }
                addView(dot, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
            }
            row.addView(cell, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        return row
    }

    /** A circle of the body paint with a half moon of the detail colour. */
    private class PairDot(ctx: Context, private val body: Int, private val accent: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            r.set(1f, 1f, width - 1f, height - 1f)
            p.style = Paint.Style.FILL; p.color = body; c.drawOval(r, p)
            p.color = accent; c.drawArc(r, -45f, 180f, true, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = Color.argb(64, 255, 255, 255); c.drawOval(r, p)
        }
    }

    companion object {
        private const val KEY_BODY = "draft.body"
        private const val KEY_ACCENT = "draft.accent"
        fun start(ctx: Context) = ctx.startActivity(Intent(ctx, ThemeActivity::class.java))

        /** The row that opens the picker, for the settings card of the display. */
        fun entry(ctx: Context): View = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val d = ctx.resources.displayMetrics.density
            setPadding(0, (4 * d).toInt(), 0, (10 * d).toInt())
            isClickable = true
            setOnClickListener { start(ctx) }
            addView(TextView(ctx).apply { setText(R.string.theme_entry); textSize = 16f; setTextColor(ctx.getColor(R.color.text_primary)); setTypeface(typeface, Typeface.BOLD) })
            val t = RideThemeStore.current
            addView(TextView(ctx).apply {
                text = "${ctx.getString(t.body.nameRes)} · ${ctx.getString(t.accent.nameRes)}  ›"
                textSize = 13f; setTextColor(RideColors.of(ctx, R.color.brand_gold))
            })
        }
    }
}
