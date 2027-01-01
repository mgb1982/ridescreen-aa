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
        SettingsSection.ADVANCED -> R.string.settings_sec_advanced_sub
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
        SettingsSection.ADVANCED -> "🛠️"
    }

/** Settings hub: one big card per section; each opens Setup or Controls showing only that section. */
class SettingsHubActivity : AppCompatActivity() {
    private var bgLocation: android.view.View? = null

    override fun onResume() {
        super.onResume()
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
        val list = findViewById<LinearLayout>(R.id.hub_list)
        findViewById<TextView>(R.id.settings_search).setOnClickListener { FeatureSearchActivity.start(this) }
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
        for (section in SettingsSection.entries) {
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
