// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.cos

/**
 * Port of the data-layer tests of SpeedCameraTests.swift and SpeedLimitIndexTests.swift: the Overpass parsing,
 * the tile policy, the backoff, the merge, the stored tile and the country catalogue; plus a few tests of the
 * service itself (SafetyDataService, driven synchronously). The network is never touched.
 *
 * Not ported: testIncidentPolicy, testHereLanguageTag and the incident tests (Android has no HERE),
 * the dead-reckoning and road-follow tests, and testPersistence (the country is kept through SafetyPrefs;
 * its round trip is tested here as testKnownCountryRoundTrips).
 */
class SafetyDataTests {
    private val base = SafetyPoint(41.0, 2.0)

    /** A point `north` / `east` metres from `c`. */
    private fun offset(c: SafetyPoint, north: Double = 0.0, east: Double = 0.0) = SafetyPoint(
        c.latitude + north / PlanarGeo.metersPerDegree,
        c.longitude + east / (PlanarGeo.metersPerDegree * cos(c.latitude * Math.PI / 180)),
    )

    private fun camera(
        north: Double = 0.0,
        east: Double = 0.0,
        limit: Double? = 50.0,
        bearing: Double? = null,
        kind: SpeedCamera.Kind = SpeedCamera.Kind.FIXED,
    ): SpeedCamera {
        val p = offset(base, north, east)
        return SpeedCamera(kind, p.latitude, p.longitude, limit, bearing)
    }

    private fun tempDir(): File = Files.createTempDirectory("safety-test").toFile()

    // MARK: OSM parsing

    @Test
    fun testSpeedLimitParsing() {
        assertEquals(50.0, OsmSpeedCameraProvider.speedLimitKmh("50")!!, 0.0)
        assertEquals(80.0, OsmSpeedCameraProvider.speedLimitKmh("80")!!, 0.0)
        assertNull(OsmSpeedCameraProvider.speedLimitKmh("none"))
        assertNull(OsmSpeedCameraProvider.speedLimitKmh(null))
        assertNull(OsmSpeedCameraProvider.speedLimitKmh("  "))
        val mph = OsmSpeedCameraProvider.speedLimitKmh("50 mph")
        assertEquals(80.47, mph!!, 0.1)
        // First number wins when several are listed.
        assertEquals(50.0, OsmSpeedCameraProvider.speedLimitKmh("50;70")!!, 0.0)
    }

    @Test
    fun testKindFromTags() {
        assertEquals(SpeedCamera.Kind.FIXED, OsmSpeedCameraProvider.kind(mapOf("highway" to "speed_camera")))
        assertEquals(
            SpeedCamera.Kind.AVERAGE,
            OsmSpeedCameraProvider.kind(mapOf("highway" to "speed_camera", "note" to "fi radar tram")),
        )
        assertEquals(
            SpeedCamera.Kind.MOBILE,
            OsmSpeedCameraProvider.kind(mapOf("highway" to "speed_camera", "speed_camera:type" to "mobile")),
        )
        assertEquals(SpeedCamera.Kind.AVERAGE, OsmSpeedCameraProvider.kind(mapOf("enforcement" to "average_speed")))
        assertEquals(SpeedCamera.Kind.RED_LIGHT, OsmSpeedCameraProvider.kind(mapOf("enforcement" to "traffic_signals")))
        assertEquals(SpeedCamera.Kind.FIXED, OsmSpeedCameraProvider.kind(mapOf("enforcement" to "maxspeed")))
    }

    @Test
    fun testOnlyEnforcementDevicesAreCameras() {
        assertTrue(OsmSpeedCameraProvider.isCameraNode(mapOf("highway" to "speed_camera")))
        assertTrue(OsmSpeedCameraProvider.isCameraNode(mapOf("highway" to "traffic_signals", "enforcement" to "traffic_signals")))
        // A plain traffic light, or one with a CCTV camera, is not an enforcement device.
        assertFalse(OsmSpeedCameraProvider.isCameraNode(mapOf("highway" to "traffic_signals")))
        assertFalse(OsmSpeedCameraProvider.isCameraNode(mapOf("highway" to "traffic_signals", "surveillance" to "camera")))
        assertFalse(OsmSpeedCameraProvider.isCameraNode(mapOf("man_made" to "surveillance", "surveillance:type" to "camera")))
    }

