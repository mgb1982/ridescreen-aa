// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.GpxNav.TurnDir
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.cos

/** Lanes at the junctions of a route: which ones are good for a turn, and finding its junction. The same cases as on the iPhone. */
class LaneGuideTest {

    // Which lanes

    private fun good(text: String, dir: TurnDir, fast: Boolean = false, ramp: Boolean = false) = LaneChoice.lanes(text, dir, fast, ramp)?.map { it.valid }
    private val no = false
    private val yes = true

    @Test fun plainTurnsTakeTheirOwnArrow() {
        assertEquals(listOf(yes, no, no), good("left|through|through;right", TurnDir.LEFT))
        assertEquals(listOf(no, no, yes), good("left|through|through;right", TurnDir.RIGHT))
        assertEquals(listOf(yes, yes, no), good("left|left;through|through", TurnDir.LEFT))
        // With both painted, each turn has its own.
        assertEquals(listOf(yes, no, no), good("left|slight_left|through", TurnDir.LEFT))
        assertEquals(listOf(no, yes, no), good("left|slight_left|through", TurnDir.SLIGHT_LEFT))
        // The router and the paint may call the same corner by neighbouring names.
        assertEquals(listOf(no, yes), good("through|slight_right", TurnDir.RIGHT))
        assertEquals(listOf(no, yes), good("through|right", TurnDir.SLIGHT_RIGHT))
        assertEquals(listOf(no, yes), good("through|right", TurnDir.SHARP_RIGHT))
    }

    @Test fun nothingWhenTheLanesDoNotSettleIt() {
        assertNull("no lane goes there", good("through|right", TurnDir.LEFT))
        assertNull("all of them do: nothing to say", good("left|left", TurnDir.LEFT))
        assertNull("two different ways to the left", good("slight_left|sharp_left|through", TurnDir.LEFT))
        for (dir in listOf(TurnDir.STRAIGHT, TurnDir.CONTINUE, TurnDir.ARRIVE, TurnDir.ROUNDABOUT, TurnDir.MERGE_LEFT, TurnDir.MERGE_RIGHT)) {
            assertNull("$dir", good("left|through|right", dir))
        }
        assertNull("an arrow that is not known", good("left|sideways", TurnDir.LEFT))
        assertNull("a doubtful junction", good("?", TurnDir.LEFT))
    }

    @Test fun exitsAndForks() {
        assertEquals(listOf(no, no, yes), good("through|through|slight_right", TurnDir.EXIT_RIGHT))
        assertEquals(listOf(no, no, yes), good("none|none|through;slight_right", TurnDir.EXIT_RIGHT))
        assertNull("two exits to the right", good("through|slight_right|right", TurnDir.EXIT_RIGHT))
        assertNull(good("through|through", TurnDir.EXIT_RIGHT))
        assertEquals(listOf(yes, yes, no), good("slight_left|slight_left|slight_right", TurnDir.FORK_LEFT))
        // The branch that goes on is painted straight.
        assertEquals(listOf(yes, yes, no), good("through|through|slight_right", TurnDir.FORK_LEFT))
        assertEquals(listOf(no, yes, yes), good("slight_left||", TurnDir.FORK_RIGHT))
        // A full arrow beside a straight one: on a motorway it is the branch, in town the corner.
        assertNull(good("left;through|through", TurnDir.FORK_LEFT))
        assertEquals(listOf(no, yes), good("through|right", TurnDir.FORK_RIGHT, fast = true))
        assertEquals(listOf(yes, no), good("left|right", TurnDir.FORK_LEFT))
        // A ramp "to the right" of a router that does not say how much it turns.
        assertEquals(listOf(no, yes), good("through|slight_right", TurnDir.RIGHT, ramp = true))
        assertNull("the ramp or the corner after it", good("through|slight_right|right", TurnDir.RIGHT, ramp = true))
    }

