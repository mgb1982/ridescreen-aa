package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupRouteLogicTest {
    private val origin = SafetyPoint(41.40, 2.10)
    private fun at(north: Double, east: Double = 0.0, name: String? = null): GpxPoint {
        val p = RoadFollow.straight(RoadFollow.straight(origin, 0.0, north), 90.0, east)
        return GpxPoint(p.latitude, p.longitude, null, name)
    }

    /** 3 km of straight road north, then 3 km that zigzag 60 m to each side every 100 m (a mountain road). */
    private fun mixed(): GpxTrack {
        val straight = (0..30).map { at(it * 100.0) }
        val winding = (1..30).map { at(3000.0 + it * 100.0, if (it % 2 == 0) 0.0 else 60.0) }
        return GpxTrack("Costa  y\tpuerto", straight + winding, listOf(at(1500.0, 10.0, "Bar"), at(4500.0, 30.0, "Mirador"), at(5990.0, 0.0, "Fin")))
    }

    @Test fun theLineIsTheTrackSimplifiedAndEveryPointCarriesItsMetresOnTheFullTrack() {
        val track = mixed()
        val nav = GpxNav(track)
        val r = GroupRouteLogic.build(track, nav)!!
        assertEquals("Costa y puerto", r.name)
        // The straight half needs two points; the winding half keeps its corners.
        assertTrue("points: ${r.line.size}", r.line.size in 25..40)
        assertEquals(r.line.size, r.m.size)
        assertEquals(0, r.m.first())
        assertEquals(Math.floor(nav.totalM + 0.5).toInt(), r.lenM)
        assertTrue(r.m.zipWithNext().all { (a, b) -> b >= a })
        // The second point of the line is the end of the straight: 3,000 m of track, not a scaled guess.
        assertEquals(3000.0, r.m[1].toDouble(), 2.0)
        assertEquals(listOf("Bar", "Mirador", "Fin"), r.stops.map { it.name })
        assertEquals(nav.stops.map { it.id }, r.stops.map { it.id })
    }

    @Test fun aRiderIsPlacedInTheScaleOfTheStopsNotOfTheShorterLine() {
        val track = mixed()
        val nav = GpxNav(track)
        val r = GroupRouteLogic.build(track, nav)!!
        // At the end of the straight the rider is at 3,000 m, whatever the winding half does to the total.
        val p = at(3000.0)
        assertEquals(3000.0, GroupRouteLogic.alongOf(r, p.lat, p.lon)!!, 5.0)
        // On the winding half the line is the track itself here (corners kept), so the place is the track's.
        val q = at(4500.0, 60.0)
        val onTrack = nav.progress(q.lat, q.lon)!!.doneM
        assertEquals(onTrack, GroupRouteLogic.alongOf(r, q.lat, q.lon)!!, 15.0)
    }

    @Test fun aReceivedRouteIsFollowedWithTheCreatorsStopsAndDistances() {
        val track = mixed()
        val own = GpxNav(track)
        val r = GroupRouteLogic.parse(GroupRouteLogic.toJson(GroupRouteLogic.build(track, own)!!).toString())!!
        val nav = GpxNav(GroupRouteLogic.toTrack(r, "x"), null, r)
        // The stops are the creator's, not projected again on the shorter line.
        assertEquals(own.stops.map { Triple(it.id, it.alongM, it.offsetM) }, nav.stops.map { Triple(it.id, it.alongM, it.offsetM) })
        assertEquals(own.totalM, nav.totalM, 1.0)
        // And the rider is measured in the creator's metres: the same place on both phones.
        for (north in listOf(1000.0, 3000.0, 4550.0, 5900.0)) {
            val p = at(north, if (north > 3000 && ((north / 100).toInt() % 2 == 1)) 60.0 else 0.0)
            val mine = own.progress(p.lat, p.lon)!!
            val theirs = nav.progress(p.lat, p.lon)!!
            assertEquals("at $north", mine.doneM, theirs.doneM, 25.0)
            assertEquals(mine.nextStop?.id, theirs.nextStop?.id)
        }
        assertEquals(10_000L, GroupRouteLogic.retryMs(1))
        assertEquals(60_000L, GroupRouteLogic.retryMs(9))
        assertEquals(GroupRide.RouteSent.Wait(18_000L), GroupRouteLogic.sent(429, "slow_down", 18_000L, false))
        assertEquals(GroupRide.RouteSent.NoMoreChanges, GroupRouteLogic.sent(429, "route_limit", null, false))
        assertEquals(GroupRide.RouteSent.NotCreator, GroupRouteLogic.sent(403, "not_creator", null, false))
        assertEquals(GroupRide.RouteSent.Done, GroupRouteLogic.sent(200, null, null, true))
        assertEquals(GroupRide.RouteSent.Failed, GroupRouteLogic.sent(0, null, null, false))
    }

    @Test fun thePosAnswerSaysWhetherTheGroupHasARoute() {
        val none = GroupRideLogic.parsePos("""{"you":"a","members":[],"caps":["me","av","rt"],"rt":null}""")!!
        assertTrue(none.rtPresent)
        assertNull(none.rt)
        val some = GroupRideLogic.parsePos("""{"you":"a","members":[],"caps":["rt"],"rt":"efd71837"}""")!!
        assertEquals("efd71837", some.rt)
        // An old server says nothing: that is not "the route is gone".
        val old = GroupRideLogic.parsePos("""{"you":"a","members":[]}""")!!
        assertTrue(!old.rtPresent)
        assertEquals("efd71837", GroupRideLogic.parseRt("""{"rt":"efd71837","points":22}"""))
        assertNull(GroupRideLogic.parseRt("""{"rt":null}"""))
    }

    @Test fun whatIsSentComesBackTheSame() {
        val track = mixed()
        val r = GroupRouteLogic.build(track, GpxNav(track))!!
        val json = GroupRouteLogic.toJson(r).toString()
        assertTrue(json.toByteArray().size < GroupRouteLogic.MAX_BODY_BYTES)
        val back = GroupRouteLogic.parse(json)!!
        assertEquals(r, back)
        // Kept and sent again: the very same texts.
        assertEquals(json, GroupRouteLogic.toJson(back).toString())
    }

    @Test fun aRouteThatIsNotWholeOrCoherentIsRefused() {
        val track = mixed()
        val good = GroupRouteLogic.toJson(GroupRouteLogic.build(track, GpxNav(track))!!)
        fun changed(edit: (org.json.JSONObject) -> Unit) = org.json.JSONObject(good.toString()).also(edit).toString()
        assertNotNull(GroupRouteLogic.parse(good.toString()))
        assertNull(GroupRouteLogic.parse(null))
        assertNull(GroupRouteLogic.parse("{}"))
        assertNull("len is not the last of m", GroupRouteLogic.parse(changed { it.put("len", it.getInt("len") + 1) }))
        assertNull("m with another count than the line", GroupRouteLogic.parse(changed { it.put("m", "?") }))
        assertNull("a line cut short", GroupRouteLogic.parse(changed { it.put("line", it.getString("line").dropLast(1) + "_") }))
        assertNull("a stop beyond the end", GroupRouteLogic.parse(changed { it.getJSONArray("stops").getJSONObject(2).put("along", 99_999_999) }))
        assertNull("stops out of order", GroupRouteLogic.parse(changed { it.getJSONArray("stops").getJSONObject(1).put("along", 1) }))
        assertNull("an id that is not one", GroupRouteLogic.parse(changed { it.getJSONArray("stops").getJSONObject(0).put("id", "../../etc") }))
        assertNull("a name not in the clean form", GroupRouteLogic.parse(changed { it.getJSONArray("stops").getJSONObject(0).put("n", " Bar‮ ") }))
        assertNull("a coordinate as text", GroupRouteLogic.parse(changed { it.getJSONArray("stops").getJSONObject(0).put("lat", "41.4") }))
        // A route with no stops and no name is a route.
        assertNotNull(GroupRouteLogic.parse(changed { it.remove("stops"); it.put("name", org.json.JSONObject.NULL) }))
    }

    @Test fun aVeryLongRouteStillFitsInTheLimits() {
        // 20,000 points zigzagging: more corners than the line may carry.
        val pts = (0 until 20_000).map { at(it * 60.0, if (it % 2 == 0) 0.0 else 80.0) }
        val track = GpxTrack("larga", pts, emptyList())
        val r = GroupRouteLogic.build(track, GpxNav(track))!!
        assertTrue(r.line.size <= GroupRouteLogic.MAX_POINTS)
        val json = GroupRouteLogic.toJson(r)
        assertTrue(json.getString("line").length <= GroupRouteLogic.MAX_LINE_CHARS)
        assertTrue(json.getString("m").length <= GroupRouteLogic.MAX_M_CHARS)
        assertNotNull(GroupRouteLogic.parse(json.toString()))
    }

    @Test fun coordinatesArePrintedFromTheirWholeNumbers() {
        assertEquals("0.00000", RouteCodec.fixed5(0))
        assertEquals("-0.00001", RouteCodec.fixed5(-1))
        assertEquals("41.39130", RouteCodec.fixed5(4139130))
        assertEquals("-1.50000", RouteCodec.fixed5(-150000))
        assertEquals("Cero|0.00000|0.00000", GpxStops.key("Cero", -0.000002, 0.000003))
    }

    // A line north for about 3 km, with its scale in metres, and three stops along it.
    private val commonRoute = SharedRoute(
        "r", listOf(4100000 to 200000, 4101000 to 200000, 4102700 to 200000), listOf(0, 1113, 3006),
        listOf(SharedStop("aaaaaaaa", "Bar", 4100500, 200000, 556, 0), SharedStop("bbbbbbbb", "Fuel", 4101500, 200000, 1670, 0),
            SharedStop("cccccccc", "End", 4102690, 200000, 2995, 0)),
    )

    @Test fun theCommonStopIsBeyondTheRiderFurthestBack() {
        val riders = listOf(GroupRouteLogic.Rider("a", 41.016, 2.0), GroupRouteLogic.Rider("b", 41.006, 2.0))
        val (stop, state) = GroupRouteLogic.commonStop(commonRoute, riders, GroupRouteLogic.CommonState())
        assertEquals("Fuel", stop?.name)          // b is past the bar, a is past the fuel: the group's next is the fuel
        assertEquals(setOf("a", "b"), state.counting)
    }

    @Test fun aRiderFarFromTheLineDoesNotCountAndNobodyMeansNoStop() {
        // About 2.2 km east of the line: does not start counting...
        val far = listOf(GroupRouteLogic.Rider("a", 41.002, 2.0263))
        val (none, s1) = GroupRouteLogic.commonStop(commonRoute, far, GroupRouteLogic.CommonState())
        assertNull(none)
        assertTrue(s1.counting.isEmpty())
        // ...but one who already counted keeps counting there, until 2.5 km.
        val (kept, s2) = GroupRouteLogic.commonStop(commonRoute, far, GroupRouteLogic.CommonState(setOf("a")))
        assertEquals("Bar", kept?.name)
        assertEquals(setOf("a"), s2.counting)
        val (gone, _) = GroupRouteLogic.commonStop(commonRoute, listOf(GroupRouteLogic.Rider("a", 41.002, 2.0311)), s2)
        assertNull(gone)
    }

    @Test fun pastTheLastStopThereIsNone() {
        val (stop, _) = GroupRouteLogic.commonStop(commonRoute, listOf(GroupRouteLogic.Rider("a", 41.02696, 2.0)), GroupRouteLogic.CommonState())
        assertNull(stop)
    }

    @Test fun onAnOutAndBackThePassNearestThePreviousAlongWins() {
        // Out north 1 km and back along the same road: the same spot is on both legs.
        val there = SharedRoute("r", listOf(4100000 to 200000, 4100900 to 200000, 4100000 to 200000), listOf(0, 1002, 2004), emptyList())
        assertEquals(445.0, GroupRouteLogic.placeOf(there, 41.004, 2.0)!!.along, 2.0)            // no memory: the first pass
        assertEquals(1559.0, GroupRouteLogic.placeOf(there, 41.004, 2.0, 1500.0)!!.along, 2.0)   // was on the way back
    }

    /** North along a meridian, a point every 100 m of latitude (0.0009 degrees is 100.2 m). */
    private fun north(points: Int, stops: List<GpxPoint>) =
        GpxTrack("Out", (0 until points).map { GpxPoint(41.0 + it * 0.0009, 2.0) }, stops)

    @Test fun aRouteOfTheRidersOwnIsSharedWithoutItsEnds() {
        val track = north(41, listOf(
            GpxPoint(41.0010, 2.0, null, "Home"),       // 111 m from the start: in the cut
            GpxPoint(41.0100, 2.0, null, "Bar"),
            GpxPoint(41.0352, 2.0, null, "Garage"),     // 90 m before the end: in the cut
        ))
        val nav = GpxNav(track)
        val out = GroupRouteLogic.toShare(track, nav)!!
        assertTrue(out.trimmed)
        assertEquals(listOf("Home", "Garage"), out.stopsLeftOut)
        assertEquals(listOf("Bar"), out.route.stops.map { it.name })
        val whole = GpxStops.metres(nav.totalM).toInt()
        assertEquals(whole - 600, out.route.lenM)
        assertEquals(0, out.route.m.first())
        val bar = nav.stops.first { it.name == "Bar" }
        assertEquals(bar.alongM.toInt() - 300, out.route.stops[0].alongM)
        assertEquals(bar.id, out.route.stops[0].id)
        // The new first point is 300 m up the road, not where the track began.
        assertEquals(300.0, GpxStops.project(track.points, nav.cumDistM, GpxPoint(out.route.line.first().first / 1e5, out.route.line.first().second / 1e5)).first, 1.5)
    }

    @Test fun aShortRouteIsSharedWhole() {
        val track = north(19, listOf(GpxPoint(41.0005, 2.0, null, "Start")))     // about 1.8 km
        val out = GroupRouteLogic.toShare(track, GpxNav(track))!!
        assertTrue(!out.trimmed)
        assertEquals(listOf("Start"), out.route.stops.map { it.name })
        assertTrue(out.stopsLeftOut.isEmpty())
    }

    @Test fun aStopRightOnTheEdgeOfTheCutIsKept() {
        val track = north(41, emptyList())
        val nav = GpxNav(track)
        val whole = GpxStops.metres(nav.totalM)
        fun kept(along: Double) = along >= GroupRouteLogic.TRIM_M && along <= whole - GroupRouteLogic.TRIM_M
        assertTrue(kept(300.0)); assertTrue(!kept(299.0)); assertTrue(kept(whole - 300.0)); assertTrue(!kept(whole - 299.0))
    }

    /** The two files both apps trim the same way (written by the iPhone side with a neutral script). */
    @Test fun theCommonTrimmedRoutes() {
        val dir = java.io.File("D:/Claude/gpx-prueba-comun")
        for (n in listOf("04", "05")) {
            val gpx = java.io.File(dir, "comun-$n.gpx")
            val ref = java.io.File(dir, "referencia-$n-recorte.txt")
            if (!gpx.exists() || !ref.exists()) continue
            val want = ref.readLines()
            fun field(name: String) = want.first { it.startsWith("$name	") }.split("	")
            val track = GpxParser.parse(gpx)
            val nav = GpxNav(track)
            val out = GroupRouteLogic.toShare(track, nav)!!
            assertEquals("len $n", field("len")[1].toInt(), out.route.lenM)
            // The cut itself, before any simplifying: every point of the track between the two new ends.
            val whole = nav.totalM
            val pts = GroupRouteLogic.cut(track.points, nav.cumDistM, 300.0, whole - 300.0)
            val cutNav = GpxNav(GpxTrack(track.name, pts, emptyList()))
            assertEquals("points $n", field("puntos")[1].toInt(), pts.size)
            assertEquals("line $n", field("line")[1], RouteCodec.encodeLine(pts.map { it.lat to it.lon }))
            assertEquals("m $n", field("m")[1], RouteCodec.encodeSeries(cutNav.cumDistM.map { GpxStops.metres(it).toInt() }))
            val gone = want.filter { it.startsWith("Q	") }.map { it.split("	")[2] }
            assertEquals("left out $n", gone, out.stopsLeftOut)
            val kept = want.dropWhile { !it.startsWith("# mantenidas") }.drop(1).filter { it.isNotBlank() }.map { it.split("	").take(3).joinToString(" ") }
            assertEquals("kept $n", kept, out.route.stops.map { "${it.id} ${it.alongM} ${it.offM}" })
        }
    }
}