    @Test
    fun testParsesOverpassElements() {
        val json = """
        {"elements":[
          {"type":"node","id":1,"lat":41.3895814,"lon":2.1322731,
           "tags":{"highway":"speed_camera","maxspeed":"50","speed_camera:direction":"forward"}},
          {"type":"node","id":2,"lat":41.4076766,"lon":2.1926889,
           "tags":{"highway":"speed_camera","maxspeed":"80","note":"fi radar tram"}}
        ]}
        """
        val cameras = OsmSpeedCameraProvider.parse(json)
        assertEquals(2, cameras.size)
        assertEquals(SpeedCamera.Kind.FIXED, cameras[0].kind)
        assertEquals(50.0, cameras[0].speedLimitKmh!!, 0.0)
        assertEquals(1, cameras[0].wayRelativeDirection)
        assertEquals(SpeedCamera.Kind.AVERAGE, cameras[1].kind)
        assertEquals(80.0, cameras[1].speedLimitKmh!!, 0.0)
        assertNull(cameras[1].bearingDegrees)
    }

    @Test
    fun testGarbageParsesToEmpty() {
        assertTrue(OsmSpeedCameraProvider.parse("not json").isEmpty())
        assertTrue(OsmSpeedCameraProvider.parse("{}").isEmpty())
    }

    @Test
    fun testRuntimeRemarkIsAFailureNotAnEmptyArea() {
        val timedOut = """{"elements":[],"remark":"runtime error: Query timed out in \"query\" at line 1 after 26 seconds."}"""
        try {
            OsmSpeedCameraProvider.parseElements(timedOut)
            fail("expected a runtime error")
        } catch (e: OsmError.Runtime) {
            // expected
        }
        val memory = """{"elements":[{"type":"node","id":1,"lat":41,"lon":2,"tags":{"highway":"speed_camera"}}],"remark":"runtime remark: out of memory"}"""
        try {
            OsmSpeedCameraProvider.parseElements(memory)
            fail("expected an error")
        } catch (e: OsmError) {
            // expected
        }
        try {
            OsmSpeedCameraProvider.parseElements("{}")
            fail("expected an error")
        } catch (e: OsmError) {
            // expected
        }
        // A genuinely empty area is fine.
        val empty = OsmSpeedCameraProvider.Parsed()
        assertTrue(empty.cameras.isEmpty())
        assertTrue(OsmSpeedCameraProvider.parseElements("""{"elements":[]}""").cameras.isEmpty())
    }

    @Test
    fun testParsesTileWithRoadsAndAverageSpeedSection() {
        val json = """
        {"elements":[
          {"type":"node","id":10,"lat":41.0,"lon":2.0,"tags":{"highway":"speed_camera","maxspeed":"80","direction":"backward"}},
          {"type":"way","id":20,"tags":{"highway":"primary","maxspeed":"80"},
           "geometry":[{"lat":40.999,"lon":2.0},{"lat":41.001,"lon":2.0}]},
          {"type":"relation","id":30,"tags":{"type":"enforcement","enforcement":"average_speed","maxspeed":"90"},
           "members":[
             {"type":"node","ref":41,"role":"device","lat":41.0,"lon":2.0},
             {"type":"node","ref":42,"role":"device","lat":41.03,"lon":2.0},
             {"type":"node","ref":41,"role":"from","lat":41.0,"lon":2.0},
             {"type":"node","ref":42,"role":"to","lat":41.03,"lon":2.0}]},
          {"type":"relation","id":31,"tags":{"type":"enforcement","enforcement":"maxspeed","maxspeed":"50"},
           "members":[{"type":"node","ref":10,"role":"device","lat":41.0,"lon":2.0}]}
        ]}
        """
        val parsed = OsmSpeedCameraProvider.parseElements(json)
        assertEquals(3, parsed.cameras.size)               // node 10 is not doubled by relation 31
        assertEquals(1, parsed.ways.size)
        assertEquals(80.0, parsed.ways.first().forwardKmh!!, 0.0)
        assertEquals(1, parsed.sections.size)
        assertEquals(90.0, parsed.sections[0].limitKmh!!, 0.0)
        assertEquals(41.03, parsed.sections[0].end.latitude, 1e-6)
        assertEquals(2, parsed.cameras.count { it.kind == SpeedCamera.Kind.AVERAGE })
        val tagged = parsed.cameras.firstOrNull { it.osmID == 10L }
        assertEquals(SpeedCamera.Kind.FIXED, tagged?.kind)
        assertEquals(-1, tagged?.wayRelativeDirection)
        // "backward" along the way (which runs south to north) is a camera watching southbound traffic.
        val resolved = SpeedCameraLogic.resolveRelativeDirections(parsed.cameras, parsed.ways)
        assertEquals(180.0, resolved.first { it.osmID == 10L }.bearingDegrees ?: -1.0, 1.0)
    }

