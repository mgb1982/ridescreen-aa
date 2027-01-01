// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Where the menus of 3.2 have each option. [Features] has the way to it in the classic ones, which is also how an option is
 * told apart there; here is what changes, by groups and, for the cards that were split, one by one.
 */
internal object FeatureWays {
    fun all(classic: Boolean): List<F> = if (classic) Features.all else Features.all.mapNotNull(::now)

    private fun path(vararg r: Int) = r

    /** Entries of the classic menus that are no more: what they opened is under other names. */
    private val gone = setOf("settings_route", "settings_advanced", "connect_mode_quick",
        // The same switches as in the options of Routes, which are always there now.
        "avoid_tolls", "avoid_highways")

    private class Way(
        val path: IntArray, val to: To? = null, val section: SettingsSection? = null, val part: MapPart? = null,
        val row: Int = 0, val title: Int = 0, val sub: Int = -1, val always: Boolean = false,
    )

    private val tab = path(R.string.tab_dash)
    private val look = Way(path(R.string.tab_dash, R.string.gpx_map_settings), part = MapPart.LOOK)
    private val voice = Way(path(R.string.tab_settings, R.string.gpx_voice_prompts), part = MapPart.VOICE)
    private val safety = Way(path(R.string.tab_settings, R.string.map_safety_settings_title), part = MapPart.SAFETY)
    private val route = Way(path(R.string.tab_routes, R.string.rt_options, R.string.menus_more_route), part = MapPart.ROUTE)
    private val offline = Way(path(R.string.tab_routes, R.string.gpx_offline_maps), part = MapPart.OFFLINE)
    private val map = Way(path(R.string.tab_routes, R.string.gpx_map), part = MapPart.MAP)
    private val tracks = Way(path(R.string.tab_routes, R.string.rt_my_routes), part = MapPart.ROUTES)
    private val fit = Way(path(R.string.tab_dash, R.string.setup_screen_fit), section = SettingsSection.FIT)
    private val connect = Way(path(R.string.tab_dash, R.string.menus_connection), section = SettingsSection.ON_CONNECT)
    private val trouble = Way(path(R.string.tab_dash, R.string.menus_trouble), section = SettingsSection.TROUBLE)
    private val labs = Way(path(R.string.tab_settings, R.string.menus_labs), section = SettingsSection.LABS)
    private val wrist = Way(path(R.string.tab_settings, R.string.settings_sec_watch), section = SettingsSection.WRIST)
    private val routesTab = Way(path(R.string.tab_routes), always = true)

    private val one: Map<String, Way> = buildMap {
        fun put(way: Way, vararg ids: String) { for (id in ids) put(id, way) }
        put(Way(path(R.string.tab_dash, R.string.menus_see), To.DASHTAB, row = R.string.connect_mode_map), "connect_mode")
        put(Way(path(R.string.tab_dash, R.string.menus_see), To.DASHTAB, row = R.string.menus_mirror, title = R.string.menus_mirror, sub = R.string.menus_mirror_sub), "screen_mirroring")
        put(Way(path(R.string.tab_dash, R.string.home_dash_options)), "dash_card")
        put(Way(path(R.string.tab_dash, R.string.menus_designs)), "dash_style")
        put(Way(tab), "dash_view", "liftoff")
        put(Way(path(R.string.tab_routes)), "traffic_lights", "group_ride", "passenger_mode")
        put(Way(path(R.string.tab_routes), To.ROUTES, row = R.string.home_tile_live), "live_share")
        put(Way(path(R.string.tab_routes), part = MapPart.ROUTES), "my_routes")
        put(Way(path(R.string.tab_routes), part = MapPart.MAP, title = R.string.gpx_map), "map_hub")
        put(routesTab, "route_options")
        put(Way(path(R.string.tab_routes, R.string.rt_options), always = true), "route_opt_fun", "route_opt_tolls", "route_opt_highways", "route_weather")
        put(tracks, "import_gpx", "pick_gpx_file", "download_gpx_maps", "reverse_route", "project_gpx", "open_gpx_map")
        put(look, "map_units", "map_theme_map", "map_chrome", "buildings_3d", "pocket_dim")
        put(voice, "voice_directions", "next_stop_details", "auto_finish")
        put(route, "route_mode", "create_circuit", "road_notices", "curvy_route", "circuit_length", "china_map")
        put(trouble, "install_android_auto", "grant_permissions", "app_system_settings", "head_unit_mode", "bike_profile", "reset_defaults", "wifi_transport", "auto_recovery")
        put(fit, "screen_fit", "mirror_orientation", "screen_margins", "resolution", "panel_aspect", "aa_text_size", "disable_touch", "force_touch")
        put(connect, "log_trips", "save_parking")
        put(wrist, "watch_turn_haptics")
        put(Way(path(R.string.tab_settings, R.string.setup_battery_power), section = SettingsSection.POWER), "power_mode")
        put(Way(path(R.string.tab_settings, R.string.extras_rain), section = SettingsSection.RAIN), "rain_alert")
        put(Way(path(R.string.tab_settings), section = SettingsSection.BIKES), "supported_bikes")
        put(Way(path(R.string.tab_settings), To.THEME), "app_colors")
        put(Way(path(R.string.tab_settings), To.CRASH), "crash_detection", "crash_settings")
        // The pages themselves, with the name they have now.
        put(Way(tab, section = SettingsSection.ON_CONNECT, title = R.string.menus_connection, sub = R.string.menus_connection_sub), "settings_connection")
        put(Way(tab, section = SettingsSection.FIT, title = R.string.setup_screen_fit, sub = 0), "settings_display")
        put(Way(tab, title = R.string.home_dash_options), "settings_dashboard")
        put(Way(path(R.string.tab_bike), title = R.string.menus_handlebar), "settings_handlebar")
        put(Way(path(R.string.tab_settings), section = SettingsSection.WRIST), "settings_watch")
    }

