// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Port of CameraCountryTests.swift. testPersistence is not ported (UserDefaults; no persistence in the Kotlin port).
class CameraCountryTests {
    private val start = 1_000_000.0

    private fun known(code: String) = KnownCountry(code, 42.0, 2.0, start)

    @Test
    fun testUnknownCountryHidesCameras() {
        assertFalse(CameraCountryPolicy.camerasAllowed(null, 42.0, 2.0))
    }

    @Test
    fun testRestrictedCountriesHideCameras() {
        for (code in listOf("FR", "DE", "CH", "fr")) {
            assertFalse(CameraCountryPolicy.camerasAllowed(known(code), 42.0, 2.0))
        }
        assertTrue(CameraCountryPolicy.camerasAllowed(known("ES"), 42.0, 2.0))
    }

    @Test
    fun testFarFromTheKnownPositionHidesCameras() {
        // Going north from (42, 2) is the way to France: there the answer is good for 5 km only (audit of 22 Dec 2026).
        assertFalse(CameraCountryPolicy.camerasAllowed(known("ES"), 42.4, 2.0))
        assertTrue(CameraCountryPolicy.camerasAllowed(known("ES"), 41.6, 2.0))
        assertFalse(CameraCountryPolicy.camerasAllowed(known("ES"), 42.5, 2.0))
    }

    @Test
    fun testRequestsAreThrottled() {
        val state = CameraCountryState()
        assertTrue(state.beginRequest(42.0, 2.0, start))
        assertFalse(state.beginRequest(43.0, 2.0, start + 120))   // in flight
        state.finishRequest("ES", 42.0, 2.0, start)
        assertFalse(state.beginRequest(42.05, 2.0, start + 30))   // too soon
        assertFalse(state.beginRequest(42.01, 2.0, start + 600))  // too near
        assertTrue(state.beginRequest(42.05, 2.0, start + 61))
    }

    @Test
    fun testFailureBacksOffAndKeepsWhatWasKnown() {
        val state = CameraCountryState(known("ES"))
        assertTrue(state.beginRequest(42.0, 2.0, start))
        state.finishRequest(null, 42.0, 2.0, start)
        assertEquals("ES", state.known?.code)
        assertFalse(state.beginRequest(42.0, 2.0, start + 59))
        assertTrue(state.beginRequest(42.0, 2.0, start + 61))
        assertEquals(120.0, CameraCountryPolicy.retryDelay(2), 0.0)
        assertEquals(900.0, CameraCountryPolicy.retryDelay(20), 0.0)
    }
}