    @Test fun uTurnOnlyWithItsArrow() {
        assertEquals(listOf(yes, no), good("reverse|through", TurnDir.UTURN))
        assertNull(good("left|through", TurnDir.UTURN))
    }

    @Test fun aLaneForBusesIsNeverGood() {
        assertEquals(listOf(no, yes, no), good("through|right|!right", TurnDir.RIGHT))
        assertNull("only the bus lane goes there", good("through|!right", TurnDir.RIGHT))
    }

    @Test fun whatIsDrawn() {
        val lanes = LaneChoice.lanes("left;through||merge_to_left|through;right", TurnDir.RIGHT)!!
        assertEquals(listOf(listOf("left", "straight"), listOf("straight"), listOf("straight"), listOf("straight", "right")), lanes.map { it.indications })
        assertEquals(listOf(null, null, null, "right"), lanes.map { it.wanted })
        // All of its words are ones that the drawing knows.
        for (word in lanes.flatMap { it.indications } + listOf("slight left", "sharp right", "uturn")) assertNotNull(word, GpxNav.laneDir(word))
    }

    @Test fun theArrowsOfALaneShareTheirTrunkAndPointToTheirSide() {
        for (deg in listOf(-180, -135, -90, -45, 0, 45, 90, 135, 180)) {
            val s = ManeuverShape.lane(deg)
            val way = ManeuverShape.commands(s.way)
            assertEquals("$deg", listOf(0.5f, 0.97f), way.first().second.toList())
            assertNull(s.rest)
            for (v in way.flatMap { it.second.toList() } + s.head.toList()) assertTrue("$deg $v", v in -0.05f..1.05f)
            val tip = s.head[0]
            if (deg == 0) assertEquals(0.5f, tip, 1e-5f) else assertEquals("$deg", deg > 0, tip > 0.5f)
        }
        val box = ManeuverShape.bounds(listOf(ManeuverShape.lane(0), ManeuverShape.lane(90)))
        assertTrue(box.toList().toString(), box[0] in 0.2f..0.4f && box[1] in 0f..0.05f && box[2] in 0.95f..1f && box[3] in 0.95f..1f)
    }

    /** Where people drive on the left they turn round by the right, in the file's lanes and in the router's. */
    @Test fun theLaneToTurnRoundFollowsTheSideOfTheRoad() {
        val mine = LaneChoice.lanes("through|right;reverse", TurnDir.UTURN)!!
        assertEquals(listOf(0 to no), laneArrows(mine[0], TurnDir.UTURN, leftHand = true))
        assertEquals(listOf(90 to no, 180 to yes), laneArrows(mine[1], TurnDir.UTURN, leftHand = true))
        assertEquals(listOf(-180 to yes), laneArrows(LaneChoice.lanes("reverse|through", TurnDir.UTURN)!![0], TurnDir.UTURN, leftHand = false))
        // The router does not say which arrow of the lane is the good one: the turn's own, and only then those of its side.
        val router = OsrmRouter.Lane(true, listOf("uturn", "right"))
        assertEquals(listOf(180 to no, 90 to yes), laneArrows(router, TurnDir.RIGHT, leftHand = true))
        assertEquals(listOf(90 to no, 180 to yes), laneArrows(router, TurnDir.UTURN, leftHand = true))
        assertEquals(listOf(0 to no, 45 to yes), laneArrows(OsrmRouter.Lane(true, listOf("straight", "slight right")), TurnDir.EXIT_RIGHT, leftHand = false))
    }

    // The junction of a turn

