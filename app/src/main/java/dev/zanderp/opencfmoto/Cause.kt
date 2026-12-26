// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Why a connection ended, or can't start. [id] stays the same whatever the language or the wording on screen: it is what
 * the anonymous report carries and what the log says. Up to 3.1 the text on screen went, so one cause was twenty errors,
 * and the most common one of all, Android Auto not attaching, was left out as "noise".
 * [notice]: something for the rider to do first (a switch, a permission) or nothing wrong at all, counted apart.
 */
enum class Cause(val id: String, val notice: Boolean = false) {
    WIFI_OFF("phone Wi-Fi off", notice = true),
    BLUETOOTH_OFF("phone Bluetooth off", notice = true),
    NEARBY_PERMISSION("nearby devices not allowed", notice = true),
    LOCAL_NETWORK("local network not allowed", notice = true),
    HOTSPOT_SETUP("phone hotspot not set up", notice = true),
    BIKE_AWAY("looked for the bike by itself, not around", notice = true),
    CAPTURE_ENDED("screen capture ended", notice = true),
    AA_SERVER_OFF("Android Auto server not started yet", notice = true),

    BIKE_WIFI_NOT_SEEN("bike Wi-Fi not around"),
    BIKE_WIFI_NOT_JOINED("bike Wi-Fi around but not joined"),
    BIKE_WIFI_GONE("bike Wi-Fi gone before linking"),
    WIFI_DIRECT("Wi-Fi Direct failed"),
    HOTSPOT_NO_DASH("dash not found on the phone hotspot"),
    VPN("VPN blocks the bike Wi-Fi"),
    PORTS_HELD("another app holds the link"),
    DASH_SILENT("dash does not answer"),
    DASH_NO_PICTURE("dash never asks for the picture"),
    LINK_LOST("link with the dash lost"),
    AA_NOT_ATTACHED("Android Auto did not attach"),
    AA_DROPPED("Android Auto attached and dropped"),
    AA_FROZEN("Android Auto frozen"),
    AA_NO_VIDEO("Android Auto sends no picture"),
    AA_PORT_BUSY("receiver port busy"),
    MAP_SWITCH("change to the map failed"),
    NOT_STARTED("connection could not start"),
    ;

    /** The first line of the report: Cloudflare groups by it. */
    val title: String get() = (if (notice) "Notice: " else "Connection: ") + id

    /** The way out is in Android Auto's own server, which Home has a shortcut to. */
    val aaServer: Boolean get() = this == AA_NOT_ATTACHED || this == AA_DROPPED || this == AA_FROZEN
}
