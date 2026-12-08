// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.GroupKeepAlive.ServiceAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupKeepAliveTest {
    @Test fun startsOnlyWithTheAppVisibleAndThePermission() {
        assertEquals(ServiceAction.START, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = false, appVisible = true, hasLocationPermission = true))
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = false, appVisible = false, hasLocationPermission = true))
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = false, appVisible = true, hasLocationPermission = false))
    }

    @Test fun neverStartsTwice() {
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = true, appVisible = true, hasLocationPermission = true))
    }

    @Test fun staysWhileTheGroupLastsWhateverElseChanges() {
        // The app goes to the background, or the permission is taken away: the running service is not touched.
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = true, appVisible = false, hasLocationPermission = true))
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = true, appVisible = false, hasLocationPermission = false))
    }

    @Test fun stopsWhenTheGroupIsOver() {
        assertEquals(ServiceAction.STOP, GroupKeepAlive.serviceAction(groupActive = false, serviceRunning = true, appVisible = false, hasLocationPermission = true))
        assertEquals(ServiceAction.STOP, GroupKeepAlive.serviceAction(groupActive = false, serviceRunning = true, appVisible = true, hasLocationPermission = true))
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = false, serviceRunning = false, appVisible = true, hasLocationPermission = true))
    }

    @Test fun bikeSessionStartHandsNothingOver() {
        // Group service running, the bike session starts: still one loop, the service stays (no START, no STOP).
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = true, appVisible = false, hasLocationPermission = true))
        assertTrue(GroupKeepAlive.mayPost(appVisible = false, bikeSession = true, serviceRunning = true))
    }

    @Test fun bikeSessionEndInThePocketKeepsPosting() {
        // The session ended with the screen off: the group service, started earlier, carries on.
        assertTrue(GroupKeepAlive.mayPost(appVisible = false, bikeSession = false, serviceRunning = true))
    }

    @Test fun bikeSessionAloneKeepsPostingAndItsEndPauses() {
        // Group resumed after a restart and the bike connected by itself: no group service (it cannot start in the background).
        assertEquals(ServiceAction.NONE, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = false, appVisible = false, hasLocationPermission = true))
        assertTrue(GroupKeepAlive.mayPost(appVisible = false, bikeSession = true, serviceRunning = false))
        assertFalse(GroupKeepAlive.mayPost(appVisible = false, bikeSession = false, serviceRunning = false))
        // Opening the app starts the service and posting resumes.
        assertEquals(ServiceAction.START, GroupKeepAlive.serviceAction(groupActive = true, serviceRunning = false, appVisible = true, hasLocationPermission = true))
        assertTrue(GroupKeepAlive.mayPost(appVisible = true, bikeSession = false, serviceRunning = false))
    }

    @Test fun gpsRelaxesOnlyAfterTwoMinutesStill() {
        assertEquals(GroupKeepAlive.GPS_MOVING_MS, GroupKeepAlive.gpsIntervalMs(moving = true, stillForMs = 0L))
        assertEquals(GroupKeepAlive.GPS_MOVING_MS, GroupKeepAlive.gpsIntervalMs(moving = false, stillForMs = 119_999L))
        assertEquals(GroupKeepAlive.GPS_STILL_MS, GroupKeepAlive.gpsIntervalMs(moving = false, stillForMs = 120_000L))
        // Moving wins even if the still clock was not reset yet.
        assertEquals(GroupKeepAlive.GPS_MOVING_MS, GroupKeepAlive.gpsIntervalMs(moving = true, stillForMs = 500_000L))
    }

    @Test fun relaxedGpsStillFeedsAStoppedPost() {
        // A stopped rider posts every 30 s with a fix under 45 s old: the relaxed interval must leave room for a missed fix.
        assertTrue(GroupKeepAlive.GPS_STILL_MS * 2 <= GroupRideConfig.STOPPED_GAP_MS)
        assertTrue(GroupKeepAlive.GPS_STILL_MS * 2 < GroupRideConfig.MAX_FIX_AGE_MS)
    }
}