    @Test
    fun testTileQueryAsksForTheRightTags() {
        val box = OsmSpeedCameraProvider.BBox(41.0, 2.0, 41.1, 2.1)
        val q = OsmSpeedCameraProvider.tileQuery(box)
        assertTrue(q.contains("\"highway\"=\"speed_camera\""))
        assertTrue(q.contains("average_speed"))
        assertTrue(q.contains("\"type\"=\"enforcement\""))
        assertTrue(q.contains("maxspeed"))
        assertTrue(q.contains("out geom"))
        assertFalse(q.contains("surveillance"))
        assertTrue(q.contains("(41.0,2.0,41.1,2.1)"))
        // The cameras alone: the same, without the roads that only have a limit.
        val cameras = OsmSpeedCameraProvider.tileQuery(box, roadLimits = false)
        assertFalse(cameras.contains("[\"maxspeed"))
        assertTrue(cameras.contains(";(way(bn.cams)[\"highway\"];)->.roads;"))
        assertTrue(cameras.endsWith(q.substringAfter(")->.roads;")))
    }

    // MARK: Bounding box

    @Test
    fun testBoundingBoxPadsThePath() {
        val box = OsmSpeedCameraProvider.boundingBox(listOf(SafetyPoint(41.0, 2.0), SafetyPoint(41.01, 2.02)), 100.0)!!
        assertTrue(box.south < 41.0)
        assertTrue(box.north > 41.01)
        assertTrue(box.west < 2.0)
        assertTrue(box.east > 2.02)
        assertNull(OsmSpeedCameraProvider.boundingBox(emptyList(), 100.0))
    }

    // MARK: Camera direction

    @Test
    fun testCameraDirectionTagsBecomeBearings() {
        val tags = mapOf("highway" to "speed_camera", "direction" to "NE;SW", "maxspeed" to "50")
        val cam = OsmSpeedCameraProvider.camera(tags, 5, 41.0, 2.0)
        assertEquals(listOf(45.0, 225.0), cam.bearings)
        val alt = OsmSpeedCameraProvider.camera(mapOf("highway" to "speed_camera", "camera:direction" to "180"), 6, 41.0, 2.0)
        assertEquals(180.0, alt.bearingDegrees!!, 0.0)
    }

    // MARK: Fetch policy

    @Test
    fun testTilePolicy() {
        val box = SafetyTilePolicy.box(base, null, 0.0)
        assertEquals(base.latitude, (box.north + box.south) / 2, 1e-6)
        assertEquals(4_000.0, (box.north - box.south) * PlanarGeo.metersPerDegree, 5.0)
        // Moving fast north: the area is centred ahead of the rider.
        val ahead = SafetyTilePolicy.box(base, 0.0, 100.0)
        assertTrue((ahead.north + ahead.south) / 2 - base.latitude > 0.008)
        val now = 10_000.0
        assertTrue(SafetyTilePolicy.needsRefetch(null, null, base, now, false))
        assertFalse(SafetyTilePolicy.needsRefetch(box, now, base, now, true))
        assertFalse(SafetyTilePolicy.needsRefetch(box, now, offset(base, north = 1_000.0), now, true))
        // Within 800 m of the edge.
        assertTrue(SafetyTilePolicy.needsRefetch(box, now, offset(base, north = 1_800.0), now, true))
        assertTrue(SafetyTilePolicy.needsRefetch(box, now, offset(base, east = 3_000.0), now, true))
        // Old data: only worth refreshing while riding.
        val later = now + 13 * 60
        assertTrue(SafetyTilePolicy.needsRefetch(box, now, base, later, true))
        assertFalse(SafetyTilePolicy.needsRefetch(box, now, base, later, false))
    }

