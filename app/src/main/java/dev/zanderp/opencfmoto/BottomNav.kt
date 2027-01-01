// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Intent
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * Wires the `include_bottom_nav` bar that the activity already contains: highlights [NavTab] `current`
 * and switches tabs without stacking activities (REORDER_TO_FRONT, no animation). A hub closes itself
 * when you leave it, so Back from any tab lands on Home.
 */
object BottomNav {
    private const val SETTINGS_HUB = "dev.zanderp.opencfmoto.SettingsHubActivity"

    fun bind(activity: Activity, current: NavTab) {
        val ids = mapOf(
            NavTab.HOME to Triple(R.id.nav_home, R.id.nav_home_icon, R.id.nav_home_label),
            NavTab.DASH to Triple(R.id.nav_dash, R.id.nav_dash_icon, R.id.nav_dash_label),
            NavTab.TRIPS to Triple(R.id.nav_trips, R.id.nav_trips_icon, R.id.nav_trips_label),
            NavTab.ROUTES to Triple(R.id.nav_routes, R.id.nav_routes_icon, R.id.nav_routes_label),
            NavTab.BIKE to Triple(R.id.nav_bike, R.id.nav_bike_icon, R.id.nav_bike_label),
        )
        val on = RideColors.of(activity, R.color.brand_gold)
        val off = ContextCompat.getColor(activity, R.color.text_secondary)
        // The tabs there are, and their order, depend on the menus in use ([MenuLayout]).
        val tabs = if (MenuLayout.classic(activity)) NavTab.classic else NavTab.entries
        for ((tab, v) in ids) {
            val box = activity.findViewById<android.view.View?>(v.first) ?: continue
            val place = tabs.indexOf(tab)
            box.visibility = if (place < 0) android.view.View.GONE else android.view.View.VISIBLE
            val color = if (tab == current) on else off
            activity.findViewById<ImageView?>(v.second)?.setColorFilter(color)
            activity.findViewById<TextView?>(v.third)?.setTextColor(color)
            box.isSelected = tab == current
            box.setOnClickListener { if (tab != current) open(activity, current, tab) }
        }
        val bar = activity.findViewById<android.view.ViewGroup?>(R.id.bottom_nav) ?: return
        tabs.forEachIndexed { i, tab ->
            val box = activity.findViewById<android.view.View?>(ids.getValue(tab).first) ?: return@forEachIndexed
            if (bar.indexOfChild(box) != i) { bar.removeView(box); bar.addView(box, i) }
        }
    }

    /** Settings hub (SetupActivity until the hub exists in this build). Also used by the home gear icon. */
    fun settingsIntent(activity: Activity): Intent =
        Intent().setClassName(activity.packageName, SETTINGS_HUB).let { i ->
            if (i.resolveActivity(activity.packageManager) != null) i else Intent(activity, SetupActivity::class.java)
        }

    @Suppress("DEPRECATION")
    fun open(activity: Activity, current: NavTab, target: NavTab, more: Intent.() -> Unit = {}) {
        val intent = when (target) {
            NavTab.HOME -> Intent(activity, MainActivity::class.java)
            NavTab.DASH -> Intent(activity, DashHubActivity::class.java)
            NavTab.TRIPS -> Intent(activity, TripsHubActivity::class.java)
            NavTab.ROUTES -> Intent(activity, RoutesHubActivity::class.java)
            NavTab.BIKE -> Intent(activity, BikeHubActivity::class.java)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        intent.more()
        activity.startActivity(intent)
        if (HubEntries.finishCurrentOnSwitch(current, target)) activity.finish()
        activity.overridePendingTransition(0, 0)
    }
}
