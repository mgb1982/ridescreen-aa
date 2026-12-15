// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.max

/**
 * The picture of one rider on a map: a coloured circle with the initials in it and the distance under it. A rider with no
 * recent signal is grey. The circle is at the centre of the bitmap (transparent padding above balances the label), so a map
 * can anchor the icon at its centre on both the MapLibre phone map and the osmdroid dash map.
 */
internal object GroupMarkIcon {
    const val LOST_GREY = 0xFF8A8F98.toInt()

    /** Text under the circle: the distance, with " +N" on the last rider when more are not drawn. */
    fun label(ctx: Context, mark: GroupMark, more: Int, isLast: Boolean): String {
        val d = GroupRideLogic.distanceText(mark.distanceMeters, Fmt.imperial(ctx))
        return if (isLast && more > 0) "$d  +$more" else d
    }

    /**
     * On the dash, with a design beside the map that lists the riders and their distances, the marks go without: one
     * rider's distance covered the next one's circle (seen on 15 Dec 2026).
     */
    fun dashLabel(ctx: Context, mark: GroupMark, more: Int, isLast: Boolean): String =
        if (DashOnMap.windowed) "" else label(ctx, mark, more, isLast)

    /** Key that changes whenever the picture would: lets a map reuse an image it already has. */
    fun key(mark: GroupMark, label: String) = "grp|${if (mark.lost) "lost" else mark.colour.toString(16)}|${mark.initials}|$label"

    /** [dash]: for the bike's dash, whose pixels are read from a metre away: bigger, and one bitmap pixel is one dash pixel. */
    fun bitmap(ctx: Context, mark: GroupMark, label: String, dash: Boolean = false): Bitmap {
        val dp = if (dash) 1.4f else ctx.resources.displayMetrics.density
        val r = 15f * dp
        val labelSize = 11f * dp
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = labelSize; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
        }
        val textW = labelPaint.measureText(label)
        val labelH = labelSize * 1.5f
        val w = max(2 * r + 6 * dp, textW + 10 * dp).toInt()
        val half = r + labelH + 3 * dp
        val h = (2 * half).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (dash) bmp.density = android.util.DisplayMetrics.DENSITY_DEFAULT
        val c = Canvas(bmp)
        val cx = w / 2f
        val cy = h / 2f
        val fill = if (mark.lost) LOST_GREY else mark.colour
        c.drawCircle(cx, cy, r + 2 * dp, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        val ini = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
            textSize = if (mark.initials.codePointCount(0, mark.initials.length) > 1) r * 0.95f else r * 1.15f
        }
        val fm = ini.fontMetrics
        c.drawText(mark.initials, cx, cy - (fm.ascent + fm.descent) / 2f, ini)
        if (label.isEmpty()) return bmp
        val ly = cy + r + 3 * dp + labelSize
        val halo = Paint(labelPaint).apply { style = Paint.Style.STROKE; strokeWidth = 3f * dp; color = Color.WHITE }
        c.drawText(label, cx, ly, halo)
        c.drawText(label, cx, ly, labelPaint.apply { color = if (mark.lost) 0xFF5A5F66.toInt() else 0xFF1A1A1A.toInt() })
        return bmp
    }
}
