package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceSearchLogicTest {
    @Test fun findsTheHouseNumber() {
        assertEquals("12", PlaceSearchLogic.houseNumber("Carrer dels Alts Forns 12"))
        assertEquals("583", PlaceSearchLogic.houseNumber("Gran Via 583, Barcelona"))
        assertEquals("12B", PlaceSearchLogic.houseNumber("12B Baker Street"))
        assertEquals("12-14", PlaceSearchLogic.houseNumber("Carrer Major 12-14"))
        assertNull(PlaceSearchLogic.houseNumber("Camp Nou"))
        assertNull("a postcode alone", PlaceSearchLogic.houseNumber("08038"))
        assertNull("a postcode is not a house number", PlaceSearchLogic.houseNumber("Barcelona 08038"))
        assertNull(PlaceSearchLogic.houseNumber("12"))
    }

    @Test fun namesAnAddressByStreetAndNumber() {
        assertEquals("Carrer dels Alts Forns 12", PlaceSearchLogic.displayName("", "Carrer dels Alts Forns", "12"))
        assertEquals("Carrer dels Alts Forns 12", PlaceSearchLogic.displayName("12", "Carrer dels Alts Forns", "12"))
        assertEquals("Bar Pepe", PlaceSearchLogic.displayName("Bar Pepe", "Carrer Major", "3"))
        assertEquals("Camp Nou", PlaceSearchLogic.displayName("Camp Nou", "", ""))
        assertEquals("Carrer Major", PlaceSearchLogic.displayName("", "Carrer Major", ""))
    }

    @Test fun dropsTheOtherSideOfTheWorldOnlyWhenThereIsEnoughNearby() {
        val km = listOf(2.0, 40.0, 250.0, 900.0, 9000.0)
        assertEquals(listOf(2.0, 40.0, 250.0, 900.0), PlaceSearchLogic.dropFarAway(km) { it })
        val few = listOf(2.0, 9000.0)
        assertEquals(few, PlaceSearchLogic.dropFarAway(few) { it })
    }

    @Test fun onlyTheLastSearchCounts() {
        val l = LatestOnly()
        val a = l.next(); val b = l.next()
        assertFalse(l.isLatest(a)); assertTrue(l.isLatest(b))
    }
}
