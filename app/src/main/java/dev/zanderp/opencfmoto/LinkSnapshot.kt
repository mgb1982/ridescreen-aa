// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * One log line with the state of the bike's Wi-Fi link at a moment that matters: the dash stopped pulling frames,
 * the watchdog gave up on the stream, a probe to the dash timed out, the dash pulled again.
 *
 * 7 Dec 2026 (build 613): the dash went silent for 40 s with the Wi-Fi "connected" and the connects to it timing out
 * instead of being refused. Without the signal at that instant nobody could tell a dead radio from a frozen dash.
 * Pure Kotlin: [BikeWifi.logLinkNow] reads the values.
 */
object LinkSnapshot {
    /** Below this the link is too weak to carry the video (a hint in the line, nothing else). */
    const val WEAK_RSSI_DBM = -75

    /**
     * [hasNetwork]: Android still lists the bike's network. [rssiDbm], [txMbps], [rxMbps], [mhz]: null when Android gave
     * no Wi-Fi details. [validated]: what Android thinks of the network, when it says.
     */
    fun line(
        reason: String,
        hasNetwork: Boolean,
        rssiDbm: Int?,
        txMbps: Int?,
        rxMbps: Int?,
        mhz: Int?,
        validated: Boolean? = null,
    ): String {
        if (!hasNetwork) return "[LINK] $reason · no bike network (Android dropped it)"
        if (rssiDbm == null) return "[LINK] $reason · network up, no Wi-Fi details"
        val parts = ArrayList<String>()
        parts.add("rssi=${rssiDbm}dBm" + if (rssiDbm <= WEAK_RSSI_DBM) " (weak)" else "")
        if (txMbps != null && txMbps >= 0) parts.add("tx=${txMbps}Mbps")
        if (rxMbps != null && rxMbps >= 0) parts.add("rx=${rxMbps}Mbps")
        if (mhz != null && mhz > 0) parts.add("${mhz}MHz")
        if (validated != null) parts.add(if (validated) "validated" else "not validated")
        return "[LINK] $reason · network up · " + parts.joinToString(" ")
    }

    /** Android reports an unknown RSSI as -127 and unknown speeds as -1. */
    fun known(rssi: Int): Int? = rssi.takeIf { it in -126..0 }
}
