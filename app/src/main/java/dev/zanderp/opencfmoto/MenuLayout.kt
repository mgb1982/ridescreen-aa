// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * Two ways to order the same screens: the menus of 3.2 (five tabs; what the dash shows, all together) and the ones before
 * them, for whoever prefers those ("Classic menus", off unless the rider turns it on). Nothing but the order changes.
 */
internal object MenuLayout {
    private const val PREFS = "menus"
    private const val CLASSIC = "classic"
    private const val NOTICE = "notice_seen"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun classic(ctx: Context): Boolean = prefs(ctx).getBoolean(CLASSIC, false)

    fun setClassic(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(CLASSIC, on).putBoolean(NOTICE, true).apply()
        LogBus.log("[MENUS] ${if (on) "classic" else "new"}")
    }

    /** "The menus have moved": once, and only for who already had the app. */
    fun noticeDue(ctx: Context): Boolean {
        if (classic(ctx) || prefs(ctx).getBoolean(NOTICE, false)) return false
        val fresh = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { it.firstInstallTime == it.lastUpdateTime } } catch (_: Exception) { false }
        if (fresh) noticeSeen(ctx)
        return !fresh
    }

    fun noticeSeen(ctx: Context) = prefs(ctx).edit().putBoolean(NOTICE, true).apply()
}

/** The parts of the map screen ([GpxActivity]) that the new menus open on their own. */
internal enum class MapPart(val key: String, val title: Int, val boxes: List<Int>) {
    MAP("map", R.string.gpx_map, listOf(R.id.gpx_card_ride, R.id.gpx_card_search, R.id.gpx_card_places, R.id.gpx_card_extras)),
    ROUTES("routes", R.string.rt_my_routes, listOf(R.id.gpx_card_track)),
    LOOK("look", R.string.gpx_map_settings, listOf(R.id.gpx_box_look, R.id.gpx_box_look2)),
    VOICE("voice", R.string.gpx_voice_prompts, listOf(R.id.gpx_box_voice)),
    SAFETY("safety", R.string.map_safety_settings_title, listOf(R.id.gpx_box_safety)),
    ROUTE("route", R.string.menus_more_route, listOf(R.id.gpx_box_route, R.id.gpx_card_routing)),
    OFFLINE("offline", R.string.gpx_offline_maps, listOf(R.id.gpx_card_offline)),
    ;

    companion object {
        const val EXTRA = "map_part"
        fun fromKey(key: String?): MapPart? = entries.firstOrNull { it.key == key }
    }
}
