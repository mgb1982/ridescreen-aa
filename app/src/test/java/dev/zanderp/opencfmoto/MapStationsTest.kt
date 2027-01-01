// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStationsTest {
    private val files = hashMapOf(
        "IT/index.json" to """{"format":1,"cell":0.5,"cells":["83_24","83_25","90_18"]}""",
        "IT/83_24.json" to """{"format":1,"s":[[41.9,12.49,"Q8","Via Appia 3","Roma","24/7"],[41.91,12.4,"","","",""]]}""",
        "IT/83_25.json" to """{"format":1,"s":[[41.9,12.51,"Eni","","",""]]}""",
    )
    private val asked = ArrayList<String>()
    private val stations = MapStations { asked.add(it); files[it] }

    @Test
    fun theStationsOfTheCellsAround() {
        val rows = stations.around(41.9, 12.495, 20.0, "it", 0)!!
        assertEquals(listOf("Q8", "", "Eni"), rows.map { it.name })
        assertEquals("Via Appia 3", rows[0].address)
        assertEquals("24/7", rows[0].hours)
        assertEquals(listOf("IT/index.json", "IT/83_24.json", "IT/83_25.json"), asked)
        asked.clear()
        stations.around(41.9, 12.495, 20.0, "IT", 1_000)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aCountryWithoutFilesIsAskedAboutOnceADay() {
        assertNull(stations.around(45.0, 20.0, 20.0, "RS", 0))
        assertNull(stations.around(45.0, 20.0, 20.0, "RS", 3_600_000))
        assertEquals(listOf("RS/index.json"), asked)
        assertNull(stations.around(45.0, 20.0, 20.0, "RS", 90_000_000))
        assertEquals(2, asked.size)
        assertNull(stations.around(45.0, 20.0, 20.0, null, 0))
        assertNull(stations.around(45.0, 20.0, 20.0, "../x", 0))
        assertEquals(2, asked.size)
    }

    @Test(expected = java.io.IOException::class)
    fun anotherFormatIsRefused() { MapStations.rows("""{"format":2,"s":[]}""") }

    /** With RS_STATIONS=<folder of a country of the generator> the real cells are read. */
    @Test
    fun theRealCells() {
        val dir = System.getenv("RS_STATIONS")?.let { java.io.File(it) } ?: return
        val index = LimitCells.index(java.io.File(dir, "index.json").readText())
        val n = index.cells.sumOf { c -> MapStations.rows(java.io.File(dir, "$c.json").readText()).size }
        println("cells ${index.cells.size} stations $n")
        assertTrue(n > 0)
    }
}
