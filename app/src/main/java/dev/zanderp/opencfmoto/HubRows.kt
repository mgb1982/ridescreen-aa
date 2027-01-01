// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** What each entry of the tabs and of the gear says and opens, wherever it is listed ([HubEntries]). */
internal object HubRows {
    private const val BLUE = 0xFF5B8DEF.toInt()
    private const val GREEN = 0xFF5FD07A.toInt()
    private const val TEAL = 0xFF4FB6A6.toInt()
    private const val RED = 0xFFE05A5A.toInt()
    private const val ORANGE = 0xFFE5774E.toInt()
    private const val VIOLET = 0xFFA98BE0.toInt()

    private fun AppCompatActivity.clean(resId: Int) = HubEntries.cleanTitle(getString(resId))
    /** What is inside, with the names it has there. */
    private fun AppCompatActivity.list(vararg names: Int) = names.joinToString(" · ") { clean(it).trimEnd('…', '.', ':') }
    private fun gold(a: AppCompatActivity) = RideColors.of(a, R.color.brand_gold)

    fun describe(a: AppCompatActivity, item: HubItem): HubRow = when (item) {
        HubItem.GARAGE -> HubRow(R.drawable.ic_line_seat, BLUE, a.getString(R.string.garage_garage), a.getString(R.string.hub_sub_garage))
        HubItem.LIFTOFF -> HubRow(R.drawable.ic_line_live, gold(a), a.getString(R.string.lo_title), a.getString(R.string.lo_sub))
        HubItem.PKE_BATTERY -> HubRow(R.drawable.ic_line_power, GREEN, a.clean(R.string.pke_entry), a.getString(R.string.hub_key_sub))
        HubItem.PKE_LOCK -> HubRow(R.drawable.ic_line_lock, gold(a), a.clean(R.string.pke_unlock_entry), a.getString(R.string.hub_key_sub))
        HubItem.OBD -> HubRow(R.drawable.ic_line_dash, TEAL, a.clean(R.string.obd_entry), a.getString(R.string.hub_sub_obd))
        HubItem.BIKE_DATA -> HubRow(R.drawable.ic_line_gauge, TEAL, a.getString(R.string.bike_data_title), a.getString(R.string.bike_data_sub))
        HubItem.OBD_THROTTLE -> HubRow(R.drawable.ic_line_gauge, TEAL, a.getString(R.string.obd_throttle_reset_title),
            a.getString(R.string.obd_throttle_reset_sub, ThrottleScale.capText(ObdLive.throttleCapNow(a))))
        HubItem.CHRONO -> HubRow(R.drawable.ic_line_gauge, ORANGE, a.getString(R.string.chr_open))
        HubItem.MAINTENANCE -> HubRow(R.drawable.ic_line_maint, TEAL, a.getString(R.string.home_tile_maint))
        HubItem.FUEL -> HubRow(R.drawable.ic_line_fuel, ORANGE, a.getString(R.string.home_tile_fuel), a.getString(R.string.home_tile_fuel_sub))
        HubItem.CRASH -> HubRow(R.drawable.ic_line_alert, RED, a.getString(R.string.crash_title), a.getString(R.string.hub_sub_crash))
        HubItem.REMOTE_PAD -> HubRow(R.drawable.ic_line_pad, BLUE, a.getString(R.string.home_big_pad), a.getString(R.string.home_big_controls_sub))
        HubItem.HANDLEBAR -> HubRow(R.drawable.ic_tune, BLUE, a.getString(R.string.controls_controls), if (MenuLayout.classic(a)) "" else a.list(R.string.controls_fullscreen, R.string.controls_volume))
        HubItem.CONNECT_MODE -> HubRow(R.drawable.ic_line_dash, TEAL, a.getString(R.string.rt_connect_mode),
            a.getString(if (ConnectMode.load(a) == ConnectMode.MAP) R.string.connect_mode_map else R.string.connect_mode_aa))
        HubItem.TRIPS_LIST -> HubRow(R.drawable.ic_line_trips, BLUE, a.getString(R.string.home_tile_trips), a.getString(R.string.hub_sub_trips_list))
        HubItem.TRIP_NOW -> HubRow(R.drawable.ic_line_watch, GREEN, a.getString(R.string.home_big_trip), a.getString(R.string.home_big_trip_sub))
        HubItem.MAP -> HubRow(R.drawable.ic_line_map, TEAL, a.getString(R.string.hub_map), a.getString(R.string.hub_sub_map))
        HubItem.TRAFFIC_LIGHTS -> HubRow(R.drawable.ic_line_traffic, RED, a.getString(R.string.home_tile_tl), if (MenuLayout.classic(a)) "" else a.getString(R.string.rt_lights_sub))
        HubItem.YEAR -> HubRow(R.drawable.ic_line_calendar, gold(a), a.getString(R.string.hub_year), a.getString(R.string.hub_sub_year))
        HubItem.TROPHIES -> HubRow(R.drawable.ic_line_trophy, gold(a), a.getString(R.string.tr_screen_title))
        HubItem.PASSPORT -> HubRow(R.drawable.ic_line_pass, TEAL, a.getString(R.string.pp_title), a.getString(R.string.pp_sub))
        HubItem.LIVE -> HubRow(
            R.drawable.ic_line_live, GREEN, a.getString(R.string.home_tile_live),
            a.getString(if (LiveShare.active) R.string.home_tile_live_on else R.string.live_title),
        )
        HubItem.GROUP -> HubRow(
            R.drawable.ic_line_people, TEAL, a.getString(R.string.grp_entry),
            a.getString(if (GroupRide.active) R.string.grp_entry_on else R.string.grp_entry_sub),
        )
        HubItem.PASSENGER -> HubRow(R.drawable.ic_line_people, VIOLET, a.clean(R.string.pax_entry), if (MenuLayout.classic(a)) "" else a.getString(R.string.rt_pax_sub))
        HubItem.DASHCAM -> HubRow(R.drawable.ic_line_camera, gold(a), a.clean(R.string.dashcam_entry))
        HubItem.HEART_RATE -> HubRow(R.drawable.ic_line_heart, RED, a.clean(R.string.help_heart_rate))
        HubItem.CALIBRATE_LEAN -> HubRow(
            R.drawable.ic_line_gauge, BLUE, a.getString(R.string.motion_calib_title),
            RideMotion.calibratedAt(a)?.let { a.getString(R.string.motion_calib_sub_on, MotionCalibUi.clock(it)) }
                ?: a.getString(R.string.motion_calib_sub_off),
        )

        // ── 3.2 ──
        HubItem.SHOW_MAP -> shown(a, R.drawable.ic_line_map, TEAL, R.string.connect_mode_map, 0, ConnectMode.load(a) == ConnectMode.MAP && !mirroring())
        HubItem.SHOW_AA -> shown(a, R.drawable.ic_line_nav, BLUE, R.string.connect_mode_aa, 0, ConnectMode.load(a) == ConnectMode.ANDROID_AUTO && !mirroring())
        HubItem.SHOW_MIRROR -> shown(a, R.drawable.ic_line_grid, VIOLET, R.string.menus_mirror, R.string.menus_mirror_sub, mirroring())
        HubItem.DESIGNS -> HubRow(R.drawable.ic_line_dash, gold(a), a.getString(R.string.menus_designs), a.list(R.string.dash_pack_create, R.string.dash_pack_import, R.string.gallery_title))
        HubItem.DESIGN_OPTIONS -> HubRow(R.drawable.ic_tune, BLUE, a.getString(R.string.home_dash_options), a.list(R.string.controls_dash_fields, R.string.controls_dash_accent, R.string.controls_dash_background))
        HubItem.DESIGN_NOW -> HubRow(R.drawable.ic_line_swap, TEAL, a.getString(when {
            !DashboardMode.wanted -> R.string.controls_dash_show
            DashOnMap.live -> R.string.controls_dash_hide_map
            else -> R.string.controls_dash_hide
        }))
        HubItem.DESIGN_START -> HubRow(R.drawable.ic_line_power, GREEN, a.getString(R.string.controls_dash_start), switch = DashboardMode.startInDashboard(a))
        HubItem.DASH_VIEW -> HubRow(R.drawable.ic_line_dash, BLUE, a.getString(R.string.menus_view), a.getString(R.string.menus_view_sub))
        HubItem.MAP_LOOK -> HubRow(R.drawable.ic_line_map, TEAL, a.getString(R.string.gpx_map_settings), a.list(R.string.gpx_units, R.string.controls_map_theme, R.string.gpx_3d_buildings))
        HubItem.FIT -> HubRow(R.drawable.ic_line_updown, ORANGE, a.getString(R.string.setup_screen_fit), a.list(R.string.setup_screen_margins, R.string.setup_video_quality, R.string.setup_resolution_orientation))
        HubItem.CONNECTION -> HubRow(R.drawable.ic_line_power, GREEN, a.getString(R.string.menus_connection), a.getString(R.string.menus_connection_sub))
        HubItem.PAIR -> HubRow(R.drawable.ic_line_plus, BLUE, a.clean(R.string.garage_add_bike_scan))
        HubItem.TROUBLE -> HubRow(R.drawable.ic_line_alert, RED, a.getString(R.string.menus_trouble), a.list(R.string.settings_initial_assistant, R.string.setup_wi_fi_transport, R.string.setup_bike_profile))
        HubItem.PLANNER -> HubRow(R.drawable.ic_line_nav, BLUE, a.getString(R.string.rt_planner), a.getString(R.string.rt_planner_sub))
        HubItem.ROUTES_MY -> HubRow(R.drawable.ic_line_pass, GREEN, a.getString(R.string.rt_my_routes), a.getString(R.string.rt_my_routes_sub))
        HubItem.MAP_FREE -> HubRow(R.drawable.ic_line_map, TEAL, a.getString(R.string.gpx_map), a.list(R.string.gpx_free_ride_place, R.string.gpx_search_poi, R.string.gpx_favorites_markers))
        HubItem.MAPS_OFFLINE -> HubRow(R.drawable.ic_line_import, ORANGE, a.getString(R.string.gpx_offline_maps))
        HubItem.ALL_RIDES -> HubRow(R.drawable.ic_line_map, RED, a.getString(R.string.all_rides_title))
        HubItem.TRIP_VIDEO -> HubRow(R.drawable.ic_line_live, BLUE, a.clean(R.string.tv_button), a.getString(R.string.fs_need_ride))
        HubItem.PARKED -> HubRow(R.drawable.ic_line_camera, gold(a), a.getString(R.string.menus_parked), Parking.get(a).let { spot ->
            if (spot == null) a.getString(R.string.menus_parked_none) else Parking.distanceFromHere(a, spot)?.let { Parking.distanceText(a, it) }.orEmpty()
        })
        HubItem.HANDLEBAR_BUTTONS -> HubRow(R.drawable.ic_tune, BLUE, a.getString(R.string.menus_handlebar), a.getString(R.string.settings_sec_handlebar_sub))
        HubItem.RADARS -> HubRow(R.drawable.ic_line_camera, RED, a.getString(R.string.map_safety_settings_title), a.list(R.string.map_safety_voice_cameras, R.string.bend_switch))
        HubItem.VOICE -> HubRow(R.drawable.ic_line_live, BLUE, a.getString(R.string.gpx_voice_prompts), a.list(R.string.gpx_next_stop_details, R.string.gpx_auto_finish_on_arrive))
        HubItem.RAIN -> HubRow(R.drawable.ic_line_alert, TEAL, a.clean(R.string.extras_rain))
        HubItem.COLOURS -> HubRow(R.drawable.ic_tune, gold(a), a.clean(R.string.theme_entry), RideThemeStore.current.let { "${a.getString(it.body.nameRes)} · ${a.getString(it.accent.nameRes)}" })
        HubItem.POWER -> HubRow(R.drawable.ic_line_power, GREEN, a.clean(R.string.setup_battery_power))
        HubItem.WATCH -> HubRow(R.drawable.ic_line_watch, BLUE, a.getString(R.string.settings_sec_watch), a.list(R.string.help_watch_guide, R.string.extras_turns))
        HubItem.LOCATION -> HubRow(R.drawable.ic_line_nav, RED, a.getString(R.string.bgloc_title), a.getString(R.string.bgloc_row_sub))
        HubItem.CLASSIC_MENUS -> HubRow(R.drawable.ic_line_undo, VIOLET, a.getString(R.string.menus_classic), a.getString(R.string.menus_classic_sub), switch = MenuLayout.classic(a))
        HubItem.PRIVACY -> HubRow(R.drawable.ic_line_lock, TEAL, a.getString(R.string.settings_sec_privacy), a.getString(R.string.settings_sec_privacy_sub))
        HubItem.HELP -> HubRow(R.drawable.ic_line_help, VIOLET, a.getString(R.string.settings_help), a.getString(R.string.settings_help_sub))
        HubItem.REPORT -> HubRow(R.drawable.ic_line_info, ORANGE, a.getString(R.string.menus_report), a.getString(R.string.menus_report_sub))
        HubItem.BIKES -> HubRow(R.drawable.ic_line_check, GREEN, a.getString(R.string.setup_supported_bikes))
        HubItem.SUPPORT -> HubRow(R.drawable.ic_line_heart, RED, a.getString(R.string.settings_support), a.getString(R.string.settings_support_sub))
        HubItem.LABS -> HubRow(R.drawable.ic_line_gauge, ORANGE, a.getString(R.string.menus_labs))
        HubItem.IMPORT_GPX -> HubRow(R.drawable.ic_line_import, BLUE, a.getString(R.string.rt_import), a.getString(R.string.rt_import_sub))
    }

