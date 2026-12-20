// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdAdapterPolicyTest {
    private val mac = "AA:BB:CC:11:22:33"

    @Test fun pairedByNameWinsOverTheSavedAddress() =
        assertEquals(ObdAdapterPolicy.Pick.PAIRED_BY_NAME, ObdAdapterPolicy.pick(true, mac))

    @Test fun savedAddressWhenNoLongerPaired() =
        assertEquals(ObdAdapterPolicy.Pick.SAVED_ADDRESS, ObdAdapterPolicy.pick(false, mac))

    @Test fun nothingWhenNotPairedAndNothingSaved() {
        assertEquals(ObdAdapterPolicy.Pick.NONE, ObdAdapterPolicy.pick(false, null))
        assertEquals(ObdAdapterPolicy.Pick.NONE, ObdAdapterPolicy.pick(false, ""))
    }

    @Test fun aBrokenSavedAddressIsIgnored() =
        assertEquals(ObdAdapterPolicy.Pick.NONE, ObdAdapterPolicy.pick(false, "not-a-mac"))

    @Test fun macCheck() {
        assertTrue(ObdAdapterPolicy.isMac(mac))
        assertTrue(ObdAdapterPolicy.isMac("aa:bb:cc:11:22:33"))
        assertFalse(ObdAdapterPolicy.isMac("AA:BB:CC:11:22"))
        assertFalse(ObdAdapterPolicy.isMac("AA:BB:CC:11:22:GG"))
        assertFalse(ObdAdapterPolicy.isMac(null))
    }

    @Test fun pairedAdapterKeepsTheOldOrderWithNothingRemembered() =
        assertEquals(listOf("secure", "insecure", "channel 1"), ObdAdapterPolicy.linkOrder(null, true))

    @Test fun pairedAdapterTriesTheRememberedLinkFirst() {
        assertEquals(listOf("insecure", "secure", "channel 1"), ObdAdapterPolicy.linkOrder("insecure", true))
        assertEquals(listOf("channel 1", "secure", "insecure"), ObdAdapterPolicy.linkOrder("channel 1", true))
    }

    @Test fun withoutABondTheSecureLinkIsNeverTried() {
        assertEquals(listOf("insecure", "channel 1"), ObdAdapterPolicy.linkOrder(null, false))
        assertEquals(listOf("insecure", "channel 1"), ObdAdapterPolicy.linkOrder("secure", false))
        assertEquals(listOf("channel 1", "insecure"), ObdAdapterPolicy.linkOrder("channel 1", false))
    }

    @Test fun anUnknownRememberedLinkIsIgnored() =
        assertEquals(listOf("secure", "insecure", "channel 1"), ObdAdapterPolicy.linkOrder("bogus", true))

    @Test fun warnsAtOnceWhenThereIsNothingToTry() {
        assertTrue(ObdAdapterPolicy.shouldWarn(ObdAdapterPolicy.Pick.NONE, 0, false))
        assertFalse(ObdAdapterPolicy.shouldWarn(ObdAdapterPolicy.Pick.NONE, 0, true))
    }

    @Test fun warnsOnlyAfterRepeatedFailuresOnTheSavedAddress() {
        assertFalse(ObdAdapterPolicy.shouldWarn(ObdAdapterPolicy.Pick.SAVED_ADDRESS, 1, false))
        assertTrue(ObdAdapterPolicy.shouldWarn(ObdAdapterPolicy.Pick.SAVED_ADDRESS, 2, false))
        assertFalse(ObdAdapterPolicy.shouldWarn(ObdAdapterPolicy.Pick.SAVED_ADDRESS, 9, true))
    }

    @Test fun neverWarnsWhileThePairingIsThere() =
        assertFalse(ObdAdapterPolicy.shouldWarn(ObdAdapterPolicy.Pick.PAIRED_BY_NAME, 50, false))

    @Test fun savesOnlyWhatChanged() {
        assertTrue(ObdAdapterPolicy.needsSave(null, null, null, "V", mac, "insecure"))
        assertFalse(ObdAdapterPolicy.needsSave("V", mac, "insecure", "V", mac.lowercase(), "insecure"))
        assertTrue(ObdAdapterPolicy.needsSave("V", mac, "insecure", "V", mac, "secure"))
        assertTrue(ObdAdapterPolicy.needsSave("V", mac, "insecure", "Other", mac, "insecure"))
        assertTrue(ObdAdapterPolicy.needsSave("V", mac, "insecure", "V", "AA:BB:CC:11:22:44", "insecure"))
    }

    @Test fun bondLineHasStatesAndReasonButNoAddress() {
        val line = ObdAdapterPolicy.bondLine(12, 10, 9)
        assertEquals("saved adapter bond BONDED → NONE (reason 9)", line)
        assertFalse(line.contains(":"))
        assertEquals("saved adapter bond BONDING → BONDED (reason -1)", ObdAdapterPolicy.bondLine(11, 12, -1))
        assertTrue(ObdAdapterPolicy.bondLine(-1, 7, -1).contains("state 7"))
    }
}
