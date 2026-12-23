// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OverpassClientTest {
    @Test
    fun parseMaxspeedKmh() {
        assertEquals(50, OverpassClient.parseMaxspeedKmh("50"))
        assertEquals(50, OverpassClient.parseMaxspeedKmh("50 km/h"))
        assertEquals(80, OverpassClient.parseMaxspeedKmh("50 mph"))
        assertNull(OverpassClient.parseMaxspeedKmh("none"))
    }

    @Test
    fun formatLimitUnits() {
        val lim = OverpassClient.SpeedLimit(100, "100")
        assertEquals("100", OverpassClient.formatLimit(lim, MapUnits.METRIC))
        assertEquals("62", OverpassClient.formatLimit(lim, MapUnits.IMPERIAL))
    }

    @Test
    fun speedCellSharedBySameGrid() {
        assertEquals(OverpassClient.cellIndex(40.4101), OverpassClient.cellIndex(40.4120))
        assertEquals(false, OverpassClient.cellIndex(40.4101) == OverpassClient.cellIndex(40.4151))
        val c = OverpassClient.cellCentre(OverpassClient.cellIndex(40.4101))
        assertEquals(true, kotlin.math.abs(c - 40.4101) <= 0.0025)
    }

    @Test
    fun nearestLimitUsesExactPosition() {
        val near = OverpassClient.SpeedWay("50", doubleArrayOf(40.0000, 40.0010), doubleArrayOf(-3.0, -3.0))
        val far = OverpassClient.SpeedWay("90", doubleArrayOf(40.0000, 40.0010), doubleArrayOf(-2.9990, -2.9990))
        val ways = listOf(far, near)
        assertEquals(50, OverpassClient.nearestLimit(ways, 40.0005, -3.0001, 25).kmh)
        assertEquals(90, OverpassClient.nearestLimit(ways, 40.0005, -2.9991, 25).kmh)
        assertNull(OverpassClient.nearestLimit(ways, 40.0005, -2.9995, 25).kmh)
    }

    @Test
    fun corridorHelpers() {
        val line = (0..1000).map { GpxPoint(lat = 40.0 + it * 0.001, lon = -3.0) }
        val d = OverpassClient.decimateByDistance(line, 120)
        assertEquals(true, d.size in 100..120)
        assertEquals(line.first(), d.first())
        assertEquals(line.last(), d.last())
        val places = listOf(
            MapPlace("late", 40.9, -3.0),
            MapPlace("early", 40.1, -3.0),
            MapPlace("mid", 40.5, -3.0),
        )
        assertEquals(listOf("early", "mid", "late"), OverpassClient.sortAlongRoute(d, places).map { it.name })
        assertEquals(listOf(1, 5, 10), OverpassClient.spreadAlongRoute((1..10).toList(), 3))
        assertEquals(listOf(1, 2), OverpassClient.spreadAlongRoute(listOf(1, 2), 5))
    }
}