    /** A route that rides north for 400 m and turns right (east) for 200 m, with its corner at 41.5, 2.0. */
    private fun at(north: Double, east: Double) =
        SafetyPoint(41.5 + north / PlanarGeo.metersPerDegree, 2.0 + east / PlanarGeo.metersPerDegree / cos(41.5 * Math.PI / 180))
    private val line = listOf(at(-400.0, 0.0), at(0.0, 0.0), at(0.0, 200.0))
    private fun way(north: Double, east: Double, lanes: String = "left|through|right", bearing: Double = 0.0, fast: Boolean = false) =
        LaneData.Junction(at(north, east), bearing, lanes, fast)
    private fun found(vararg ways: LaneData.Junction, dir: TurnDir = TurnDir.RIGHT): String? =
        LaneGuide.junction(400.0, RoutePath.of(line)!!, LaneData(ways.toList()), dir)?.lanes

    @Test fun findsTheWayIntoTheJunction() {
        assertEquals("left|through|right", found(way(0.0, 0.0)))
        assertNotNull("another map draws the road a few metres away", found(way(-6.0, 5.0)))
        assertNotNull("the near side of a wide junction", found(way(-20.0, 2.0), dir = TurnDir.LEFT))
    }

    @Test fun leavesOutTheOtherWays() {
        assertNull("the opposite direction", found(way(0.0, 0.0, bearing = 180.0)))
        assertNull("the street that crosses", found(way(0.0, 0.0, bearing = 90.0)))
        assertNull("the road next to it", found(way(-5.0, 15.0)))
        assertNull("the junction before", found(way(-45.0, 0.0), dir = TurnDir.LEFT))
        assertNull("to the right, the street before", found(way(-20.0, 2.0)))
        assertNull(found())
    }

    @Test fun onFastRoadsTheForkMayBeFarther() {
        assertNull(found(way(-50.0, 3.0)))
        assertNotNull(found(way(-50.0, 3.0, fast = true)))
    }

    @Test fun theNearestOfTwoAndNoneInDoubt() {
        assertEquals("left|through|right", found(way(-12.0, 0.0, "through|right"), way(0.0, 0.0)))
        assertNull("two that fit as well and do not agree", found(way(0.0, -3.0, "through|right"), way(0.0, 3.0)))
        assertNotNull("they agree", found(way(0.0, -3.0), way(0.0, 3.0)))
    }

    private fun step(type: String, modifier: String?, p: SafetyPoint, m: Double, lanes: List<OsrmRouter.Lane>? = null) =
        OsrmRouter.RouteStep(type, modifier, "", p.latitude, p.longitude, m, null, lanes)
    private fun route(corner: OsrmRouter.RouteStep) = OsrmRouter.Route(
        line.map { GpxPoint(it.latitude, it.longitude) }, 600.0, 60.0,
        listOf(step("depart", null, line[0], 400.0), corner, step("arrive", null, line[2], 0.0)),
    )

    @Test fun theLanesOfARoute() {
        val data = LaneData(listOf(way(0.0, 0.0)))
        val out = LaneGuide.fill(route(step("turn", "right", line[1], 200.0)), data).steps
        assertEquals(listOf(no, no, yes), out[1].lanes?.map { it.valid })
        assertNull(out[0].lanes); assertNull(out[2].lanes)
        // What the router says is left as it is, and where there is nothing to do there are no lanes.
        val own = listOf(OsrmRouter.Lane(true, listOf("right")))
        assertEquals(own, LaneGuide.fill(route(step("turn", "right", line[1], 200.0, own)), data).steps[1].lanes)
        assertNull(LaneGuide.fill(route(step("new name", "straight", line[1], 200.0)), data).steps[1].lanes)
        // The junction itself is a doubtful one: the lanes of the one before are not its own.
        assertNull(LaneGuide.fill(route(step("turn", "right", line[1], 200.0)), LaneData(listOf(way(0.0, 0.0, "?"), way(-12.0, 0.0)))).steps[1].lanes)
    }