    @Test
    fun testBackoffGrowsAndRespectsRateLimits() {
        assertEquals(15.0, SafetyBackoff.delay(1, null, null), 0.0)
        assertEquals(30.0, SafetyBackoff.delay(2, 500, null), 0.0)
        assertEquals(60.0, SafetyBackoff.delay(3, null, null), 0.0)
        assertEquals(60.0, SafetyBackoff.delay(1, 429, null), 0.0)
        assertEquals(120.0, SafetyBackoff.delay(1, 429, 120.0), 0.0)
        assertEquals(900.0, SafetyBackoff.delay(20, 429, null), 0.0)
        // A bad gateway or a time-out never waits long: the next try goes to another server.
        assertEquals(90.0, SafetyBackoff.delay(6, 502, null), 0.0)
        assertEquals(90.0, SafetyBackoff.delay(6, null, null), 0.0)
        assertEquals(90.0, SafetyBackoff.delay(3, 504, null), 0.0)
        val backoff = SafetyBackoff()
        val now = 0.0
        assertTrue(backoff.canAttempt(now))
        backoff.failure(OsmError.Http(429, null), now)
        assertFalse(backoff.canAttempt(now + 30))
        assertTrue(backoff.canAttempt(now + 61))
        backoff.success()
        assertEquals(0, backoff.failures)
        assertTrue(backoff.canAttempt(now))
    }

    @Test
    fun testFailureKeepsThePreviousData() {
        val previous = listOf(camera(north = 100.0))
        val failed = SafetyMerge.apply(previous, Result.failure(OsmError.Runtime("timed out")))
        assertEquals(previous, failed.value)
        assertNotNull(failed.error)
        // A fetch that worked replaces it, even with nothing in it (really no cameras there).
        val emptied = SafetyMerge.apply(previous, Result.success(emptyList<SpeedCamera>()))
        assertEquals(0, emptied.value?.size)
        assertNull(emptied.error)
        val first = SafetyMerge.apply<List<SpeedCamera>>(null, Result.failure(OsmError.Invalid()))
        assertNull(first.value)
    }

    // MARK: Average-speed sections

    /** Ronda del Mig (Barcelona) northbound, as mapped: three "from" (Placa Cerda and two slip roads), one "to". */
    private val rondaDelMig = """
    {"version":1,"country":"ES","generatedAt":"2026-12-03T22:36:00Z","elements":[
      {"type":"node","id":992001566,"lat":41.3654869,"lon":2.1352176,"tags":{"highway":"speed_camera","maxspeed":"60"}},
      {"type":"node","id":7,"lat":41.25,"lon":2.10,"tags":{"highway":"speed_camera","maxspeed":"50","direction":"90"}},
      {"type":"relation","id":18345478,"tags":{"type":"enforcement","enforcement":"average_speed","maxspeed":"60"},
       "members":[
        {"type":"node","ref":1,"role":"from","lat":41.365594,"lon":2.1351254},
        {"type":"node","ref":2,"role":"to","lat":41.3891146,"lon":2.1277738},
        {"type":"node","ref":992001566,"role":"device","lat":41.3654869,"lon":2.1352176},
        {"type":"node","ref":3,"role":"device","lat":41.3885286,"lon":2.1275957},
        {"type":"node","ref":4,"role":"from","lat":41.3756693,"lon":2.130624},
        {"type":"node","ref":5,"role":"from","lat":41.3698937,"lon":2.1327437}]}
    ]}
    """

    @Test
    fun testEverySectionEntryStartsTheAverage() {
        val parsed = OsmSpeedCameraProvider.parseElements(rondaDelMig)
        assertEquals(3, parsed.sections.size)
        // The first one starts at Placa Cerda, not 400 m later at the last "from" listed (the old behaviour).
        assertEquals(18345478L, parsed.sections[0].id)
        assertEquals(41.365594, parsed.sections[0].start.latitude, 1e-6)
        assertEquals(41.3891146, parsed.sections[0].end.latitude, 1e-6)
        assertEquals(3, parsed.sections.map { it.id }.toSet().size)
        assertTrue(parsed.sections.all { it.limitKmh == 60.0 })
        // The device at the start is an average-speed camera.
        assertEquals(SpeedCamera.Kind.AVERAGE, parsed.cameras.firstOrNull { it.osmID == 992001566L }?.kind)
    }

    // MARK: Country catalogue

