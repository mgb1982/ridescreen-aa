package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ServiceNoticeTest {
    private fun of(map: Boolean, paused: Boolean = false, onDash: Boolean = false, noGps: Boolean = false) =
        ServiceNotice.of(map, paused, onDash, noGps)

    @Test
    fun theOwnMapNeverSaysAndroidAuto() {
        for (paused in listOf(false, true)) for (onDash in listOf(false, true)) for (noGps in listOf(false, true)) {
            assertNotEquals(ServiceNotice.ANDROID_AUTO, of(map = true, paused, onDash, noGps))
        }
    }

    @Test
    fun theMapSaysWhatItIsDoing() {
        assertEquals(ServiceNotice.MAP_CONNECTING, of(map = true))
        assertEquals(ServiceNotice.MAP, of(map = true, onDash = true))
        assertEquals(ServiceNotice.MAP_PAUSED, of(map = true, paused = true))
        assertEquals(ServiceNotice.MAP_PAUSED, of(map = true, paused = true, onDash = true, noGps = true))
    }

    /** It is the only way left to record that trip, so it goes before anything else the notice could say. */
    @Test
    fun withoutGpsTheTapIsAskedForInBoth() {
        assertEquals(ServiceNotice.TAP_FOR_TRIP, of(map = true, onDash = true, noGps = true))
        assertEquals(ServiceNotice.TAP_FOR_TRIP, of(map = false, noGps = true))
    }

    @Test
    fun androidAutoSaysAndroidAuto() {
        assertEquals(ServiceNotice.ANDROID_AUTO, of(map = false))
        assertEquals(ServiceNotice.ANDROID_AUTO, of(map = false, paused = true))
    }
}
