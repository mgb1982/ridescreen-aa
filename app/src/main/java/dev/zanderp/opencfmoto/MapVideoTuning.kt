// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * How the own map is encoded for the dash. Pure.
 *
 * The map used to get MORE than Android Auto (1.35x the bitrate, twice the keyframes, 30 pictures a second with no
 * cap), on the idea that a moving map needs the bits. On the bike (9 Dec 2026, Zontes 125X, build 624) the dash took
 * about 13 pictures a second and roughly 330 KB/s whatever was offered: 3375 kbps with 200 KB keyframes every 2.5 s
 * filled the queue 19 times in 13 minutes, each overflow asked for one more keyframe, and the dash stopped pulling
 * nine times for 3 to 11 s, with the Wi-Fi at -43 dBm and 72 Mbps all along. So the map now asks for LESS than
 * Android Auto: under what the dash was seen to take, and no faster than it pulls.
 */
object MapVideoTuning {
    /** Share of the rider's chosen bitrate the map uses (2500 kbps balanced -> 2000). */
    const val BITRATE_FACTOR = 0.8f
    /** Never below this: under it the map turns to blocks. */
    const val MIN_BITRATE = 1_200_000
    /** Pictures per second handed to the encoder; the dash pulled 12.9 on average (7.5 to 24.8). */
    const val MAX_FPS = 15f
    /**
     * How long the encoder waits before it repeats the last picture. The dash takes one every 70 to 135 ms (125X, 30 Dec 2026):
     * at 100 ms repeats went in between the pictures of "Lift-off" and one in four that reached the dash was not new.
     */
    const val REPEAT_US = 250_000L

    fun bitrate(baseBitrate: Int): Int =
        if (baseBitrate <= MIN_BITRATE) baseBitrate else maxOf(MIN_BITRATE, (baseBitrate * BITRATE_FACTOR).toInt())
}
