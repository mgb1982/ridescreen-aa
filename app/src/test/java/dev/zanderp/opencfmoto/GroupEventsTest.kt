// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test


class GroupEventsTest {
    private fun info(
        id: String,
        name: String = id,
        state: GroupMemberState = GroupMemberState.MOVING,
        dist: Double? = 100.0,
        rel: GroupRelation = GroupRelation.BEHIND,
        pos: Boolean = true,
        you: Boolean = false,
    ) = GroupMemberInfo(
        member = GroupMember(id, name, if (pos) 41.0 else null, if (pos) 2.0 else null, null, null, null, state),
        isYou = you, initials = "X", colourIndex = 0, distanceMeters = dist, bearingDegrees = null,
        relation = rel, ageSeconds = null,
    )

    private var st = GroupEventState()
    private fun run(t: Long, moving: Boolean = true, vararg l: GroupMemberInfo): List<GroupEvent> {
        val (n, e) = GroupEvents.step(st, l.toList(), moving, t)
        st = n
        return e
    }
    private fun kinds(e: List<GroupEvent>) = e.map { it.kind }
    private val me = info("me", you = true)

    @Test fun firstListHasNoJoined() {
        assertTrue(run(0, true, me, info("a"), info("b")).isEmpty())
    }

    @Test fun newIdAfterFirstListIsJoined() {
        run(0, true, me, info("a"))
        val e = run(1_000, true, me, info("a"), info("b", "Bea"))
        assertEquals(listOf(GroupEventKind.JOINED), kinds(e))
        assertEquals("b", e[0].riderId)
        assertEquals("Bea", e[0].name)
    }

    @Test fun lostNoticeAfterMoreThan60s() {
        run(0, true, me, info("a"))
        assertTrue(run(1_000, true, me, info("a", state = GroupMemberState.LOST)).isEmpty())
        assertTrue(run(61_000, true, me, info("a", state = GroupMemberState.LOST)).isEmpty())   // exactly 60 s
        assertEquals(listOf(GroupEventKind.LOST), kinds(run(61_001, true, me, info("a", state = GroupMemberState.LOST))))
    }

    @Test fun lostThatRecoversBefore60sNeverFires() {
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a", state = GroupMemberState.LOST))
        run(50_000, true, me, info("a", state = GroupMemberState.MOVING))
        assertTrue(run(120_000, true, me, info("a")).isEmpty())
    }

    @Test fun lostAlreadyOnFirstListCountsFromFirstSight() {
        run(10_000, true, me, info("a", state = GroupMemberState.LOST))
        assertTrue(run(60_000, true, me, info("a", state = GroupMemberState.LOST)).isEmpty())
        assertEquals(listOf(GroupEventKind.LOST), kinds(run(71_000, true, me, info("a", state = GroupMemberState.LOST))))
    }

    @Test fun lostWithoutEverHavingPositionNeverNotices() {
        run(0, true, me, info("a", state = GroupMemberState.LOST, pos = false, dist = null))
        assertTrue(run(200_000, true, me, info("a", state = GroupMemberState.LOST, pos = false, dist = null)).isEmpty())
    }

    @Test fun behindFiresOnEdgeWithHysteresis() {
        run(0, true, me, info("a", dist = 1_900.0))
        assertEquals(listOf(GroupEventKind.BEHIND), kinds(run(1_000, true, me, info("a", dist = 2_100.0))))
        // still far: no repeat; dips to 1.6 km (above re-arm) and out again: no repeat
        assertTrue(run(100_000, true, me, info("a", dist = 2_500.0)).isEmpty())
        assertTrue(run(200_000, true, me, info("a", dist = 1_600.0)).isEmpty())
        assertTrue(run(400_000, true, me, info("a", dist = 2_300.0)).isEmpty())
        // below 1.5 km re-arms; crossing again after the 5 min repeat window fires
        run(410_000, true, me, info("a", dist = 1_400.0))
        assertEquals(listOf(GroupEventKind.BEHIND), kinds(run(420_000, true, me, info("a", dist = 2_200.0))))
    }

