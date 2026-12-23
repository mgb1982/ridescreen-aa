// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.GroupKeepAlive.ServiceAction
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveKeepAliveTest {
    private fun action(sharing: Boolean = true, running: Boolean = false, visible: Boolean = true, permission: Boolean = true, bike: Boolean = false) =
        LiveKeepAlive.serviceAction(sharing, running, visible, permission, bike)

    @Test fun startsOnlyFromAVisibleScreenWithThePermission() {
        assertEquals(ServiceAction.START, action())
        assertEquals(ServiceAction.NONE, action(visible = false))   // resumed in the background after a kill
        assertEquals(ServiceAction.NONE, action(permission = false))
        assertEquals(ServiceAction.NONE, action(running = true))
    }

    @Test fun theBikeSessionNeedsNoSecondNotification() {
        assertEquals(ServiceAction.NONE, action(bike = true))
        // Started before the bike connected: it stays, or the pocket would be left without it.
        assertEquals(ServiceAction.NONE, action(running = true, bike = true))
    }

    @Test fun endsWithTheLinkWhateverElseHappens() {
        for (visible in listOf(true, false)) for (bike in listOf(true, false)) {
            assertEquals(ServiceAction.STOP, action(sharing = false, running = true, visible = visible, bike = bike))
            assertEquals(ServiceAction.NONE, action(sharing = false, running = false, visible = visible, bike = bike))
        }
    }
}
