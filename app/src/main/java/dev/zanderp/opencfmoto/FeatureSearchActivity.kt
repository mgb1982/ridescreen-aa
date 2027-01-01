// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Where is…? One place to find anything the app does, whatever menu it is in, by its name or by what people call it: what it
 * is, the way to it, and a tap takes the rider there. Nothing typed leaves the phone or is written in the log.
 */
class FeatureSearchActivity : AppCompatActivity() {
    private class Row(val f: F, val title: String, val sub: String, val path: String, val entry: FeatureMatch.Entry)

    private lateinit var list: LinearLayout
    private lateinit var box: EditText
    private val rows: List<Row> by lazy { build() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or if (savedInstanceState == null) WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE else 0)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(RideColors.of(this@FeatureSearchActivity, R.color.bg))
        }
        root.addView(TextView(this).apply {
            setText(R.string.fs_title)
            textSize = 28f
            setTextColor(color(R.color.text_primary))
            typeface = ResourcesCompat.getFont(this@FeatureSearchActivity, R.font.archivo_black)
            setPadding(dp(20), dp(16), dp(20), dp(12))
        })
        box = EditText(this).apply {
            setHint(R.string.fs_hint)
            textSize = 17f
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setTextColor(color(R.color.text_primary))
            setHintTextColor(color(R.color.text_secondary))
            setBackgroundResource(R.drawable.bg_stat_tile)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setCompoundDrawablesRelativeWithIntrinsicBounds(ContextCompat.getDrawable(context, R.drawable.ic_search)?.mutate()?.apply { setTint(color(R.color.text_secondary)) }, null, null, null)
            compoundDrawablePadding = dp(12)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = render()
            })
        }
        root.addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(20), 0, dp(20), dp(10)) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), dp(24)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        box.requestFocus()
    }

    override fun onResume() { super.onResume(); render() }

    private fun build(): List<Row> {
        val words = try { org.json.JSONObject(assets.open("feature_words.json").bufferedReader().use { it.readText() }) } catch (_: Exception) { org.json.JSONObject() }
        return FeatureWays.all(MenuLayout.classic(this)).filter(::here).map { f ->
            fun say(r: Int) = HubEntries.cleanTitle(FeatureMatch.plain(getString(r)))
            val title = say(f.title)
            val sub = if (f.sub == 0) "" else getString(f.sub).let { if ('%' in it) "" else it.lineSequence().first().trim() }
            val path = f.path.joinToString(" › ", transform = ::say)
            val w = words.optJSONArray(f.id)
            Row(f, title, sub, path, FeatureMatch.Entry(title, if (w == null) emptyList() else List(w.length()) { w.getString(it) }, "$sub $path"))
        }
    }

    /** Not what this phone or this edition does not have. */
    private fun here(f: F): Boolean = when (f.id) {
        "donate", "support_project" -> Support.available
        "check_update", "update_watch_app" -> BuildConfig.SELF_UPDATE
        "group_ride", "group_create", "group_join", "group_scan_qr", "group_voice", "group_share_code", "group_share_route", "group_profile", "group_leave" -> GroupRide.available
        "live_share" -> LiveShare.available
        "road_notices" -> RoadNotices.available
        "crash_test_sms" -> CrashDetector.smsSupported
        "background_location" -> BackgroundLocationAsk.missing(this)
        "move_from_other_app" -> MoveInActivity.possible(this)
        "install_android_auto", "head_unit_mode" -> !SetupHelper.onlyTheMap(this)
        else -> true
    }

    private fun render() {
        val q = box.text?.toString().orEmpty()
        list.removeAllViews()
        if (FeatureMatch.tokens(q).isEmpty()) {
            val seen = recent()
            val before = seen.mapNotNull { id -> rows.firstOrNull { it.f.id == id } }
            if (before.isNotEmpty()) { heading(R.string.fs_recent); before.forEach { list.addView(card(it)) } }
            heading(R.string.fs_asked)
            Features.asked.filter { it !in seen }.mapNotNull { id -> rows.firstOrNull { it.f.id == id } }.forEach { list.addView(card(it)) }
            return
        }
        val found = FeatureMatch.find(q, rows) { it.entry }.take(MOST)
        // Never a page with no way out: Help, and telling us what is missing.
        if (found.isEmpty()) { heading(R.string.fs_none); OUT.mapNotNull { id -> rows.firstOrNull { it.f.id == id } }.forEach { list.addView(card(it)) }; return }
        found.forEach { list.addView(card(it)) }
    }

    private fun heading(text: Int) {
        list.addView(TextView(this).apply {
            setText(text)
            textSize = 14f
            setTextColor(color(R.color.text_secondary))
            setPadding(dp(4), dp(8), 0, dp(8))
        })
    }

    private fun card(r: Row): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(16), dp(12), dp(12), dp(12))
        setBackgroundResource(R.drawable.bg_stat_tile)
        val tv = TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) foreground = ContextCompat.getDrawable(context, tv.resourceId)
        isClickable = true
        isFocusable = true
        setOnClickListener { remember(r.f.id); FeatureSpot.go(this@FeatureSearchActivity, r.f) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(line(r.title, 16f, R.color.text_primary, 2).apply { typeface = ResourcesCompat.getFont(context, R.font.archivo_medium) })
            addView(line(r.path, 12f, R.color.brand_gold, 2))
            if (r.sub.isNotBlank()) addView(line(r.sub, 12f, R.color.text_secondary, 2))
            r.f.need?.let { addView(line(getString(it.text), 12f, R.color.text_secondary, 2)) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_line_chevron)
            setColorFilter(color(R.color.text_secondary))
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(8) })
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
    }

    private fun line(s: String, size: Float, c: Int, most: Int) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color(c))
        maxLines = most
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun recent(): List<String> = getSharedPreferences(PREFS, MODE_PRIVATE).getString("recent", "").orEmpty().split(',').filter { it.isNotEmpty() }
    private fun remember(id: String) = getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("recent", (listOf(id) + recent().filter { it != id }).take(4).joinToString(",")).apply()

    private fun color(id: Int) = RideColors.of(this, id)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFS = "feature_search"
        private const val MOST = 30
        private val OUT = listOf("guide", "report_problem")
        fun start(ctx: Context) = ctx.startActivity(Intent(ctx, FeatureSearchActivity::class.java))
    }
}