    @Test
    fun testCatalogueParsesNearAndMerges() {
        val catalog = CameraCatalog.parse(rondaDelMig, "ES")
        assertEquals("ES", catalog.country)
        assertNotNull(catalog.generatedAt)
        assertEquals(3, catalog.cameras.size)
        val cerda = SafetyPoint(41.3637, 2.1355)
        val near = catalog.near(cerda, 8_000.0)
        assertEquals(2, near.cameras.size)          // the one 8 km away is left out
        assertEquals(3, near.sections.size)
        // A tile camera already in the catalogue is not doubled; a newly mapped one is added; same for sections.
        val same = SpeedCamera(SpeedCamera.Kind.AVERAGE, 41.3654869, 2.1352176, 60.0, null, osmID = 992001566L)
        val nearlySame = SpeedCamera(SpeedCamera.Kind.AVERAGE, 41.36549, 2.13522, 60.0, null)
        val fresh = SpeedCamera(SpeedCamera.Kind.FIXED, 41.37, 2.14, 50.0, null, osmID = 99L)
        val newSection = SpeedSection(5, 80.0, 41.0, 2.0, 41.1, 2.0)
        val merged = CameraCatalogPolicy.merge(
            tileCameras = listOf(same, nearlySame, fresh), tileSections = listOf(near.sections[0], newSection),
            catalogCameras = near.cameras, catalogSections = near.sections,
        )
        assertEquals(3, merged.cameras.size)
        assertEquals(4, merged.sections.size)
        // Without a catalogue the tile is used as it is.
        assertEquals(
            listOf(fresh),
            CameraCatalogPolicy.merge(listOf(fresh), emptyList(), emptyList(), emptyList()).cameras,
        )
    }

    @Test
    fun testCatalogueURLAndTimings() {
        assertEquals("https://ridescreen.app/data/cameras/ES.json", CameraCatalogPolicy.url("es"))
        assertNull(CameraCatalogPolicy.url("../x"))
        assertNull(CameraCatalogPolicy.url("ESP"))
        val now = 1_000_000.0
        assertTrue(CameraCatalogPolicy.needsCheck(null, now))
        assertFalse(CameraCatalogPolicy.needsCheck(now - 3_600, now))
        assertTrue(CameraCatalogPolicy.needsCheck(now - 90_000, now))
        assertTrue(CameraCatalogPolicy.needsRecenter(null, base))
        assertFalse(CameraCatalogPolicy.needsRecenter(base, offset(base, north = 1_000.0)))
        assertTrue(CameraCatalogPolicy.needsRecenter(base, offset(base, north = 2_500.0)))
    }

    @Test
    fun testCatalogueStoreKeepsTheFileAndDropsABadOne() {
        val dir = File(tempDir(), "catalog")
        try {
            assertTrue(CameraCatalogStore.save(rondaDelMig.toByteArray(Charsets.UTF_8), "es", dir))
            assertEquals(3, CameraCatalogStore.load("ES", dir)?.sections?.size)
            CameraCatalogStore.file("ES", dir).writeText("not json")
            assertNull(CameraCatalogStore.load("ES", dir))
            assertFalse(CameraCatalogStore.file("ES", dir).exists())
        } finally {
            dir.parentFile.deleteRecursively()
        }
    }

    // MARK: Stored tile