    /** By the classic way: the longest that fits. What comes after it stays. */
    private val rest: List<Pair<IntArray, Way>> = listOf(
        path(R.string.tab_home, R.string.cuadro_title) to Way(path(R.string.tab_dash, R.string.menus_view)),
        path(R.string.tab_trips, R.string.grp_entry) to Way(path(R.string.tab_routes, R.string.grp_entry)),
        path(R.string.tab_trips, R.string.pax_entry) to Way(path(R.string.tab_routes, R.string.pax_entry)),
        path(R.string.tab_trips, R.string.home_tile_tl) to Way(path(R.string.tab_routes, R.string.home_tile_tl)),
        path(R.string.tab_trips, R.string.hub_map, R.string.gpx_map_settings, R.string.map_safety_settings_title) to safety,
        path(R.string.tab_trips, R.string.hub_map, R.string.gpx_offline_maps) to offline,
        path(R.string.tab_trips, R.string.hub_map, R.string.gpx_routing) to route,
        path(R.string.tab_trips, R.string.hub_map) to map,
        path(R.string.tab_bike, R.string.lo_title) to Way(path(R.string.tab_dash, R.string.lo_title)),
        path(R.string.tab_bike, R.string.crash_title) to Way(path(R.string.tab_settings, R.string.crash_title)),
        path(R.string.tab_settings, R.string.settings_sec_dashboard, R.string.controls_dash_design) to Way(path(R.string.tab_dash, R.string.menus_designs)),
        path(R.string.tab_settings, R.string.settings_sec_dashboard) to Way(path(R.string.tab_dash, R.string.home_dash_options)),
        path(R.string.tab_settings, R.string.settings_sec_handlebar) to Way(path(R.string.tab_bike, R.string.menus_handlebar)),
        path(R.string.tab_settings, R.string.settings_sec_display, R.string.theme_entry) to Way(path(R.string.tab_settings, R.string.theme_entry)),
        path(R.string.tab_settings, R.string.settings_sec_display) to fit,
        path(R.string.tab_settings, R.string.settings_sec_advanced, R.string.setup_screen_margins) to
            Way(path(R.string.tab_dash, R.string.setup_screen_fit, R.string.setup_screen_margins)),
        path(R.string.tab_settings, R.string.settings_sec_advanced) to labs,
        path(R.string.tab_settings, R.string.settings_sec_connection) to connect,
        path(R.string.tab_settings, R.string.settings_sec_watch) to wrist,
    )

    private fun now(f: F): F? {
        if (f.id in gone) return null
        one[f.id]?.let { return with(f, it, it.path) }
        val (was, way) = rest.firstOrNull { (from, _) -> f.path.size >= from.size && from.indices.all { f.path[it] == from[it] } } ?: return f
        return with(f, way, way.path + f.path.drop(was.size))
    }

    private fun with(f: F, w: Way, path: IntArray) = F(
        f.id, if (w.title != 0) w.title else f.title, if (w.sub >= 0) w.sub else f.sub, path, w.to ?: f.to,
        section = if (f.section != null && w.section != null) w.section else if (w.to != null) null else f.section,
        view = if (w.to != null) 0 else f.view, row = if (w.to != null) w.row else f.row, need = if (w.always) null else f.need,
        part = w.part.takeIf { f.to == To.MAP },
    )
}
