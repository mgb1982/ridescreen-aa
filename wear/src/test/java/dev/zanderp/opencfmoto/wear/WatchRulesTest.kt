// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class WatchRulesTest {
    private fun group(vararg al: String) = groupFrom(JSONObject("""{"n":3,"al":[${al.joinToString(",")}]}"""))
    private fun msg(id: String, k: String, ago: Int, from: String = "Marta") = """{"id":"$id","k":"$k","ago":$ago,"from":"$from"}"""

    @Test fun theFirstMessageOfTheRideBuzzes() {
        assertEquals("help", newsKind(group(msg("1", "help", 3)), emptySet()))
        assertNull(newsKind(group(msg("1", "help", 3)), setOf("1")))
        assertNull(newsKind(group(msg("1", "help", 600)), emptySet()))          // old news when the app opens
        assertNull(newsKind(group(msg("1", "ok", 3, from = "")), emptySet()))   // my own
        assertEquals("stop", newsKind(group(msg("1", "fuel", 40), msg("2", "stop", 1)), setOf("1")))
        assertNull(newsKind(group(), emptySet()))
    }

    @Test fun snapshotCarriesCameraAndLimit() {
        val s = RideStats.parse("""{"session":true,"cam":"fixed","camM":420,"lim":90,"over":true}""")!!
        assertEquals(listOf(420, 90, true), listOf(s.cameraM, s.limitKmh, s.over))
        val none = RideStats.parse("""{"session":true}""")!!
        assertEquals(listOf(null, null, false), listOf(none.cameraM, none.limitKmh, none.over))
    }

    @Test fun milesOnTheWatch() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("10.0 mi", Units.long(16_093.44, true))
            assertEquals("0.8 mi", Units.short(1_300, true))
            assertEquals("330 ft", Units.short(100, true))
            assertEquals("850 m", Units.short(850, false))
            assertEquals(62, Units.speed(100.0, true))
            assertEquals(100, Units.speed(100.0, false))
        } finally { Locale.setDefault(old) }
    }
}
