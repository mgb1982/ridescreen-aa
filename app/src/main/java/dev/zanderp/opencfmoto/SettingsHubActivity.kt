// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat

val SettingsSection.titleRes: Int
    get() = when (this) {
        SettingsSection.CONNECTION -> R.string.settings_sec_connection
        SettingsSection.DISPLAY -> R.string.settings_sec_display
        SettingsSection.DASHBOARD -> R.string.settings_sec_dashboard
        SettingsSection.HANDLEBAR -> R.string.settings_sec_handlebar
        SettingsSection.ROUTE -> R.string.settings_sec_route
        SettingsSection.WATCH -> R.string.settings_sec_watch
        SettingsSection.PRIVACY -> R.string.settings_sec_privacy
        SettingsSection.ADVANCED -> R.string.settings_sec_advanced
        SettingsSection.FIT -> R.string.setup_screen_fit
        SettingsSection.ON_CONNECT -> R.string.menus_connection
        SettingsSection.TROUBLE -> R.string.menus_trouble
        SettingsSection.RAIN -> R.string.extras_rain
        SettingsSection.POWER -> R.string.setup_battery_power
        SettingsSection.WRIST -> R.string.settings_sec_watch
        SettingsSection.BIKES -> R.string.setup_supported_bikes
        SettingsSection.LABS -> R.string.menus_labs
    }

val SettingsSection.subtitleRes: Int
    get() = when (this) {
        SettingsSection.CONNECTION -> R.string.settings_sec_connection_sub
        SettingsSection.DISPLAY -> R.string.settings_sec_display_sub
        SettingsSection.DASHBOARD -> R.string.settings_sec_dashboard_sub
        SettingsSection.HANDLEBAR -> R.string.settings_sec_handlebar_sub
        SettingsSection.ROUTE -> R.string.settings_sec_route_sub
        SettingsSection.WATCH -> R.string.settings_sec_watch_sub
        SettingsSection.PRIVACY -> R.string.settings_sec_privacy_sub
        else -> R.string.settings_sec_advanced_sub
    }

/** Emoji used as the section icon (the app already uses emoji instead of icon drawables). */
val SettingsSection.icon: String
    get() = when (this) {
        SettingsSection.CONNECTION -> "🔗"
        SettingsSection.DISPLAY -> "🎯"
        SettingsSection.DASHBOARD -> "📊"
        SettingsSection.HANDLEBAR -> "🎮"
        SettingsSection.ROUTE -> "🛣️"
        SettingsSection.WATCH -> "⌚"
        SettingsSection.PRIVACY -> "🔒"
        else -> "🛠️"
    }

/**
 * The gear. In the menus of 3.2, what is of the app and the phone, in groups ([HubEntries.gear]). In the classic ones, one
 * big card per section of the settings; each opens Setup or Controls showing only that section.
 */
class SettingsHubActivity : AppCompatActivity() {
    private var bgLocation: android.view.View? = null
    private lateinit var list: LinearLayout

    override fun onResume() {
        super.onResume()
        render()
        // Only while it is missing: the rider may come back from the system screen having allowed it.
        bgLocation?.visibility = if (BackgroundLocationAsk.missing(this)) android.view.View.VISIBLE else android.view.View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings_hub)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.hub_root)) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(v.paddingLeft, b.top, v.paddingRight, b.bottom)
            insets
        }
        list = findViewById(R.id.hub_list)
        findViewById<TextView>(R.id.settings_search).setOnClickListener { FeatureSearchActivity.start(this) }
    }

    private fun render() {
        // All but the title and the search, which are of the layout.
        val fixed = list.indexOfChild(findViewById(R.id.settings_search)) + 1
        list.removeViews(fixed, list.childCount - fixed)
        bgLocation = null
        if (!MenuLayout.classic(this)) {
            for (g in HubEntries.gear(BackgroundLocationAsk.missing(this), Support.available)) {
                if (g.title != 0) list.addView(HubViews.title(this, g.title))
                list.addView(HubViews.group(this, g.slots) { render() })
            }
            return
        }
        // The way back to the new menus: first, as whoever looks for it has just seen everything move.
        list.addView(HubViews.card(this, HubSlot(HubItem.CLASSIC_MENUS)) { render() })
        // First row: Help (it used to be the "?" icon on Home). Home owns the callbacks, so it shows the menu.
        val help = LayoutInflater.from(this).inflate(R.layout.row_settings_section, list, false)
        help.findViewById<TextView>(R.id.row_icon).text = "❓"
        help.findViewById<TextView>(R.id.row_title).setText(R.string.settings_help)
        help.findViewById<TextView>(R.id.row_sub).setText(R.string.settings_help_sub)
        help.setOnClickListener {
            HubHooks.helpPending = true
            HubHooks.openHome(this)
        }
        list.addView(help)
        for (section in SettingsSection.entries.filter { it.classic }) {
            val row = LayoutInflater.from(this).inflate(R.layout.row_settings_section, list, false)
            row.findViewById<TextView>(R.id.row_icon).text = section.icon
            row.findViewById<TextView>(R.id.row_title).setText(section.titleRes)
            row.findViewById<TextView>(R.id.row_sub).setText(section.subtitleRes)
            row.setOnClickListener {
                val target = when (section.host) {
                    SettingsHost.SETUP -> SetupActivity::class.java
                    SettingsHost.CONTROLS -> ControlsActivity::class.java
                }
                startActivity(Intent(this, target).putExtra(SettingsSection.EXTRA, section.key))
            }
            list.addView(row)
        }
        val loc = LayoutInflater.from(this).inflate(R.layout.row_settings_section, list, false)
        loc.findViewById<TextView>(R.id.row_icon).text = "📍"
        loc.findViewById<TextView>(R.id.row_title).setText(R.string.bgloc_title)
        loc.findViewById<TextView>(R.id.row_sub).setText(R.string.bgloc_row_sub)
        loc.setOnClickListener { BackgroundLocationAsk.showFromSettings(this) }
        list.addView(loc)
        bgLocation = loc
        loc.visibility = if (BackgroundLocationAsk.missing(this)) android.view.View.VISIBLE else android.view.View.GONE
        // v2.5: last row, quiet — Ko-fi (not in the Play build, see [Support]).
        if (!Support.available) return
        val support = LayoutInflater.from(this).inflate(R.layout.row_settings_section, list, false)
        support.findViewById<TextView>(R.id.row_icon).text = "☕"
        support.findViewById<TextView>(R.id.row_title).setText(R.string.settings_support)
        support.findViewById<TextView>(R.id.row_sub).setText(R.string.settings_support_sub)
        support.setOnClickListener { Support.open(this) }
        list.addView(support)
    }
}