    /** Where one rides on the left, the wide turn is the one to the right. */
    @Test fun theFarSideFollowsTheSideOfTheRoad() {
        val far = way(-20.0, 2.0); val farLeftHand = far.copy(leftHand = true)
        assertNull(found(far, dir = TurnDir.RIGHT)); assertNotNull(found(farLeftHand, dir = TurnDir.RIGHT))
        assertNull(found(farLeftHand, dir = TurnDir.LEFT)); assertNotNull(found(far, dir = TurnDir.LEFT))
        assertNotNull(found(farLeftHand, dir = TurnDir.UTURN)); assertNotNull(found(far, dir = TurnDir.UTURN))
    }

    // The file

    private val file by lazy { LaneFile.parse(File("src/main/assets/lanes/junctions.dat").readBytes())!! }

    /** Two squares: one of Spain with two junctions and one south of the equator and west of Greenwich, as in Argentina. */
    private fun bytes(
        header: String = """{"format":2,"updated":"x","source":"x","values":["left|through","through|right"],"squares":[83,4,2,-70,-117,1]}""",
        rows: List<Int> = listOf(0, 0, 270 + 512, 0, 100, 250, 90, 1, 49_999, 10, 359 + 1024, 1),
    ) = header.toByteArray() + 10 + rows.flatMap { listOf((it and 255).toByte(), (it shr 8).toByte()) }.toByteArray()

    @Test fun readsTheFile() {
        val file = LaneFile.parse(bytes())!!
        assertEquals(3, file.count)
        val spain = SafetyPoint(41.5, 2.0); val south = SafetyPoint(-34.50001, -58.4999)
        val near = file.around(listOf(spain)).near(spain).sortedBy { it.bearing }
        assertEquals(listOf("through|right", "left|through"), near.map { it.lanes })
        assertEquals(listOf(no, yes), near.map { it.fast })
        assertEquals(41.501, near[0].at.latitude, 1e-9)
        assertEquals(2.0025, near[0].at.longitude, 1e-9)
        val far = file.around(listOf(south))
        assertEquals("only its square is read", 1, far.count)
        val one = far.near(south).single()
        assertTrue(one.leftHand)
        assertEquals(359.0, one.bearing, 0.0)
        assertEquals(-34.50001, one.at.latitude, 1e-9)
        assertEquals(-58.4999, one.at.longitude, 1e-9)
        // Next to the border of a square, also the one beside it; far from all, nothing.
        assertEquals(2, file.around(listOf(SafetyPoint(41.495, 1.995))).count)
        assertEquals(0, file.around(listOf(SafetyPoint(10.0, 10.0))).count)
        assertEquals(3, file.around(listOf(spain, south, spain)).count)
    }

    @Test fun rejectsWhatIsNotTheFile() {
        assertNull(LaneFile.parse(ByteArray(0)))
        assertNull(LaneFile.parse("[]\n".toByteArray()))
        assertNull("a later format", LaneFile.parse(bytes("""{"format":3,"values":[],"squares":[]}""", emptyList())))
        assertNull("cut short", LaneFile.parse(bytes(rows = listOf(0, 0, 270, 0))))
        assertNull(LaneFile.parse(bytes("""{"format":2,"values":["left|right"],"squares":[83,4]}""")))
        assertNull(LaneFile.parse(bytes("""{"format":2,"values":["left|right"],"squares":[83,4,-1]}""", emptyList())))
        assertEquals("lanes that are not in the list", 0, LaneFile.parse(bytes("""{"format":2,"values":[],"squares":[83,4,3]}"""))!!.around(listOf(SafetyPoint(41.5, 2.0))).count)
    }

