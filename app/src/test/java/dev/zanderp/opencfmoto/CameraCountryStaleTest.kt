// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCountryStaleTest {
    private val t0 = 1_000_000.0

    @Test fun nextToFranceAnOldAnswerExpires() {
        val figueres = KnownCountry("ES", 42.27, 2.96, t0)
        assertTrue(CameraCountryPolicy.camerasAllowed(figueres, 42.28, 2.96, t0 + 300))
        assertFalse(CameraCountryPolicy.camerasAllowed(figueres, 42.28, 2.96, t0 + 601))
        // No time given: only the distance counts, as before.
        assertTrue(CameraCountryPolicy.camerasAllowed(figueres, 42.28, 2.96))
    }

    @Test fun farFromTheBorderTimeDoesNotMatter() {
        val madrid = KnownCountry("ES", 40.42, -3.70, t0)
        assertTrue(CameraCountryPolicy.camerasAllowed(madrid, 40.43, -3.70, t0 + 6 * 3600))
    }

    @Test fun marginInsideTheBoxesIsThreeKm() {
        val figueres = KnownCountry("ES", 42.27, 2.96, t0)
        assertFalse(CameraCountryPolicy.camerasAllowed(figueres, 42.31, 2.96, t0))   // ~4.4 km
    }

    @Test fun anExpiredAnswerIsAskedAgainWithoutMoving() {
        val state = CameraCountryState(KnownCountry("ES", 42.27, 2.96, t0))
        assertTrue(state.beginRequest(42.27, 2.96, t0))
        state.finishRequest("ES", 42.27, 2.96, t0)
        assertFalse(state.beginRequest(42.27, 2.96, t0 + 120))
        assertTrue(state.beginRequest(42.27, 2.96, t0 + 700))
    }
}
