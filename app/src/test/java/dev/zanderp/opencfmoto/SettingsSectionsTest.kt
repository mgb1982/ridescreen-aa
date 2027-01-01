// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSectionsTest {
    /** A card the screen does not know of is never hidden: the video one was in every section (3.1). */
    @Test fun everyCardOfTheScreenHasItsSection() {
        val cards = Regex("""@\+id/(card_\w+)""").findAll(java.io.File("src/main/res/layout/activity_setup.xml").readText()).map { it.groupValues[1] }.toList()
        val screen = java.io.File("src/main/java/dev/zanderp/opencfmoto/SetupActivity.kt").readText()
        assertTrue(cards.size > 15)
        for (id in cards) assertTrue(id, Regex("""SettingsBlock\.\w+ to R\.id\.$id,""").containsMatchIn(screen))
    }

    @Test fun everySectionHasBlocks() {
        for (s in SettingsSection.entries) assertTrue(s.name, SettingsSections.blocksFor(s).isNotEmpty())
    }

    @Test fun blocksLiveInTheirSectionsHost() {
        for (b in SettingsBlock.entries) {
            val s = b.section ?: continue
            assertEquals(b.name, s.host, b.host)
        }
    }

    /** The pages of 3.2 have all the cards of the classic sections they take the place of. */
    @Test fun everyBlockIsInThePagesOfTheNewMenus() {
        val kept = setOf(SettingsSection.DASHBOARD, SettingsSection.HANDLEBAR, SettingsSection.PRIVACY)
        val pages = SettingsSection.entries.filter { !it.classic } + kept
        val there = pages.flatMap { SettingsSections.blocksFor(it) }.toSet()
        assertEquals(SettingsBlock.entries.filter { it.section != null }.toSet(), there)
        for (p in pages) for (b in SettingsSections.blocksFor(p)) assertEquals("$p $b", p.host, b.host)
        // The card that is four things: each in one page.
        val extras = listOf(SettingsSection.ON_CONNECT, SettingsSection.RAIN, SettingsSection.WRIST).flatMap { SettingsSections.extrasFor(it) }
        assertEquals(RideExtra.entries.toList(), extras.sorted())
        assertEquals(RideExtra.entries.toSet(), SettingsSections.extrasFor(SettingsSection.ROUTE))
    }

    @Test fun keysAreUniqueAndRoundTrip() {
        assertEquals(SettingsSection.entries.size, SettingsSection.entries.map { it.key }.toSet().size)
        for (s in SettingsSection.entries) assertEquals(s, SettingsSection.fromKey(s.key))
        assertNull(SettingsSection.fromKey("nope"))
        assertNull(SettingsSection.fromKey(null))
    }

    @Test fun noSectionSetupShowsEverything() {
        for (b in SettingsBlock.entries.filter { it.host == SettingsHost.SETUP }) {
            assertTrue(SettingsSections.visible(b, null))
        }
    }

    @Test fun noSectionControlsIsMandoOnly() {
        for (b in SettingsBlock.entries.filter { it.host == SettingsHost.CONTROLS }) {
            val expected = b == SettingsBlock.NAV || b == SettingsBlock.PAD
            assertEquals(b.name, expected, SettingsSections.visible(b, null))
        }
    }

    @Test fun sectionShowsOnlyItsBlocks() {
        assertTrue(SettingsSections.visible(SettingsBlock.THEME, SettingsSection.DISPLAY))
        assertFalse(SettingsSections.visible(SettingsBlock.THEME, SettingsSection.ADVANCED))
        assertFalse(SettingsSections.visible(SettingsBlock.NAV, SettingsSection.HANDLEBAR))
        assertTrue(SettingsSections.visible(SettingsBlock.PRESS_DELAYS, SettingsSection.HANDLEBAR))
    }

    @Test fun themeIsInOnePlaceOnly() {
        val holders = SettingsBlock.entries.filter { it.name.contains("THEME") }
        assertEquals(listOf(SettingsBlock.THEME), holders)
    }
}
