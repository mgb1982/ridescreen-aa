// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTicketsTest {
    @Test
    fun otherSourceDoesNotCancel() {
        val t = SearchTickets()
        val phone = SearchTickets.key("phone", liveOnly = false)
        val dash = SearchTickets.key("dash", liveOnly = false)
        val a = t.next(phone)
        val b = t.next(dash)
        assertTrue(t.isLatest(phone, a))
        assertTrue(t.isLatest(dash, b))
    }

    @Test
    fun sameSourceNewestWins() {
        val t = SearchTickets()
        val k = SearchTickets.key("phone", liveOnly = true)
        val a = t.next(k)
        val b = t.next(k)
        assertFalse(t.isLatest(k, a))
        assertTrue(t.isLatest(k, b))
    }

    @Test
    fun goIsNotCancelledByTypingInTheSameScreen() {
        val t = SearchTickets()
        val go = t.next(SearchTickets.key("", liveOnly = false))
        t.next(SearchTickets.key("", liveOnly = true)) // another letter typed afterwards
        assertTrue(t.isLatest(SearchTickets.key("", liveOnly = false), go))
    }

    @Test fun aServerThatCannotBeReachedIsLeftAloneForAWhile() {
        val p = ServerPause(600_000L)
        assertFalse("asked the first time", p.on(1_000L))
        p.start(1_000L)
        assertTrue(p.on(2_000L) && p.on(600_999L))
        assertFalse("and again later", p.on(601_000L))
    }
}
