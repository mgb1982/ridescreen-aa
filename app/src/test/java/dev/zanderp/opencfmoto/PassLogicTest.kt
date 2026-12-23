// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PassLogicTest {
    private fun row(id: Long, lat: Double, lon: Double, cls: String = "tertiary", ele: Int? = 2000, name: String = "Pass $id", names: Map<String, String> = emptyMap()) =
        PassRow(id, lat, lon, ele, cls, null, name, names)

    private fun pt(lat: Double, lon: Double, t: Long = 0) = TrackPoint(lat, lon, t, 10f)

    /** A west-east road at [lat] from lon0 to lon1, one point every ~0.001 degrees. */
    private fun road(lat: Double, lon0: Double, lon1: Double, step: Double = 0.001): List<TrackPoint> {
        val out = ArrayList<TrackPoint>()
        var l = lon0
        while (l <= lon1) { out += pt(lat, l); l += step }
        return out
    }

    private val index = PassIndex(1, null, listOf(
        row(1, 42.0, 1.50), row(2, 42.0, 1.60, cls = "track"), row(3, 43.0, 1.50), row(4, 42.0010, 1.80, name = "Far"),
    ))

    @Test fun trackThroughAPassStampsIt() {
        val found = PassLogic.passes(road(42.0, 1.40, 1.55), index)
        assertEquals(listOf(1L), found.map { it.osmId })
    }

    @Test fun trackBetweenTwoPointsStillCrossesWhenNoPointIsNear() {
        // Two points 800 m apart straddling the pass: no point within 150 m, the segment is.
        val found = PassLogic.passes(listOf(pt(42.0, 1.495), pt(42.0, 1.505)), index)
        assertEquals(listOf(1L), found.map { it.osmId })
    }

    @Test fun passesWithTheIgnoredRoadClassesDoNotStamp() {
        assertTrue(PassLogic.passes(road(42.0, 1.55, 1.65), index).isEmpty())
    }

    @Test fun parallelRoadBeyondToleranceDoesNotStamp() {
        // 0.0020 degrees of latitude is ~222 m.
        assertTrue(PassLogic.passes(road(42.0020, 1.40, 1.55), index).isEmpty())
        // 0.0010 degrees is ~111 m: inside the 150 m tolerance.
        assertEquals(listOf(4L), PassLogic.passes(road(42.0, 1.75, 1.85), index).map { it.osmId })
    }

    @Test fun longGapIsNotTrustedToCrossAnything() {
        // 2.2 km straight line over the pass is a recording gap: only the ends count.
        assertTrue(PassLogic.passes(listOf(pt(42.0, 1.485), pt(42.0, 1.515)), index).isEmpty())
    }

    @Test fun eachPassOnceEvenWithManyChunks() {
        val track = road(42.0, 1.0, 2.0, 0.0002) // ~5000 points, many chunks
        val found = PassLogic.passes(track, index)
        assertEquals(listOf(1L, 4L), found.map { it.osmId }.sorted().filter { it != 2L })
        assertEquals(found.size, found.map { it.osmId }.toSet().size)
    }

    @Test fun segmentBetweenTwoChunksIsTested() {
        val a = road(41.9, 1.0, 1.2, 0.001).take(255)
        val track = a + listOf(pt(42.0, 1.495), pt(42.0, 1.505))
        assertEquals(listOf(1L), PassLogic.passes(track, index).map { it.osmId })
    }

    @Test fun emptyOrInvalidInputIsHarmless() {
        assertTrue(PassLogic.passes(emptyList(), index).isEmpty())
        assertTrue(PassLogic.passes(listOf(pt(Double.NaN, 1.0), pt(95.0, 1.0)), index).isEmpty())
        assertTrue(PassLogic.passes(road(42.0, 1.4, 1.55), PassIndex(1, null, emptyList())).isEmpty())
    }

    @Test fun antimeridianPassIsFound() {
        val idx = PassIndex(1, null, listOf(row(9, -16.0, 179.9995)))
        val found = PassLogic.passes(listOf(pt(-16.0, 179.9990), pt(-16.0, -179.9990)), idx)
        assertEquals(listOf(9L), found.map { it.osmId })
    }

    @Test fun stampingTwiceForTheSameTripChangesNothing() {
        val m = HashMap<Long, PassStamp>()
        val p = row(1, 42.0, 1.5)
        assertTrue(PassLogic.stamp(m, p, "t1", 1000, "es"))
        assertFalse(PassLogic.stamp(m, p, "t1", 1000, "es"))
        assertEquals(1, m[1]!!.count)
        assertFalse(PassLogic.stamp(m, p, "t2", 500, "es"))
        val s = m[1]!!
        assertEquals(2, s.count)
        assertEquals(500L, s.firstDate)
        assertEquals(1000L, s.lastDate)
        assertEquals(listOf("t1", "t2"), s.tripIds)
    }

    @Test fun nameFollowsTheAppLanguage() {
        val p = row(1, 0.0, 0.0, name = "Passo dello Stelvio - Stilfser Joch", names = mapOf("en" to "Stelvio Pass"))
        assertEquals("Stelvio Pass", PassLogic.displayName(p, "en-GB"))
        assertEquals("Passo dello Stelvio - Stilfser Joch", PassLogic.displayName(p, "es"))
    }

    @Test fun statsAndOrder() {
        val m = HashMap<Long, PassStamp>()
        PassLogic.stamp(m, row(1, 0.0, 0.0, ele = 1500, name = "b"), "t1", 100, "es")
        PassLogic.stamp(m, row(2, 0.0, 0.0, ele = 2700, name = "A"), "t2", 300, "es")
        PassLogic.stamp(m, row(3, 0.0, 0.0, ele = null, name = "c"), "t2", 300, "es")
        PassLogic.stamp(m, row(1, 0.0, 0.0, ele = 1500, name = "b"), "t2", 300, "es")
        val st = PassLogic.stats(m.values)
        assertEquals(3, st.total)
        assertEquals(2L, st.highest!!.osmId)
        assertEquals(4, st.crossings)
        // Same last date for all three: the id breaks the tie.
        assertEquals(listOf(1L, 2L, 3L), PassLogic.sorted(m.values, PassSort.DATE).map { it.osmId })
        assertEquals(listOf(2L, 1L, 3L), PassLogic.sorted(m.values, PassSort.ELEVATION).map { it.osmId })
        assertEquals(listOf(2L, 1L, 3L), PassLogic.sorted(m.values, PassSort.NAME).map { it.osmId })
    }

    @Test fun passportFileRoundTripsInTheIphoneLayout() {
        val m = HashMap<Long, PassStamp>()
        PassLogic.stamp(m, row(4353043451, 46.52862, 10.45321, ele = 2758, name = "Stelvio"), "t1", 1_700_000_000_000, "it")
        val text = PassLogic.encode(PassPassportFile(m.values.toList(), setOf("t1", "t0"), 20261208))
        assertTrue(text.contains("\"osm_id\":4353043451"))
        assertTrue(text.contains("\"scannedCatalogVersion\":20261208"))
        val back = PassLogic.decode(text)!!
        assertEquals(m[4353043451], back.stamps.single())
        assertEquals(setOf("t1", "t0"), back.scannedTripIds)
        assertEquals(20261208, back.scannedCatalogVersion)
        assertNull(PassLogic.decode("not json"))
        assertNull(PassLogic.decode("{\"version\":99,\"stamps\":[]}"))
    }

    @Test fun parserIsStrictAboutTheFileAndTolerantAboutRows() {
        val ok = """{"format":1,"version":5,"count":2,"scale":100000,"classes":["track","tertiary"],"passes":[
            [1,4200000,150000,2000,1,1,null,"A",null],[2,"x",1,1,1,1,null,"bad",null]]}"""
        val idx = PassLogic.parseCatalog(ok)
        assertEquals(1, idx.rows.size)
        assertEquals(5, idx.version)
        assertEquals(42.0, idx.rows[0].lat, 1e-9)
        for (bad in listOf("nope", """{"format":2,"count":0,"passes":[]}""", """{"format":1,"count":3,"passes":[]}""")) {
            try { PassLogic.parseCatalog(bad); org.junit.Assert.fail("should reject $bad") } catch (e: PassCatalogException) { }
        }
    }

    @Test fun bundledCatalogueIsTheSharedOneAndParses() {
        val f = File("src/main/assets/passes/passes.json")
        assertTrue("catalogue asset missing", f.exists())
        val idx = PassLogic.parseCatalog(f.readText())
        assertEquals(8472, idx.rows.size)
        assertEquals(20261208, idx.version)
        val stelvio = idx.rows.first { it.osmId == 4353043451L }
        assertEquals("Stelvio Pass", PassLogic.displayName(stelvio, "en"))
        assertNotNull(stelvio.elevation)
        // Riding straight over the Stelvio saddle stamps exactly it.
        val found = PassLogic.passes(listOf(pt(stelvio.lat - 0.003, stelvio.lon - 0.003), pt(stelvio.lat, stelvio.lon), pt(stelvio.lat + 0.003, stelvio.lon + 0.003)), idx)
        assertTrue(found.any { it.osmId == 4353043451L })
    }

    // ---- Merged trips: no double counting ----

    @Test fun mergedTripIsMatchedThroughItsOriginals_notItself() {
        // A, B merged into M. Only M is on the list (the originals are archived). None matched yet.
        val plan = PassLogic.scanPlan(listOf("M" to listOf("A", "B"), "C" to emptyList()), emptySet())
        assertEquals(listOf("A", "B", "C"), plan.rides)
        assertFalse("M" in plan.rides)
        assertTrue("M" in plan.markScanned)
    }

    @Test fun mergeOfAlreadyMatchedOriginalsAddsNothing() {
        val plan = PassLogic.scanPlan(listOf("M" to listOf("A", "B")), setOf("A", "B"))
        assertTrue(plan.rides.isEmpty())
        // M is only marked, so the pending counter reaches zero
        assertEquals(listOf("M"), plan.markScanned)
    }

    @Test fun undoingAMergeAddsNothing() {
        // After the undo A and B are on the list again and were matched before the merge.
        val plan = PassLogic.scanPlan(listOf("A" to emptyList(), "B" to emptyList()), setOf("A", "B", "M"))
        assertTrue(plan.rides.isEmpty())
    }

    @Test fun endToEnd_oneCrossingByAandB_countsTwice_notFour_afterMergeAndUndo() {
        val m = HashMap<Long, PassStamp>()
        val p = row(1, 42.0, 1.5)
        // matched before the merge
        PassLogic.stamp(m, p, "A", 100, "es"); PassLogic.stamp(m, p, "B", 200, "es")
        // merge: the plan has nothing to match, so nothing is stamped for M
        val plan = PassLogic.scanPlan(listOf("M" to listOf("A", "B")), setOf("A", "B"))
        for (id in plan.rides) PassLogic.stamp(m, p, id, 300, "es")
        assertEquals(2, m[1L]!!.count)
        // undo: still nothing to match
        assertTrue(PassLogic.scanPlan(listOf("A" to emptyList(), "B" to emptyList()), setOf("A", "B", "M")).rides.isEmpty())
        assertEquals(2, m[1L]!!.count)
    }

    @Test fun oldDoubleCount_isRepairedOnlyWhenBothIdsAreOnTheStamp() {
        val m = HashMap<Long, PassStamp>()
        val p = row(1, 42.0, 1.5)
        val q = row(2, 42.0, 1.6)
        // old behaviour: A, B and the merged M all stamped pass 1 (count 3); pass 2 only through M (count 1)
        PassLogic.stamp(m, p, "A", 100, "es"); PassLogic.stamp(m, p, "B", 200, "es"); PassLogic.stamp(m, p, "M", 300, "es")
        PassLogic.stamp(m, q, "M", 300, "es")
        assertEquals(1, PassLogic.dropMergedDuplicate(m, "M", listOf("A", "B")))
        assertEquals(2, m[1L]!!.count)
        assertEquals(listOf("A", "B"), m[1L]!!.tripIds)
        assertEquals(1, m[2L]!!.count) // untouched: unsafe to guess
        // idempotent
        assertEquals(0, PassLogic.dropMergedDuplicate(m, "M", listOf("A", "B")))
    }

    @Test fun mergedMarkedByOldVersionButOriginalsNeverMatched_getsMatched() {
        val plan = PassLogic.scanPlan(listOf("M" to listOf("A", "B")), setOf("M"))
        assertEquals(listOf("A", "B"), plan.rides)
    }
}
