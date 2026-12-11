package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RideThemeTest {
    @Test fun standardIsMatteGreenAndGold() {
        assertEquals(RideTheme(RideBody.GREEN, RideAccent.GOLD), RideTheme.standard)
        assertEquals(0x1A231D, RideBody.GREEN.ground)
        assertEquals(0xD1A955, RideAccent.GOLD.color)
        assertEquals(6, RideTheme.presets.size)
        assertEquals(RideTheme.standard, RideTheme.presets.first())
    }

    @Test fun contrastOfBlackOnWhite() = assertEquals(21.0, RideTheme.contrast(0x000000, 0xFFFFFF), 0.01)

    @Test fun everyPairOfThePickerReadsWell() {
        for (b in RideBody.entries) {
            for (s in listOf(b.ground, b.surface, b.surfaceHigh)) {
                assertTrue("text on ${b.id}", RideTheme.contrast(RideTheme.TEXT, s) >= 7)
                assertTrue("secondary on ${b.id}", RideTheme.contrast(RideTheme.SECONDARY, s) >= 4.5)
            }
            for (a in RideAccent.entries) {
                assertTrue("${a.id} as text on ${b.id}", RideTheme.contrast(a.color, b.surface) >= 4.5)
                assertTrue("${a.id} as icon on ${b.id}", RideTheme.contrast(a.color, b.surfaceHigh) >= 4)
                assertTrue("danger of ${a.id} on ${b.id}", RideTheme.contrast(a.danger, b.surfaceHigh) >= 4)
            }
        }
        for (a in RideAccent.entries) {
            assertTrue("text on ${a.id}", RideTheme.contrast(a.on, a.color) >= 4.5)
            assertTrue("danger is not the accent (${a.id})", a.danger != a.color)
        }
        assertTrue(RideTheme.contrast(RideAccent.RED.danger, RideAccent.RED.color) >= 1.4)
    }

    @Test fun unknownIdsFallBackKeyByKey() {
        assertEquals(RideTheme(RideBody.GREEN, RideAccent.LIME), RideThemeStore.read("chrome", "lime"))
        assertEquals(RideTheme.standard, RideThemeStore.read(null, null))
        assertEquals(RideTheme(RideBody.BURGUNDY, RideAccent.GOLD), RideThemeStore.read("burgundy", ""))
    }

    @Test fun theDashColourByDayStaysAColourThatReads() {
        for (a in RideAccent.entries) {
            assertEquals(a.color, DashThemeLink.accentRgb(a, dark = true))
            val c = RideTheme.contrast(DashThemeLink.accentRgb(a, dark = false), DashThemeLink.DAY_GROUND)
            assertTrue("${a.id} by day: $c", c >= 3.0 && c <= 6.0)
        }
        assertEquals(0xA9873E, DashThemeLink.accentRgb(RideAccent.GOLD, dark = false))
    }
}
