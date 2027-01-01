// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import kotlin.math.min

/** The arrow of a turn (see [ManeuverShape]). [byTheRight] is only for the U-turn. */
class ManeuverIcon private constructor(shape: ManeuverShape?) : Drawable() {
    constructor(dir: GpxNav.TurnDir, byTheRight: Boolean = false) : this(ManeuverShape.of(dir, byTheRight))

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = ManeuverShape.WAY_WIDTH; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.ROUND
    }
    private val rest = Paint(line).apply { strokeWidth = ManeuverShape.REST_WIDTH }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val way = Path()
    private val other = Path()
    private val head = Path()

    init {
        shape?.let { s ->
            trace(s.way, way)
            s.rest?.let { trace(it, other) }
            head.moveTo(s.head[0], s.head[1]); head.lineTo(s.head[2], s.head[3]); head.lineTo(s.head[4], s.head[5]); head.close()
        }
    }

    private fun trace(text: String, path: Path) = ManeuverShape.commands(text).forEach { (c, v) ->
        when (c) {
            'M' -> path.moveTo(v[0], v[1])
            'L' -> path.lineTo(v[0], v[1])
            'Q' -> path.quadTo(v[0], v[1], v[2], v[3])
            'C' -> path.cubicTo(v[0], v[1], v[2], v[3], v[4], v[5])
        }
    }

    override fun draw(canvas: Canvas) {
        val side = min(bounds.width(), bounds.height()).toFloat()
        canvas.save()
        canvas.translate(bounds.exactCenterX() - side / 2, bounds.exactCenterY() - side / 2)
        canvas.scale(side, side)
        rest.alpha = (line.alpha * ManeuverShape.REST_ALPHA).toInt()
        canvas.drawPath(other, rest)
        canvas.drawPath(way, line)
        canvas.drawPath(head, fill)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { line.alpha = alpha; fill.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { listOf(line, rest, fill).forEach { it.colorFilter = filter }; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** One of the arrows of a lane ([ManeuverShape.lane]). */
        fun lane(deg: Int): ManeuverIcon = ManeuverIcon(ManeuverShape.lane(deg))

        /** The icon of a turn, whichever it is: the one drawn here, the roundabout's own, or the flag of the destination. */
        fun of(context: Context, dir: GpxNav.TurnDir, round: TurnShape.Round?, uturnToRight: Boolean?): Drawable? {
            val left = DrivingSide.isLeft(context)
            return when (dir) {
                GpxNav.TurnDir.ROUNDABOUT -> (round?.clockwise ?: left).let { RoundaboutIcon(round?.exit(it), it) }
                GpxNav.TurnDir.ARRIVE -> context.getDrawable(R.drawable.ic_man_arrive)
                else -> ManeuverIcon(dir, uturnToRight ?: left)
            }
        }
    }
}

/**
 * The lanes of a turn, left to right, as painted on the road: the good ones framed and bright, the others dim. They were a
 * line of letters with only the good ones, which said "go to the right" but not how many lanes there were. The arrows of one
 * lane share their trunk, and the one to follow goes on top.
 */
class LaneRow(val lanes: List<OsrmRouter.Lane>, private val turn: GpxNav.TurnDir, private val cell: Int, private val leftHand: Boolean) : Drawable() {
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFB74D.toInt(); style = Paint.Style.STROKE; strokeWidth = cell * 0.06f }
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFB74D }

    override fun getIntrinsicWidth(): Int = cell * lanes.size
    override fun getIntrinsicHeight(): Int = (cell * 1.15f).toInt()

    override fun draw(canvas: Canvas) {
        val h = bounds.height().toFloat()
        lanes.forEachIndexed { i, lane ->
            val x = bounds.left + i * cell.toFloat()
            val gap = cell * 0.07f
            if (lane.valid) {
                val r = cell * 0.16f
                canvas.drawRoundRect(x + gap, bounds.top + gap, x + cell - gap, bounds.top + h - gap, r, r, ground)
                canvas.drawRoundRect(x + gap, bounds.top + gap, x + cell - gap, bounds.top + h - gap, r, r, frame)
            }
            val arrows = laneArrows(lane, turn, leftHand)
            // As big as they fit (a turn on its own leaves the top empty), in the middle and with every trunk at the same height.
            val box = ManeuverShape.bounds(arrows.map { ManeuverShape.lane(it.first) })
            val room = cell * 0.68f
            val side = room * minOf(1.35f, 1 / (box[2] - box[0]), 1 / (1 - box[1]))
            val left = x + cell / 2f - (box[0] + box[2]) / 2 * side
            val foot = bounds.top + (h + room) / 2
            for ((deg, bright) in arrows) ManeuverIcon.lane(deg).also {
                it.alpha = if (bright) 255 else 105
                it.setBounds(left.toInt(), (foot - side).toInt(), (left + side).toInt(), foot.toInt())
            }.draw(canvas)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The arrows of [lane], clockwise from straight on as [ManeuverShape.lane] wants them, and whether each is a bright one; those go last, on
 * top. Of a lane that is good for the turn and for going on, only the arrow of the turn is. [leftHand]: where people drive on the
 * left, they turn round by the right.
 */
internal fun laneArrows(lane: OsrmRouter.Lane, turn: GpxNav.TurnDir, leftHand: Boolean): List<Pair<Int, Boolean>> {
    fun degrees(d: GpxNav.TurnDir): Int = when (d) {
        GpxNav.TurnDir.SLIGHT_LEFT -> -45
        GpxNav.TurnDir.LEFT -> -90
        GpxNav.TurnDir.SHARP_LEFT -> -135
        GpxNav.TurnDir.SLIGHT_RIGHT -> 45
        GpxNav.TurnDir.RIGHT -> 90
        GpxNav.TurnDir.SHARP_RIGHT -> 135
        GpxNav.TurnDir.UTURN -> if (leftHand) 180 else -180
        else -> 0
    }
    fun side(d: GpxNav.TurnDir): Int = when {
        d == GpxNav.TurnDir.UTURN -> if (leftHand) 1 else -1
        d.name.endsWith("LEFT") -> -1
        d.name.endsWith("RIGHT") -> 1
        else -> 0
    }
    val dirs = lane.indications.mapNotNull(GpxNav::laneDir).distinct().ifEmpty { listOf(GpxNav.TurnDir.STRAIGHT) }
    val mine = lane.wanted?.let { w -> dirs.filter { it == GpxNav.laneDir(w) } }
        ?: dirs.filter { it == turn }.ifEmpty { dirs.filter { side(it) == side(turn) } }.ifEmpty { dirs }
    return dirs.sortedBy { it in mine }.map { degrees(it) to (lane.valid && it in mine) }
}
