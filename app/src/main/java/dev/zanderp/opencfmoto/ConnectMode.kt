// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * What Connect puts on the dash: Android Auto (as always) or the app's own map ("free ride": the map
 * follows the rider, a destination can be searched once projected). Chosen on the main screen and kept.
 * The map path is the one the Map hub's "free ride" already uses; this only makes it reachable from
 * Connect, the widget, the Bluetooth trigger and auto-connect.
 */
enum class ConnectMode(val stored: String) {
    ANDROID_AUTO("aa"),
    MAP("map");

    companion object {
        private const val PREFS = "connect_mode"
        private const val KEY = "mode"

        /** Anything unknown (or never chosen) is Android Auto: an update must not change what Connect does. */
        fun fromStored(value: String?): ConnectMode = entries.firstOrNull { it.stored == value } ?: ANDROID_AUTO

        /** Never chosen on a phone that cannot have Android Auto: the map, or its first Connect would ask for what it can't install. */
        fun load(context: Context): ConnectMode {
            if (Edition.noGoogle) return MAP   // whatever the normal app had stored before this edition went over it
            val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return if (stored == null && SetupHelper.onlyTheMap(context)) MAP else fromStored(stored)
        }

        fun save(context: Context, mode: ConnectMode) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, mode.stored).apply()
        }
    }
}
