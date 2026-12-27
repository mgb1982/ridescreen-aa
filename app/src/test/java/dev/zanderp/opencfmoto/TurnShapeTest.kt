// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.aa.AapControlNav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class TurnShapeTest {
    /** A road of 100 m into a ring of [radius] m and 100 m out of it at [exit] degrees (0 straight on, 90 right), the whole turned by [turned]. */
    private class Ride(exit: Double, clockwise: Boolean, radius: Double = 18.0, turned: Double = 0.0, lat0: Double = 41.4) {
        val line = ArrayList<GpxPoint>()
        val enter: Int
        val leave: Int
        init {
            fun add(x: Double, y: Double) {
                val r = Math.toRadians(-turned)
                val e = x * cos(r) - y * sin(r); val n = x * sin(r) + y * cos(r)
                line += GpxPoint(lat0 + n / 111_195.0, 2.1 + e / (111_195.0 * cos(Math.toRadians(lat0))))
            }
            for (i in 0..4) add(0.0, -radius - 100 + i * 25.0)
            enter = line.lastIndex
            val sweep = Math.toRadians(if (clockwise) 180 + exit else 180 - exit)
            val n = (sweep * radius / 3).toInt().coerceAtLeast(2)
            for (i in 1..n) { val a = -PI / 2 + (if (clockwise) -1 else 1) * sweep * i / n; add(radius * cos(a), radius * sin(a)) }
            leave = line.lastIndex
            val out = Math.toRadians(90 - exit)
            for (i in 1..4) add((radius + i * 25) * cos(out), (radius + i * 25) * sin(out))
        }
        val cum = DoubleArray(line.size).also { for (i in 1 until line.size) it[i] = it[i - 1] + GpxNav.haversineM(line[i - 1].lat, line[i - 1].lon, line[i].lat, line[i].lon) }
        val shape get() = TurnShape.round(line, cum, enter, leave)
    }

    @Test fun theExitIsWhereItIsOnTheGround() {
        for (clockwise in listOf(false, true)) for (turned in listOf(0.0, 73.0, 181.0, 304.0)) for (exit in listOf(-120.0, -90.0, -45.0, 0.0, 45.0, 90.0, 120.0)) {
            val r = Ride(exit, clockwise, turned = turned).shape
            assertEquals("way round, exit $exit turned $turned", clockwise, r.clockwise)
            assertEquals("exit, clockwise $clockwise turned $turned", exit, r.exitDeg!!.toDouble(), 6.0)
        }
    }

    @Test fun aBigRingAndASmallOneReadTheSame() {
        for (radius in listOf(9.0, 40.0, 90.0)) {
            val r = Ride(-90.0, false, radius).shape
            assertEquals(false, r.clockwise); assertEquals(-90.0, r.exitDeg!!.toDouble(), 8.0)
        }
    }

    /** Back where one came from: the way round is almost the whole ring, never a short hop to the first exit. */
    @Test fun goingBackByTheRingIsTheLongWayRound() {
        assertEquals(180, Ride(-178.0, false).shape.exit(false))
        assertEquals(180, Ride(178.0, true).shape.exit(true))
        // The first exit, so sharp that it almost comes back: not a way back by the ring.
        assertEquals(135, Ride(165.0, false).shape.exit(false))
        assertEquals(-135, Ride(-165.0, true).shape.exit(true))
    }

    @Test fun theDrawnExitIsTheNearestOfTheEight() {
        fun e(deg: Float?, clockwise: Boolean? = false) = TurnShape.Round(deg, clockwise).exit(clockwise ?: false)
        assertEquals(0, e(-20f)); assertEquals(-45, e(-24f)); assertEquals(90, e(78f)); assertEquals(-90, e(-100f)); assertEquals(135, e(150f))
        assertEquals(180, e(180f, null)); assertEquals(180, e(-180f, null)); assertNull(e(null))
    }

    /** The bends just before and after the ring are not the road, nor is what lies beyond the manoeuvres next to it. */
    @Test fun theBendIntoTheRingDoesNotCount() {
        val m = 1 / 111_195.0
        fun line(vararg p: Pair<Double, Double>) = p.map { (e, n) -> GpxPoint(41.4 + n * m, 2.1 + e * m / cos(Math.toRadians(41.4))) }
        // From the south, 8 m bending to the right, a quarter of the ring and a bit, and north again.
        val l = line(0.0 to -120.0, 0.0 to -26.0, 5.0 to -18.0, 14.0 to -12.0, 18.0 to 0.0, 14.0 to 12.0, 5.0 to 18.0, 0.0 to 26.0, 0.0 to 120.0)
        val cum = DoubleArray(l.size).also { for (i in 1 until l.size) it[i] = it[i - 1] + GpxNav.haversineM(l[i - 1].lat, l[i - 1].lon, l[i].lat, l[i].lon) }
        assertEquals(0.0, TurnShape.round(l, cum, 2, 6).exitDeg!!.toDouble(), 6.0)
        // The manoeuvre before is 12 m away: only those metres are looked at.
        assertTrue(TurnShape.round(l, cum, 2, 6, before = 1).exitDeg!! < -20)
    }

    @Test fun aRouteThatEndsInTheRingHasNoExit() {
        val r = Ride(0.0, false)
        val s = TurnShape.round(r.line, r.cum, r.enter, null)
        assertNull(s.exitDeg); assertEquals(false, s.clockwise)
        assertEquals(TurnShape.Round(null, null), TurnShape.round(emptyList(), DoubleArray(0), 0, null))
    }

    @Test fun uturnByOneSideOrTheOther() {
        // Across the gap in the middle of the road: 90 degrees now, the other 90 at the other side.
        fun side(x: Double): Boolean? {
            val m = 1 / 111_195.0
            val line = listOf(0.0 to -200.0, 0.0 to -50.0, 0.0 to 0.0, x to 0.0, x to -200.0).map { (e, n) -> GpxPoint(7.9 + n * m, 98.3 + e * m / cos(Math.toRadians(7.9))) }
            val cum = DoubleArray(line.size).also { for (i in 1 until line.size) it[i] = it[i - 1] + GpxNav.haversineM(line[i - 1].lat, line[i - 1].lon, line[i].lat, line[i].lon) }
            return TurnShape.uturnToRight(line, cum, 2)
        }
        assertEquals(true, side(14.0)); assertEquals(false, side(-14.0))
        assertNull("folded on itself: the line does not tell", side(0.0))
    }

    @Test fun smallRoundaboutsGoByTheModifier() {
        assertEquals(-90f, TurnShape.small("left").exitDeg); assertEquals(90f, TurnShape.small("right").exitDeg)
        assertEquals(0f, TurnShape.small("straight").exitDeg); assertNull(TurnShape.small(null).exitDeg)
    }

    /** A roundabout too small to show its way round takes it from the others of the route. */
    @Test fun aClearRoundaboutSpeaksForTheRest() {
        val r = Ride(-90.0, true)
        fun step(type: String, i: Int, modifier: String? = null) = OsrmRouter.RouteStep(type, modifier, "", r.line[i].lat, r.line[i].lon, 50.0, null, null)
        val nav = GpxNav(GpxTrack("t", r.line, emptyList()), listOf(step("depart", 0), step("roundabout turn", 2, "right"), step("roundabout", r.enter),
            step("exit roundabout", r.leave), step("arrive", r.line.lastIndex)))
        assertEquals(TurnShape.Round(90f, true), nav.upcomingTurn(0)!!.round)
    }

    @Test fun theCueBringsIt() {
        val r = Ride(-90.0, true)
        fun step(type: String, i: Int, m: Double) = OsrmRouter.RouteStep(type, null, "", r.line[i].lat, r.line[i].lon, m, null, null)
        val nav = GpxNav(GpxTrack("t", r.line, emptyList()), listOf(step("depart", 0, r.cum[r.enter]), step("roundabout", r.enter, r.cum[r.leave] - r.cum[r.enter]),
            step("exit roundabout", r.leave, 100.0), step("arrive", r.line.lastIndex, 0.0)))
        val cue = nav.upcomingTurn(0)!!
        assertEquals(GpxNav.TurnDir.ROUNDABOUT, cue.dir)
        assertEquals(true, cue.round!!.clockwise); assertTrue(abs(cue.round!!.exitDeg!! + 90) < 8)
    }

    @Test fun countriesThatDriveOnTheLeft() {
        for (c in listOf("th", "GB", "my", "JP", "ie", "MT", "au", "ZA", "hk")) assertTrue(c, DrivingSide.leftIn(c))
        for (c in listOf("es", "FR", "cn", "tr", "US", "GR", "it", "", null)) assertFalse("$c", DrivingSide.leftIn(c))
    }

    @Test fun whatAndroidAutoSaysAboutTheWayRound() {
        val nav = AapControlNav()
        assertEquals(false, nav.wayRound("ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE")); assertEquals(true, nav.wayRound("ROUNDABOUT_ENTER_AND_EXIT_CW"))
        assertEquals(false, nav.wayRound("U_TURN_LEFT")); assertEquals(true, nav.wayRound("U_TURN_RIGHT")); assertNull(nav.wayRound("ROUNDABOUT_ENTER"))
    }
}