    /** All the lanes of the file that goes in the app are ones this version can read and draw, and the places where people ride have some. */
    @Test fun theFileOfTheApp() {
        assertTrue("${file.count}", file.count > 400_000)
        for (text in file.values) if (text != "?") {
            assertTrue(text, text.split('|').size in 2..8)
            assertTrue(text, LaneChoice.readable(text))
        }
        val right = listOf(40.4168 to -3.7038, 41.39 to 2.16, 39.47 to -0.376, 41.9028 to 12.4964, 48.8566 to 2.3522, 52.52 to 13.405, 52.2297 to 21.0122, 37.9838 to 23.7275, -34.6037 to -58.3816, -23.5505 to -46.6333)
        val left = listOf(13.7563 to 100.5018, 3.139 to 101.6869, 51.5074 to -0.1278)
        for ((lat, lon) in right + left) {
            val p = SafetyPoint(lat, lon)
            assertTrue("$lat", file.around(listOf(p)).count > 20)
            assertTrue("$lat", file.around(listOf(p)).near(p).all { it.leftHand == ((lat to lon) in left) })
        }
    }

    /**
     * With RS_LANE_ROUTES=<files of routes of OSRM, separated by commas>, a list of {"ruta": route}: the lanes of OSRM, taken away and looked up.
     * Almost all of the ones that both have must be the same.
     */
    @Test fun onManyRealRoutes() {
        for (path in System.getenv("RS_LANE_ROUTES")?.split(',') ?: return) {
            fun told(l: List<OsrmRouter.Lane>?) = l?.takeIf { x -> x.size in 2..8 && x.any { it.valid } && x.any { !it.valid } }?.map { it.valid }
            var same = 0; var other = 0; var missing = 0; var ours = 0; var longest = 0L
            val seen = HashSet<List<Any?>>()
            val routes = org.json.JSONArray(File(path).readText())
            for (i in 0 until routes.length()) {
                val r = OsrmRouter.parseRoute(routes.getJSONObject(i).getJSONObject("ruta"), "")
                val t0 = System.nanoTime()
                val mine = LaneGuide.fill(r.copy(steps = r.steps.map { it.copy(lanes = null) }), file).steps
                longest = maxOf(longest, (System.nanoTime() - t0) / 1_000_000)
                for ((a, b) in r.steps.zip(mine)) if (GpxNav.isDecision(a.maneuverType, a.modifier) && seen.add(listOf<Any?>(a.maneuverLat, a.maneuverLon, a.maneuverType, a.modifier))) {
                    val said = told(a.lanes); val found = told(b.lanes)
                    if (said == null && found != null) ours++ else if (said != null && found == null) missing++ else if (said != found) other++ else if (said != null) same++
                }
            }
            println("LANES ${File(path).name}: ${routes.length()} routes, same $same, other $other, missing $missing, only ours $ours, longest $longest ms")
            assertTrue("$same $other", same > 15 * other)
        }
    }

    private fun text(name: String) = javaClass.getResource("/nav/$name.json")!!.readText()

    /** A route of Valhalla, which never says the lanes, gets them; and OSRM's own, taken away and looked up, come back the same. */
    @Test fun onRealRoutes() {
        val valhalla = ValhallaRouter.parseTrip(JSONObject(text("bcn-terrassa-valhalla")).getJSONObject("trip"), "")!!.route
        assertTrue(valhalla.steps.all { it.lanes == null })
        assertTrue(LaneGuide.fill(valhalla, file).steps.any { it.lanes != null })
        var same = 0
        for (name in listOf("bcn-terrassa", "girona-figueres", "madrid-toledo")) {
            val r = OsrmRouter.parseRoute(JSONObject(text(name)).getJSONArray("routes").getJSONObject(0), "")
            val mine = LaneGuide.fill(r.copy(steps = r.steps.map { it.copy(lanes = null) }), file).steps
            for ((a, b) in r.steps.zip(mine)) {
                val said = a.lanes?.takeIf { l -> l.any { it.valid } && l.any { !it.valid } }
                if (System.getenv("NAV_PRINT") != null && (said != null || b.lanes != null)) println("$name ${a.maneuverType}/${a.modifier}: $said | ${b.lanes}")
                if (said != null && b.lanes != null) { assertEquals(name, said.map { it.valid }, b.lanes!!.map { it.valid }); same++ }
            }
        }
        assertTrue("$same", same >= 1)
    }
}