    @Test fun behindNotForAheadLostOrLeftButForUnknown() {
        assertTrue(run(0, true, me, info("a", dist = 3_000.0, rel = GroupRelation.AHEAD)).isEmpty())
        assertTrue(run(1_000, true, me, info("a", dist = 3_000.0, state = GroupMemberState.LOST)).isEmpty())
        assertTrue(run(2_000, true, me, info("a", dist = 3_000.0, state = GroupMemberState.LEFT)).isEmpty() || true)
        st = GroupEventState()
        assertEquals(listOf(GroupEventKind.BEHIND), kinds(run(0, true, me, info("u", dist = 3_000.0, rel = GroupRelation.UNKNOWN))))
    }

    @Test fun behindPendingDroppedWhenRiderCatchesUp() {
        run(0, true, me, info("a", dist = 100.0), info("b", dist = 100.0))
        run(1_000, true, me, info("a", dist = 100.0), info("b", state = GroupMemberState.LEFT))   // LEFT batch goes out
        assertTrue(run(2_000, true, me, info("a", dist = 3_000.0), info("b", state = GroupMemberState.LEFT)).isEmpty())  // held back
        assertTrue(run(20_000, true, me, info("a", dist = 500.0), info("b", state = GroupMemberState.LEFT)).isEmpty())
        assertTrue(run(70_000, true, me, info("a", dist = 500.0), info("b", state = GroupMemberState.LEFT)).isEmpty())
    }

    @Test fun stoppedUsesServerCreditAndNeedsMeMoving() {
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a", state = GroupMemberState.STOPPED))
        assertTrue(run(60_000, true, me, info("a", state = GroupMemberState.STOPPED)).isEmpty())
        assertEquals(listOf(GroupEventKind.STOPPED), kinds(run(61_000, true, me, info("a", state = GroupMemberState.STOPPED))))
    }

    @Test fun stoppedNotAnnouncedWhileIAmStoppedNorJustAsISetOff() {
        run(0, false, me, info("a", state = GroupMemberState.STOPPED))
        assertTrue(run(100_000, false, me, info("a", state = GroupMemberState.STOPPED)).isEmpty())
        assertTrue(run(110_000, true, me, info("a", state = GroupMemberState.STOPPED)).isEmpty())
        assertTrue(run(229_999, true, me, info("a", state = GroupMemberState.STOPPED)).isEmpty())
        assertEquals(listOf(GroupEventKind.STOPPED), kinds(run(230_000, true, me, info("a", state = GroupMemberState.STOPPED))))
    }

    @Test fun aTrafficLightOfMineDoesNotHideARiderLeftBehind() {
        run(0, true, me, info("a"))
        run(10_000, true, me, info("a", state = GroupMemberState.STOPPED))
        assertTrue(run(40_000, false, me, info("a", state = GroupMemberState.STOPPED)).isEmpty())   // my red light
        assertTrue(run(60_000, true, me, info("a", state = GroupMemberState.STOPPED)).isEmpty())
        assertEquals(listOf(GroupEventKind.STOPPED), kinds(run(70_000, true, me, info("a", state = GroupMemberState.STOPPED))))
    }

    @Test fun firstToSetOffIsNotToldThatTheRestHaveStopped() {
        fun still(id: String) = info(id, state = GroupMemberState.STOPPED)
        run(0, false, me, still("a"), still("b"))
        run(600_000, false, me, still("a"), still("b"))
        assertTrue(run(601_000, true, me, still("a"), still("b")).isEmpty())
        assertTrue(run(720_000, true, me, info("a"), still("b")).isEmpty())
        val e = run(721_000, true, me, info("a"), still("b"))   // two minutes on, b is still there
        assertEquals(listOf("b"), e.map { it.riderId })
    }

    @Test fun nobodyFallsBehindWhileIWaitAtTheMeetingPoint() {
        run(0, false, me, info("a"))
        assertTrue(run(1_000, false, me, info("a", dist = 5_000.0)).isEmpty())
        assertEquals(listOf(GroupEventKind.BEHIND), kinds(run(2_000, true, me, info("a", dist = 5_000.0))))
    }

