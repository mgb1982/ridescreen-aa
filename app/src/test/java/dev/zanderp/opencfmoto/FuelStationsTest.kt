// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class FuelStationsTest {
    private fun spain(text: String) = LocalDateTime.parse(text).atZone(ZoneId.of("Europe/Madrid")).toInstant().toEpochMilli()

    @Test
    fun pricesOfAnotherDayCarryTheirDay() {
        assertEquals(spain("2026-12-09T13:12:43"), FuelStations.olderThanToday("09/12/2026 13:12:43", spain("2026-12-26T14:30:00")))
        assertEquals(spain("2026-12-25T23:58:10"), FuelStations.olderThanToday("25/12/2026 23:58:10", spain("2026-12-26T00:05:00")))
        assertEquals(spain("2026-12-25T09:05:00"), FuelStations.olderThanToday("25/12/2026 9:05:00", spain("2026-12-26T08:00:00")))
    }

    @Test
    fun todaysPricesKeepTheHourAlone() {
        assertNull(FuelStations.olderThanToday("26/12/2026 14:43:56", spain("2026-12-26T23:59:00")))
        assertNull(FuelStations.olderThanToday("26/12/2026 0:10:00", spain("2026-12-26T00:12:00")))
        assertNull(FuelStations.olderThanToday("", spain("2026-12-26T12:00:00")))
        assertNull(FuelStations.olderThanToday("mañana", spain("2026-12-26T12:00:00")))
    }

    @Test
    fun stationsWithoutAPrice() {
        fun station(price: Double?) = FuelStations.Station(41.9, 12.5, price, "Q8", "", "", "", 300f)
        assertEquals(true, FuelStations.Result(listOf(station(null)), 20, "").withoutPrices)
        assertEquals(false, FuelStations.Result(listOf(station(1.5), station(null)), 20, "").withoutPrices)
        assertEquals(false, FuelStations.Result(emptyList(), 20, "").withoutPrices)
        // What the map's server is told: about a kilometre.
        assertEquals(41.89, FuelStations.rough(41.8902), 1e-9)
        assertEquals(-3.7, FuelStations.rough(-3.7038), 1e-9)
    }
}
