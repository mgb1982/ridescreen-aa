// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat

/**
 * The places of a route in order: to look over the ones of a shared link before setting off, or to add, move and take out
 * stops with a destination already set. Nothing changes until the button at the bottom.
 */
class RouteStopsActivity : AppCompatActivity() {
    private lateinit var list: LinearLayout
    private lateinit var addBox: LinearLayout
    private lateinit var results: LinearLayout
    private lateinit var field: EditText
    private lateinit var full: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var liveSearch = Runnable {}
    private var searchSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (places.isEmpty()) { finish(); return }   // the phone closed the app meanwhile: the draft went with it
        enableEdgeToEdge()
        val scroll = ScrollView(this).apply { setBackgroundColor(color(R.color.bg)); isFillViewport = true; clipToPadding = false }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(28)) }
        scroll.addView(content)
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS or androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        content.addView(label(getString(R.string.stops_title), 30f, R.font.archivo_black, R.color.text_primary), matchWrap(bottom = 12))
        if (missing.isNotEmpty()) {
            content.addView(label(getString(R.string.stops_missing, missing.joinToString(", ")), 13f, R.font.archivo_regular, R.color.brand_gold), matchWrap(bottom = 10))
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)
        addBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        field = EditText(this).apply {
            hint = getString(R.string.stops_add)
            setHintTextColor(color(R.color.text_secondary))
            setTextColor(color(R.color.text_primary))
            textSize = 14f
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
            background = round(R.color.surface, 12)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setOnEditorActionListener { _, _, _ -> search(typing = false); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    ui.removeCallbacks(liveSearch)
                    if (s.isNullOrBlank()) { searchSeq++; results.removeAllViews() } else ui.postDelayed(liveSearch, 350)
                }
            })
        }
        liveSearch = Runnable { search(typing = true) }
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addBox.addView(field, matchWrap(top = 8))
        addBox.addView(results)
        content.addView(addBox)
        full = label(getString(R.string.stops_full, RouteStopRules.MAX_STOPS), 12f, R.font.archivo_regular, R.color.text_secondary)
        content.addView(full, matchWrap(top = 8))
        content.addView(label(getString(R.string.main_go), 16f, R.font.archivo_semibold, 0).apply {
            gravity = Gravity.CENTER
            setTextColor(0xFF000000.toInt())
            background = round(R.color.brand_gold, 14)
            minHeight = dp(50)
            isClickable = true
            setOnClickListener { setResult(Activity.RESULT_OK); finish() }
        }, matchWrap(top = 16))
        render()
    }

    override fun onDestroy() {
        ui.removeCallbacks(liveSearch)
        searchSeq++
        super.onDestroy()
    }

    private fun render() {
        list.removeAllViews()
        var number = 1
        places.forEachIndexed { i, p ->
            list.addView(row(i, p, number), matchWrap(bottom = 8))
            if (!p.pass) number++
        }
        val isFull = places.size > RouteStopRules.MAX_STOPS
        addBox.visibility = if (isFull) View.GONE else View.VISIBLE
        full.visibility = if (isFull) View.VISIBLE else View.GONE
    }

    private fun row(i: Int, p: RouteStop, number: Int): View {
        val last = i == places.lastIndex
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = round(R.color.surface, 14)
            setPadding(dp(14), dp(8), dp(4), dp(8))
            minimumHeight = dp(56)
        }
        row.addView(label(if (last) "🏁" else if (p.pass) "↝" else "$number", 16f, R.font.archivo_extrabold, R.color.brand_gold).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(dp(28), LinearLayout.LayoutParams.WRAP_CONTENT))
        val name = p.name.ifBlank { getString(R.string.stop_generic, number) }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        fun line(t: String, size: Float, font: Int, c: Int) = texts.addView(label(t, size, font, c).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        line(name, 15f, R.font.archivo_semibold, R.color.text_primary)
        val under = if (p.pass && !last) getString(R.string.stops_pass_note) else p.subtitle
        if (under.isNotBlank()) line(under, 12f, R.font.archivo_regular, R.color.text_secondary)
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label("⋮", 22f, R.font.archivo_semibold, R.color.text_secondary).apply {
            gravity = Gravity.CENTER
            contentDescription = getString(R.string.stops_change)
            isClickable = true
            setOnClickListener { menu(it, i, last) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        return row
    }

    private fun menu(anchor: View, i: Int, last: Boolean) {
        val m = PopupMenu(this, anchor)
        fun item(textId: Int, act: () -> Unit) = m.menu.add(textId).also { it.setOnMenuItemClickListener { act(); render(); true } }
        fun swap(a: Int, b: Int) { places = places.toMutableList().also { val t = it[a]; it[a] = it[b]; it[b] = t } }
        if (i > 0) item(R.string.stops_up) { swap(i, i - 1) }
        if (!last) {
            item(R.string.stops_down) { swap(i, i + 1) }
            item(R.string.stops_pass) { places = places.mapIndexed { k, s -> if (k == i) s.copy(pass = !s.pass) else s } }
                .apply { isCheckable = true; isChecked = places[i].pass }
        }
        if (places.size > 1) item(R.string.stops_remove) { places = places.filterIndexed { k, _ -> k != i } }
        m.show()
    }

    /** While typing only the server that allows it is asked, and near somewhere; the key of the keyboard asks everything. */
    private fun search(typing: Boolean) {
        val q = field.text?.toString()?.trim().orEmpty()
        val near = DestinationFlow.lastKnownLatLon(this) ?: places.lastOrNull()?.let { it.lat to it.lon }
        if (q.length < (if (typing) 3 else 1) || (typing && near == null)) { searchSeq++; results.removeAllViews(); return }
        ui.removeCallbacks(liveSearch)
        val seq = ++searchSeq
        fun show(found: List<MapPlace>?) = runOnUiThread {
            if (seq != searchSeq || isFinishing || isDestroyed) return@runOnUiThread
            results.removeAllViews()
            if (found.isNullOrEmpty()) {
                if (found != null || !typing) results.addView(label(getString(if (found == null) R.string.link_search_failed else R.string.gpx_no_results), 12f, R.font.archivo_regular, R.color.text_secondary), matchWrap(top = 8))
                return@runOnUiThread
            }
            for (p in found.take(6)) results.addView(label(if (p.subtitle.isBlank()) p.name else p.name + "\n" + p.subtitle, 14f, R.font.archivo_regular, R.color.text_primary).apply {
                background = round(R.color.surface, 12)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                isClickable = true
                setOnClickListener { add(p) }
            }, matchWrap(top = 6))
        }
        NominatimSearch.searchAsync(q, near?.first, near?.second, liveOnly = typing, source = "stops", onResult = { show(it) }, onError = { show(null) })
    }

    private fun add(p: MapPlace) {
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(field.windowToken, 0)
        // Before the destination: it is a stop on the way there.
        places = places.toMutableList().also { it.add(it.size - 1, RouteStop.of(p)) }
        field.setText("")
        render()
    }

    private fun label(t: String, size: Float, font: Int, colorRes: Int) = TextView(this).apply {
        text = t
        textSize = size
        if (colorRes != 0) setTextColor(color(colorRes))
        typeface = ResourcesCompat.getFont(this@RouteStopsActivity, font)
    }
    private fun round(fill: Int, radiusDp: Int) = GradientDrawable().apply { setColor(color(fill)); cornerRadius = dp(radiusDp).toFloat() }
    private fun matchWrap(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top); bottomMargin = dp(bottom) }
    private fun color(id: Int) = RideColors.of(this, id)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** What is being looked over, the destination last. Only in memory: these are places of the rider. */
        private var places: List<RouteStop> = emptyList()
        private var missing: List<String> = emptyList()

        fun intent(ctx: Context, draft: List<RouteStop>, notFound: List<String> = emptyList()): Intent {
            places = draft
            missing = notFound
            return Intent(ctx, RouteStopsActivity::class.java)
        }

        /** The rider said "Go": takes the draft. Returns the destination to start, or null when only the stops of the one in use changed. */
        fun take(): MapPlace? {
            val all = places
            places = emptyList()
            missing = emptyList()
            val dest = all.lastOrNull()?.place() ?: return null
            val before = all.dropLast(1)
            if (GpxSession.active && GpxSession.mode == GpxSession.Mode.NAV_TO && RoutePlan.same(GpxSession.destination, dest)) {
                if (before.map { it.id to it.pass } != RoutePlan.stops.map { it.id to it.pass }) RoutePlan.change(before)
                return null
            }
            RoutePlan.arm(dest, before)
            return dest
        }
    }
}
