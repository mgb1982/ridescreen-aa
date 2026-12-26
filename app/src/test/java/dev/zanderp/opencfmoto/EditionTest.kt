// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The edition without Google leaves out what it cannot honour, and the normal app keeps everything. */
class EditionTest {
    private fun items(rows: List<HubSlot>) = rows.map { it.item }

    @Test fun withoutGoogleTheHubsLoseOnlyWhatNeedsIt() {
        assertEquals(
            items(HubEntries.trips(true)) - HubItem.PASSENGER - HubItem.HEART_RATE,
            items(Edition.hubRows(HubEntries.trips(true), noGoogle = true)),
        )
        assertEquals(
            items(HubEntries.bike()) - HubItem.CONNECT_MODE - HubItem.FUEL,   // the prices are only Spain's
            items(Edition.hubRows(HubEntries.bike(), noGoogle = true)),
        )
        assertEquals(items(HubEntries.routes(true)) - HubItem.PASSENGER, items(Edition.hubRows(HubEntries.routes(true), noGoogle = true)))
    }

    @Test fun groupRidesAndLiveSharingStay() {
        val trips = items(Edition.hubRows(HubEntries.trips(true), noGoogle = true))
        assertTrue(HubItem.GROUP in trips && HubItem.LIVE in trips)
    }

    @Test fun theNormalAppKeepsEverything() {
        assertEquals(HubEntries.trips(true), Edition.hubRows(HubEntries.trips(true), noGoogle = false))
        assertEquals(HubEntries.bike(), Edition.hubRows(HubEntries.bike(), noGoogle = false))
        assertEquals(SettingsSection.entries.toList(), Edition.settings(noGoogle = false))
    }

    @Test fun settingsLoseTheWatch() {
        val s = Edition.settings(noGoogle = true)
        assertFalse(SettingsSection.WATCH in s)
        assertEquals(SettingsSection.entries.size - 1, s.size)
    }

    @Test fun settingsLoseTheCardsThatOnlyChangeAndroidAuto() {
        val out = SettingsBlock.entries.filter { !Edition.has(it, noGoogle = true) }
        assertEquals(listOf(SettingsBlock.WATCH, SettingsBlock.ADV_RESOLUTION, SettingsBlock.ADV_TOUCH), out)
        assertTrue(SettingsBlock.entries.all { Edition.has(it, noGoogle = false) })
    }

    @Test fun whoCouldUseTheNormalAppIsToldUntilTheyKeepThisOne() {
        assertTrue(EditionNotice.due(noGoogle = true, canRunAndroidAuto = true, keepsIt = false))
        assertFalse(EditionNotice.due(noGoogle = true, canRunAndroidAuto = true, keepsIt = true))
        assertFalse("the phones it is made for", EditionNotice.due(noGoogle = true, canRunAndroidAuto = false, keepsIt = false))
        assertFalse("never in the normal app", EditionNotice.due(noGoogle = false, canRunAndroidAuto = true, keepsIt = false))
    }

    @Test fun aDestinationGoesToOurMapOnlyWhenNoOtherAppCanTakeIt() {
        assertTrue(OwnMapNav.needed(onlyTheMap = true, navAppInstalled = false))
        assertFalse(OwnMapNav.needed(onlyTheMap = true, navAppInstalled = true))
        assertFalse(OwnMapNav.needed(onlyTheMap = false, navAppInstalled = false))
    }
}
