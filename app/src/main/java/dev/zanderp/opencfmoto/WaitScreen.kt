// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * 2.6.1 · the blue screen the dash shows while Android Auto sends no picture (it used to read "frame tick N").
 * Ticks come every 100 ms; the line changes on every tick (spinner) so the encoder keeps sending frames.
 */
object WaitScreen {
    private val SPINNER = charArrayOf('◐', '◓', '◑', '◒')
    const val HINT_AFTER_TICKS = 300   // 30 s

    /** "◓  12 s" for tick [n]. */
    fun clockLine(n: Int): String = "${SPINNER[(n / 2) % SPINNER.size]}  ${n / 10} s"

    fun showHint(n: Int): Boolean = n >= HINT_AFTER_TICKS
}
