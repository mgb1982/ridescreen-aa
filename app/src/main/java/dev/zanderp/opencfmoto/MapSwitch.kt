// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

/**
 * What a new route, destination or free ride has to redo of the link with the dash (QJ ATR 125, 23 Dec 2026: a free
 * ride asked for with the map already on the dash closed a healthy session and dropped the Wi‑Fi Direct group, and the
 * dash was not found again).
 */
object MapSwitch {
    /**
     * The map already on the dash takes the new ride where it is: same picture, same connection. [restart]: the rider
     * asked to connect again, so the link is made anew.
     */
    fun inPlace(phase: Phase, mapOnDash: Boolean, restart: Boolean): Boolean =
        !restart && mapOnDash && phase == Phase.STREAMING

    /**
     * The Wi‑Fi Direct group stays for the next picture. Only from a link that was working, and not when Android Auto
     * comes next: it takes longer to start than the group to form, so there is nothing to gain.
     */
    fun keepGroup(phase: Phase, groupUp: Boolean, waitsForAndroidAuto: Boolean): Boolean =
        groupUp && !waitsForAndroidAuto && phase == Phase.STREAMING
}
