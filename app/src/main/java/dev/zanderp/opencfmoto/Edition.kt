// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * The edition for phones without Google's services (China first): the RideScreen map is what the dash shows and
 * nothing that goes through Google is offered. Android Auto, the watch app (and the heart rate it sends) and the
 * passenger's phone all need Google Play Services. Decided when it is built ([BuildConfig.NO_GOOGLE]); the package
 * and the signature are the normal app's.
 */
object Edition {
    val noGoogle: Boolean get() = BuildConfig.NO_GOOGLE

    /** Where a rider of this edition can write: they are in none of our chat groups. */
    const val CONTACT = "hola@ridescreen.app"

    /** What needs Google, and the fuel prices, which are only Spain's. */
    private val leftOut = setOf(HubItem.PASSENGER, HubItem.HEART_RATE, HubItem.CONNECT_MODE, HubItem.FUEL)

    /** Cards that only change how Android Auto is drawn or touched; the map takes nothing from them. */
    private val onlyAndroidAuto = setOf(SettingsBlock.ADV_RESOLUTION, SettingsBlock.ADV_TOUCH)

    /** The rows of a hub without the ones this edition cannot honour. */
    fun hubRows(rows: List<HubSlot>, noGoogle: Boolean = this.noGoogle): List<HubSlot> =
        if (noGoogle) rows.filter { it.item !in leftOut } else rows

    /** The sections of Settings, without the watch's here. */
    fun settings(noGoogle: Boolean = this.noGoogle): List<SettingsSection> =
        SettingsSection.entries.filter { !(noGoogle && it == SettingsSection.WATCH) }

    /** Whether this edition has a card of Settings. */
    fun has(block: SettingsBlock, noGoogle: Boolean = this.noGoogle): Boolean =
        !noGoogle || (block !in onlyAndroidAuto && block.section != SettingsSection.WATCH)
}