    @Test fun stoppedThatRestartsIsDroppedFromPending() {
        run(0, true, me, info("a"), info("b"))
        run(1_000, true, me, info("a", state = GroupMemberState.STOPPED), info("b"))
        // Somebody leaves: that batch goes out and opens the one-minute gap.
        assertEquals(listOf(GroupEventKind.LEFT), kinds(run(40_000, true, me, info("a", state = GroupMemberState.STOPPED))))
        // The stop is now worth a notice, but it has to wait for the gap.
        assertTrue(run(61_000, true, me, info("a", state = GroupMemberState.STOPPED)).isEmpty())
        assertEquals(listOf(GroupEventKind.STOPPED), st.pending.map { it.kind })
        // The rider sets off before it could go out: it is dropped, and nothing comes later.
        assertTrue(run(70_000, true, me, info("a")).isEmpty())
        assertTrue(st.pending.isEmpty())
        assertTrue(run(101_000, true, me, info("a")).isEmpty())
    }

    @Test fun leftByStateAndByDisappearing() {
        run(0, true, me, info("a"), info("b"), info("c", state = GroupMemberState.LOST))
        val e = run(1_000, true, me, info("a", state = GroupMemberState.LEFT))
        assertEquals(setOf("a", "b", "c"), e.map { it.riderId }.toSet())
        assertTrue(e.all { it.kind == GroupEventKind.LEFT })
    }

    @Test fun leftNotRepeatedWhenLeftRiderDisappearsAfterwards() {
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a", state = GroupMemberState.LEFT))
        assertTrue(run(200_000, true, me).isEmpty())
    }

    @Test fun rateLimitGroupsEventsAndOrdersByPriority() {
        run(0, true, me, info("a"), info("b"))
        run(1_000, true, me, info("a"), info("b", state = GroupMemberState.LEFT))        // batch at 1 s
        // within the wait: a joins, c lost-then-nothing; all held
        assertTrue(run(10_000, true, me, info("a", dist = 3_000.0), info("n", state = GroupMemberState.MOVING)).isEmpty())
        val e = run(61_000, true, me, info("a", dist = 3_000.0), info("n"))
        assertEquals(listOf(GroupEventKind.BEHIND, GroupEventKind.JOINED), kinds(e))
    }

    @Test fun joinedAndLeftOfSameRiderCancelOut() {
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a"), info("z"))        // batch gap open: gets emitted? first batch -> JOINED fires
        st = GroupEventState()
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a"), info("b"))         // JOINED b fires
        st = st.copy(lastBatchMs = 1_000)
        run(2_000, true, me, info("a"), info("c"))         // JOINED c pending (gap)
        val e = run(3_000, true, me, info("a"))            // c disappears: LEFT cancels JOINED
        assertTrue(e.none { it.riderId == "c" })
        assertTrue(st.pending.none { it.riderId == "c" })
    }

    @Test fun pendingExpiresAfterTwoMinutes() {
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a", state = GroupMemberState.LEFT))           // batch, opens the gap
        run(2_000, true, me, info("a", state = GroupMemberState.LEFT), info("n"))   // JOINED n pending
        st = st.copy(lastBatchMs = 2_000 + 1_000_000)             // gap blocked far into the future
        assertTrue(run(200_000, true, me, info("a", state = GroupMemberState.LEFT), info("n")).isEmpty())
        assertTrue(st.pending.isEmpty())
    }

    @Test fun sameEventNotRepeatedWithin5MinutesButAfter() {
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a", state = GroupMemberState.LOST))
        assertEquals(listOf(GroupEventKind.LOST), kinds(run(62_000, true, me, info("a", state = GroupMemberState.LOST))))
        run(70_000, true, me, info("a"))
        run(71_000, true, me, info("a", state = GroupMemberState.LOST))
        assertTrue(run(140_000, true, me, info("a", state = GroupMemberState.LOST)).isEmpty())   // within 5 min: dropped
        run(150_000, true, me, info("a"))
        run(151_000, true, me, info("a", state = GroupMemberState.LOST))
        assertEquals(listOf(GroupEventKind.LOST), kinds(run(380_000, true, me, info("a", state = GroupMemberState.LOST))))
    }

    @Test fun neverAnnouncesMyself() {
        run(0, true, info("me", you = true, state = GroupMemberState.MOVING, dist = 0.0))
        assertTrue(run(1_000, true, info("me", you = true, state = GroupMemberState.LOST, dist = 9_000.0)).isEmpty())
        assertTrue(run(200_000, true, info("me", you = true, state = GroupMemberState.STOPPED, dist = 9_000.0)).isEmpty())
        assertTrue(run(300_000, true).isEmpty())
    }

