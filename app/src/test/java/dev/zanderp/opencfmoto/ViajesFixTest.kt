package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2 audit, trips group: top speed rule, decimation, odometer rule, notices, Overpass cache, trip names, lazy compare. */
class ViajesFixTest {

    private fun pts(speedsKmh: List<Double>, stepMs: Long = 1000L): List<TrackPoint> =
        speedsKmh.mapIndexed { i, v -> TrackPoint(41.0 + i * 0.0001, 2.0, 1_000_000L + i * stepMs, (v / 3.6).toFloat()) }

    private fun trip(id: String, maxKmh: Double, points: List<TrackPoint> = emptyList(), km: Double = 10.0, start: Long = 0L) =
        Trip(id, start, start + 3_600_000L, km * 1000, 3_000_000L, (maxKmh / 3.6).toFloat(), points)

    // ── TopSpeed

    @Test fun normalRidesKeepTheirStoredTopSpeed() {
        assertEquals(trip("a", 98.5).maxKmh, TopSpeed.kmh(trip("a", 98.5)))
        assertEquals(trip("b", 150.0).maxKmh, TopSpeed.kmh(trip("b", 150.0)))
    }

    @Test fun aSingleGpsSpikeDoesNotCount() {
        val speeds = MutableList(30) { 80.0 }; speeds[15] = 230.0
        val t = trip("spike", 230.0, pts(speeds))
        assertTrue(TopSpeed.sustainedKmh(t.points) in 79..80)
        assertTrue(TopSpeed.kmh(t) <= 80)
    }

    @Test fun aSustainedHighSpeedCountsAboveOldCap() {
        val ramp = listOf(100.0, 110.0, 120.0, 130.0, 140.0, 150.0, 160.0, 170.0, 172.0, 173.0, 174.0, 172.0, 160.0, 150.0, 140.0, 130.0, 120.0)
        val t = trip("fast", 174.0, pts(ramp))
        assertTrue(TopSpeed.kmh(t) in 171..173)
    }

    @Test fun jumpsInSpeedAreRejected() {
        // 80 → 200 in one second is not a bike.
        val t = pts(listOf(80.0, 80.0, 200.0, 200.0, 200.0, 80.0, 80.0))
        assertTrue(TopSpeed.sustainedKmh(t) <= 80)
    }

    /** 60 km/h, a GPS cut, and 214, 212 and 210 before the receiver settles: until 27 Dec 2026 it counted as 210. */
    @Test fun aWildSpeedAfterAGpsCutIsNotATopSpeed() {
        for (cut in listOf(5_000L, 11_000L, 20_000L)) {
            var t = 1_000_000L
            val out = ArrayList<TrackPoint>()
            fun add(kmh: Double, step: Long = 1_000L) { t += step; out += TrackPoint(41.0, 2.0, t, (kmh / 3.6).toFloat()) }
            repeat(30) { add(60.0) }
            add(214.0, cut); add(212.0); add(210.0)
            repeat(30) { add(60.0) }
            assertTrue("cut of $cut ms", TopSpeed.sustainedKmh(out) in 59..60)
        }
    }

    @Test fun absoluteCeilingAndMissingPoints() {
        assertEquals(0, TopSpeed.kmh(trip("nopts", 400.0)))
        val ramp = (1..40).map { minOf(it * 10.0, 350.0) }
        assertTrue(TopSpeed.sustainedKmh(pts(ramp, 5000L)) <= TopSpeed.CEILING_KMH)
    }

    @Test fun recordsKeepNormalRidesStable() {
        val trips = listOf(trip("1", 90.0, km = 20.0, start = 1_000_000_000L), trip("2", 120.0, km = 5.0, start = 2_000_000_000L))
        val s = Records.compute(trips)
        assertEquals(trip("2", 120.0).maxKmh, s.topKmh)
        assertEquals("2", s.topTrip?.id)
    }

    @Test fun ridesFromAGpxFileSetNoRecordsAndNoTrophies() {
        val own = trip("1", 90.0, km = 20.0, start = 1_000_000_000L)
        val gpx = trip("2", 140.0, km = 900.0, start = 1_000_000_000L + 86_400_000L).copy(imported = true)
        val s = Records.compute(listOf(own, gpx))
        assertEquals("1", s.longestTrip?.id)
        assertEquals("1", s.topTrip?.id)
        assertEquals(20.0, s.bestDayKm, 0.001)
        assertEquals(1, s.bestStreak)
        assertEquals(Trophies.compute(listOf(own)), Trophies.compute(listOf(own, gpx)))
        assertEquals(0, Trophies.currentStreak(listOf(gpx), gpx.start))
    }

    // ── decimation

    @Test fun decimationKeepsEndsAndRespectsBudget() {
        val p = pts(List(5000) { 50.0 })
        val d = TripDecimate.decimate(p, 500)
        assertEquals(p.first(), d.first()); assertEquals(p.last(), d.last())
        assertTrue(d.size <= 1000)
        assertEquals(p.take(100), TripDecimate.decimate(p.take(100), 500))
        assertEquals(TripDecimate.PER_TRIP_MAX, TripDecimate.perTrip(10))
        assertEquals(TripDecimate.PER_TRIP_MIN, TripDecimate.perTrip(1_000_000))
        assertTrue(TripDecimate.perTrip(2000) * 2000 <= TripDecimate.TOTAL_BUDGET)
    }

    // ── maintenance odometer

