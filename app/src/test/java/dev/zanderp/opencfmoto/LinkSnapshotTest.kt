// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkSnapshotTest {
    @Test fun healthyLink() {
        assertEquals(
            "[LINK] dash stopped pulling · network up · rssi=-46dBm tx=39Mbps rx=54Mbps 5180MHz",
            LinkSnapshot.line("dash stopped pulling", true, -46, 39, 54, 5180),
        )
    }

    @Test fun weakLinkIsFlagged() {
        assertEquals(
            "[LINK] probe failed · network up · rssi=-82dBm (weak) tx=6Mbps rx=6Mbps 5180MHz not validated",
            LinkSnapshot.line("probe failed", true, -82, 6, 6, 5180, validated = false),
        )
    }

    @Test fun networkGone() {
        assertEquals("[LINK] watchdog · no bike network (Android dropped it)", LinkSnapshot.line("watchdog", false, -40, 1, 1, 5180))
    }

    @Test fun noWifiDetails() {
        assertEquals("[LINK] watchdog · network up, no Wi-Fi details", LinkSnapshot.line("watchdog", true, null, null, null, null))
    }

    @Test fun unknownSpeedsAreLeftOut() {
        assertEquals("[LINK] x · network up · rssi=-60dBm", LinkSnapshot.line("x", true, -60, -1, -1, 0))
    }

    @Test fun unknownRssi() {
        assertNull(LinkSnapshot.known(-127))
        assertEquals(-75, LinkSnapshot.known(-75))
    }
}
