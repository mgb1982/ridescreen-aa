// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.BikeLookout.Near
import org.junit.Assert.assertEquals
import org.junit.Test

class BikeLookoutTest {
    @Test fun seenOnlyIfTheBikeWasListedJustNow() {
        assertEquals(Near.SEEN, BikeLookout.judge(all = listOf(2_000, 90_000), bike = listOf(2_000)))
        assertEquals("one of its two radios is enough", Near.SEEN, BikeLookout.judge(all = listOf(3_000, 80_000), bike = listOf(80_000, 3_000)))
    }

    @Test fun switchedOffABikeStaysListedForAWhile() {
        assertEquals(Near.NOT_SEEN, BikeLookout.judge(all = listOf(1_000, 45_000), bike = listOf(45_000)))
        assertEquals("nothing fresh at all: it can't be told", Near.UNKNOWN, BikeLookout.judge(all = listOf(45_000), bike = listOf(45_000)))
    }

    @Test fun othersInSightButNotTheBike() {
        assertEquals(Near.NOT_SEEN, BikeLookout.judge(all = listOf(500), bike = emptyList()))
    }

    @Test fun thePhoneHasNotLooked() {
        assertEquals(Near.UNKNOWN, BikeLookout.judge(all = emptyList(), bike = emptyList()))
    }

    @Test fun aNewInstallationAsksForThePermissionBeforeLookingForTheBike() {
        org.junit.Assert.assertTrue(BikeLookout.askFirst(BikeLookout.Near.CANNOT_LOOK, allowed = false, answered = false))
        org.junit.Assert.assertFalse("they said no: as before", BikeLookout.askFirst(BikeLookout.Near.CANNOT_LOOK, false, true))
        org.junit.Assert.assertFalse("allowed, but location is off", BikeLookout.askFirst(BikeLookout.Near.CANNOT_LOOK, true, false))
        org.junit.Assert.assertFalse(BikeLookout.askFirst(BikeLookout.Near.SEEN, false, false))
    }
}
