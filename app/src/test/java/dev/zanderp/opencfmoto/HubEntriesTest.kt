// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubEntriesTest {
    @Test fun tabsAreInTheAgreedOrder() {
        assertEquals(listOf(NavTab.HOME, NavTab.DASH, NavTab.ROUTES, NavTab.TRIPS, NavTab.BIKE), NavTab.values().toList())
        assertEquals(listOf(NavTab.HOME, NavTab.TRIPS, NavTab.ROUTES, NavTab.BIKE), NavTab.classic)
    }

    private fun now() = (HubEntries.dash(true) + HubEntries.routesNow(true) + HubEntries.tripsNow() + HubEntries.bikeNow(true) + HubEntries.gear(location = true, support = true))
        .flatMap { it.slots }.map { it.item }

    /** In the menus of 3.2 each thing has one home, and nothing of the classic ones is lost. */
    @Test fun eachThingHasOneHome() {
        val now = now()
        assertEquals(now.size, now.toSet().size)
        // What the two big entries of before are now: the map by its parts, and what Connect shows.
        val split = setOf(HubItem.MAP, HubItem.CONNECT_MODE, HubItem.IMPORT_GPX)
        val before = (HubEntries.trips(true) + HubEntries.bike() + HubEntries.routes(true)).map { it.item }.toSet()
        assertEquals(emptySet<HubItem>(), before - split - now.toSet())
        assertEquals("entries that no menu has", HubItem.values().toSet() - split, now.toSet())
    }

    @Test fun theNewMenusHideWhatIsNotThere() {
        val off = HubEntries.routesNow(false).flatMap { it.slots }.map { it.item }
        assertFalse(HubItem.LIVE in off || HubItem.GROUP in off)
        assertFalse(HubEntries.dash(false).flatMap { it.slots }.any { it.item == HubItem.DESIGN_NOW })
        assertFalse(HubEntries.bikeNow(false).flatMap { it.slots }.single { it.item == HubItem.PARKED }.enabled)
        assertFalse(HubEntries.gear(location = false, support = false).flatMap { it.slots }.any { it.item == HubItem.LOCATION || it.item == HubItem.SUPPORT })
    }

    @Test fun routesHubListsItsCardsAndHidesLiveAndGroupWithoutServer() {
        val with = HubEntries.routes(true).map { it.item }
        assertEquals(with.size, with.toSet().size)
        assertEquals(HubItem.ROUTES_MY, with.first())
        assertTrue(HubItem.LIVE in with && HubItem.GROUP in with)
        assertEquals(with.indexOf(HubItem.LIVE) + 1, with.indexOf(HubItem.GROUP))
        val without = HubEntries.routes(false).map { it.item }
        assertFalse(HubItem.LIVE in without || HubItem.GROUP in without)
        assertTrue(HubItem.PASSENGER in without && HubItem.TRAFFIC_LIGHTS in without)
    }

    @Test fun routesTabClosesItselfOnSwitchLikeTheOtherHubs() {
        assertTrue(HubEntries.finishCurrentOnSwitch(NavTab.ROUTES, NavTab.HOME))
        assertFalse(HubEntries.finishCurrentOnSwitch(NavTab.HOME, NavTab.ROUTES))
    }

    @Test fun tripsHubHasThirteenEntriesWithoutDuplicates() {
        val items = HubEntries.trips(true).map { it.item }
        assertEquals(13, items.size)
        assertEquals(items.size, items.toSet().size)
        assertEquals(HubItem.TRIPS_LIST, items.first())
        assertEquals(HubItem.CALIBRATE_LEAN, items.last())
    }

    @Test fun liveShareIsDimmedOnlyWithoutServer() {
        assertTrue(HubEntries.trips(true).single { it.item == HubItem.LIVE }.enabled)
        assertFalse(HubEntries.trips(false).single { it.item == HubItem.LIVE }.enabled)
        assertTrue(HubEntries.trips(false).filter { it.item != HubItem.LIVE && it.item != HubItem.GROUP }.all { it.enabled })
    }

    @Test fun groupRideFollowsLiveShareAndSitsNextToIt() {
        val items = HubEntries.trips(true).map { it.item }
        assertEquals(items.indexOf(HubItem.LIVE) + 1, items.indexOf(HubItem.GROUP))
        assertTrue(HubEntries.trips(true).single { it.item == HubItem.GROUP }.enabled)
        assertFalse(HubEntries.trips(false).single { it.item == HubItem.GROUP }.enabled)
    }

    @Test fun bikeHubHasFourteenEntriesAndKeyRowsStayTogether() {
        val items = HubEntries.bike().map { it.item }
        assertEquals(14, items.size)
        assertEquals(HubItem.CONNECT_MODE, items.last())
        assertEquals(items.size, items.toSet().size)
        assertEquals(items.indexOf(HubItem.PKE_BATTERY) + 1, items.indexOf(HubItem.PKE_LOCK))
        assertTrue(HubEntries.bike().all { it.enabled })
    }

    @Test fun hubsDoNotShareEntries() {
        val a = HubEntries.trips(true).map { it.item }.toSet()
        assertTrue(a.intersect(HubEntries.bike().map { it.item }.toSet()).isEmpty())
    }

    @Test fun hubsCloseThemselvesOnSwitchButHomeStays() {
        assertFalse(HubEntries.finishCurrentOnSwitch(NavTab.HOME, NavTab.TRIPS))
        assertTrue(HubEntries.finishCurrentOnSwitch(NavTab.TRIPS, NavTab.BIKE))
        assertTrue(HubEntries.finishCurrentOnSwitch(NavTab.BIKE, NavTab.HOME))
        assertFalse(HubEntries.finishCurrentOnSwitch(NavTab.BIKE, NavTab.BIKE))
    }

    @Test fun cleanTitleDropsLeadingEmojiOnly() {
        assertEquals("Battery (keyless box)", HubEntries.cleanTitle("🔋 Battery (keyless box)"))
        assertEquals("Heart rate (watch)", HubEntries.cleanTitle("❤️ Heart rate (watch)"))
        assertEquals("OBD reader (test)", HubEntries.cleanTitle("🔌 OBD reader (test)"))
        assertEquals("Passenger mode", HubEntries.cleanTitle("Passenger mode"))
        assertEquals("0–100 timer", HubEntries.cleanTitle("0–100 timer"))
        assertEquals("", HubEntries.cleanTitle(""))
    }
}