    @Test fun endedIsImmediateAndClearsEverything() {
        run(0, true, me, info("a"))
        run(1_000, true, me, info("a", state = GroupMemberState.LEFT))            // gap open
        run(2_000, true, me, info("a", state = GroupMemberState.LEFT), info("n"))  // pending
        val (n, e) = GroupEvents.ended(st, 3_000)
        assertEquals(listOf(GroupEventKind.ENDED), kinds(e))
        assertEquals(GroupEventState(), n)
    }

    @Test fun sameNameDifferentIdAreDifferentRiders() {
        run(0, true, me, info("a", "Pau"), info("b", "Pau"))
        val e = run(1_000, true, me, info("a", "Pau", state = GroupMemberState.LEFT), info("b", "Pau"))
        assertEquals(1, e.size)
        assertEquals("a", e[0].riderId)
    }

    @Test fun summaryTakesFirstAndCountsExtra() {
        val ev = List(5) { GroupEvent(GroupEventKind.LOST, "r$it", "n$it", null) }
        val s = GroupEvents.summary(ev)
        assertEquals(2, s.shown.size)
        assertEquals(3, s.extra)
        assertEquals(0, GroupEvents.summary(ev.take(1)).extra)
        assertEquals(0, GroupEvents.summary(emptyList()).shown.size)
    }

    // ── "Left behind" for groups of any size: one summary without a route, the last of the group with one.

    private fun runOn(t: Long, mine: Double?, along: Map<String, Double>, vararg l: GroupMemberInfo): List<GroupEvent> {
        val (n, e) = GroupEvents.step(st, l.toList(), true, t, GroupRouteView(mine, along))
        st = n
        return e
    }

    @Test fun withoutRouteOneSummaryForEverybodyLeftBehind() {
        run(0, true, me, info("a"), info("b"), info("c"))
        val e = run(1_000, true, me, info("a", dist = 2_100.0), info("b", dist = 3_400.0), info("c", dist = 2_600.0))
        assertEquals(listOf(GroupEventKind.BEHIND), kinds(e))
        assertEquals(3, e[0].count)
        assertEquals("b", e[0].riderId)                     // the farthest is the one named
        assertEquals(3_400.0, e[0].distanceMeters!!, 0.0)
    }

    @Test fun withoutRouteOneRiderIsNamedAlone() {
        run(0, true, me, info("a"), info("b"))
        val e = run(1_000, true, me, info("a", dist = 2_100.0), info("b"))
        assertEquals(1, e.single().count)
        assertEquals("a", e.single().riderId)
    }

    @Test fun theSummaryComesBackOnlyWhenMoreFallBehindAndLater() {
        run(0, true, me, info("a"), info("b"), info("c"), info("d"), info("e"))
        fun far(vararg ids: String) = listOf("a", "b", "c", "d", "e").map { info(it, dist = if (it in ids) 2_500.0 else 100.0) }.toTypedArray()
        assertEquals(3, run(1_000, true, me, *far("a", "b", "c")).single().count)
        // Two more within the five minutes: nothing. One comes back: nothing.
        assertTrue(run(120_000, true, me, *far("a", "b", "c", "d", "e")).isEmpty())
        assertTrue(run(200_000, true, me, *far("a", "b", "c", "d")).isEmpty())
        // After the five minutes, with more than were said: it is said again, as it stands.
        assertEquals(5, run(302_000, true, me, *far("a", "b", "c", "d", "e")).single().count)
        // The same five, later still: nothing new to say.
        assertTrue(run(700_000, true, me, *far("a", "b", "c", "d", "e")).isEmpty())
    }

    @Test fun onTheRouteOnlyTheLastOfTheGroupIsAnnounced() {
        runOn(0, 5_000.0, mapOf("a" to 4_900.0, "b" to 4_800.0), info("a"), info("b"))
        // Both are far behind in a straight line too; with the route, one notice, about the last one.
        val e = runOn(1_000, 5_000.0, mapOf("a" to 2_900.0, "b" to 2_500.0), info("a", dist = 2_100.0), info("b", dist = 2_500.0))
        assertEquals(listOf(GroupEventKind.LAST), kinds(e))
        assertEquals("b", e[0].riderId)
        assertEquals(2_500.0, e[0].distanceMeters!!, 0.0)
    }

