// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

/**
 * A speed camera on the map, one picture for each kind, the same as in the iPhone app: a red disc with a camera (orange for a
 * mobile one), a blue disc with a gauge where the average speed is measured, and a small traffic light. They were dots.
 */
internal object CameraIcon {
    fun key(kind: SpeedCamera.Kind) = "cam|${kind.tag}"

    /** [radius] of the disc, in pixels. The place is the centre of the picture. */
    fun bitmap(kind: SpeedCamera.Kind, radius: Float): Bitmap {
        val u = radius / 12f   // the iPhone's drawing is in units of a disc of 12
        val side = (30 * u).toInt().coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(side / 2f, side / 2f)
        c.scale(u, u)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2f }
        if (kind == SpeedCamera.Kind.RED_LIGHT) {
            val body = RectF(-6f, -13f, 6f, 13f)
            c.drawRoundRect(body, 4f, 4f, p.apply { color = 0xF21F1F1F.toInt() })
            c.drawRoundRect(body, 4f, 4f, rim.apply { strokeWidth = 1.5f })
            intArrayOf(0xFFF2332E.toInt(), 0xFFFAB81A.toInt(), 0xFF33CC59.toInt()).forEachIndexed { i, lamp ->
                c.drawCircle(0f, -7.5f + i * 7.5f, 3f, p.apply { color = lamp })
            }
            return bmp
        }
        p.color = when (kind) {
            SpeedCamera.Kind.AVERAGE -> 0xFF216BDB.toInt()
            SpeedCamera.Kind.MOBILE -> 0xFFF2801F.toInt()
            else -> 0xFFDB2E29.toInt()
        }
        c.drawCircle(0f, 0f, 12f, p)
        c.drawCircle(0f, 0f, 12f, rim)
        p.color = Color.WHITE
        if (kind == SpeedCamera.Kind.AVERAGE) gauge(c) else camera(c, p)
        return bmp
    }

    private fun camera(c: Canvas, white: Paint) {
        // Body and viewfinder in one piece, with the lens cut out of it.
        val body = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRoundRect(RectF(-7.5f, -4f, 7.5f, 6f), 1.8f, 1.8f, Path.Direction.CW)
            addCircle(0f, 1f, 3.9f, Path.Direction.CW)
        }
        c.drawPath(body, white)
        c.drawPath(Path().apply { moveTo(-3.6f, -3.8f); lineTo(-2.2f, -6.4f); lineTo(2.2f, -6.4f); lineTo(3.6f, -3.8f); close() }, white)
        c.drawCircle(0f, 1f, 2.3f, white)
    }

    private fun gauge(c: Canvas) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND }
        c.drawArc(RectF(-7f, -6f, 7f, 8f), 150f, 240f, false, line)
        // The needle points to two thirds.
        val a = Math.toRadians(150.0 + 240.0 * 0.67)
        c.drawLine(0f, 1f, (5f * cos(a)).toFloat(), 1f + (5f * sin(a)).toFloat(), line.apply { strokeWidth = 2f })
        c.drawCircle(0f, 1f, 1.7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
    }
}
