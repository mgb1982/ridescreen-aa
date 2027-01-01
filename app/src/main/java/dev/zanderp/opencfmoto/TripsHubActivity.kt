// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** "Trips" tab: everything about rides. Only changes where each screen is opened from, not what it does. */
class TripsHubActivity : HubActivity() {
    override val tab = NavTab.TRIPS
    override val titleRes = R.string.tab_trips

    override fun groups() = if (MenuLayout.classic(this)) listOf(HubGroup(0, HubEntries.trips(LiveShare.available))) else HubEntries.tripsNow()
}
