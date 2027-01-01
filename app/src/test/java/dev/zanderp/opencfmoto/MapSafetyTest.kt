// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The texts, units and marker choice of the map safety layer (the pure part of MapSafety). */
class MapSafetyTest {
    private val es = MapSafetyLabels("Radar", "Radar de tramo", "Semáforo con cámara", "Tramo", "media")
    private val base = SafetyPoint(41.0, 2.0)

    private fun cam(north: Double, kind: SpeedCamera.Kind = SpeedCamera.Kind.FIXED, limit: Double? = 90.0) =
        SpeedCamera(kind, base.latitude + north / PlanarGeo.metersPerDegree, base.longitude, limit)

    private fun cameraCard(kind: SpeedCamera.Kind, distance: Double, limit: Int?, over: Boolean = false) =
        DashSafetyHUD.CameraCard(kind, distance, 300.0, limit, over)

    @Test fun cameraLineWithLimit() {
        assertEquals(
            "Radar · 350 m · 90",
            MapSafetyText.cameraLine(cameraCard(SpeedCamera.Kind.FIXED, 352.0, 90), MapUnits.METRIC, es),
        )
    }

    @Test fun redLightHasNoLimit() {
        assertEquals(
            "Semáforo con cámara · 200 m",
            MapSafetyText.cameraLine(cameraCard(SpeedCamera.Kind.RED_LIGHT, 198.0, null), MapUnits.METRIC, es),
        )
    }

    @Test fun averageCameraAndMobileLabels() {
        assertEquals(
            "Radar de tramo · 500 m",
            MapSafetyText.cameraLine(cameraCard(SpeedCamera.Kind.AVERAGE, 500.0, null), MapUnits.METRIC, es),
        )
        assertEquals(
            "Radar · 120 m",
            MapSafetyText.cameraLine(cameraCard(SpeedCamera.Kind.MOBILE, 120.0, null), MapUnits.METRIC, es),
        )
    }

    @Test fun sectionLine() {
        assertEquals(
            "Tramo · media 87 / 90",
            MapSafetyText.sectionLine(DashSafetyHUD.SectionCard(87, 90, false), MapUnits.METRIC, es),
        )
        assertEquals(
            "Tramo · media – / 90",
            MapSafetyText.sectionLine(DashSafetyHUD.SectionCard(null, 90, false), MapUnits.METRIC, es),
        )
        assertEquals(
            "Tramo · media 87",
            MapSafetyText.sectionLine(DashSafetyHUD.SectionCard(87, null, false), MapUnits.METRIC, es),
        )
        assertEquals("Tramo", MapSafetyText.sectionLine(DashSafetyHUD.SectionCard(null, null, false), MapUnits.METRIC, es))
    }

    @Test fun imperialUnits() {
        // 90 km/h = 56 mph; 350 m = 0.2 mi; 100 m = 330 ft.
        assertEquals(
            "Radar · 0.2 mi · 56",
            MapSafetyText.cameraLine(cameraCard(SpeedCamera.Kind.FIXED, 350.0, 90), MapUnits.IMPERIAL, es),
        )
        assertEquals("330 ft", MapSafetyText.distance(100.0, MapUnits.IMPERIAL))
        assertEquals("56", MapSafetyText.limitSign(90.0, MapUnits.IMPERIAL))
        assertEquals("90", MapSafetyText.limitSign(90.0, MapUnits.METRIC))
    }

    @Test fun noLimitNoSign() {
        assertNull(MapSafetyText.limitSign(null, MapUnits.METRIC))
        assertNull(MapSafetyText.limitSign(0.0, MapUnits.METRIC))
    }

    @Test fun distanceIgnoresTheDefaultLocale() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale("es", "ES"))
            assertEquals("1.2 km", MapSafetyText.distance(1234.0, MapUnits.METRIC))
            assertEquals("0.8 mi", MapSafetyText.distance(1300.0, MapUnits.IMPERIAL))
        } finally {
            Locale.setDefault(old)
        }
        assertEquals("80 m", MapSafetyText.distance(83.0, MapUnits.METRIC))
    }

    @Test fun spokenDistance() {
        assertEquals(Pair(350, true), MapSafetyText.spokenDistance(352.0, MapUnits.METRIC))
        assertEquals(Pair(50, true), MapSafetyText.spokenDistance(10.0, MapUnits.METRIC))
        assertEquals(Pair(1100, false), MapSafetyText.spokenDistance(335.0, MapUnits.IMPERIAL))
    }

    @Test fun cardStacksCameraAndSection() {
        val hud = DashSafetyHUD(
            camera = cameraCard(SpeedCamera.Kind.FIXED, 350.0, 90),
            section = DashSafetyHUD.SectionCard(87, 90, false),
        )
        assertEquals("Radar · 350 m · 90\nTramo · media 87 / 90", MapSafetyText.card(hud, MapUnits.METRIC, es))
        assertNull(MapSafetyText.card(DashSafetyHUD(), MapUnits.METRIC, es))
    }

    @Test fun cardFromTheRealHud() {
        // A camera 280 m ahead of a rider heading north at 80 km/h, limit 90: the card says so.
        val state = SafetyMapState(cameras = listOf(cam(280.0)))
        val hud = DashSafetyHUD.make(state, base, 0.0, 80.0)
        assertEquals("Radar · 280 m · 90", MapSafetyText.card(hud, MapUnits.METRIC, es))
        // Behind the rider: nothing.
        val behind = DashSafetyHUD.make(SafetyMapState(cameras = listOf(cam(-300.0))), base, 0.0, 80.0)
        assertNull(MapSafetyText.card(behind, MapUnits.METRIC, es))
    }

    @Test fun nearestCamerasAreDrawn() {
        val cams = (1..100).map { cam(it * 100.0) }
        val chosen = MapSafetyText.selectCameras(cams, base)
        assertEquals(MapSafetyText.maxPins, chosen.size)
        assertEquals(cams[0], chosen.first())
        assertEquals(cams[59], chosen.last())
        assertEquals(5, MapSafetyText.selectCameras(cams.take(5), base).size)
    }

    @Test fun pinColourFollowsKind() {
        assertEquals(SpeedCamera.Kind.FIXED, MapSafetyText.pin(cam(10.0)).kind)
        assertEquals(SpeedCamera.Kind.AVERAGE, MapSafetyText.pin(cam(10.0, SpeedCamera.Kind.AVERAGE)).kind)
        val c = cam(10.0)
        assertEquals(c.latitude, MapSafetyText.pin(c).lat, 0.0)
    }

    @Test fun pinsKeyIgnoresOrder() {
        val a = cam(100.0)
        val b = cam(200.0)
        assertEquals(MapSafetyText.pinsKey(listOf(a, b)), MapSafetyText.pinsKey(listOf(b, a)))
        assertFalse(MapSafetyText.pinsKey(listOf(a)) == MapSafetyText.pinsKey(listOf(a, b)))
    }

    @Test fun logDistanceIsRoundedTo50() {
        assertEquals(350, MapSafetyText.logDistance(352.0))
        assertEquals(400, MapSafetyText.logDistance(380.0))
    }

}