    @Test
    fun testStoredTileRoundTrips() {
        val way = RoadWay.make(
            3, listOf(offset(base, 0.0, 0.0), offset(base, 100.0, 20.0), offset(base, 200.0, 0.0)),
            mapOf("highway" to "secondary", "maxspeed:forward" to "80", "maxspeed:backward" to "60"),
        )!!
        val camera = SpeedCamera(
            SpeedCamera.Kind.AVERAGE, 41.001, 2.001, 90.0,
            bearingDegrees = 180.0, extraBearings = listOf(0.0), wayRelativeDirection = null, osmID = 99L,
        )
        val section = SpeedSection(5, 90.0, 41.0, 2.0, 41.01, 2.01)
        val box = OsmSpeedCameraProvider.BBox(40.9, 1.9, 41.1, 2.1)
        val fetched = System.currentTimeMillis() / 1000.0 - 600
        val tile = OsmSafetyTile(box, listOf(camera), listOf(section), listOf(way), fetched)
        val dir = tempDir()
        try {
            assertTrue(SafetyTileStore.save(tile, dir))
            val loaded = SafetyTileStore.load(dir)!!
            assertEquals(box, loaded.box)
            assertEquals(listOf(camera), loaded.cameras)
            assertEquals(listOf(section), loaded.sections)
            assertEquals(1, loaded.ways.size)
            assertEquals(3L, loaded.ways[0].id)
            assertEquals(80.0, loaded.ways[0].forwardKmh!!, 0.0)
            assertEquals(60.0, loaded.ways[0].backwardKmh!!, 0.0)
            assertEquals(3, loaded.ways[0].coordinates.size)
            assertEquals(fetched, loaded.fetchedAt, 0.01)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun testCorruptStoredTileIsDeletedAndIgnored() {
        val dir = tempDir()
        try {
            val file = SafetyTileStore.file(dir)
            file.writeText("{ not json")
            assertNull(SafetyTileStore.load(dir))
            assertFalse(file.exists())
            // A missing file is simply null.
            assertNull(SafetyTileStore.load(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    // MARK: Extra (not in the Swift suite): the rest of what the store drops, and the service

    private fun tileAt(fetchedAt: Double, box: OsmSpeedCameraProvider.BBox = OsmSpeedCameraProvider.BBox(40.9, 1.9, 41.1, 2.1)) =
        OsmSafetyTile(box, listOf(camera(north = 500.0)), emptyList(), emptyList(), fetchedAt)

    @Test
    fun testStoredTileWithImpossibleCoordinatesFutureDateOrOldAgeIsDeleted() {
        val now = 2_000_000_000.0
        val cases = listOf(
            tileAt(now + 3 * 86_400),                                               // dated in the future
            tileAt(now - 31 * 86_400),                                              // older than 30 days
            tileAt(now - 60, OsmSpeedCameraProvider.BBox(95.0, 1.9, 96.0, 2.1)),     // latitude out of range
            tileAt(now - 60, OsmSpeedCameraProvider.BBox(41.1, 1.9, 40.9, 2.1)),     // south above north
        )
        for (tile in cases) {
            val dir = tempDir()
            try {
                assertTrue(SafetyTileStore.save(tile, dir))
                assertNull(SafetyTileStore.load(dir, now))
                assertFalse(SafetyTileStore.file(dir).exists())
            } finally {
                dir.deleteRecursively()
            }
        }
        // A tile of yesterday is kept.
        val dir = tempDir()
        try {
            assertTrue(SafetyTileStore.save(tileAt(now - 86_400), dir))
            assertNotNull(SafetyTileStore.load(dir, now))
            assertTrue(SafetyTileStore.file(dir).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun testKnownCountryRoundTrips() {
        val prefs = MemorySafetyPrefs()
        assertNull(KnownCountryStore.load(prefs))
        val known = KnownCountry("ES", 41.0, 2.0, 1_700_000_000.5)
        KnownCountryStore.save(known, prefs)
        assertEquals(known, KnownCountryStore.load(prefs))
    }

    private class Rig(
        val prefs: MemorySafetyPrefs = MemorySafetyPrefs(),
        val tileDir: File? = null,
        val catalogDir: File? = null,
        var country: String? = "ES",
        var tileFails: Throwable? = null,
        startTime: Double = 1_000.0,
        var catalogAnswer: () -> CameraCatalogResponse = { CameraCatalogResponse.Missing },
        /** Countries with cells of our own (ISO codes): their tiles bring roads and no cameras. */
        val ownLimits: Set<String> = emptySet(),
    ) {
        var time = startTime
        var tileFetches = 0
        var catalogFetches = 0
        var lookups = 0
        var limitFetches = 0
        var cameraFetches = 0
        var camerasFail: Throwable? = null
        /** Runs the geocoder's answers; by default at once. */
        var lookup: (Runnable) -> Unit = { it.run() }
        val shown = ArrayList<List<SpeedCamera>>()
        val logs = ArrayList<String>()
        val service: SafetyDataService = SafetyDataService(
            prefs = prefs, tileDirectory = tileDir, catalogDirectory = catalogDir,
            executor = { it.run() }, deliver = { it.run() },
            tileFetch = { box, country ->
                tileFetches++
                tileFails?.let { throw it }
                if (country in ownLimits) own(box) else OsmSafetyTile(box, listOf(SpeedCamera(SpeedCamera.Kind.FIXED, 41.001, 2.0, 50.0, null)), emptyList(), emptyList(), 1_000.0)
            },
            catalogFetch = { _, _ -> catalogFetches++; catalogAnswer() },
            countryLookup = { _, _ -> lookups++; country },
            countryExecutor = { lookup(it) },
            limitFetch = { box, country -> limitFetches++; if (country in ownLimits) own(box) else null },
            cameraFetch = { box ->
                cameraFetches++
                camerasFail?.let { throw it }
                OsmSafetyTile(box, listOf(SpeedCamera(SpeedCamera.Kind.FIXED, 41.002, 2.0, 70.0, null)), emptyList(), emptyList(), 1_000.0)
            },
            clock = { time },
        ).also { s ->
            s.onCameras = { cams, _ -> shown.add(cams) }
            s.log = { logs.add(it) }
        }

        private fun own(box: OsmSpeedCameraProvider.BBox) = OsmSafetyTile(
            box, emptyList(), emptyList(),
            listOf(RoadWay.of(1, listOf(SafetyPoint(40.99, 2.0), SafetyPoint(41.01, 2.0)), 90.0, 90.0)!!), 1_000.0, camerasMissing = true,
        )

        /** One GPS fix at `at` (seconds), riding north at 50 km/h. */
        fun fix(at: Double, position: SafetyPoint = SafetyPoint(41.0, 2.0)): SafetyFixResult {
            time = at
            return service.update(position, 0.0, 50.0, 5.0, now = at)
        }
    }

    @Test
    fun testServiceDownloadsNothingWhenSwitchedOffOrInactive() {
        val rig = Rig()
        rig.fix(1_000.0)         // not active yet
        assertEquals(0, rig.tileFetches)
        assertEquals(0, rig.lookups)
        rig.service.active = true
        rig.prefs.putBoolean(SafetySettings.dataEnabledKey, false)
        val result = rig.fix(1_000.0)
        assertNull(result.limit)
        assertNull(result.section)
        assertEquals(0, rig.tileFetches)
        assertEquals(0, rig.catalogFetches)
        assertEquals(0, rig.lookups)
        // Back on: it downloads.
        rig.prefs.putBoolean(SafetySettings.dataEnabledKey, true)
        rig.fix(1_001.0)
        assertEquals(1, rig.tileFetches)
    }

    @Test
    fun testServiceShowsCamerasOnlyWhereTheCountryAllows() {
        val spain = Rig()
        spain.service.active = true
        spain.fix(1_000.0)
        assertEquals(1, spain.tileFetches)
        assertEquals(1, spain.shown.last().size)
        assertTrue(spain.logs.any { it.startsWith("[SAFETY] tile ok") })

        val france = Rig(country = "FR")
        france.service.active = true
        france.fix(1_000.0)
        assertEquals(1, france.tileFetches)                                // the tile is still fetched (it has the limits)
        assertTrue(france.shown.all { it.isEmpty() })
        assertEquals(0, france.catalogFetches)                             // and no catalogue where cameras are not allowed

        val unknown = Rig(country = null)                                  // fails closed
        unknown.service.active = true
        unknown.fix(1_000.0)
        assertTrue(unknown.shown.all { it.isEmpty() })
    }

    /** Our own limits bring no cameras: where the country has no catalogue, the area's are asked of Overpass. */
    @Test
    fun testOwnLimitsInACountryWithoutACatalogueKeepTheLiveCameras() {
        val dir = tempDir()
        try {
            val italy = Rig(country = "IT", ownLimits = setOf("IT"), prefs = MemorySafetyPrefs(), catalogDir = dir)
            KnownCountryStore.save(KnownCountry("IT", 41.0, 2.0, 1_000.0), italy.prefs)
            val rig = Rig(country = "IT", ownLimits = setOf("IT"), prefs = italy.prefs, catalogDir = dir)
            rig.camerasFail = OsmError.Http(504, null)
            rig.service.active = true
            assertEquals(90.0, rig.fix(1_000.0).let { rig.fix(1_001.0).limit?.limitKmh ?: -1.0 }, 0.0)   // the limits do not wait for them
            assertEquals(1, rig.cameraFetches)                                       // and a failure is not asked over and over
            assertTrue(rig.service.tile!!.camerasMissing)
            rig.camerasFail = null
            rig.fix(1_000.0 + 200)
            assertEquals(2, rig.cameraFetches)
            assertEquals(listOf(70.0), rig.shown.last().map { it.speedLimitKmh })
            rig.fix(1_000.0 + 300)
            assertEquals(2, rig.cameraFetches)                                       // they are there already
            // The next area comes without its cameras yet: the ones shown stay meanwhile.
            rig.camerasFail = OsmError.Http(504, null)
            rig.fix(1_000.0 + 400, SafetyPoint(41.03, 2.0))
            assertEquals(3, rig.cameraFetches)
            assertEquals(1, rig.shown.last().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun testOwnLimitsWithACatalogueAskForNoCameras() {
        val dir = tempDir()
        try {
            val rig = Rig(ownLimits = setOf("ES"), catalogDir = dir, catalogAnswer = {
                CameraCatalogResponse.Fresh(rondaDelMig.toByteArray(Charsets.UTF_8), "\"abc\"")
            })
            KnownCountryStore.save(KnownCountry("ES", 41.0, 2.0, 1_000.0), rig.prefs)
            rig.service.active = true
            rig.fix(1_000.0)
            rig.fix(1_100.0)
            assertEquals(0, rig.cameraFetches)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The first area may be asked for before the country is known: its own limits are looked for once more, and once only. */
    @Test
    fun testTheCountrysLimitsAreLookedAtWhenItIsTold() {
        val waiting = ArrayList<Runnable>()
        val rig = Rig(country = "IT", ownLimits = setOf("IT"))
        rig.lookup = { waiting.add(it) }
        rig.service.active = true
        rig.fix(1_000.0)
        assertEquals(0, rig.service.tile!!.ways.size)
        assertEquals(0, rig.limitFetches)
        waiting.forEach { it.run() }
        rig.fix(1_001.0)
        assertEquals(1, rig.limitFetches)
        assertEquals(1, rig.service.tile!!.ways.size)
        assertEquals(1, rig.service.tile!!.cameras.size)                             // what Overpass had brought stays
        assertEquals(90.0, rig.fix(1_002.0).limit?.limitKmh ?: -1.0, 0.0)
        assertEquals(1, rig.limitFetches)
        assertEquals(1, rig.tileFetches)                                             // and Overpass is not asked again
        assertEquals(0, rig.cameraFetches)
    }

    @Test
    fun testServiceKeepsTheTileWhenARefetchFailsAndBacksOff() {
        val rig = Rig()
        rig.service.active = true
        rig.fix(1_000.0)
        val first = rig.service.tile
        assertNotNull(first)
        rig.tileFails = OsmError.Http(429, null)
        rig.fix(1_000.0 + 13 * 60)     // old data and moving: asks again
        assertEquals(2, rig.tileFetches)
        assertSame(first, rig.service.tile)                                   // what the rider had stays
        assertTrue(rig.logs.any { it.contains("tile failed (HTTP 429)") && it.contains("next try in 60 s") })
        rig.fix(1_000.0 + 13 * 60 + 30)
        assertEquals(2, rig.tileFetches)                                      // still inside the 60 s of backoff
        rig.fix(1_000.0 + 13 * 60 + 61)
        assertEquals(3, rig.tileFetches)
    }

    @Test
    fun testServiceLoadsTheStoredTileAndTheCatalogue() {
        val dir = tempDir()
        try {
            val now = System.currentTimeMillis() / 1000.0
            assertTrue(SafetyTileStore.save(tileAt(now - 3_600), dir))
            val rig = Rig(startTime = now, tileDir = dir, catalogDir = File(dir, "catalogs"), catalogAnswer = {
                CameraCatalogResponse.Fresh(rondaDelMig.toByteArray(Charsets.UTF_8), "\"abc\"")
            })
            assertNotNull(rig.service.tile)                                   // adopted when created, before any fix
            assertTrue(rig.logs.isEmpty() || rig.logs.all { it.startsWith("[SAFETY]") })
            rig.service.active = true
            rig.fix(now, SafetyPoint(41.3637, 2.1355))
            assertEquals(1, rig.catalogFetches)
            assertEquals("\"abc\"", CameraCatalogStore.etag("ES", rig.prefs))
            assertNotNull(CameraCatalogStore.lastCheck("ES", rig.prefs))
            assertTrue(File(dir, "catalogs/ES.json").isFile)
            assertTrue(rig.shown.last().size >= 2)                            // catalogue cameras around the rider
            assertTrue(rig.logs.any { it.startsWith("[SAFETY] catalogue ES (downloaded)") })
        } finally {
            dir.deleteRecursively()
        }
    }
}
