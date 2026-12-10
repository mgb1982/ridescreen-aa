package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavSyncTest {
    private class Map(override val projected: Boolean) : NavSync.Peer<String, Int> {
        val seen = mutableListOf<String>()
        override fun adoptStart(place: String, route: Int?) { seen += "start $place $route" }
        override fun adoptRoute(route: Int) { seen += "route $route" }
        override fun adoptFinish() { seen += "finish" }
        override fun startOwn(place: String) { seen += "own $place" }
    }

    @Test fun destinationPickedOnThePhoneReachesTheDash() {
        val sync = NavSync<String, Int>()
        val dash = Map(true); val phone = Map(false)
        sync.join(dash); sync.join(phone)
        sync.started(phone, "Camp Nou", 7)
        assertEquals(listOf("start Camp Nou 7"), dash.seen)
        assertTrue(phone.seen.isEmpty())
    }

    @Test fun rerouteAndFinishOnTheDashReachThePhone() {
        val sync = NavSync<String, Int>()
        val dash = Map(true); val phone = Map(false)
        sync.join(dash); sync.join(phone)
        sync.routed(dash, 9); sync.finished(dash)
        assertEquals(listOf("route 9", "finish"), phone.seen)
        assertTrue(dash.seen.isEmpty())
    }

    @Test fun phoneIsPassiveOnlyWhileADashMapIsAlive() {
        val sync = NavSync<String, Int>()
        val dash = Map(true); val phone = Map(false)
        sync.join(phone)
        assertFalse(sync.passive(phone))
        sync.join(dash)
        assertTrue(sync.passive(phone))
        assertFalse(sync.passive(dash))
        sync.leave(dash)
        assertFalse(sync.passive(phone))
    }

    @Test fun aMapThatLeftHearsNothing() {
        val sync = NavSync<String, Int>()
        val dash = Map(true); val phone = Map(false)
        sync.join(dash); sync.join(phone); sync.leave(dash)
        sync.started(phone, "x", null)
        assertTrue(dash.seen.isEmpty())
    }

    @Test fun oneBrokenMapDoesNotStopTheOthers() {
        val sync = NavSync<String, Int>()
        val broken = object : NavSync.Peer<String, Int> {
            override val projected = true
            override fun adoptStart(place: String, route: Int?) = throw IllegalStateException()
            override fun adoptRoute(route: Int) = throw IllegalStateException()
            override fun adoptFinish() = throw IllegalStateException()
            override fun startOwn(place: String) = throw IllegalStateException()
        }
        val phone = Map(false); val other = Map(true)
        sync.join(broken); sync.join(other)
        sync.started(phone, "x", 1)
        assertEquals(listOf("start x 1"), other.seen)
    }

    @Test fun aDestinationFromTheHomeScreenGoesToTheDashMap() {
        val sync = NavSync<String, Int>()
        assertFalse(sync.request("x"))
        val phone = Map(false); val dash = Map(true)
        sync.join(phone); sync.join(dash)
        assertTrue(sync.request("Camp Nou"))
        assertEquals(listOf("own Camp Nou"), dash.seen)
        assertTrue(phone.seen.isEmpty())
    }
}
