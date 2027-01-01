// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

/** Real routes (answers of the public OSRM and Valhalla servers, map data © OpenStreetMap contributors) ridden from end to end. */
class GuidanceRideTest {
    private class Said(val call: TurnCalls.Call, val index: Int, val atM: Double, val toGoM: Double, val text: String)
    private class Ride(val route: OsrmRouter.Route, val said: List<Said>, val seconds: Double, val etas: List<Pair<Double, Double>>, val cues: List<GpxNav.TurnCue>)

    private fun text(name: String) = javaClass.getResource("/nav/$name.json")!!.readText()
    private fun osrm(name: String) = OsrmRouter.parseRoute(JSONObject(text(name)).getJSONArray("routes").getJSONObject(0), "")
    private fun valhalla(name: String) = ValhallaRouter.parseTrip(JSONObject(text(name)).getJSONObject("trip"), "")!!.route

    private fun <T> speaking(lang: String, block: () -> T): T {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag(lang))
        try { return block() } finally { Locale.setDefault(before) }
    }

    /** One fix a second. [slow]: how much longer than the router says everything takes. */
    private fun ride(route: OsrmRouter.Route, slow: Double = 1.0, lang: String = "es"): Ride = speaking(lang) {
        val nav = GpxNav(GpxTrack("t", route.points, emptyList()), route.steps, pace = RidePace())
        val cum = DoubleArray(route.points.size)
        for (i in 1 until cum.size) cum[i] = cum[i - 1] + GpxNav.haversineM(route.points[i - 1].lat, route.points[i - 1].lon, route.points[i].lat, route.points[i].lon)
        // The speed of each stretch is the router's.
        val ends = route.steps.runningFold(0.0) { a, s -> a + s.distanceM }.drop(1)
        val calls = TurnCalls(); val words = MapPhrases.forLanguage(lang)
        val said = ArrayList<Said>(); val etas = ArrayList<Pair<Double, Double>>(); val cues = ArrayList<GpxNav.TurnCue>()
        var at = 0.0; var t = 0.0; var k = 0
        while (at < cum.last()) {
            val s = ends.indexOfFirst { it > at }.takeIf { it >= 0 } ?: route.steps.lastIndex
            val v = route.steps[s].let { if (it.durationSec > 0) it.distanceM / it.durationSec else 10.0 }.coerceIn(3.0, 36.0) / slow
            while (k < cum.size - 2 && cum[k + 1] <= at) k++
            val f = if (cum[k + 1] > cum[k]) ((at - cum[k]) / (cum[k + 1] - cum[k])).coerceIn(0.0, 1.0) else 0.0
            val a = route.points[k]; val b = route.points[k + 1]
            val p = nav.progress(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f, v.toFloat(), nowMs = 1_000_000L + (t * 1000).toLong())!!
            etas.add(t to p.etaSec!!.toDouble())
            p.upcomingTurn?.let { c ->
                // On a straight road with two points in a kilometre the metres to the turn go down with every fix, not in jumps.
                cues.lastOrNull()?.takeIf { it.index == c.index }?.let { assertEquals("at $at", c.distanceAlongM - at, c.distanceFromRiderM, 25.0) }
                if (cues.lastOrNull()?.index != c.index) cues.add(c)
                calls.update(c.route, c.index, c.distanceAlongM, c.distanceFromRiderM, v.toFloat(), c.major, c.exact, c.once)?.let {
                    said.add(Said(it, c.index, at, c.distanceFromRiderM, TurnCalls.phrase(it, c, MapUnits.METRIC, words, calls.told)))
                }
            }
            at += v; t += 1.0
        }
        Ride(route, said, t, etas, cues)
    }

    private fun print(name: String, r: Ride) {
        println("== $name: ${(r.route.distanceM / 1000).toInt()} km, ${(r.seconds / 60).toInt()} min, ${r.cues.size} turns")
        for (s in r.said) println("%6.1f km %-5s %5.0f m  %s".format(Locale.US, s.atM / 1000, s.call, s.toGoM, s.text))
    }

    @Test fun everyTurnIsToldAheadAndAtTheTurnAndNeverTwice() {
        for (r in listOf("bcn-terrassa", "girona-figueres", "madrid-toledo", "milano-bergamo").map { it to ride(osrm(it)) } +
            listOf("bcn-terrassa-valhalla", "milano-bergamo-valhalla").map { it to ride(valhalla(it)) }) {
            if (System.getenv("NAV_PRINT") != null) print(r.first, r.second)
            val byTurn = r.second.said.groupBy { it.index }
            for ((i, all) in byTurn) assertEquals("${r.first} turn $i: ${all.map { it.call }}", all.map { it.call }.distinct(), all.map { it.call })
            for (c in r.second.cues.filter { it.dir != GpxNav.TurnDir.ARRIVE }) {
                val told = byTurn[c.index].orEmpty().map { it.call }
                assertTrue("${r.first} ${c.instr}: $told", TurnCalls.Call.NOW in told || c.once && TurnCalls.Call.AHEAD in told)
            }
        }
    }

    @Test fun theExitIsToldWithItsNumberAndWhereItGoes() {
        val said = ride(osrm("bcn-terrassa")).said.map { it.text } + ride(osrm("milano-bergamo")).said.map { it.text } + ride(valhalla("milano-bergamo-valhalla")).said.map { it.text }
        assertTrue(said.toString(), said.any { Regex("""toma la salida \d+\w* hacia .+""").containsMatchIn(it) })
        // Of the two roads on the sign of the ramp, the one the route takes.
        assertTrue(said.any { it.contains("toma la incorporación hacia la A 51, Venezia") })
        // The short one keeps the number and leaves out the places.
        assertTrue(said.any { Regex("""^Toma la salida \d+\w*(, y después .+)?$""").matches(it) })
        assertTrue(said.none { it.contains(Regex("""\b[A-Z]{1,3}-\d""")) })   // "A-42" is read "A minus 42"
    }

    @Test fun twoTurnsInARowAreToldTogetherAndOnlyOnce() {
        val rides = listOf("bcn-terrassa", "girona-figueres", "madrid-toledo", "milano-bergamo").map { ride(osrm(it)) }
        assertTrue(rides.any { r -> r.said.any { it.call == TurnCalls.Call.AHEAD && ", y después " in it.text } })
        for (r in rides) for ((_, all) in r.said.groupBy { it.index }) {
            assertTrue(all.map { it.text }.toString(), all.count { ", y después " in it.text } <= 1)
            assertTrue(all.none { it.call == TurnCalls.Call.FAR && ", y después " in it.text })
        }
    }

    @Test fun theArrivalTimeStaysPutWhenTheRideGoesAsPlanned() {
        val r = ride(osrm("madrid-toledo"), slow = RidePace.PRIOR)
        for ((t, eta) in r.etas) assertTrue("at $t: ${t + eta} of ${r.seconds}", abs(t + eta - r.seconds) < 150)
    }

    @Test fun inTrafficTheArrivalTimeCatchesUpSoonAndDoesNotJump() {
        val r = ride(osrm("madrid-toledo"), slow = 1.6)
        // It begins with the router's time; a quarter of an hour later most of the delay is already in it.
        val (t, eta) = r.etas.first { it.first >= 900 }
        assertTrue("${t + eta} of ${r.seconds}", t + eta > r.seconds * 0.8 && t + eta < r.seconds * 1.05)
        for ((a, b) in r.etas.zipWithNext()) assertTrue("at ${a.first}: ${b.second - a.second}", abs(b.first + b.second - a.first - a.second) < 45)
    }

    @Test fun aStopForCoffeeTeachesNothing() {
        val pace = RidePace(); val mark = RidePace.Mark()
        for (i in 0..1_200) pace.fix(mark, 1_000L + i * 1_000L, 5_000.0, 0f, true)
        assertTrue("${pace.factor}", pace.factor < 1.5)   // two minutes and a half count, as a traffic light
    }

    @Test fun lanesAreOnlyDrawnWhenTheySaySomething() {
        val turn = ride(osrm("bcn-terrassa")).cues.first { it.lanes != null }
        fun with(lanes: List<OsrmRouter.Lane>?, m: Double = 300.0) = GpxNav.lanesToShow(turn.copy(lanes = lanes, distanceFromRiderM = m))
        val good = OsrmRouter.Lane(true, listOf("right")); val bad = OsrmRouter.Lane(false, listOf("straight"))
        assertNotNull(with(listOf(bad, good)))
        assertNull(with(listOf(bad, good), 1_500.0))
        assertNull(with(listOf(good, good)))
        assertNull(with(listOf(good)))
        assertNull(with(null))
    }

    @Test fun offTheRouteANewOneIsAskedForInThreeSeconds() {
        val off = OffRoute()
        assertNull(off.update(20.0, 90f, 92f, 14f, 5f))
        assertNull(off.update(55.0, 90f, 60f, 14f, 5f))
        assertNull(off.update(66.0, 90f, 45f, 14f, 5f))
        assertEquals(OffRoute.Why.AWAY, off.update(80.0, 90f, 45f, 14f, 5f))
        // A poor fix is given more room, and one bad reading is nothing.
        off.reset()
        assertNull(off.update(65.0, 90f, 90f, 14f, 45f)); assertFalse(off.leaving)
        assertNull(off.update(90.0, 90f, 90f, 14f, 5f)); assertNull(off.update(10.0, 90f, 90f, 14f, 5f)); assertFalse(off.leaving)
        // On the road of the route, but the other way.
        var why: OffRoute.Why? = null
        repeat(5) { why = off.update(6.0, 90f, 268f, 14f, 5f) }
        assertEquals(OffRoute.Why.WRONG_WAY, why)
        assertEquals(listOf(8_000L, 8_000L, 16_000L, 32_000L, 45_000L), (0..4).map(OffRoute::waitMs))
    }

    @Test fun drawingsOfBothSidesAreMirrorImagesAndStayInTheSquare() {
        for (d in GpxNav.TurnDir.entries) {
            val s = ManeuverShape.of(d) ?: continue
            for (line in listOfNotNull(s.way, s.rest)) for ((_, v) in ManeuverShape.commands(line)) assertTrue("$d $line", v.all { it in 0.02f..0.98f })
            assertTrue("$d ${s.head.toList()}", s.head.all { it in -0.01f..1.01f })
        }
        assertEquals(ManeuverShape.of(GpxNav.TurnDir.EXIT_RIGHT)!!.head[0], 1 - ManeuverShape.of(GpxNav.TurnDir.EXIT_LEFT)!!.head[0], 1e-5f)
    }

    @Test fun whichWayOutIsAnExit() {
        val n21 = RoadSign("21")
        assertEquals(GpxNav.TurnDir.EXIT_RIGHT, GpxNav.dirFor("off ramp", "slight right"))
        assertEquals(GpxNav.TurnDir.EXIT_LEFT, GpxNav.dirFor("off ramp", "slight left"))
        assertEquals(GpxNav.TurnDir.EXIT_RIGHT, GpxNav.dirFor("fork", "right", n21))
        assertEquals(GpxNav.TurnDir.FORK_LEFT, GpxNav.dirFor("fork", "slight left"))
        assertEquals(GpxNav.TurnDir.RIGHT, GpxNav.dirFor("off ramp", "right"))
        assertEquals(GpxNav.TurnDir.MERGE_LEFT, GpxNav.dirFor("merge", "slight left"))
    }
}
