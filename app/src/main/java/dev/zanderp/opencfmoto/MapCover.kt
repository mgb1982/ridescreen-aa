// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.ceil

/**
 * How much of the bottom of the projected picture the bike's dash covers with its own strip, for the own map screen.
 * The same measures the dashboard designs use ([DashboardRenderer.VIS_BOTTOM], [DashboardRenderer.VIS_BOTTOM_RIGHT] on
 * the 800x416 picture), scaled to the height of the picture in pixels. Pure.
 */
object MapCover {
    private const val DESIGN_H = 416f

    /** Pixels covered at the bottom, left and centre. */
    fun bottomPx(pictureHeightPx: Int, pictureWidthPx: Int = 0): Int =
        if (TallLayout.isTall(pictureWidthPx, pictureHeightPx)) 0   // a portrait dash lays no strip over the picture
        else scaled(pictureHeightPx, DESIGN_H - DashboardRenderer.VIS_BOTTOM)

    /** Pixels covered at the bottom right, where the strip steps up for the dash's own speed readout. */
    fun bottomRightPx(pictureHeightPx: Int): Int = scaled(pictureHeightPx, DESIGN_H - DashboardRenderer.VIS_BOTTOM_RIGHT)

    private fun scaled(h: Int, coveredDesign: Float): Int =
        if (h <= 0) 0 else ceil(h * coveredDesign / DESIGN_H).toInt()
}
