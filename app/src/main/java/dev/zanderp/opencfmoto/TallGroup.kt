// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * 3.2 · the group's design on a portrait dash: the map on top, the speed under it, then the riders and the two
 * distances. Pure Kotlin, unit tested. Units of [TallLayout.W]; the pieces are those of the design's own picture
 * (800×416), so nothing changes in the `.rsdash` file.
 */
internal object TallGroup {
    /** Pieces of the design's picture, in its own space: x, y, w, h. */
    val WINDOW = floatArrayOf(8f, 6f, 400f, 320f)
    val HEADER = floatArrayOf(410f, 14f, 380f, 76f)
    val LIST = floatArrayOf(410f, 90f, 380f, 199f)
    val LAST = floatArrayOf(411f, 291f, 124f, 32f)
    val STOP = floatArrayOf(544f, 291f, 124f, 32f)

    private const val EDGE = 10f
    private const val GAP = 6f
    private const val ROW_GAP = 5f
    private const val ROW_MIN = 34f
    private const val ROW_MAX = 42f
    /** The map with its frame is never lower than this. */
    private const val WINDOW_MIN = 200f

    class Place(val windowH: Float, val headerY: Float, val listY: Float, val listH: Float, val rows: Int, val rowH: Float, val footerY: Float) {
        val rowGap get() = ROW_GAP
    }

    fun place(height: Float): Place {
        // Top edge, header, list margins, footer, bottom edge and the gaps between them.
        val fixed = 4f + GAP + HEADER[3] + GAP + 2 * 4f + GAP + LAST[3] + EDGE
        val room = height - fixed - WINDOW_MIN
        val rows = ((room + ROW_GAP) / (ROW_MIN + ROW_GAP)).toInt().coerceIn(2, 4)
        val rowH = ((room - ROW_GAP * (rows - 1)) / rows).coerceIn(ROW_MIN, ROW_MAX)
        val listH = rows * rowH + (rows - 1) * ROW_GAP + 8f
        val footerY = height - EDGE - LAST[3]
        val listY = footerY - GAP - listH
        val headerY = listY - GAP - HEADER[3]
        return Place(headerY - GAP - 4f, headerY, listY, listH, rows, rowH, footerY)
    }

    /** Where the map goes, in pixels of a [w]×[h] dash. */
    fun window(w: Int, h: Int): AaWindowLayout.Box {
        val k = w / TallLayout.W
        val p = place(TallLayout.height(w, h))
        // The frame is drawn from (1, 4); its inside starts 8 from the sides, 10 from the top and 6 from the bottom.
        val x = Math.round(9f * k)
        val y = Math.round(14f * k)
        return AaWindowLayout.Box(x, y, w - 2 * x, Math.round((4f + p.windowH - 6f) * k) - y)
    }
}
