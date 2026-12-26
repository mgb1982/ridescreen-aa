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
 *
 * 3.1.1 · the same can happen without the saver: with a still map Android Auto may have nothing to send (703F, 25 Dec
 * 2026: three relaunches in five minutes, each exactly 15 s after its last message, with the dash and the Wi-Fi fine).
 * So once its picture is up, [QUIET_MS] without a message is enough to start asking ([quiet]). An answer keeps the
 * session; no answer still ends in the same 15 s timeout, so a session that is really gone is not found out any later.
 */
object AaSilence {
    const val PING_EVERY_MS = 4_000L
    /** Silence that makes the head unit ask: leaves room for three pings before the 15 s read timeout. */
    const val QUIET_MS = 5_000L

    enum class Verdict { DEAD, PROBE }

    /** A read timeout (no message for 15 s). [timeoutsInARow] counts this one (1 = first). */
    fun onReadTimeout(lossHeld: Boolean, timeoutsInARow: Int): Verdict =
        if (lossHeld && timeoutsInARow == 1) Verdict.PROBE else Verdict.DEAD

    /** Android Auto had its picture up ([steady]) and has sent nothing for [QUIET_MS]. */
    fun quiet(steady: Boolean, nowMs: Long, lastMessageMs: Long): Boolean =
        steady && lastMessageMs > 0L && nowMs - lastMessageMs >= QUIET_MS

    /** Send a head-unit ping now? While the saver holds Android Auto's screen, or while it is [quiet]. */
    fun pingDue(lossHeld: Boolean, nowMs: Long, lastPingMs: Long, quiet: Boolean = false): Boolean =
        (lossHeld || quiet) && nowMs - lastPingMs >= PING_EVERY_MS
}
