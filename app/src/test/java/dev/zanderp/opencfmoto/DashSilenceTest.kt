// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

class DashSilenceTest {
    private val timeout = SocketTimeoutException("failed to connect after 3000ms")

    @Test fun aHungDashIsToldAfterTwoUnansweredCalls() {
        var n = DashSilence.after(0, timeout, linkUp = true)
        assertFalse("one can be a dash that is only slow", DashSilence.tell(n, pictured = true))
        n = DashSilence.after(n, timeout, linkUp = true)
        assertTrue(DashSilence.tell(n, pictured = true))
    }

    @Test fun aDashThatRefusesIsRestartingNotHung() {
        val n = DashSilence.after(1, ConnectException("ECONNREFUSED"), linkUp = true)
        assertEquals(0, n)
        assertEquals("it starts again", 1, DashSilence.after(n, timeout, linkUp = true))
    }

    @Test fun aBikeSwitchedOffIsNotAHungDash() {
        assertEquals(0, DashSilence.after(1, timeout, linkUp = false))
        assertEquals(0, DashSilence.after(1, IOException("the bike's network is gone"), linkUp = false))
    }

    @Test fun withoutAPictureBeforeItSaysNothing() = assertFalse(DashSilence.tell(5, pictured = false))
}
