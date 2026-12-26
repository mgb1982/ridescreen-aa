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

    private val needsGoogle = setOf(HubItem.PASSENGER, HubItem.HEART_RATE, HubItem.CONNECT_MODE)

    /** The rows of a hub without the ones this edition cannot honour. */
    fun hubRows(rows: List<HubSlot>, noGoogle: Boolean = this.noGoogle): List<HubSlot> =
        if (noGoogle) rows.filter { it.item !in needsGoogle } else rows

    /** The sections of Settings, without the watch's here. */
    fun settings(noGoogle: Boolean = this.noGoogle): List<SettingsSection> =
        SettingsSection.entries.filter { !(noGoogle && it == SettingsSection.WATCH) }
}
