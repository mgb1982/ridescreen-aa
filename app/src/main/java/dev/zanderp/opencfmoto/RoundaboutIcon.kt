// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The banner's icon for a roundabout: the way through, from the road in (always from below) round to the road out, where it
 * really is, and the rest of the ring thin and dim. The same drawing as in the iPhone app, in a square of side 1.
 * [exit]: one of the eight of [TurnShape.Round.exit]; null when it is not known (then only the way round is shown).
 */
class RoundaboutIcon(val exit: Int?, val clockwise: Boolean) : Drawable() {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 0.12f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val rest = Paint(line).apply { strokeWidth = 0.07f; strokeCap = Paint.Cap.BUTT }
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val way = Path()
    private val ring = Path()
    private val arrow = Path()

    init {
        // Drawn going round anticlockwise; the other way is its mirror image, with the exit mirrored first. Degrees from above, clockwise.
        when (exit) {
            null -> {
                way.moveTo(0.5f, 0.94f)
                arc(way, 0.38f, 0.27f, 180f, -78f)
                arc(ring, 0.38f, 0.27f, -132f, -162f)
                head(x(0.29f, -128f), y(0.38f, 0.29f, -128f), 170f)
            }
            180 -> {
                // The road in and the road out, side by side.
                way.moveTo(0.66f, 0.94f)
                arc(way, 0.5f, R, 110f, -110f)
                way.lineTo(0.34f, 0.76f)
                arc(ring, 0.5f, R, -128f, -232f)
                head(0.34f, 0.98f, 180f)
            }
            else -> {
                val out = (if (clockwise) -exit else exit).toFloat()
                way.moveTo(0.5f, 0.94f)
                arc(way, 0.5f, R, 180f, out)
                way.lineTo(x(0.29f, out), y(0.5f, 0.29f, out))
                arc(ring, 0.5f, R, out - 20, -160f)
                head(x(0.5f, out), y(0.5f, 0.5f, out), out)
            }
        }
    }

    private fun arc(path: Path, cy: Float, r: Float, from: Float, to: Float) =
        path.arcTo(RectF(0.5f - r, cy - r, 0.5f + r, cy + r), from - 90, to - from, path === ring)

    private fun x(r: Float, deg: Float): Float = 0.5f + r * sin(Math.toRadians(deg.toDouble())).toFloat()
    private fun y(cy: Float, r: Float, deg: Float): Float = cy - r * cos(Math.toRadians(deg.toDouble())).toFloat()

    private fun head(tipX: Float, tipY: Float, towards: Float) {
        val dx = sin(Math.toRadians(towards.toDouble())).toFloat(); val dy = -cos(Math.toRadians(towards.toDouble())).toFloat()
        arrow.moveTo(tipX, tipY)
        arrow.lineTo(tipX - dx * 0.26f - dy * 0.18f, tipY - dy * 0.26f + dx * 0.18f)
        arrow.lineTo(tipX - dx * 0.26f + dy * 0.18f, tipY - dy * 0.26f - dx * 0.18f)
        arrow.close()
    }

    override fun draw(canvas: Canvas) {
        val side = min(bounds.width(), bounds.height()).toFloat()
        canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        canvas.scale(if (clockwise) -side else side, side)
        canvas.translate(-0.5f, -0.5f)
        rest.alpha = line.alpha * 115 / 255
        canvas.drawPath(ring, rest)
        canvas.drawPath(way, line)
        canvas.drawPath(arrow, head)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { line.alpha = alpha; head.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { listOf(line, rest, head).forEach { it.colorFilter = filter }; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object { const val R = 0.17f }
}
