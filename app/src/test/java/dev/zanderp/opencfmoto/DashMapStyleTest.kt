package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashMapStyleTest {
    @Test
    fun theStyleIsWhole() {
        for (night in listOf(false, true)) {
            val o = JSONObject(DashMapStyle.json(night))
            assertEquals(8, o.getInt("version"))
            val layers = o.getJSONArray("layers")
            val ids = (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
            assertEquals(ids.size, ids.toSet().size)
            assertEquals("ground", ids.first())
            // Every edge is under every road, and the names are over both.
            assertTrue(ids.filter { it.startsWith("edge-") }.maxOf { ids.indexOf(it) } < ids.filter { it.startsWith("road-") }.minOf { ids.indexOf(it) })
            assertTrue(ids.indexOf("road-motorway") < ids.indexOf("name-minor"))
            assertTrue(ids.none { "poi" in it || "3d" in it })
        }
    }

    @Test
    fun howMuchRoadIsSeenAtEachSpeed() {
        fun perPixel(z: Double) = 156_543.034 * Math.cos(Math.toRadians(41.4)) / Math.pow(2.0, z)
        val at40 = GpxNav.dashZoom(40f, 41.4)
        // Nobody near: the zoom of the speed. Three at up to 250 m: they fit. Far away: not beyond the motorway zoom.
        assertEquals(at40, GpxNav.groupZoom(at40, 41.4, 310, listOf(1500.0)), 1e-9)
        assertEquals(250.0, perPixel(GpxNav.groupZoom(at40, 41.4, 310, listOf(250.0, 100.0, 180.0, 700.0))) * 310 * 0.4, 1.0)
        assertEquals(GpxNav.dashZoom(110f, 41.4), GpxNav.groupZoom(at40, 41.4, 310, listOf(790.0)), 1e-9)
        assertEquals(at40, GpxNav.groupZoom(at40, 41.4, 310, listOf(20.0)), 1e-9)
        fun across(kmh: Float) = 800 * 156_543.034 * Math.cos(Math.toRadians(41.4)) / Math.pow(2.0, GpxNav.dashZoom(kmh, 41.4))
        assertEquals(450.0, across(0f), 1.0)
        assertEquals(450.0, across(20f), 1.0)
        assertEquals(900.0, across(65f), 2.0)
        assertEquals(1800.0, across(110f), 4.0)
        assertEquals(1800.0, across(180f), 4.0)
    }
}
