// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What a roundabout or a U-turn looks like on the ground, read from the route's own line, so it is the same with every route
 * service: none gives all of it, and OSRM's `driving_side` says "right" in Thailand. No Android here (unit-tested).
 */
object TurnShape {
    /**
     * [exitDeg]: where the road out points, seen from the road in: 0 straight on, 90 to the right, -90 to the left; null when it is
     * not known. [clockwise]: which way the traffic goes round (clockwise where people drive on the left); null when it is not known.
     */
    data class Round(val exitDeg: Float?, val clockwise: Boolean?) {
        /** The nearest of the eight exits that are drawn: -135, -90 ... 135, and 180 for back where one came from; null when not known. */
        fun exit(clockwise: Boolean): Int? {
            val e = exitDeg ?: return null
            // Past the last exit: either all the way round (back) or, the other way, a very sharp first exit.
            if (abs(e) >= 157.5f) return if ((e > 0) == clockwise || this.clockwise == null) 180 else if (e > 0) 135 else -135
            return (e / 45).roundToInt() * 45
        }
    }

    /** The road in and the road out are measured from here to there (m from the ring): nearer, they already bend into it. */
    private const val NEAR_M = 10.0
    private const val FAR_M = 45.0
    private const val SAMPLE_M = 4.0

    /**
     * [enter] and [leave]: points of the line where the ring begins and ends; [leave] null when the route ends inside.
     * [before] and [after]: those of the manoeuvres on either side; the roads are not measured beyond them.
     */
    fun round(line: List<GpxPoint>, cum: DoubleArray, enter: Int, leave: Int?, before: Int = 0, after: Int = line.lastIndex): Round {
        if (line.size < 3 || enter !in line.indices) return Round(null, null)
        val a = cum[enter]
        val b = cum[leave?.takeIf { it in line.indices && it >= enter } ?: line.lastIndex]
        val roadIn = road(line, cum, (a - FAR_M).coerceAtLeast(cum[before.coerceIn(0, enter)]), a, a - NEAR_M, fromRing = false)
        val atRing = if (a < 3) null else bearing(at(line, cum, a - 25), line[enter])
        // Inside the ring: how much the line bends on the way round, and which way it bends on entering.
        val n = ((b - a) / SAMPLE_M).toInt().coerceIn(2, 200)
        val ring = (0..n).map { at(line, cum, a + (b - a) * it / n) }.zipWithNext()
            .filter { (p, q) -> GpxNav.haversineM(p.lat, p.lon, q.lat, q.lon) > 0.5 }.map { (p, q) -> bearing(p, q) }
        val arc = ring.zipWithNext().sumOf { (p, q) -> turn(p, q).toDouble() }
        val entry = if (atRing == null || ring.isEmpty()) 0f else turn(atRing, ring[0])
        val clockwise = when {
            abs(arc) >= 25 -> arc > 0
            abs(entry) >= 15 -> entry < 0
            else -> null
        }
        if (roadIn == null || leave == null) return Round(null, clockwise)
        val roadOut = road(line, cum, b, (b + FAR_M).coerceAtMost(cum[after.coerceIn(leave.coerceAtMost(line.lastIndex), line.lastIndex)]), b + NEAR_M, fromRing = true)
            ?: return Round(null, clockwise)
        var exit = turn(roadIn, roadOut)
        // Almost back where one came from: the sign says little there, the length of the way round decides.
        when (clockwise) {
            false -> if (exit > 90 && arc < -150) exit -= 360f else if (exit < -120 && arc > -60) exit += 360f
            true -> if (exit < -90 && arc > 150) exit += 360f else if (exit > 120 && arc < 60) exit -= 360f
            null -> {}
        }
        return Round(exit, clockwise)
    }

    /** OSRM's "roundabout turn": so small that it is a plain turn, and the modifier says which. */
    fun small(modifier: String?): Round = Round(
        when (modifier?.lowercase()) {
            "left" -> -90f
            "right" -> 90f
            "slight left" -> -45f
            "slight right" -> 45f
            "sharp left" -> -135f
            "sharp right" -> 135f
            "uturn" -> 180f
            "straight" -> 0f
            else -> null
        },
        null,
    )

    /** Does the U-turn at [index] go round by the right? Null when the line folds back on itself and does not tell. */
    fun uturnToRight(line: List<GpxPoint>, cum: DoubleArray, index: Int): Boolean? {
        if (index <= 0 || index >= line.lastIndex) return null
        val p = line[index]
        val d = turn(bearing(at(line, cum, cum[index] - 12), p), bearing(p, at(line, cum, cum[index] + 12)))
        return if (abs(d) in 30f..165f) d > 0 else null
    }

    /** Course of the road between [from] and [to], leaving out what is nearer to the ring than [clear] when enough is left. */
    private fun road(line: List<GpxPoint>, cum: DoubleArray, from: Double, to: Double, clear: Double, fromRing: Boolean): Float? {
        val s = if (fromRing && to - clear >= 10) clear else from
        val e = if (!fromRing && clear - from >= 10) clear else to
        return if (e - s < 3) null else bearing(at(line, cum, s), at(line, cum, e))
    }

    private fun turn(from: Float, to: Float): Float = GpxNav.normalizeDelta(to - from)

    private fun bearing(a: GpxPoint, b: GpxPoint): Float = GpxNav.bearingDeg(a.lat, a.lon, b.lat, b.lon)

    /** The point [m] metres along the line. */
    private fun at(line: List<GpxPoint>, cum: DoubleArray, m: Double): GpxPoint {
        val want = m.coerceIn(0.0, cum.last())
        var i = cum.binarySearch(want).let { if (it >= 0) it else -it - 2 }.coerceIn(0, line.size - 2)
        while (i > 0 && cum[i] > want) i--
        val leg = cum[i + 1] - cum[i]
        val t = if (leg <= 0) 0.0 else ((want - cum[i]) / leg).coerceIn(0.0, 1.0)
        return GpxPoint(line[i].lat + t * (line[i + 1].lat - line[i].lat), line[i].lon + t * (line[i + 1].lon - line[i].lon))
    }
}
