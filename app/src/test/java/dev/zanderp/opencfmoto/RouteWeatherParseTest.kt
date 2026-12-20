// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteWeatherParseTest {
    private fun one(t0: Long) =
        """{"hourly":{"time":[$t0,${t0 + 3600}],"temperature_2m":[11.5,null],"precipitation":[0.0,0.4],""" +
            """"precipitation_probability":[20,null],"weather_code":[3,61]}}"""

    @Test fun oneObjectForOnePlace() {
        val r = RouteWeather.parse(one(1_000_000), 1)!!
        assertEquals(1, r.size)
        assertEquals(2, r[0].size)
        assertEquals(1_000_000_000L, r[0][0].startMs)
        assertEquals(0.2, r[0][0].chance, 1e-9)
        assertEquals(11.5, r[0][0].temperatureC, 1e-9)
        assertTrue(r[0][1].chance.isNaN())
        assertTrue(r[0][1].temperatureC.isNaN())
        assertEquals(61, r[0][1].code)
    }

    @Test fun anArrayForSeveralPlacesInOrder() {
        val r = RouteWeather.parse("[" + one(0) + "," + one(7200) + "]", 2)!!
        assertEquals(2, r.size)
        assertEquals(7_200_000L, r[1][0].startMs)
    }

    @Test fun wrongCountOrGarbageIsNull() {
        assertNull(RouteWeather.parse(one(0), 2))
        assertNull(RouteWeather.parse("not json", 1))
    }

    @Test fun urlHasOneCoordinatePerPlaceAndNoSpaces() {
        val s = RouteWeatherLogic.samples(
            listOf(RouteWeatherLogic.LatLon(40.123456, -3.987654), RouteWeatherLogic.LatLon(40.5, -3.5)), 0L, 600.0,
        )
        val u = RouteWeather.url(s)
        assertTrue(u.contains("latitude=40.12,") && u.contains(",40.50&longitude="))
        assertTrue(u.contains("longitude=-3.99,") && u.contains(",-3.50&hourly="))
        assertTrue(u.contains("hourly=temperature_2m,precipitation,precipitation_probability,weather_code"))
    }

    @Test fun summaryTextShowsKmAndMinutes() {
        assertEquals("0.3 km Â· 3 min", ActiveRoute.summaryText(300.0, 180.0, false, java.util.Locale.US))
        assertEquals("1.0 mi Â· 10 min", ActiveRoute.summaryText(1609.344, 600.0, true, java.util.Locale.US))
        assertEquals("12,3 km Â· 25 min", ActiveRoute.summaryText(12_300.0, 1500.0, false, java.util.Locale.GERMANY))
    }
}
