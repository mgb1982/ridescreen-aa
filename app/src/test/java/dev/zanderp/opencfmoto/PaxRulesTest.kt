package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaxRulesTest {
    private val secret = "ab".repeat(24)

    @Test fun pairAcceptedOnlyWhilePairingFromTheConfirmedRider() {
        assertTrue(PaxRules.pairAccepted(true, "r1", "r1", secret))
        assertFalse(PaxRules.pairAccepted(false, "r1", "r1", secret))   // not pairing: ignore
        assertFalse(PaxRules.pairAccepted(true, null, "r1", secret))
        assertFalse(PaxRules.pairAccepted(true, "r1", "other", secret)) // another phone
    }

    @Test fun pairRejectsMalformedValues() {
        assertFalse(PaxRules.pairAccepted(true, "", "", secret))
        assertFalse(PaxRules.pairAccepted(true, "r1", "r1", ""))
        assertFalse(PaxRules.pairAccepted(true, "r1", "r1", "short"))
        assertFalse(PaxRules.pairAccepted(true, "r1", "r1", "x".repeat(200)))
        assertFalse(PaxRules.pairAccepted(true, "r1", "r1", "ab cd".repeat(8)))
    }

    @Test fun placeSlots() {
        assertTrue(PaxRules.placeSlotOk(0, 5)); assertTrue(PaxRules.placeSlotOk(4, 5))
        assertFalse(PaxRules.placeSlotOk(-1, 5)); assertFalse(PaxRules.placeSlotOk(5, 5))
    }
}
