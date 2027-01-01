// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** "Bike" tab: garage, keyless key, OBD, upkeep. Only changes where each screen is opened from. */
class BikeHubActivity : HubActivity() {
    override val tab = NavTab.BIKE
    override val titleRes = R.string.tab_bike

    override fun groups() = if (MenuLayout.classic(this)) listOf(HubGroup(0, HubEntries.bike())) else HubEntries.bikeNow(Parking.get(this) != null)
}
