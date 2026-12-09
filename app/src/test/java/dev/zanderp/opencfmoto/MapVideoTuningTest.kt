// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapVideoTuningTest {
    @Test fun theMapAsksForLessThanAndroidAuto() {
        assertEquals(2_000_000, MapVideoTuning.bitrate(2_500_000))
        assertTrue(MapVideoTuning.bitrate(4_000_000) < 4_000_000)
    }

    @Test fun neverUnderTheFloorNorOverALowProfile() {
        assertEquals(MapVideoTuning.MIN_BITRATE, MapVideoTuning.bitrate(1_400_000))
        assertEquals(1_000_000, MapVideoTuning.bitrate(1_000_000))   // a profile already below the floor is left alone
    }

    @Test fun underWhatTheDashWasSeenToTake() {
        // About 330 KB/s on the 125X; the default must stay clearly under it.
        assertTrue(MapVideoTuning.bitrate(2_500_000) / 8 < 300_000)
        assertTrue(MapVideoTuning.MAX_FPS <= 15f)
    }
}