    @Test fun oldOrImportedRidesDoNotAddKm() {
        val now = 100L * 86_400_000L
        assertTrue(Maintenance.countsForOdometer(0L, now - 3_600_000L, now))
        assertFalse(Maintenance.countsForOdometer(0L, now - 30L * 86_400_000L, now))        // imported old ride
        assertFalse(Maintenance.countsForOdometer(now - 1000L, now - 3_600_000L, now))      // before the reading
        assertTrue(Maintenance.countsForOdometer(now - 7_200_000L, now - 3_600_000L, now))  // after the reading
    }

    // ── notices

    @Test fun noticesAreOnlyShownWhenAllowed() {
        assertTrue(NoticeGate.allowed(true, null))
        assertTrue(NoticeGate.allowed(true, 3))
        assertFalse(NoticeGate.allowed(false, 3))
        assertFalse(NoticeGate.allowed(true, 0))
    }

    @Test fun backlogOfTrophiesAnnouncesOnlyTheLatestRide() {
        fun tr(f: Trophies.Family, tier: Int, at: Long) = Trophies.Trophy(f, tier, f.tiers[tier], f.tiers[tier].toDouble(), at)
        val fresh = listOf(tr(Trophies.Family.DISTANCE, 0, 100), tr(Trophies.Family.RIDES, 0, 100), tr(Trophies.Family.DISTANCE, 1, 300), tr(Trophies.Family.SPEED, 0, 300))
        assertEquals(listOf(300L, 300L), Trophies.latestRideOnly(fresh).map { it.unlockedAt })
    }

    // ── Overpass cache

    @Test fun overpassTimeoutIsNotAnEmptyArea() {
        assertFalse(TrafficLights.overpassAnswerUsable(JSONObject("{\"elements\":[],\"remark\":\"runtime error: Query timed out\"}")))
        assertFalse(TrafficLights.overpassAnswerUsable(JSONObject("{\"version\":0.6}")))
        assertTrue(TrafficLights.overpassAnswerUsable(JSONObject("{\"elements\":[]}")))
        assertTrue(TrafficLights.overpassAnswerUsable(JSONObject("{\"elements\":[{\"lat\":1,\"lon\":2}]}")))
    }

    @Test fun emptyCellsExpireAfterSevenDays() {
        val day = 86_400_000L
        assertTrue(TrafficLights.cellStillValid(6 * day, true))
        assertFalse(TrafficLights.cellStillValid(8 * day, true))
        assertTrue(TrafficLights.cellStillValid(40 * day, false))
        assertFalse(TrafficLights.cellStillValid(61 * day, false))
    }

    // ── trip names

    @Test fun nameRequestsAreRoundedAndTownLevel() {
        val url = TripNames.requestUrl(41.387654, 2.169876, "es")
        assertTrue(url, url.contains("lat=41.39&lon=2.17"))
        assertTrue(url.contains("zoom=13"))
        assertFalse(url.contains("41.3876"))
        assertEquals("41.39,2.17", TripNames.cellKey(41.387654, 2.169876))
    }

    @Test fun savedPlacesAreUsedBeforeAskingAnyone() {
        val home = MapPlace("Casa", 41.3877, 2.1699)
        val far = MapPlace("Lejos", 42.0, 3.0)
        assertEquals("Casa", TripNames.nearestSaved(41.3880, 2.1700, listOf(far, home))?.name)
        assertNull(TripNames.nearestSaved(41.40, 2.20, listOf(home)))
    }

    @Test fun townNameIgnoresStreets() {
        assertEquals("Sants", TripNames.townFrom(JSONObject("{\"road\":\"Carrer X\",\"suburb\":\"Sants\",\"city\":\"Barcelona\"}")))
        assertEquals("Barcelona", TripNames.townFrom(JSONObject("{\"road\":\"Carrer X\",\"city\":\"Barcelona\"}")))
        assertNull(TripNames.townFrom(JSONObject("{\"road\":\"Carrer X\"}")))
    }

    // ── lazy compare gives the same answer

    private fun ride(id: String, start: Long, kmh: Double = 30.0, stopS: Int = 60, km: Double = 5.0): Trip {
        val out = ArrayList<TrackPoint>()
        val ms = kmh / 3.6
        val movingS = (km * 1000 / ms).toInt()
        var t = start; var lat = 41.38
        val dLat = ms / 111_000.0
        for (s in 0 until movingS) {
            if (s == movingS / 2) repeat(stopS) { out += TrackPoint(lat, 2.15, t, 0f); t += 1000 }
            out += TrackPoint(lat, 2.15, t, ms.toFloat()); lat += dLat; t += 1000
        }
        return Trip(id, start, t, km * 1000, movingS * 1000L, ms.toFloat(), out)
    }

    @Test fun lazyCompareEqualsCompare() {
        val usual = (1..4).map { ride("u$it", it * 86_400_000L) }
        val today = ride("t", 10 * 86_400_000L, stopS = 300)
        val full = TripCompare.compare(today, usual)
        val byId = usual.associateBy { it.id }
        val lazy = TripCompare.compareLazy(today, usual.map { it.copy(points = emptyList()) }) { byId[it] }
        assertNotNull(full); assertNotNull(lazy)
        assertEquals(full, lazy)
        assertNull(TripCompare.compareLazy(today, usual.take(2).map { it.copy(points = emptyList()) }) { byId[it] })
    }
}
