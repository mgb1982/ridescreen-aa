// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Bottom bar tabs, in display order. */
enum class NavTab { HOME, TRIPS, ROUTES, BIKE }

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
}

data class HubSlot(val item: HubItem, val enabled: Boolean = true)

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

    /** Tapping [target] while on [current]: hubs close themselves so tabs never pile up (Home stays underneath). */
    fun finishCurrentOnSwitch(current: NavTab, target: NavTab): Boolean =
        current != NavTab.HOME && current != target

    /** Old Help entries start with an emoji ("🔋 Battery…"); the hub rows already have an icon, so drop it. */
    fun cleanTitle(s: String): String {
        val i = s.indexOfFirst { it.isLetterOrDigit() || it == '(' }
        return if (i <= 0) s.trim() else s.substring(i).trim()
    }
}
