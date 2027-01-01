// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** What there is on the road, drawn as its road sign: a triangle, and for a closed road the sign of no entry. */
object RoadEventIcon {
    enum class Look(val key: String) {
        CLOSED("road|closed"), ACCIDENT("road|accident"), JAM("road|jam"), WORKS("road|works"), SNOW("road|snow"), HAZARD("road|hazard")
    }

    fun look(e: RoadEventAhead): Look = when {
        e.blocks -> Look.CLOSED
        else -> when (e.event.kind) {
            RoadEvent.Kind.ACCIDENT -> Look.ACCIDENT
            RoadEvent.Kind.JAM -> Look.JAM
            RoadEvent.Kind.WORKS -> Look.WORKS
            RoadEvent.Kind.SNOW -> Look.SNOW
            RoadEvent.Kind.HAZARD, RoadEvent.Kind.WEATHER -> Look.HAZARD
        }
    }

    /** As big as a camera of the same [radius] ([CameraIcon]). The place is the centre of the picture. */
    fun bitmap(look: Look, radius: Float): Bitmap {
        val u = radius / 12f
        val side = (30 * u).toInt().coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(side / 2f, side / 2f)
        c.scale(u, u)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        if (look == Look.CLOSED) {
            c.drawCircle(0f, 0f, 13f, fill.apply { color = Color.WHITE })
            c.drawCircle(0f, 0f, 11.6f, fill.apply { color = RED })
            c.drawRoundRect(RectF(-8f, -2.4f, 8f, 2.4f), 0.8f, 0.8f, fill.apply { color = Color.WHITE })
            return bmp
        }
        val triangle = Path().apply { moveTo(0f, -11.5f); lineTo(12.5f, 10f); lineTo(-12.5f, 10f); close() }
        val round = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND }
        c.drawPath(triangle, round.apply { color = RED; strokeWidth = 3.4f })
        val inner = Path().apply { moveTo(0f, -7.6f); lineTo(9.2f, 8.2f); lineTo(-9.2f, 8.2f); close() }
        // Works have a yellow ground on the road too.
        c.drawPath(inner, round.apply { color = if (look == Look.WORKS) YELLOW else Color.WHITE; strokeWidth = 1f })
        fill.color = INK
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; style = Paint.Style.STROKE; strokeWidth = 1.7f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        when (look) {
            Look.WORKS -> {
                // Somebody digging: head, back, arms with the shovel, legs, and the heap.
                c.drawCircle(-1.6f, -3.2f, 1.5f, fill)
                c.drawPath(Path().apply { moveTo(-2.2f, -1.2f); lineTo(-3f, 2.8f); lineTo(-4.6f, 7.2f); moveTo(-3f, 2.8f); lineTo(-0.9f, 7.2f) }, line)
                c.drawLine(-2.2f, -0.4f, 1.2f, 2.2f, line.apply { strokeWidth = 1.4f })
                c.drawLine(-0.6f, 0f, 3.2f, 5f, line)
                c.drawPath(Path().apply { moveTo(1.9f, 8f); quadTo(4.8f, 2.4f, 7.4f, 8f); close() }, fill)
            }
            Look.JAM -> {
                // Three cars, one behind another.
                for (y in floatArrayOf(-3.6f, 1f, 5.6f)) {
                    val w = 2.1f + (y + 3.6f) * 0.17f
                    c.drawRoundRect(RectF(-w, y - 1.2f, w, y + 1.5f), 0.9f, 0.9f, fill)
                    c.drawRoundRect(RectF(-w * 0.68f, y - 2.4f, w * 0.68f, y), 0.7f, 0.7f, fill)
                }
            }
            Look.ACCIDENT -> {
                // Two cars, one into the other.
                c.drawRoundRect(RectF(-7.4f, 3f, -0.8f, 6.4f), 1f, 1f, fill)
                c.drawRoundRect(RectF(-6f, 0.9f, -2.2f, 4f), 1f, 1f, fill)
                c.save(); c.rotate(-24f, 3.6f, 4f)
                c.drawRoundRect(RectF(0.6f, 2.8f, 7f, 6.2f), 1f, 1f, fill)
                c.drawRoundRect(RectF(2f, 0.8f, 5.6f, 4f), 1f, 1f, fill)
                c.restore()
                for ((x, y) in listOf(-1.6f to -3.4f, 0.4f to -4.6f, 2.2f to -3.2f)) c.drawLine(0f, 0f, x, y, line.apply { strokeWidth = 1.1f })
            }
            Look.SNOW -> {
                c.translate(0f, 2.4f)
                for (a in 0 until 3) {
                    c.save(); c.rotate(a * 60f)
                    c.drawLine(0f, -5f, 0f, 5f, line.apply { strokeWidth = 1.3f })
                    for (s in intArrayOf(-1, 1)) { c.drawLine(0f, s * 3.2f, -1.6f, s * 4.8f, line); c.drawLine(0f, s * 3.2f, 1.6f, s * 4.8f, line) }
                    c.restore()
                }
            }
            else -> {
                c.drawRoundRect(RectF(-1.35f, -4.6f, 1.35f, 3.2f), 1.2f, 1.2f, fill)
                c.drawCircle(0f, 6f, 1.6f, fill)
            }
        }
        return bmp
    }

    private const val RED = 0xFFDB2E29.toInt()
    private const val YELLOW = 0xFFFFD21F.toInt()
    private const val INK = 0xFF1F1F1F.toInt()
}