    private fun shown(a: AppCompatActivity, icon: Int, color: Int, title: Int, sub: Int, now: Boolean) =
        HubRow(icon, color, a.getString(title), if (now) a.getString(R.string.menus_current) else if (sub == 0) "" else a.getString(sub), on = now)

    private fun mirroring() = ConnectionState.phase == Phase.MIRRORING || ProjectionHolder.projection != null

    /** [again]: what the list says may have changed. */
    fun open(a: AppCompatActivity, item: HubItem, again: () -> Unit) {
        when (item) {
            HubItem.GARAGE -> GarageActivity.start(a)
            HubItem.LIFTOFF -> a.startActivity(Intent(a, LiftOffActivity::class.java))
            HubItem.PKE_BATTERY -> PkeBatteryUi.show(a)
            HubItem.PKE_LOCK -> PkeUnlockUi.show(a)
            HubItem.OBD -> ObdProbeUi.show(a)
            HubItem.BIKE_DATA -> a.startActivity(Intent(a, BikeDataActivity::class.java))
            HubItem.OBD_THROTTLE -> MaterialAlertDialogBuilder(a)
                .setTitle(R.string.obd_throttle_reset_title)
                .setMessage(R.string.obd_throttle_reset_confirm)
                .setPositiveButton(R.string.obd_throttle_reset_do) { _, _ -> ObdLive.resetThrottleCap(a); again() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            HubItem.CHRONO -> a.startActivity(Intent(a, ChronoActivity::class.java))
            HubItem.MAINTENANCE -> MaintenanceActivity.start(a)
            HubItem.FUEL -> FuelActivity.start(a)
            HubItem.CRASH -> CrashSettingsActivity.start(a)
            HubItem.REMOTE_PAD -> HudViewActivity.start(a, openControls = true)
            HubItem.HANDLEBAR -> a.startActivity(Intent(a, ControlsActivity::class.java))
            HubItem.CONNECT_MODE -> chooseConnectMode(a, again)
            HubItem.TRIPS_LIST -> TripsListActivity.start(a)
            HubItem.TRIP_NOW -> TripActivity.start(a)
            HubItem.MAP -> map(a, null)
            HubItem.TRAFFIC_LIGHTS -> TrafficLightsActivity.start(a)
            HubItem.YEAR -> YearInReviewActivity.start(a)
            HubItem.TROPHIES -> TrophiesActivity.start(a)
            HubItem.PASSPORT -> PassportActivity.start(a)
            HubItem.LIVE -> {
                // Same as MainActivity.renderLive: tap starts, or stops while sharing.
                if (LiveShare.active) {
                    val app = a.applicationContext
                    LiveShare.stop { confirmed ->
                        if (confirmed) Toast.makeText(app, R.string.live_stopped, Toast.LENGTH_SHORT).show()
                    }
                    again()
                } else LiveShare.begin(a)
            }
            HubItem.GROUP -> GroupRideActivity.start(a)
            HubItem.PASSENGER -> CompanionActivity.start(a)
            HubItem.DASHCAM -> {
                val stop = HubHooks.stopEverything
                val projecting = ConnectionState.phase.let { it == Phase.STREAMING || it == Phase.MIRRORING || it.busy }
                if (stop == null && projecting) {
                    // Hook not wired by Home yet: never import over a live projection.
                    Toast.makeText(a, R.string.dashcam_stop_first_msg, Toast.LENGTH_LONG).show()
                } else DashcamImport.showForTrips(a) { stop?.invoke() }
            }
            HubItem.HEART_RATE -> HeartRateStore.show(a)
            HubItem.CALIBRATE_LEAN -> MotionCalibUi.show(a) { again() }

            // ── 3.2 ──
            HubItem.SHOW_MAP -> connectShows(a, ConnectMode.MAP, again)
            HubItem.SHOW_AA -> connectShows(a, ConnectMode.ANDROID_AUTO, again)
            // Home runs the screen-capture permission flow.
            HubItem.SHOW_MIRROR -> { HubHooks.mirrorPending = true; HubHooks.openHome(a); a.finish() }
            HubItem.DESIGNS -> if (!a.supportFragmentManager.isStateSaved && a.supportFragmentManager.findFragmentByTag(DashStyleSheet.TAG) == null)
                DashStyleSheet().show(a.supportFragmentManager, DashStyleSheet.TAG)
            HubItem.DESIGN_OPTIONS -> section(a, SettingsSection.DASHBOARD)
            HubItem.DESIGN_NOW -> { DashboardMode.set(a, !DashboardMode.wanted); again() }
            HubItem.DESIGN_START -> { DashboardMode.setStartInDashboard(a, !DashboardMode.startInDashboard(a)); again() }
            HubItem.DASH_VIEW -> HudViewActivity.start(a, openControls = false)
            HubItem.MAP_LOOK -> map(a, MapPart.LOOK)
            HubItem.FIT -> section(a, SettingsSection.FIT)
            HubItem.CONNECTION -> section(a, SettingsSection.ON_CONNECT)
            HubItem.PAIR -> GarageActivity.start(a)
            HubItem.TROUBLE -> section(a, SettingsSection.TROUBLE)
            HubItem.PLANNER -> planner(a)
            HubItem.ROUTES_MY -> map(a, MapPart.ROUTES)
            HubItem.IMPORT_GPX -> a.startActivity(Intent(a, GpxActivity::class.java).putExtra(GpxActivity.EXTRA_ACTION, GpxActivity.ACTION_PICK))
            HubItem.MAP_FREE -> map(a, MapPart.MAP)
            HubItem.MAPS_OFFLINE -> map(a, MapPart.OFFLINE)
            HubItem.ALL_RIDES -> TripMapActivity.startAll(a)
            HubItem.TRIP_VIDEO -> TripsListActivity.start(a)
            HubItem.PARKED -> { HubHooks.parkedPending = true; HubHooks.openHome(a); a.finish() }
            HubItem.HANDLEBAR_BUTTONS -> section(a, SettingsSection.HANDLEBAR)
            HubItem.RADARS -> map(a, MapPart.SAFETY)
            HubItem.VOICE -> map(a, MapPart.VOICE)
            HubItem.RAIN -> section(a, SettingsSection.RAIN)
            HubItem.COLOURS -> ThemeActivity.start(a)
            HubItem.POWER -> section(a, SettingsSection.POWER)
            HubItem.WATCH -> section(a, SettingsSection.WRIST)
            HubItem.LOCATION -> BackgroundLocationAsk.showFromSettings(a)
            HubItem.CLASSIC_MENUS -> { MenuLayout.setClassic(a, !MenuLayout.classic(a)); again() }
            HubItem.PRIVACY -> section(a, SettingsSection.PRIVACY)
            HubItem.HELP -> { HubHooks.helpPending = true; HubHooks.openHome(a) }
            HubItem.REPORT -> { HubHooks.helpItem = R.string.help_share_logs; HubHooks.openHome(a) }
            HubItem.BIKES -> section(a, SettingsSection.BIKES)
            HubItem.SUPPORT -> Support.open(a)
            HubItem.LABS -> section(a, SettingsSection.LABS)
        }
    }

    fun openLong(a: AppCompatActivity, item: HubItem): Boolean {
        if (item == HubItem.LIVE && LiveShare.active) { LiveShare.shareLink(a); return true }
        return false
    }

    private fun section(a: AppCompatActivity, s: SettingsSection) {
        val host = if (s.host == SettingsHost.SETUP) SetupActivity::class.java else ControlsActivity::class.java
        a.startActivity(Intent(a, host).putExtra(SettingsSection.EXTRA, s.key))
    }

    private fun map(a: AppCompatActivity, part: MapPart?) {
        // Same as MainActivity.onMapPressed (private there): drop a stale NAV_TO unless projecting.
        if ((part == null || part == MapPart.MAP || part == MapPart.ROUTES) && ConnectionState.phase != Phase.STREAMING && ConnectionState.phase != Phase.MIRRORING) {
            GpxSession.abandonStaleNavigation("map hub")
        }
        GpxActivity.start(a, part)
    }

    /** Fast / Fun set the route mode the map uses; Round trip opens the map hub's circuit, as its own button does. */
    fun planner(a: AppCompatActivity) {
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.rt_planner)
            .setItems(arrayOf(a.getString(R.string.rt_plan_fast), a.getString(R.string.rt_plan_fun), a.getString(R.string.rt_plan_circuit))) { _, i ->
                when (i) {
                    0 -> { MapPrefs.setRouteMode(a, RouteMode.FAST); GpxActivity.start(a) }
                    1 -> { MapPrefs.setRouteMode(a, RouteMode.FUN); GpxActivity.start(a) }
                    else -> GpxActivity.startCircuit(a)
                }
            }
            .show()
    }

