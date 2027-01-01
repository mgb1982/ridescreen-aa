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

    @Test
    fun spainIsAtTheTopAndEveryOtherCountryInItsFolder() {
        assertEquals("IT", LimitCells.folder("it"))
        for (other in listOf(null, "ES", "es", "", "ITA", "..", "1T")) assertNull(LimitCells.folder(other))
    }

    /** The rider's country first and then Spain's; a country without files is asked about once a day. */
    @Test
    fun theCellsOfTheRidersCountryComeFirstAndThenSpains() {
        val line = RouteCodec.encodeLine(listOf(41.371 to 2.151, 41.372 to 2.152)).replace("\\", "\\\\")
        fun road(id: Int) = """{"format":1,"ways":[[$id,"primary","50",null,null,null,null,"$line"]]}"""
        val index = """{"format":1,"cell":0.05,"cells":["827_43"]}"""
        val files = hashMapOf("index.json" to index, "827_43.json" to road(1), "IT/index.json" to index, "IT/827_43.json" to road(2))
        val asked = ArrayList<String>()
        var down = false
        val all = LimitCountries({ asked.add(it); if (down) throw OsmError.Http(503, null); files[it] })
        val area = box(41.36, 2.151, 41.39, 2.195)
        fun id(country: String?, now: Double) = all.tile(area, country, now)?.ways?.single()?.id

        assertEquals(2L, id("IT", 0.0))
        assertEquals(1L, id(null, 0.0))
        assertEquals(1L, id("ES", 0.0))
        assertTrue(all.tile(area, "IT", 0.0)!!.camerasMissing)
        assertEquals(1L, id("LA", 0.0))          // no files there: Spain's
        asked.clear()
        assertEquals(1L, id("LA", 80_000.0))
        assertEquals(2L, id("IT", 80_000.0))
        assertTrue(asked.isEmpty())
        // The next day the indexes are asked for again; if the site does not answer, the ones held still serve.
        down = true
        assertEquals(2L, id("IT", 90_000.0))
        assertEquals(listOf("IT/index.json"), asked)
        assertNull(all.tile(box(45.0, 9.0, 45.03, 9.04), "IT", 90_000.0))
    }

    /** A big city's cell is not kept along with others as big: the phone also holds the map and the picture. */
    @Test
    fun theCellsKeptAreCountedByWhatTheyWeigh() {
        val half = LimitCountries.MAX_POINTS / 2 + 10
        fun file(id: Int, lat: Double, points: Int) =
            """{"format":1,"ways":[[$id,"primary","50",null,null,null,null,"${RouteCodec.encodeLine((0 until points).map { lat + it * 1e-7 to 9.1 }).replace("\\", "\\\\")}"]]}"""
        val files = hashMapOf(
            "IT/index.json" to """{"format":1,"cell":0.25,"cells":["180_36","181_36","182_36"]}""", "IT/180_36.json" to file(1, 45.1, half),
            "IT/181_36.json" to file(2, 45.3, half), "IT/182_36.json" to file(3, 45.6, 5),
        )
        val all = LimitCountries({ files[it] })
        fun ask(lat: Double) = all.tile(box(lat - 0.02, 9.08, lat + 0.02, 9.12), "IT", 0.0)!!.ways.map { it.id }
        assertEquals(listOf(1L), ask(45.1))
        assertEquals(listOf(3L), ask(45.6))
        assertEquals(setOf("IT/180_36", "IT/182_36"), all.kept)
        assertEquals(listOf(2L), ask(45.3))
        assertEquals(setOf("IT/182_36", "IT/181_36"), all.kept)
    }

    @Test
    fun aCountryThatCannotBeHadIsSaidSoUnlessSpainCoversTheArea() {
        val none = LimitCountries({ if (it.startsWith("IT/")) throw OsmError.Http(503, null) else null })
        try {
            none.tile(box(45.0, 9.0, 45.03, 9.04), "IT", 0.0)
            org.junit.Assert.fail("the failure has to come out")
        } catch (_: OsmError) {}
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
