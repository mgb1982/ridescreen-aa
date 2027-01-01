// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat

/**
 * "Where to?" on Home, with or without the bike: it opens the search of the Routes tab, with "Home" in it once it is saved.
 * With a destination set, its name and how long it takes, and the cross that drops it.
 */
internal class HomeDestination(private val activity: AppCompatActivity, private val box: LinearLayout) {
    private val ink = RideColors.of(activity, R.color.bg)
    private var shown = ""

    init {
        box.background = GradientDrawable().apply { setColor(RideColors.of(activity, R.color.text_primary)); cornerRadius = dp(16).toFloat() }
        box.clipToOutline = true
        box.elevation = dp(4).toFloat()
    }

    fun refresh() {
        val dest = if (GpxSession.active && GpxSession.mode == GpxSession.Mode.NAV_TO) GpxSession.destination else null
        val route = ActiveRoute.current?.takeIf { dest != null && it.name == dest.name }
        val home = dest == null && SavedPlaces.isSet(activity, QuickDestinations.SLOT_HOME)
        val key = "${dest?.name}|${route?.revision}|$home|${MapPrefs.units(activity)}"
        if (key == shown) return
        shown = key
        box.removeAllViews()
        if (dest == null) ask(home) else chosen(dest.name, route?.let { ActiveRoute.summaryText(it.distanceM, it.durationSec, MapPrefs.units(activity) == MapUnits.IMPERIAL) })
    }

    private fun ask(home: Boolean) {
        box.addView(part(R.drawable.ic_search, activity.getString(R.string.menus_where)) { open(search = true) }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        if (!home) return
        box.addView(View(activity).apply { setBackgroundColor(ink); alpha = 0.2f }, LinearLayout.LayoutParams(dp(1), MATCH_PARENT).apply { topMargin = dp(10); bottomMargin = dp(10) })
        box.addView(part(R.drawable.ic_line_home, activity.getString(R.string.dest_home)) {
            ArrivalNotice.onDepart(activity, QuickDestinations.SLOT_HOME)
            DestinationFlow.go(activity, SavedPlaces.query(activity, QuickDestinations.SLOT_HOME))
        }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
    }

    private fun chosen(name: String, summary: String?) {
        box.addView(part(R.drawable.ic_line_nav, name, summary) { open(search = false) }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        box.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_line_close)
            setColorFilter(ink)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = activity.getString(R.string.rt_clear_dest)
            isClickable = true
            isFocusable = true
            setOnClickListener { DestinationFlow.clear(); refresh() }
        }, LinearLayout.LayoutParams(dp(52), MATCH_PARENT))
    }

    private fun open(search: Boolean) = BottomNav.open(activity, NavTab.HOME, NavTab.ROUTES) { if (search) putExtra(RoutesHubActivity.EXTRA_FOCUS_SEARCH, true) }

    private fun part(icon: Int, text: String, sub: String? = null, click: () -> Unit) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        isClickable = true
        isFocusable = true
        setOnClickListener { click() }
        addView(ImageView(activity).apply { setImageResource(icon); setColorFilter(ink) }, LinearLayout.LayoutParams(dp(20), dp(20)))
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(line(text, 16f, R.font.archivo_semibold))
            if (sub != null) addView(line(sub, 12f, R.font.archivo_regular))
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
    }

    private fun line(t: String, size: Float, font: Int) = TextView(activity).apply {
        text = t; textSize = size; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        setTextColor(ink)
        typeface = ResourcesCompat.getFont(activity, font)
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}
