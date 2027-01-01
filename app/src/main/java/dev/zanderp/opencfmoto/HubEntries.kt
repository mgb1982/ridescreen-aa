// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Bottom bar tabs, in display order. */
enum class NavTab {
    HOME, DASH, ROUTES, TRIPS, BIKE;

    companion object {
        /** The tabs of the menus before 3.2 ([MenuLayout]). */
        val classic = listOf(HOME, TRIPS, ROUTES, BIKE)
    }
}

/** Everything the Trips and Bike hubs can list. Pure ids: titles, icons and actions live in the activities. */
enum class HubItem {
    // Trips
    TRIPS_LIST, TRIP_NOW, MAP, TRAFFIC_LIGHTS, YEAR, TROPHIES, PASSPORT, LIVE, GROUP, PASSENGER, DASHCAM, HEART_RATE, CALIBRATE_LEAN,
    // Bike
    GARAGE, PKE_BATTERY, PKE_LOCK, OBD, BIKE_DATA, OBD_THROTTLE, CHRONO, MAINTENANCE, FUEL, CRASH,
    // Bike, "More": what used to sit on Home (3.1)
    REMOTE_PAD, HANDLEBAR, CONNECT_MODE,
    // The film before setting off (3.2)
    LIFTOFF,
    // Routes (3.1; the others it lists are shared with Trips)
    ROUTES_MY, PLANNER, IMPORT_GPX,
    // Dash, the tab with everything that is seen on the bike (3.2)
    SHOW_MAP, SHOW_AA, SHOW_MIRROR, DESIGNS, DESIGN_OPTIONS, DESIGN_NOW, DESIGN_START, DASH_VIEW, MAP_LOOK, FIT, CONNECTION, PAIR, TROUBLE,
    // Given a place of their own in the other tabs (3.2)
    MAP_FREE, MAPS_OFFLINE, ALL_RIDES, TRIP_VIDEO, PARKED, HANDLEBAR_BUTTONS,
    // The gear (3.2)
    RADARS, VOICE, RAIN, COLOURS, POWER, WATCH, LOCATION, CLASSIC_MENUS, PRIVACY, HELP, REPORT, BIKES, SUPPORT, LABS,
}

data class HubSlot(val item: HubItem, val enabled: Boolean = true)

/** Some entries under a heading ([title] 0: none). */
class HubGroup(val title: Int, val slots: List<HubSlot>) {
    constructor(title: Int, vararg items: HubItem) : this(title, items.map { HubSlot(it) })
}

/** Which entries each hub shows, and in which order. No Android types, so it is unit tested. */
object HubEntries {
    /** [liveAvailable]: the Worker is configured (BuildConfig.TELEMETRY_URL), which live share and group rides need. Otherwise the rows stay but dimmed. */
    fun trips(liveAvailable: Boolean): List<HubSlot> = listOf(
        HubSlot(HubItem.TRIPS_LIST),
        HubSlot(HubItem.TRIP_NOW),
        HubSlot(HubItem.MAP),
        HubSlot(HubItem.TRAFFIC_LIGHTS),
        HubSlot(HubItem.YEAR),
        HubSlot(HubItem.TROPHIES),
        HubSlot(HubItem.PASSPORT),
        HubSlot(HubItem.LIVE, enabled = liveAvailable),
        HubSlot(HubItem.GROUP, enabled = liveAvailable),
        HubSlot(HubItem.PASSENGER),
        HubSlot(HubItem.DASHCAM),
        HubSlot(HubItem.HEART_RATE),
        HubSlot(HubItem.CALIBRATE_LEAN),
    )

    fun bike(): List<HubSlot> = listOf(
        HubSlot(HubItem.GARAGE),
        HubSlot(HubItem.LIFTOFF),
        HubSlot(HubItem.PKE_BATTERY),
        HubSlot(HubItem.PKE_LOCK),
        HubSlot(HubItem.OBD),
        HubSlot(HubItem.BIKE_DATA),
        HubSlot(HubItem.OBD_THROTTLE),
        HubSlot(HubItem.CHRONO),
        HubSlot(HubItem.MAINTENANCE),
        HubSlot(HubItem.FUEL),
        HubSlot(HubItem.CRASH),
        HubSlot(HubItem.REMOTE_PAD),
        HubSlot(HubItem.HANDLEBAR),
        HubSlot(HubItem.CONNECT_MODE),
    )

    /**
     * The entry cards of the Routes tab, below the destination card. [liveAvailable]: the Worker is configured; live
     * share and group rides are left out without it (the iPhone app hides them too), not dimmed.
     */
    fun routes(liveAvailable: Boolean): List<HubSlot> = buildList {
        add(HubSlot(HubItem.ROUTES_MY))
        add(HubSlot(HubItem.PLANNER))
        add(HubSlot(HubItem.IMPORT_GPX))
        add(HubSlot(HubItem.TRAFFIC_LIGHTS))
        if (liveAvailable) { add(HubSlot(HubItem.LIVE)); add(HubSlot(HubItem.GROUP)) }
        add(HubSlot(HubItem.PASSENGER))
    }

