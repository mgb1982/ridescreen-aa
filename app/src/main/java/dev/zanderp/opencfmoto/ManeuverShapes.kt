// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.cos
import kotlin.math.sin

/**
 * The arrows of the turns, in a square of side 1: the way to take ([way], with its [head]) and, where another road is the
 * whole point (an exit, a fork, a merge), that road, drawn thin and dim ([rest]). Until now a fork was a Y with both arms the
 * same and a merge an H, whichever the side (ride of 31 Dec 2026). The same drawings as in the iPhone app; those of the
 * roundabouts are in [RoundaboutIcon]. Plain text on purpose ("M x y L x y Q x y x y"): no Android here (unit-tested).
 */
class ManeuverShape(val way: String, val rest: String?, val head: FloatArray) {
    companion object {
        const val WAY_WIDTH = 0.14f
        const val REST_WIDTH = 0.10f
        const val REST_ALPHA = 0.42f
        private const val HEAD_LONG = 0.28f
        private const val HEAD_HALF = 0.19f

        /** The drawing of a turn to the right (or with no side); the one to the left is its mirror image. Null: it has another icon. */
        private fun right(dir: GpxNav.TurnDir): ManeuverShape? = when (dir) {
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> arrow("M 0.5 0.95", 0.5f, 0.04f, 0f)
            GpxNav.TurnDir.SLIGHT_RIGHT -> bend(0.33f, 0.52f, 45f, 0.56f)
            GpxNav.TurnDir.RIGHT -> bend(0.28f, 0.36f, 90f, 0.66f)
            GpxNav.TurnDir.SHARP_RIGHT -> bend(0.28f, 0.17f, 135f, 0.74f)
            GpxNav.TurnDir.UTURN -> arrow("M 0.3 0.95 L 0.3 0.38 Q 0.3 0.14 0.51 0.14 Q 0.72 0.14 0.72 0.38", 0.72f, 0.82f, 180f)
            // One road opens in two: the arm to take and, dim, the other.
            GpxNav.TurnDir.FORK_RIGHT -> arrow("M 0.5 0.95 L 0.5 0.66 Q 0.5 0.5 0.62 0.38", 0.85f, 0.08f, 37f, rest = "M 0.47 0.56 Q 0.44 0.46 0.35 0.36 L 0.17 0.14")
            // The road goes straight on and the exit leaves it.
            GpxNav.TurnDir.EXIT_RIGHT -> arrow("M 0.3 0.95 L 0.3 0.74 Q 0.3 0.58 0.44 0.47", 0.9f, 0.13f, 53f, rest = "M 0.3 0.55 L 0.3 0.05")
            // One comes in from the left and joins the road that runs at the right.
            GpxNav.TurnDir.MERGE_RIGHT -> arrow("M 0.18 0.95 L 0.18 0.86 Q 0.18 0.75 0.36 0.64 Q 0.66 0.46 0.66 0.34", 0.66f, 0.04f, 0f, rest = "M 0.66 0.95 L 0.66 0.5")
            else -> null
        }

        private val MIRRORED = mapOf(
            GpxNav.TurnDir.LEFT to GpxNav.TurnDir.RIGHT, GpxNav.TurnDir.SLIGHT_LEFT to GpxNav.TurnDir.SLIGHT_RIGHT,
            GpxNav.TurnDir.SHARP_LEFT to GpxNav.TurnDir.SHARP_RIGHT, GpxNav.TurnDir.FORK_LEFT to GpxNav.TurnDir.FORK_RIGHT,
            GpxNav.TurnDir.EXIT_LEFT to GpxNav.TurnDir.EXIT_RIGHT, GpxNav.TurnDir.MERGE_LEFT to GpxNav.TurnDir.MERGE_RIGHT,
        )

        /** [byTheRight]: a U-turn goes round by the right, as where people drive on the left. */
        fun of(dir: GpxNav.TurnDir, byTheRight: Boolean = false): ManeuverShape? {
            if (dir == GpxNav.TurnDir.UTURN) return right(dir)?.let { if (byTheRight) it else it.mirrored() }
            return MIRRORED[dir]?.let { right(it)?.mirrored() } ?: right(dir)
        }

        /** Up along [x], round the corner at [y] and out at [deg] (clockwise from straight on) for [out]. */
        private fun bend(x: Float, y: Float, deg: Float, out: Float): ManeuverShape {
            val dx = sin(Math.toRadians(deg.toDouble())).toFloat(); val dy = -cos(Math.toRadians(deg.toDouble())).toFloat()
            val r = 0.16f
            return arrow("M $x 0.95 L $x ${y + r} Q $x $y ${x + dx * r} ${y + dy * r}", x + dx * out, y + dy * out, deg)
        }

        /** [line] goes on to the head, whose tip is at [tipX], [tipY] looking towards [deg]. */
        private fun arrow(line: String, tipX: Float, tipY: Float, deg: Float, rest: String? = null): ManeuverShape {
            val dx = sin(Math.toRadians(deg.toDouble())).toFloat(); val dy = -cos(Math.toRadians(deg.toDouble())).toFloat()
            val bx = tipX - dx * HEAD_LONG; val by = tipY - dy * HEAD_LONG
            return ManeuverShape(
                "$line L ${bx + dx * 0.02f} ${by + dy * 0.02f}", rest,
                floatArrayOf(tipX, tipY, bx - dy * HEAD_HALF, by + dx * HEAD_HALF, bx + dy * HEAD_HALF, by - dx * HEAD_HALF),
            )
        }

        /** The commands of a line, one by one: the letter and its numbers. */
        fun commands(line: String): List<Pair<Char, FloatArray>> {
            val out = ArrayList<Pair<Char, FloatArray>>()
            val parts = line.trim().split(' ')
            var i = 0
            while (i < parts.size) {
                val c = parts[i][0]
                val n = if (c == 'Q') 4 else 2
                out.add(c to FloatArray(n) { parts[i + 1 + it].toFloat() })
                i += 1 + n
            }
            return out
        }

        private fun flip(line: String): String = commands(line).joinToString(" ") { (c, v) ->
            "$c " + v.mapIndexed { k, f -> if (k % 2 == 0) 1 - f else f }.joinToString(" ")
        }
    }

    fun mirrored(): ManeuverShape = ManeuverShape(flip(way), rest?.let(::flip), FloatArray(head.size) { if (it % 2 == 0) 1 - head[it] else head[it] })
}
