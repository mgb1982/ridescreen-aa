// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.RouteWeatherLogic.Headline
import dev.zanderp.opencfmoto.RouteWeatherLogic.Hour
import dev.zanderp.opencfmoto.RouteWeatherLogic.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteWeatherLogicTest {
    private val h = 3_600_000L

    private fun hour(startMs: Long, chance: Double = 0.0, mm: Double = 0.0) = Hour(startMs, 12.0, chance, mm, 0)

    @Test fun oneSamplePerThirtyKmPlusOneBetweenTwoAndEight() {
        assertEquals(2, RouteWeatherLogic.sampleCount(500.0))
        assertEquals(2, RouteWeatherLogic.sampleCount(30_000.0))
        assertEquals(3, RouteWeatherLogic.sampleCount(30_001.0))
        assertEquals(3, RouteWeatherLogic.sampleCount(60_000.0))
        assertEquals(4, RouteWeatherLogic.sampleCount(61_000.0))
        assertEquals(8, RouteWeatherLogic.sampleCount(900_000.0))
        assertEquals(2, RouteWeatherLogic.sampleCount(0.0))
        assertEquals(2, RouteWeatherLogic.sampleCount(Double.NaN))
    }

    @Test fun alongsAreEvenAndEndAtTheFullLength() {
        val a = RouteWeatherLogic.alongs(90_000.0, 4)
        assertEquals(listOf(0.0, 30_000.0, 60_000.0, 90_000.0), a)
        assertEquals(listOf(0.0), RouteWeatherLogic.alongs(0.0, 3))
    }

    @Test fun passageTimeIsTheSameShareOfTheTotalTime() {
        assertEquals(1_000L + 900_000L, RouteWeatherLogic.passageTimeMs(25_000.0, 100_000.0, 1_000L, 3_600.0))
        assertEquals(1_000L, RouteWeatherLogic.passageTimeMs(0.0, 100_000.0, 1_000L, 3_600.0))
        assertEquals(1_000L + 3_600_000L, RouteWeatherLogic.passageTimeMs(200_000.0, 100_000.0, 1_000L, 3_600.0))
        assertEquals(1_000L, RouteWeatherLogic.passageTimeMs(5.0, 0.0, 1_000L, 3_600.0))
    }

    @Test fun samplesStartAtTheStartAndEndAtTheDestination() {
        // About 111 km due north: 1 degree of latitude.
        val path = listOf(LatLon(40.0, -3.0), LatLon(40.5, -3.0), LatLon(41.0, -3.0))
        val s = RouteWeatherLogic.samples(path, 0L, 3600.0)
        assertEquals(5, s.size)
        assertTrue(s.first().isFirst && s.last().isLast)
        assertEquals(40.0, s.first().lat, 1e-9)
        assertEquals(41.0, s.last().lat, 1e-9)
        assertEquals(40.5, s[2].lat, 0.01)
        assertEquals(3_600_000L, s.last().timeMs)
        assertEquals(1_800_000.0, s[2].timeMs.toDouble(), 5_000.0)
        assertTrue(RouteWeatherLogic.samples(emptyList(), 0L, 60.0).isEmpty())
    }

    @Test fun rainFromPointThreeMmOrSixtyPercent() {
        assertTrue(RouteWeatherLogic.isRainy(0.0, 0.3))
        assertFalse(RouteWeatherLogic.isRainy(0.0, 0.29))
        assertTrue(RouteWeatherLogic.isRainy(0.6, 0.0))
        assertFalse(RouteWeatherLogic.isRainy(0.59, 0.0))
        assertFalse(RouteWeatherLogic.isRainy(Double.NaN, Double.NaN))
        assertTrue(RouteWeatherLogic.isRainy(Double.NaN, 1.0))
    }

    @Test fun hourThatContainsTheTimeOrTheNearestWithinAnHour() {
        val hours = listOf(hour(0), hour(h), hour(2 * h))
        assertEquals(h, RouteWeatherLogic.hourAt(hours, h + 10)!!.startMs)
        assertEquals(2 * h, RouteWeatherLogic.hourAt(hours, 3 * h - 1)!!.startMs)
        // Exactly an hour past the last start: the nearest hour still counts; later, nothing does.
        assertEquals(2 * h, RouteWeatherLogic.hourAt(hours, 3 * h)?.startMs)
        assertNull(RouteWeatherLogic.hourAt(hours, 3 * h + 60_000))
        assertNull(RouteWeatherLogic.hourAt(hours, 6 * h))
        assertNull(RouteWeatherLogic.hourAt(emptyList(), 0))
    }

    private fun pts(vararg hours: Hour?): List<RouteWeatherLogic.Point> {
        val n = hours.size
        return hours.mapIndexed { i, hr ->
            RouteWeatherLogic.Point(RouteWeatherLogic.Sample(i, i * 30_000.0, 0.0, 0.0, i * h, i == 0, i == n - 1), hr)
        }
    }

    @Test fun headlineDryWhenNothingRains() {
        assertEquals(Headline.Dry, RouteWeatherLogic.headline(pts(hour(0), hour(h))))
    }

    @Test fun headlineDryPartialWhenSomePointHasNoData() {
        assertEquals(Headline.DryPartial, RouteWeatherLogic.headline(pts(hour(0), null, hour(2 * h))))
    }

    @Test fun headlineNullWithoutAnyData() {
        assertNull(RouteWeatherLogic.headline(pts(null, null)))
        assertNull(RouteWeatherLogic.headline(emptyList()))
    }

    @Test fun headlineNamesTheFirstRainyPointAndItsKm() {
        val hl = RouteWeatherLogic.headline(pts(hour(0), hour(h, chance = 0.7), hour(2 * h, mm = 2.0))) as Headline.Rain
        assertEquals(h, hl.timeMs)
        assertEquals(30, hl.km)
        assertEquals(70, hl.chancePercent)
        assertFalse(hl.atStart)
    }

    @Test fun headlineAtStartWhenTheFirstPointRains() {
        val hl = RouteWeatherLogic.headline(pts(hour(0, chance = 0.8), hour(h))) as Headline.Rain
        assertTrue(hl.atStart)
        assertEquals(0, hl.km)
    }

    @Test fun pointsPairEachSampleWithItsOwnPlace() {
        val s = RouteWeatherLogic.samples(listOf(LatLon(40.0, -3.0), LatLon(40.1, -3.0)), 0L, 600.0)
        val p = RouteWeatherLogic.points(s, listOf(listOf(hour(0)), emptyList()))
        assertEquals(2, p.size)
        assertEquals(0L, p[0].hour!!.startMs)
        assertNull(p[1].hour)
    }

    @Test fun percentAndKilometersAreClamped() {
        assertEquals(100, RouteWeatherLogic.percent(1.4))
        assertEquals(0, RouteWeatherLogic.percent(Double.NaN))
        assertEquals(13, RouteWeatherLogic.kilometers(12_600.0))
        assertEquals(0, RouteWeatherLogic.kilometers(-5.0))
    }

    @Test fun onlyWhatIsLeftOfTheRouteCounts() {
        val path = (0..10).map { RouteWeatherLogic.LatLon(41.0 + it * 0.1, 2.0) }
        val (left, share) = RouteWeatherLogic.remaining(path, RouteWeatherLogic.LatLon(41.5, 2.001))
        org.junit.Assert.assertEquals(6, left.size)
        org.junit.Assert.assertEquals(0.5, share, 0.001)
        // Not on the route, or position unknown: all of it.
        org.junit.Assert.assertEquals(11, RouteWeatherLogic.remaining(path, RouteWeatherLogic.LatLon(41.5, 3.0)).first.size)
        org.junit.Assert.assertEquals(1.0, RouteWeatherLogic.remaining(path, null).second, 0.0)
    }
}
