package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitCellsTest {
    private fun box(s: Double, w: Double, n: Double, e: Double) = OsmSpeedCameraProvider.BBox(s, w, n, e)

    @Test
    fun theCellsAnAreaTouches() {
        val index = LimitCells.index("""{"format":1,"cell":0.05,"cells":["827_43","827_42","828_43","-1_-3"]}""")
        assertEquals("827_43", index.name(41.385, 2.17))
        assertEquals("-1_-3", index.name(-0.01, -0.11))
        assertEquals(listOf("827_42", "827_43"), index.covering(box(41.36, 2.14, 41.39, 2.18)))
        // The centre is in a cell we do not publish: the area is not ours, however much of it touches one that is.
        assertTrue(index.covering(box(41.34, 2.21, 41.39, 2.28)).isEmpty())
    }

    @Test
    fun aRoadKeepsItsLimitsAndItsDirection() {
        val line = RouteCodec.encodeLine(listOf(41.38 to 2.15, 41.39 to 2.16))
        val ways = LimitCells.ways(
            """{"format":1,"ways":[
            [7,"primary","50",null,"30","yes",null,"${line.replace("\\", "\\\\")}"],
            [8,"motorway","120",null,null,null,null,"${line.replace("\\", "\\\\")}"],
            [9,"residential","ES:urban",null,null,null,null,""]]}""",
        )
        assertEquals(listOf(7L, 8L), ways.map { it.id })   // a road without a line is left out
        assertEquals(50.0, ways[0].forwardKmh!!, 0.0)
        assertEquals(30.0, ways[0].backwardKmh!!, 0.0)
        assertFalse(ways[0].allowsBackward)
        assertFalse(ways[1].allowsBackward)                // motorways only go forward
        assertEquals(41.39, ways[0].coordinates[1].latitude, 1e-5)
    }

    @Test
    fun aRoadInTwoCellsCountsOnceAndFarOnesAreLeftOut() {
        val near = RoadWay.of(1, listOf(SafetyPoint(41.38, 2.15), SafetyPoint(41.385, 2.155)), 50.0, 50.0)!!
        val far = RoadWay.of(2, listOf(SafetyPoint(41.45, 2.15), SafetyPoint(41.46, 2.155)), 50.0, 50.0)!!
        val tile = LimitCells.tile(box(41.36, 2.14, 41.40, 2.18), listOf(listOf(near, far), listOf(near)), 5.0)
        assertEquals(listOf(1L), tile.ways.map { it.id })
        assertTrue(tile.cameras.isEmpty())
    }

    @Test(expected = OsmError::class)
    fun anotherFormatIsRefused() { LimitCells.ways("""{"format":2,"ways":[]}""") }

    /** With RS_LIMITS=<folder of the generator> the real cells are read: every road of them has to come through. */
    @Test
    fun theRealCells() {
        val dir = System.getenv("RS_LIMITS")?.let { java.io.File(it) } ?: return
        val index = LimitCells.index(java.io.File(dir, "index.json").readText())
        var roads = 0; var withLimit = 0
        for (c in index.cells) for (w in LimitCells.ways(java.io.File(dir, "$c.json").readText())) {
            roads++; if (w.forwardKmh != null || w.backwardKmh != null) withLimit++
        }
        println("cells ${index.cells.size} roads $roads with limit $withLimit")
        assertTrue(withLimit > roads * 0.98)
        assertNull(null)
    }
}