    // ── The menus of 3.2: each thing has one home, by what the rider wants to do. The ones above are the classic menus. ──

    /** [live]: the bike is connected and the design can be put on the dash, or taken off it, now. */
    fun dash(live: Boolean): List<HubGroup> = listOf(
        HubGroup(R.string.menus_see, HubItem.SHOW_MAP, HubItem.SHOW_AA, HubItem.SHOW_MIRROR),
        HubGroup(R.string.style_layout, buildList {
            add(HubSlot(HubItem.DESIGNS))
            if (live) add(HubSlot(HubItem.DESIGN_NOW))
            add(HubSlot(HubItem.DESIGN_START))
            add(HubSlot(HubItem.DESIGN_OPTIONS))
        }),
        HubGroup(R.string.menus_map_screen, HubItem.DASH_VIEW, HubItem.MAP_LOOK, HubItem.FIT),
        HubGroup(R.string.menus_on_connect, HubItem.CONNECTION, HubItem.LIFTOFF, HubItem.PAIR, HubItem.TROUBLE),
    )

    /** Below the destination card, which has the route options. */
    fun routesNow(liveAvailable: Boolean): List<HubGroup> = listOf(
        HubGroup(0, HubItem.PLANNER, HubItem.ROUTES_MY, HubItem.MAP_FREE, HubItem.MAPS_OFFLINE),
        HubGroup(R.string.menus_people, buildList {
            if (liveAvailable) add(HubSlot(HubItem.GROUP))
            add(HubSlot(HubItem.PASSENGER))
            if (liveAvailable) add(HubSlot(HubItem.LIVE))
        }),
        HubGroup(R.string.menus_city, HubItem.TRAFFIC_LIGHTS),
    )

    fun tripsNow(): List<HubGroup> = listOf(
        HubGroup(0, HubItem.TRIP_NOW, HubItem.TRIPS_LIST),
        HubGroup(R.string.menus_stats, HubItem.YEAR, HubItem.ALL_RIDES, HubItem.TROPHIES, HubItem.PASSPORT),
        HubGroup(R.string.menus_videos, HubItem.TRIP_VIDEO, HubItem.DASHCAM),
        HubGroup(R.string.menus_recording, HubItem.CALIBRATE_LEAN, HubItem.HEART_RATE),
    )

    /** [parked]: there is a spot kept. */
    fun bikeNow(parked: Boolean): List<HubGroup> = listOf(
        HubGroup(0, listOf(HubSlot(HubItem.GARAGE), HubSlot(HubItem.MAINTENANCE), HubSlot(HubItem.FUEL), HubSlot(HubItem.PARKED, parked))),
        HubGroup(R.string.hn_quick_key, HubItem.PKE_LOCK, HubItem.PKE_BATTERY),
        HubGroup(R.string.menus_engine, HubItem.OBD, HubItem.BIKE_DATA, HubItem.OBD_THROTTLE, HubItem.CHRONO),
        HubGroup(R.string.settings_sec_handlebar, HubItem.HANDLEBAR_BUTTONS, HubItem.REMOTE_PAD, HubItem.HANDLEBAR),
    )

    /** [location]: "allow all the time" is missing. [support]: this edition can take donations. */
    fun gear(location: Boolean, support: Boolean): List<HubGroup> = listOf(
        HubGroup(R.string.menus_warnings, HubItem.RADARS, HubItem.VOICE, HubItem.RAIN, HubItem.CRASH),
        HubGroup(R.string.menus_phone, buildList {
            if (location) add(HubSlot(HubItem.LOCATION))
            for (i in listOf(HubItem.COLOURS, HubItem.POWER, HubItem.WATCH, HubItem.CLASSIC_MENUS)) add(HubSlot(i))
        }),
        HubGroup(0, HubItem.PRIVACY),
        HubGroup(0, buildList {
            for (i in listOf(HubItem.HELP, HubItem.REPORT, HubItem.BIKES)) add(HubSlot(i))
            if (support) add(HubSlot(HubItem.SUPPORT))
        }),
        HubGroup(0, HubItem.LABS),
    )

    /** Tapping [target] while on [current]: hubs close themselves so tabs never pile up (Home stays underneath). */
    fun finishCurrentOnSwitch(current: NavTab, target: NavTab): Boolean =
        current != NavTab.HOME && current != target

    /** Old Help entries start with an emoji ("🔋 Battery…"); the hub rows already have an icon, so drop it. */
    fun cleanTitle(s: String): String {
        val i = s.indexOfFirst { it.isLetterOrDigit() || it == '(' }
        return if (i <= 0) s.trim() else s.substring(i).trim()
    }
}
