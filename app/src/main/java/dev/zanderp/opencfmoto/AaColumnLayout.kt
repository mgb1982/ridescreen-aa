// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * How the data column beside the Android Auto window is split into rows (pure, unit tested):
 * big speed on top, a thin RPM bar (with its label just above) and up to [MAX_CARDS] stacked cards.
 * Pixels of the bike canvas, top-left origin, same space as [AaWindowLayout.column].
 */
internal object AaColumnLayout {
    const val MAX_CARDS = 4

    class Rows(val speed: DashLayout.Box, val rpmLabelY: Float, val rpmLabelSize: Float,
               val bar: DashLayout.Box, val cards: List<DashLayout.Box>)

    fun rows(col: AaWindowLayout.Box, cardCount: Int, tall: Boolean = false): Rows {
        val x = col.x.toFloat(); val y = col.y.toFloat(); val w = col.w.toFloat(); val h = col.h.toFloat()
        val n = cardCount.coerceIn(0, MAX_CARDS)
        if (tall) return wideRows(x, y, w, h, n)
        // The column now ends above the dash's strip, so with three or more cards the big speed gives up
        // some height to keep them readable.
        val speed = DashLayout.Box(x, y, w, h * (if (n >= 3) .24f else .32f))
        val labelSize = (h * .045f).coerceAtLeast(11f)
        val barY = speed.bottom + h * .07f
        val bar = DashLayout.Box(x, barY, w, (h * .06f).coerceAtLeast(8f))
        val gap = (h * .018f).coerceAtLeast(4f)
        val top = bar.bottom + h * .035f
        val room = y + h - top
        val cardH = if (n == 0) 0f else minOf(h * .2f, (room - gap * (n - 1)) / n).coerceAtLeast(1f)
        val cards = List(n) { i -> DashLayout.Box(x, top + i * (cardH + gap), w, cardH) }
        return Rows(speed, barY - h * .012f, labelSize, bar, cards)
    }

    /** 3.2 · under the window of a portrait dash: speed on the left, RPM bar on the right, the cards in two columns. */
    private fun wideRows(x: Float, y: Float, w: Float, h: Float, n: Int): Rows {
        val gap = h * .03f
        val speedH = h * (if (n >= 3) .38f else if (n > 0) .5f else .8f)
        val speed = DashLayout.Box(x, y, w * .5f, speedH)
        val labelSize = (h * .075f).coerceAtLeast(11f)
        val barH = (h * .085f).coerceAtLeast(8f)
        val barY = y + speedH * .55f
        val bar = DashLayout.Box(x + w * .54f, barY, w * .46f, barH)
        val top = y + speedH + gap
        val area = DashLayout.Area(left = x, top = top, right = x + w, bottom = y + h, stepX = Float.MAX_VALUE,
            stepBottom = Float.MAX_VALUE, gapX = gap, gapY = gap, maxH = h * .3f)
        return Rows(speed, barY - h * .03f, labelSize, bar, DashLayout.cards(area, n))
    }
}