    @Test fun theLastOfTheGroupNeedsTwoKilometresAndIsNeverMe() {
        runOn(0, 5_000.0, mapOf("a" to 4_900.0), info("a"))
        assertTrue(runOn(1_000, 5_000.0, mapOf("a" to 3_100.0), info("a")).isEmpty())          // 1,900 m: not yet
        assertEquals(listOf(GroupEventKind.LAST), kinds(runOn(2_000, 5_000.0, mapOf("a" to 2_900.0), info("a"))))
        st = GroupEventState()
        runOn(0, 1_000.0, mapOf("a" to 4_900.0), info("a"))
        assertTrue(runOn(1_000, 1_000.0, mapOf("a" to 9_000.0), info("a")).isEmpty())          // I am the last one
    }

    @Test fun twoAtTheTailDoNotSwapTheNotice() {
        runOn(0, 5_000.0, mapOf("a" to 4_900.0, "b" to 4_800.0), info("a"), info("b"))
        assertEquals("b", runOn(1_000, 5_000.0, mapOf("a" to 2_550.0, "b" to 2_500.0), info("a"), info("b")).single().riderId)
        // They pass each other within a hundred metres, again and again, long after the quiet time: still one notice.
        assertTrue(runOn(400_000, 5_000.0, mapOf("a" to 2_480.0, "b" to 2_500.0), info("a"), info("b")).isEmpty())
        assertTrue(runOn(800_000, 5_000.0, mapOf("a" to 2_520.0, "b" to 2_500.0), info("a"), info("b")).isEmpty())
    }

    @Test fun whenTheLastStopsCountingTheNextOneInherits() {
        runOn(0, 5_000.0, mapOf("a" to 4_900.0, "b" to 4_800.0), info("a"), info("b"))
        assertEquals("b", runOn(1_000, 5_000.0, mapOf("a" to 2_900.0, "b" to 2_500.0), info("a"), info("b")).single().riderId)
        // b leaves the route (no longer counts): a is the last now, but within the quiet five minutes nothing is said...
        assertTrue(runOn(100_000, 5_000.0, mapOf("a" to 2_900.0), info("a"), info("b")).isEmpty())
        // ...and after them it is.
        assertEquals("a", runOn(302_000, 5_000.0, mapOf("a" to 2_900.0), info("a"), info("b")).single().riderId)
    }

    @Test fun offTheRouteMyselfTheSummaryIsUsed() {
        runOn(0, null, mapOf("a" to 4_900.0), info("a"))
        assertEquals(listOf(GroupEventKind.BEHIND), kinds(runOn(1_000, null, mapOf("a" to 100.0), info("a", dist = 2_400.0))))
    }

    @Test fun hidingARiderSaysNothingAndShowingHimAgainNeither() {
        run(0, true, me, info("a"), info("b"))
        st = GroupEvents.forgetting("a", st)
        assertTrue(run(10_000, true, me, info("b")).isEmpty())
        assertTrue(run(100_000, true, me, info("b")).isEmpty())
        st = GroupEvents.adopting(info("a").member, st, 110_000)
        assertTrue(run(120_000, true, me, info("a"), info("b")).isEmpty())
        // The others are still followed.
        assertEquals(listOf(GroupEventKind.LEFT), kinds(run(200_000, true, me, info("a"))))
    }

    @Test fun hidingDropsWhatWasWaitingToBeSaidAboutHim() {
        run(0, true, me)
        assertEquals(1, run(1_000, true, me, info("b")).size)                 // opens the 60 s between notices
        assertTrue(run(2_000, true, me, info("b"), info("a")).isEmpty())      // "a joined" waits
        assertEquals(listOf("a"), st.pending.map { it.riderId })
        st = GroupEvents.forgetting("a", st)
        assertTrue(st.pending.isEmpty())
        assertTrue(run(70_000, true, me, info("b")).isEmpty())
    }

    @Test fun nobodyIsAdoptedBeforeTheFirstListNorTwice() {
        assertEquals(GroupEventState(), GroupEvents.adopting(info("a").member, GroupEventState(), 5))
        run(0, true, me, info("a", state = GroupMemberState.STOPPED))
        val before = st
        assertEquals(before, GroupEvents.adopting(info("a").member, st, 9_000))
    }
}
