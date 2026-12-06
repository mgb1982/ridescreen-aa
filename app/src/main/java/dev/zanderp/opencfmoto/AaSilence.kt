// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * 2.6.1 · what the head unit does when Android Auto goes quiet (CeeC's 125X + Pixel 7a + LEXIN, 6 Dec 2026).
 *
 * With the dashboard's battery saver on, Android Auto has video focus LOSS and, with the music going to the intercom
 * over Bluetooth, may send nothing at all: after 15 s the Wi-Fi read timed out, the link was taken for dead, Android Auto
 * was relaunched and the relaunch grabbed audio focus again, cutting the music (~200 times in one ride). Now:
 *  - while the saver holds the screen the head unit pings Android Auto every [PING_EVERY_MS] (its answers keep the read
 *    alive, so a silent but healthy session never reaches the timeout);
 *  - if a 15 s timeout still happens under LOSS, the first one only gives the screen back ([Verdict.PROBE]): Android
 *    Auto starts sending video again if it is alive; a second timeout in a row means it is really gone.
 */
object AaSilence {
    const val PING_EVERY_MS = 4_000L

    enum class Verdict { DEAD, PROBE }

    /** A read timeout (no message for 15 s). [timeoutsInARow] counts this one (1 = first). */
    fun onReadTimeout(lossHeld: Boolean, timeoutsInARow: Int): Verdict =
        if (lossHeld && timeoutsInARow == 1) Verdict.PROBE else Verdict.DEAD

    /** Send a head-unit ping now? Only while the saver holds Android Auto's screen. */
    fun pingDue(lossHeld: Boolean, nowMs: Long, lastPingMs: Long): Boolean =
        lossHeld && nowMs - lastPingMs >= PING_EVERY_MS
}
