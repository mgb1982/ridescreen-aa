// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteCurvatureTest {
    private val mPerDegLat = 111_320.0

    private fun line(pts: List<Pair<Double, Double>>) =
        DoubleArray(pts.size) { pts[it].first } to DoubleArray(pts.size) { pts[it].second }

    private fun straightNorth(km: Double, vertexM: Double = 1000.0): List<Pair<Double, Double>> {
        val n = (km * 1000 / vertexM).toInt()
        return (0..n).map { 40.0 + it * vertexM / mPerDegLat to -3.0 }
    }

    /** Zigzag: each 200 m leg alternates +-30 deg around north. */
    private fun zigzag(legs: Int): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        var lat = 40.0
        var lon = -3.0
        out.add(lat to lon)
        for (i in 0 until legs) {
            val a = Math.toRadians(if (i % 2 == 0) 30.0 else -30.0)
            lat += 200.0 * Math.cos(a) / mPerDegLat
            lon += 200.0 * Math.sin(a) / (mPerDegLat * Math.cos(Math.toRadians(40.0)))
            out.add(lat to lon)
        }
        return out
    }

    @Test fun straightLineIsAboutZero() {
        val (la, lo) = line(straightNorth(10.0))
        assertEquals(0.0, RouteCurvature.score(la, lo), 1.0)
    }

    @Test fun zigzagMatchesKnownValue() {
        // 20 legs of 200 m = 4 km; 19 turns of 60 deg at the vertices => 1140 deg / 4 km = 285 deg/km.
        val (la, lo) = line(zigzag(20))
        assertEquals(285.0, RouteCurvature.score(la, lo), 15.0)
    }

    @Test fun shortRouteScoresZero() {
        val (la, lo) = line(zigzag(2)) // 400 m
        assertEquals(0.0, RouteCurvature.score(la, lo), 0.0)
    }

    @Test fun scoreDoesNotDependOnVertexDensity() {
        val coarse = line(straightNorth(5.0, 1000.0))
        val fine = line(straightNorth(5.0, 7.0))
        assertEquals(RouteCurvature.score(coarse.first, coarse.second), RouteCurvature.score(fine.first, fine.second), 1.0)
    }

    @Test fun resampleStepsEvery50m() {
        val (la, lo) = line(straightNorth(1.0))
        val pts = RouteCurvature.resample(la, lo, 50.0)
        assertEquals(21, pts.size)
    }

    @Test fun pickRespectsTimeCap() {
        // Third route is the curviest but 50 % slower: out. Second is within 30 %.
        val i = RouteCurvature.pickIndex(listOf(100.0, 125.0, 150.0), listOf(10.0, 200.0, 900.0))
        assertEquals(1, i)
    }

    @Test fun pickTieGoesToQuicker() {
        assertEquals(0, RouteCurvature.pickIndex(listOf(100.0, 110.0), listOf(100.0, 100.5)))
    }

    @Test fun pickEmptyOrMismatched() {
        assertNull(RouteCurvature.pickIndex(emptyList(), emptyList()))
        assertNull(RouteCurvature.pickIndex(listOf(1.0), emptyList()))
    }

    @Test fun twistScorePrefersCurvyRoute() {
        fun route(p: List<Pair<Double, Double>>, dur: Double) =
            OsrmRouter.Route(p.map { GpxPoint(it.first, it.second) }, 4000.0, dur)
        val straight = route(straightNorth(4.0), 240.0)
        val curvy = route(zigzag(20), 300.0)
        assertTrue(FunRoutePlanner.twistScore(curvy) > FunRoutePlanner.twistScore(straight))
        assertEquals(curvy, FunRoutePlanner.pickTwistiest(listOf(straight, curvy)))
        // Too slow (+50 %): not eligible.
        val slow = curvy.copy(durationSec = 360.0)
        assertEquals(straight, FunRoutePlanner.pickTwistiest(listOf(straight, slow)))
    }
}
