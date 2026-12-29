package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test

class LocationWhyTest {
    @Test fun `the text comes before the first question, and not again once read`() {
        assertEquals(true, LocationWhy.due(granted = false, read = false))
        assertEquals(false, LocationWhy.due(granted = false, read = true))
        assertEquals(false, LocationWhy.due(granted = true, read = false))
    }

    @Test fun `Google's warning is only announced where Google shows it`() {
        assertEquals(true, LocationWhy.storeWarns("play", 34))
        assertEquals(false, LocationWhy.storeWarns("play", 33))
        assertEquals(false, LocationWhy.storeWarns("github", 37))
    }
}
