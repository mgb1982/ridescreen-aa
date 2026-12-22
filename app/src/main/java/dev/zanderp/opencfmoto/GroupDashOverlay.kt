// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * A one-line banner ("Group: 4 · last one at 1.2 km") over the finished dashboard bitmap while a group ride is active.
 * The dashboard has no map to put riders on, so the group shows as text; with no group nothing is drawn.
 */
internal object GroupDashOverlay {
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 0, 0, 0) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }

    fun overlay(ctx: Context, bmp: Bitmap): Bitmap {
        val line = GroupRide.dashText(ctx) ?: return bmp
        draw(Canvas(bmp), bmp.width, bmp.height, line)
        return bmp
    }

    internal fun draw(c: Canvas, w: Int, h: Int, line: String) {
        // Visible zone of the dash: left block, above y = 326 (see ChronoOverlay).
        val tall = TallLayout.isTall(w, h)   // a portrait dash shows the whole picture
        val right = if (tall) w.toFloat() else minOf(w, DashboardRenderer.VIS_RIGHT_STEP_X.toInt()).toFloat()
        val bottom = if (tall) h.toFloat() else minOf(h.toFloat(), DashboardRenderer.VIS_BOTTOM)
        val cx = right / 2f
        text.textSize = 26f
        text.textSize *= DashLayout.fitScale(right - 60f, text.measureText(line))
        val half = minOf(text.measureText(line) / 2f + 22f, right / 2f - 8f)
        val top = bottom - 52f
        c.drawRoundRect(cx - half, top, cx + half, top + 40f, 20f, 20f, shade)
        val fm = text.fontMetrics
        c.drawText(line, cx, top + 20f - (fm.ascent + fm.descent) / 2f, text)
    }
}
