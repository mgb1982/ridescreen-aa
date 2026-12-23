package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxLibraryTest {
    private fun e(id: String, at: Long = 0, reversed: Boolean = false) =
        GpxLibrary.Entry(id, "r$id", 10, 2, 0, 1234.5, at, reversed)

    private fun hex(n: Int) = String.format(java.util.Locale.ROOT, "%016x", n)

    @Test fun theRouteJustOpenedGoesFirstAndOnlyOnce() {
        val old = listOf(e(hex(1)), e(hex(2)), e(hex(3)))
        assertEquals(listOf(hex(2), hex(1), hex(3)), GpxLibrary.merge(old, e(hex(2), 9)).map { it.id })
        assertEquals(listOf(hex(4), hex(1), hex(2), hex(3)), GpxLibrary.merge(old, e(hex(4))).map { it.id })
    }

    @Test fun noMoreThanTheCapAndTheOldestGoes() {
        val old = (1..GpxLibrary.MAX_ROUTES).map { e(hex(it)) }
        val merged = GpxLibrary.merge(old, e(hex(999)))
        assertEquals(GpxLibrary.MAX_ROUTES, merged.size)
        assertEquals(hex(999), merged.first().id)
        assertTrue(merged.none { it.id == hex(GpxLibrary.MAX_ROUTES) })
    }

    @Test fun theIndexSurvivesAWriteAndRefusesStrangeIds() {
        val list = listOf(e(hex(1), 5, reversed = true), e(hex(2), 6))
        assertEquals(list, GpxLibrary.parse(GpxLibrary.toJson(list)))
        // An id is a file name: nothing that is not sixteen hex digits comes back from the index.
        assertTrue(GpxLibrary.parse("""[{"id":"../../x","name":"n"},{"id":"zz","name":"n"}]""").isEmpty())
        assertTrue(GpxLibrary.parse("not json").isEmpty())
        assertTrue(GpxLibrary.parse(null).isEmpty())
    }

    @Test fun aReversedTrackKeepsItsStopsAndItsJumps() {
        val xml = """<gpx><wpt lat="0.0001" lon="0.002"><name>W</name></wpt>
            <trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/></trkseg>
            <trkseg><trkpt lat="0" lon="0.05"/><trkpt lat="0" lon="0.06"/><trkpt lat="0" lon="0.07"/></trkseg></trk></gpx>"""
        val t = GpxParser.parse(xml, "x")
        assertEquals(setOf(2), t.gaps)
        val r = t.reversed()
        assertEquals(0.07, r.points.first().lon, 1e-9)
        // The jump was before point 2 of 5; the other way round it is before point 3.
        assertEquals(setOf(3), r.gaps)
        assertEquals(t.waypoints, r.waypoints)
        val along = GpxNav(t).stops.single().alongM
        val back = GpxNav(r).stops.single().alongM
        assertEquals(GpxNav(t).totalM, along + back, 2.0)
    }

    @Test fun anUnreadableIndexIsNotTakenAsAnEmptyList() {
        assertEquals(null, GpxLibrary.parseOrNull(null))
        assertEquals(null, GpxLibrary.parseOrNull("{broken"))
        assertEquals(emptyList<GpxLibrary.Entry>(), GpxLibrary.parseOrNull("[]"))
        assertEquals(emptyList<GpxLibrary.Entry>(), GpxLibrary.parse("{broken"))
    }
}
