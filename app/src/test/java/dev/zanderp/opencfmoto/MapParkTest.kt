package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test

class MapParkTest {
    private val grace = 180_000L

    @Test fun aShortDropChangesNothing() {
        assertEquals(MapPark.Step.UP, MapPark.next(false, true, 0, 1_000, grace))
        assertEquals(MapPark.Step.START_GRACE, MapPark.next(false, false, 0, 1_000, grace))
        assertEquals(MapPark.Step.WAIT, MapPark.next(false, false, 1_000, 60_000, grace))
        assertEquals(MapPark.Step.UP, MapPark.next(false, true, 1_000, 61_000, grace))
    }

    @Test fun theBikeGoneForGoodLetsTheScreenGoAndItsReturnTakesItBack() {
        assertEquals(MapPark.Step.PARK, MapPark.next(false, false, 1_000, 1_000 + grace + 1, grace))
        assertEquals(MapPark.Step.WAIT, MapPark.next(true, false, 1_000, 999_999, grace))
        assertEquals(MapPark.Step.RESUME, MapPark.next(true, true, 1_000, 999_999, grace))
    }
}
