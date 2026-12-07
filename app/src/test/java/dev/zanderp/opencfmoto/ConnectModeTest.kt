package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectModeTest {
    @Test fun neverChosenIsAndroidAuto() = assertEquals(ConnectMode.ANDROID_AUTO, ConnectMode.fromStored(null))
    @Test fun unknownValueIsAndroidAuto() = assertEquals(ConnectMode.ANDROID_AUTO, ConnectMode.fromStored("mirror"))
    @Test fun storedValuesRoundTrip() {
        for (m in ConnectMode.entries) assertEquals(m, ConnectMode.fromStored(m.stored))
    }
}
