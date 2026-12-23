// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Pure rules of the mirrored picture (JVM-testable). */
internal object MirrorPicture {
    /**
     * How the phone's picture goes on the dash. "Fill" crops a little when both have the same orientation; an upright
     * phone on a wide dash (or the other way round) would lose four fifths of the picture, so there it is shown whole.
     */
    fun fit(chosen: ScreenFit, srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): ScreenFit =
        if (chosen == ScreenFit.FILL && (srcW > srcH) != (canvasW > canvasH)) ScreenFit.FIT else chosen

    /**
     * The size to start with. [before]: what the last pipeline of this same capture had. The whole screen may have turned
     * since (nobody was told), so it is measured again; a single app cannot be measured, and keeps the one it had.
     */
    fun startSize(before: Pair<Int, Int>?, screen: Pair<Int, Int>): Pair<Int, Int> {
        val (w, h) = even(screen.first) to even(screen.second)
        return if (before == null || before == (w to h) || before == (h to w)) w to h else before
    }

    /** Even size for the capture buffer. */
    fun even(v: Int): Int = v.coerceAtLeast(2).let { it - (it % 2) }
}