    private fun connectShows(a: AppCompatActivity, mode: ConnectMode, again: () -> Unit) {
        if (mode == ConnectMode.load(a)) return
        if (ConnectModeTile.locked(ConnectionState.phase)) { Toast.makeText(a, R.string.rt_connect_mode_locked, Toast.LENGTH_SHORT).show(); return }
        ConnectMode.save(a, mode)
        LogBus.log("→ Connect mode: ${mode.stored}")
        again()
    }

    /** What Connect shows on the dash (it was a toggle on Home): kept between launches, locked while linking or projecting. */
    private fun chooseConnectMode(a: AppCompatActivity, again: () -> Unit) {
        val phase = ConnectionState.phase
        if (phase.busy || phase == Phase.STREAMING || phase == Phase.MIRRORING) {
            Toast.makeText(a, R.string.rt_connect_mode_locked, Toast.LENGTH_SHORT).show()
            return
        }
        val modes = arrayOf(ConnectMode.ANDROID_AUTO, ConnectMode.MAP)
        val names = arrayOf(a.getString(R.string.connect_mode_aa), a.getString(R.string.connect_mode_map))
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.rt_connect_mode)
            .setSingleChoiceItems(names, modes.indexOf(ConnectMode.load(a)).coerceAtLeast(0)) { d, i ->
                if (modes[i] != ConnectMode.load(a)) {
                    ConnectMode.save(a, modes[i])
                    LogBus.log("→ Connect mode: ${modes[i].stored}")
                }
                d.dismiss()
                again()
            }
            .show()
    }
}
