// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Intent

/** Orders that travel in [MainActivity]'s launch intent (widget, Bluetooth, notification): each is for one tap only. */
internal object LaunchOrders {
    val KEYS = listOf(
        MainActivity.EXTRA_WIDGET_CONNECT, MainActivity.EXTRA_BT_TRIGGER, AndroidAutoService.EXTRA_RESUME,
        MainActivity.EXTRA_RECONNECT, MainActivity.EXTRA_START_GPX,
    )

    /** The screen is being rebuilt, or reopened from Recents: its intent is the old one, already carried out. */
    fun stale(rebuilt: Boolean, flags: Int): Boolean = rebuilt || flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
}
