// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words over the Connect button say what is going on, and only that. */
class ConnectionLabelTest {
    private fun label(p: Phase, pictured: Boolean = false, explained: Boolean = true) = ConnectionState.labelOf(p, pictured, explained)

    @Test fun nothingIsDroppedBeforeTheFirstPicture() {
        assertEquals(R.string.conn_pxc_connecting, label(Phase.RECONNECTING))
        assertEquals(R.string.conn_reconnecting, label(Phase.RECONNECTING, pictured = true))
    }

    @Test fun anErrorThatExplainsItselfDoesNotSendToTheLogs() {
        assertEquals(R.string.conn_not_connected, label(Phase.ERROR))
        assertEquals(R.string.conn_error, label(Phase.ERROR, explained = false))
    }

    @Test fun theRestKeepTheirName() {
        for (p in Phase.entries) if (p != Phase.RECONNECTING && p != Phase.ERROR) assertEquals(p.labelRes, label(p))
    }

    @Test fun aPictureCountsUntilTheNextConnection() {
        var seen = false
        fun go(vararg ps: Phase): Boolean { for (p in ps) seen = ConnectionState.picturedAfter(p, seen); return seen }
        assertFalse(go(Phase.STARTING_AA, Phase.JOINING_WIFI, Phase.PXC_CONNECTING, Phase.RECONNECTING))
        assertTrue(go(Phase.STREAMING, Phase.RECONNECTING, Phase.PXC_CONNECTING, Phase.WAITING_FOR_BIKE, Phase.RECONNECTING))
        assertFalse(go(Phase.STOPPED))
        assertTrue(go(Phase.STREAMING))
        assertFalse(go(Phase.JOINING_WIFI))
    }

    /** Nobody sets MIRRORING: it said "connected" before connecting. */
    @Test fun mirroringIsNotSetBeforeConnecting() {
        val src = java.io.File("src/main/java").walk().filter { it.extension == "kt" }.map { it.readText() }
        assertEquals(0, src.count { "ConnectionState.set(Phase.MIRRORING" in it })
    }
}
