package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class HomeLogicTest {
    // ── the Android Auto / map access
    @Test fun oneTapSwitchesBetweenTheTwoModes() {
        assertEquals(ConnectMode.MAP, ConnectModeTile.tap(ConnectMode.ANDROID_AUTO, Phase.IDLE))
        assertEquals(ConnectMode.ANDROID_AUTO, ConnectModeTile.tap(ConnectMode.MAP, Phase.STOPPED))
        assertEquals(ConnectMode.MAP, ConnectModeTile.tap(ConnectMode.ANDROID_AUTO, Phase.ERROR))
    }

    @Test fun lockedWhileConnectingOrProjecting() {
        for (p in Phase.entries) {
            val free = p == Phase.IDLE || p == Phase.STOPPED || p == Phase.ERROR
            assertEquals(p.name, !free, ConnectModeTile.locked(p))
            assertEquals(p.name, free, ConnectModeTile.tap(ConnectMode.MAP, p) != null)
        }
    }

    // ── order of the designs
    @Test fun importedDesignsGoBeforeTheBuiltInOnes() =
        assertEquals(listOf("pond", "retro", "sport", "map"), DashStyleRows.swipeOrder(listOf("pond", "retro"), listOf("sport", "map")))

    @Test fun nextAndPreviousGoRoundTheEnds() {
        assertEquals(1, DashStyleRows.neighbour(0, 1, 4))
        assertEquals(0, DashStyleRows.neighbour(3, 1, 4))
        assertEquals(3, DashStyleRows.neighbour(0, -1, 4))
        assertNull(DashStyleRows.neighbour(0, 1, 1))
        assertNull(DashStyleRows.neighbour(0, 1, 0))
    }

    @Test fun goingForwardVisitsEveryDesignOnce() {
        val seen = generateSequence(0) { DashStyleRows.neighbour(it, 1, 17) }.take(17).toSet()
        assertEquals(17, seen.size)
    }

    // ── the swipe
    private fun gesture() = SwipeGesture(slop = 20f, min = 100f).apply { down(500f, 500f) }

    @Test fun leftIsNextAndRightIsPrevious() {
        val left = gesture()
        assertTrue(left.move(470f, 503f))
        assertFalse("told once", left.move(400f, 505f))
        assertEquals(1, left.up(350f, 510f))
        val right = gesture()
        assertTrue(right.move(530f, 500f))
        assertEquals(-1, right.up(650f, 510f))
    }

    @Test fun aTapStaysATap() {
        val g = gesture()
        assertFalse(g.move(510f, 508f))
        assertFalse(g.horizontal)
        assertEquals(0, g.up(510f, 508f))
    }

    @Test fun aVerticalMoveIsThePagesEvenIfItTurnsLater() {
        val g = gesture()
        assertFalse(g.move(505f, 540f))
        assertFalse(g.move(300f, 545f))
        assertEquals(0, g.up(300f, 545f))
    }

    @Test fun aShortSwipeGoesBack() {
        val g = gesture()
        assertTrue(g.move(460f, 500f))
        assertEquals(0, g.up(420f, 500f))
    }

    @Test fun eachGestureStartsClean() {
        val g = gesture()
        g.move(400f, 500f)
        g.down(0f, 0f)
        assertFalse(g.horizontal)
    }

    // ── only the last picture counts
    @Test fun requestsWhileDrawingAreReplacedNotQueued() {
        val q = NewestJob<String>()
        assertTrue(q.offer("a"))
        val a = q.take()!!
        assertFalse(q.offer("b"))
        assertFalse(q.offer("c"))
        assertFalse("a is old", q.isLatest(a))
        val c = q.take()!!
        assertEquals("c", c.value)
        assertTrue(q.isLatest(c))
        assertNull(q.take())
        assertTrue("the worker ended: start another", q.offer("d"))
    }

    @Test fun theSameDesignAskedAgainIsNotTheOldPicture() {
        val q = NewestJob<String>()
        q.offer("a")
        val first = q.take()!!
        q.offer("b"); q.offer("a")
        assertFalse(q.isLatest(first))
    }

    // ── "Aparcada fa 4 hores"
    private val hours = 4 * 3600_000L
    private fun ca(s: String, template: String = "Aparcada %1\$s", age: Long = hours) = InSentence.relativeTime(s, template, age, Locale("ca"))

    @Test fun relativeTimeInsideTheSentenceStartsInLowerCase() {
        assertEquals("fa 4 hores", ca("Fa 4 hores"))
        assertEquals("vor 4 Stunden", InSentence.relativeTime("Vor 4 Stunden", "Abgestellt %1\$s", hours, Locale.GERMAN))
        assertEquals("4 hours ago", InSentence.relativeTime("4 hours ago", "Parked %1\$s", hours, Locale.ENGLISH))
        assertEquals("4시간 전", InSentence.relativeTime("4시간 전", "%1\$s에 주차됨", hours, Locale.KOREAN))
        assertEquals("", ca(""))
    }

    @Test fun firstInTheSentenceOrADateKeepItsCapital() {
        assertEquals("Dün", InSentence.relativeTime("Dün", "%1\$s park edildi", 26 * 3600_000L, Locale("tr")))
        assertEquals("December 12", InSentence.relativeTime("December 12", "Parked %1\$s", 9 * 24 * 3600_000L, Locale.ENGLISH))
    }

    // ── «Nearby devices»
    @Test fun laterInOurExplanationStillLeavesAndroidsQuestion() {
        assertTrue(NearbyAsk.canAskSystem(systemAsked = false, rationale = false))
        assertFalse(NearbyAsk.shouldExplain(explained = true, legacy = false, systemAsked = false))
    }

    @Test fun anInstallFromBeforeIsNotExplainedAgainButIsAsked() {
        assertFalse(NearbyAsk.shouldExplain(explained = false, legacy = true, systemAsked = false))
        assertTrue(NearbyAsk.canAskSystem(systemAsked = false, rationale = false))
    }

    @Test fun refusedForGoodGoesToTheSettings() {
        assertFalse(NearbyAsk.canAskSystem(systemAsked = true, rationale = false))
        assertTrue(NearbyAsk.canAskSystem(systemAsked = true, rationale = true))
    }

    // ── new colours
    @Test fun onlyHomeWaitsAndOnlyWhileConnecting() {
        assertFalse(RideThemeStore.mayRecreate(isHome = true, phase = Phase.STARTING_AA))
        assertFalse(RideThemeStore.mayRecreate(isHome = true, phase = Phase.JOINING_WIFI))
        assertTrue(RideThemeStore.mayRecreate(isHome = true, phase = Phase.STREAMING))
        assertTrue(RideThemeStore.mayRecreate(isHome = true, phase = Phase.IDLE))
        assertTrue(RideThemeStore.mayRecreate(isHome = false, phase = Phase.JOINING_WIFI))
    }
}
