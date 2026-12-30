// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Routes with stops, the links that carry them and the sharp bends. The same cases as the iPhone app. */
class RouteStopsTest {
    /** Made up in metres (x east, y north) near Barcelona. */
    private fun line(vararg m: Pair<Double, Double>): List<GpxPoint> {
        val k = cos(Math.toRadians(41.0))
        return m.map { GpxPoint(41 + it.second / 111_195, 2 + it.first / (111_195 * k)) }
    }
    private fun stop(x: Double = 0.0, y: Double = 0.0, pass: Boolean = false, name: String = "A") = line(x to y).first().let { RouteStop(name, it.lat, it.lon, pass = pass) }

    @After fun clean() { RoutePlan.clear(); RoutePlan.clock = { System.nanoTime() / 1_000_000 } }

    // ── stops ──

    @Test fun onlyTheAnnouncedStopsAreNumbered() =
        assertEquals(listOf(1, 2, 2, 3), RouteStopRules.numbered(listOf(stop(), stop(pass = true), stop(), stop())).map { it.number })

    @Test fun stopsArePlacedInOrderAlongTheRoute() {
        val at = RouteStopRules.alongs(listOf(stop(20.0, 2_000.0), stop(3_000.0, 5_010.0)), line(0.0 to 0.0, 0.0 to 5_000.0, 5_000.0 to 5_000.0))
        assertEquals(2_000.0, at[0], 20.0)
        assertEquals(8_000.0, at[1], 20.0)
    }

    @Test fun aStopOnARoadRiddenBothWaysIsForTheFirstPass() {
        val road = line(0.0 to 0.0, 0.0 to 5_000.0, 10.0 to 5_000.0, 10.0 to 0.0)
        assertEquals(2_000.0, RouteStopRules.alongs(listOf(stop(12.0, 2_000.0)), road)[0], 20.0)
        val both = RouteStopRules.alongs(listOf(stop(0.0, 4_000.0), stop(0.0, 2_000.0)), road)
        assertEquals(4_000.0, both[0], 20.0)
        assertEquals(8_010.0, both[1], 40.0)
    }

    @Test fun whenAStopIsDone() {
        fun done(s: RouteStop, straight: Double, ahead: Double?, still: Double = 0.0) = RouteStopRules.isReached(s, straight, ahead, still)
        assertFalse(done(stop(), 120.0, 200.0))
        assertTrue(done(stop(), 39.0, 200.0))
        assertTrue("its place on the route, with the stop off the road", done(stop(), 300.0, 40.0))
        assertTrue("already behind", done(stop(), 300.0, -500.0))
        assertFalse("off the route its place on it says nothing", done(stop(), 300.0, null))
        assertTrue("parked at the back", done(stop(), 140.0, null, 130.0))
        assertFalse("a traffic light", done(stop(), 140.0, null, 60.0))
        assertTrue(done(stop(pass = true), 90.0, 30.0))
        assertFalse("the other side of a road ridden there and back", done(stop(pass = true), 10.0, 900.0))
        assertFalse(done(stop(pass = true), 10.0, null, 300.0))
    }

    private fun step(type: String, m: Double) = OsrmRouter.RouteStep(type, null, "", 41.0, 2.0, m, null, null)

    @Test fun theArrivalAtEachStopIsNotATurn() {
        val out = RouteStopRules.joinLegs(listOf(step("depart", 100.0), step("turn", 100.0), step("arrive", 0.0), step("depart", 50.0), step("turn", 80.0), step("arrive", 0.0)))
        assertEquals(listOf("depart", "turn", "turn", "arrive"), out.map { it.maneuverType })
        assertEquals(listOf(100.0, 150.0, 80.0, 0.0), out.map { it.distanceM })
        assertTrue(RouteStopRules.joinLegs(emptyList()).isEmpty())
    }

    private val home = MapPlace("Home", 41.5, 2.0)

    @Test fun stopsChosenForAPlaceStartWithItAndOnlyWithIt() {
        RoutePlan.arm(home, listOf(stop(name = "A"), stop(name = "B")))
        assertEquals(2, RoutePlan.stopsTo(home).size)
        assertTrue(RoutePlan.stopsTo(MapPlace("Other", 41.6, 2.0)).isEmpty())
        RoutePlan.begin(home)
        RoutePlan.begin(home)   // the other map takes the same navigation
        assertEquals(listOf("A", "B"), RoutePlan.stops.map { it.name })
        RoutePlan.begin(MapPlace("Other", 41.6, 2.0))
        assertTrue(RoutePlan.stops.isEmpty())
        RoutePlan.begin(home)
        assertTrue("used once", RoutePlan.stops.isEmpty())
    }

    @Test fun stopsNotStartedInTenMinutesAreForgotten() {
        var now = 1_000L
        RoutePlan.clock = { now }
        RoutePlan.arm(home, listOf(stop()))
        now += 11 * 60_000L
        RoutePlan.begin(home)
        assertTrue(RoutePlan.stops.isEmpty())
    }

    @Test fun ridingTakesTheStopsOffTheList() {
        var now = 1_000L
        RoutePlan.clock = { now }
        val road = line(0.0 to 0.0, 0.0 to 10_000.0)
        RoutePlan.arm(home, listOf(stop(0.0, 2_000.0, name = "A"), stop(0.0, 4_000.0, pass = true, name = "p"), stop(100.0, 6_000.0, name = "B")))
        RoutePlan.begin(home)
        RoutePlan.placed(road)
        fun at(y: Double, onRoute: Boolean = true, speed: Double = 15.0) = line(0.0 to y).first().let { RoutePlan.advance(it.lat, it.lon, speed, if (onRoute) y else null) }.map { it.name }
        assertEquals(1_500.0, RoutePlan.metresToNext(500.0)!!, 20.0)
        assertTrue(at(1_900.0).isEmpty())
        assertEquals(listOf("A"), at(1_970.0))
        assertEquals("the point it goes through is not the next stop", "B", RoutePlan.next!!.name)
        assertEquals(listOf("p"), at(4_100.0))
        assertTrue(at(5_990.0, onRoute = false).isEmpty())
        assertTrue(at(5_990.0, onRoute = false, speed = 0.0).isEmpty())
        now += 125_000L
        assertEquals("parked 100 m away", listOf("B"), at(5_990.0, onRoute = false, speed = 0.0))
        assertNull(RoutePlan.next)
    }

    @Test fun afterAChangeTheOldRoadDoesNotTickStopsOff() {
        RoutePlan.arm(home, listOf(stop(0.0, 2_000.0, name = "A"), stop(0.0, 4_000.0, name = "B")))
        RoutePlan.begin(home)
        RoutePlan.placed(line(0.0 to 0.0, 0.0 to 10_000.0))
        RoutePlan.skipNext()
        assertTrue(RoutePlan.waiting)
        assertEquals(listOf("B"), RoutePlan.stops.map { it.name })
        assertTrue(line(0.0 to 4_500.0).first().let { RoutePlan.advance(it.lat, it.lon, 15.0, 4_500.0) }.isEmpty())
        RoutePlan.placed(line(0.0 to 0.0, 0.0 to 10_000.0))
        assertFalse(RoutePlan.waiting)
    }

    @Test fun tooManyPlacesLoseFirstTheOnesThatOnlyShapeTheLine() {
        val many = (1..12).map { stop(name = "$it", pass = it % 3 == 0) }
        val out = MapLinkOpener.trimmed(many)
        assertEquals(9, out.size)
        assertEquals("12", out.last().name)
        assertTrue(out.dropLast(1).none { it.pass })
    }

    // ── bends ──

    /** 1 km north, an arc of [degrees] with [radius] and 1 km more. */
    private fun bend(degrees: Double, radius: Double, right: Boolean = true): List<GpxPoint> {
        val pts = arrayListOf(0.0 to 0.0, 0.0 to 1_000.0)
        val side = if (right) 1.0 else -1.0
        val steps = max(2, (degrees / 5).toInt())
        for (i in 1..steps) {
            val a = Math.toRadians(degrees * i / steps)
            pts.add(side * radius * (1 - cos(a)) to 1_000 + radius * sin(a))
        }
        val a = Math.toRadians(degrees)
        val end = pts.last()
        pts.add(end.first + side * 1_000 * sin(a) to end.second + 1_000 * cos(a))
        return line(*pts.toTypedArray())
    }

    @Test fun aHairpinIsFoundWithItsSideAndRadius() {
        for (right in listOf(true, false)) {
            val b = SharpBends.find(bend(170.0, 25.0, right), emptyList()).single()
            assertEquals(right, b.right)
            assertEquals(1_000.0, b.start, 25.0)
            assertEquals(1_074.0, b.end, 25.0)
            assertEquals(25.0, b.radius, 6.0)
        }
    }

    @Test fun wideBendsStraightRoadsAndTurnsAreNot() {
        assertTrue(SharpBends.find(line(0.0 to 0.0, 0.0 to 3_000.0), emptyList()).isEmpty())
        assertTrue(SharpBends.find(bend(90.0, 300.0), emptyList()).isEmpty())
        assertTrue(SharpBends.find(bend(40.0, 25.0), emptyList()).isEmpty())
        assertTrue(SharpBends.find(line(0.0 to 0.0, 0.0 to 5.0), emptyList()).isEmpty())
        assertTrue(SharpBends.find(bend(90.0, 15.0), listOf(1_010.0)).isEmpty())
        assertEquals(1, SharpBends.find(bend(90.0, 15.0), listOf(600.0)).size)
    }

    private fun said(list: List<SharpBend>, kmh: Double): List<Pair<Double, SharpBendAlert.Warning>> {
        val alert = SharpBendAlert(list)
        val out = ArrayList<Pair<Double, SharpBendAlert.Warning>>()
        var along = 0.0
        while (along <= 3_000) { alert.update(along, kmh / 3.6)?.takeIf { it.isNew }?.let { out.add(along to it.warning) }; along += kmh / 3.6 }
        return out
    }

    @Test fun theWarningComesInTimeAndOnlyWhenTheSpeedAsksForIt() {
        val one = listOf(SharpBend(1_000.0, 1_080.0, true, 50.0))
        val fast = said(one, 90.0).single()
        assertEquals(700.0, fast.first, 30.0)
        assertFalse(fast.second.series)
        assertTrue("at 40 a bend of 50 m is a quiet one", said(one, 40.0).isEmpty())
        assertTrue(said(listOf(SharpBend(1_000.0, 1_080.0, true, 15.0)), 28.0).isEmpty())
    }

    @Test fun theCardStaysUntilTheBend() {
        val alert = SharpBendAlert(listOf(SharpBend(1_000.0, 1_080.0, true, 50.0)))
        assertTrue(alert.update(800.0, 20.0)!!.isNew)
        val slower = alert.update(900.0, 8.0)!!
        assertFalse("also once the rider slows down", slower.isNew)
        assertEquals(100.0, slower.warning.distance, 0.01)
        assertNull(alert.update(1_001.0, 8.0))
    }

    @Test fun aWindingRoadIsOneWarningAndTheTightestStandsOut() {
        val list = (0 until 8).map { SharpBend(1_000 + it * 150.0, 1_080 + it * 150.0, it % 2 == 0, 40.0) }
        assertTrue(said(list, 60.0).single().second.series)
        assertEquals(listOf(40.0, 15.0), said(list.mapIndexed { i, b -> if (i == 5) b.copy(radius = 15.0) else b }, 60.0).map { it.second.bend.radius })
        fun apart(gap: Double) = listOf(SharpBend(1_000.0, 1_080.0, true, 40.0), SharpBend(1_080 + gap, 1_160 + gap, true, 40.0))
        assertEquals(1, said(apart(900.0), 60.0).size)
        assertEquals(2, said(apart(1_100.0), 60.0).size)
    }

    @Test fun aTurnAboutToBeSaidSilencesTheBend() {
        // At 20 m/s the turn is said at 280 and at 32 m.
        fun due(d: Double) = GpxVoice.turnDue(d, 20f, 5.0)
        assertFalse(due(450.0))
        assertTrue(due(370.0))
        assertFalse(due(200.0))
        assertTrue(due(120.0))
        assertFalse(due(20.0))
    }

    // ── links ──

    private fun text(l: MapLink) = when (l) { is MapLink.Place -> "${l.name.orEmpty()}@${l.lat},${l.lon}"; is MapLink.Search -> l.text; is MapLink.Short -> "short" }
    private fun places(link: String) = MapLink.route(link)?.places?.map { (if (it.pass) "~" else "") + text(it.link) }

    @Test fun aGoogleRouteGivesAllItsPlaces() {
        assertEquals(listOf("@41.2,2.2", "@41.3,2.3"), places("https://www.google.com/maps/dir/41.1,2.1/41.2,2.2/41.3,2.3/@41.2,2.2,12z"))
        assertEquals(listOf("Casa Pepe", "Olot, Girona"), places("https://www.google.com/maps/dir//Casa+Pepe/Olot,+Girona/@41.9,2.8,12z"))
        assertNull("from where the rider is", MapLink.route("https://www.google.com/maps/dir//Casa+Pepe/Olot")!!.origin)
        assertEquals("@41.1,2.1", text(MapLink.route("https://www.google.com/maps/dir/41.1,2.1/41.2,2.2/41.3,2.3")!!.origin!!.link))
    }

    private val exact = "https://www.google.com/maps/dir/Barcelona/Vic/Olot/@41.8,2.2,10z/data=!4m20!4m19!1m5!1m1!1s0x12a4:0x1f!2m2!1d2.17!2d41.38" +
        "!1m5!1m1!1s0x12a5:0x2f!2m2!1d2.25!2d41.93!1m5!1m1!1s0x12ba:0x3f!2m2!1d2.49!2d42.18!3e0"

    @Test fun theExactPlacesOfTheLinkAreUsed() {
        assertEquals(listOf("Vic@41.93,2.25", "Olot@42.18,2.49"), places(exact))
        assertEquals("Barcelona@41.38,2.17", text(MapLink.route(exact)!!.origin!!.link))
        assertEquals("Olot@42.18,2.49", text(MapLink.parse(exact)!!))
    }

    @Test fun aPointTheLineWasDraggedThroughOnlyShapesTheRoute() = assertEquals(
        listOf("~@41.6,2.3", "Vic@41.93,2.25"),
        places("https://www.google.com/maps/dir/41.38,2.17/Vic/data=!4m14!4m13!1m5!3m4!1m2!1d2.3!2d41.6!3s0x12a4:0x5f!1m5!1m1!1s0x12a5:0x2f!2m2!1d2.25!2d41.93!3e0"),
    )

    @Test fun aListThatDoesNotMatchItsNamesIsNotUsed() {
        assertEquals(listOf("B", "C"), places("https://www.google.com/maps/dir/A/B/C/data=!4m8!4m7!1m5!1m1!1s0x1:0x2!2m2!1d2.17!2d41.38!3e0"))
        assertNull(MapLink.directionPlaces("https://www.google.com/maps/dir/A/B/data=!4m999999999999!4m1!1m1"))
    }

    @Test fun queryLinksWithStops() {
        assertEquals(listOf("@41.2,2.2", "Vic", "~@41.3,2.3", "Olot"),
            places("https://www.google.com/maps/dir/?api=1&origin=41.1,2.1&destination=Olot&waypoints=41.2,2.2%7CVic%7Cvia:41.3,2.3"))
        assertEquals(listOf("Vic", "Ripoll", "@41.3,2.3"), places("https://maps.google.com/maps?saddr=41.1,2.1&daddr=Vic+to:Ripoll+to:41.3,2.3"))
        assertEquals(listOf("@41.2,2.2", "Vic", "@41.3,2.3"),
            places("https://maps.apple.com/directions?source=41.1,2.1&waypoint=41.2,2.2&waypoint=Vic&destination=41.3,2.3"))
    }

    @Test fun aLinkToOnePlaceIsNotARoute() {
        for (l in listOf("https://www.google.com/maps/dir/?api=1&destination=41.6,2.3", "https://www.google.com/maps/place/Foo/@41.1,2.1,17z",
            "https://maps.apple.com/?daddr=41.3,2.3", "Vic", "https://example.com/maps/dir/A/B/C")) assertNull(l, MapLink.route(l))
        assertEquals(1, MapLink.route("https://www.google.com/maps/dir/41.1,2.1/41.2,2.2")!!.places.size)
    }

    private fun read(s: String) = MapLink.parse(s)?.let(::text)

    @Test fun linksToAPlace() {
        assertEquals("Bar Pepe@41.38,2.17", read("https://www.google.com/maps/place/Bar+Pepe/@41.1,2.1,17z/data=!3m1!4b1!4m6!3m5!1s0x12a4:0x1!8m2!3d41.38!4d2.17"))
        assertEquals("Foo@41.1,2.1", read("Mira esto: https://www.google.com/maps/place/Foo/@41.1,2.1,17z."))
        assertEquals("@41.38,2.17", read("https://maps.google.com/?q=41.38,2.17"))
        assertEquals("@41.38,2.17", read("https://www.google.com/maps/search/41.38,+2.17?entry=tts"))
        assertEquals("gasolinera girona", read("https://www.google.com/maps/search/gasolinera+girona/@41.9,2.8,12z"))
        assertEquals("Casa@41.38,2.17", read("https://maps.apple.com/?ll=41.38,2.17&q=Casa"))
        assertEquals("@41.38,2.17", read("https://waze.com/ul?ll=41.38%2C2.17&navigate=yes"))
        assertEquals("@41.38,2.17", read("https://ul.waze.com/ul?to=ll.41.38%2C2.17"))
        assertEquals("Mirador@41.38,2.17", read("geo:0,0?q=41.38,2.17(Mirador)"))
        assertEquals("Calle Mayor 3", read("geo:0,0?q=Calle%20Mayor%203"))
        assertEquals("short", read("Bar Pepe\nhttps://maps.app.goo.gl/AbCdEf123"))
        assertEquals("@41.38,2.17", read("https://consent.google.com/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%3Fq%3D41.38%2C2.17&gl=ES"))
        for (l in listOf("hola", "https://example.com/?q=41.38,2.17", "https://www.google.com.evil.com/maps?q=41.38,2.17", "https://youtu.be/abc", "https://www.google.com/%zz?q=")) assertNull(l, read(l))
    }

    @Test fun theZoneOfANameWithoutCoordinates() {
        // The number of a place in Barcelona, as Google writes it.
        val near = (MapLink.parse("https://maps.google.com/?q=Sagrada+Familia&ftid=0x12a4a2dd3c1a0d0b:0x5d6f4e9a0c7e0e1c") as MapLink.Search).near!!
        assertTrue("$near", PlanarGeo.distance(SafetyPoint(near.lat, near.lon), SafetyPoint(41.40, 2.17)) < 40_000)
    }

    @Test fun aShortLinkIsFollowedOnlyToMaps() {
        val target = "https://www.google.com/maps/place/Foo/@41.1,2.1,17z"
        fun resolve(vararg hops: Pair<String, MapLink.Hop>) = MapLink.resolve("http://maps.app.goo.gl/x") { url -> hops.toMap()[url] ?: MapLink.Hop.Failed }
        val found = resolve("https://maps.app.goo.gl/x" to MapLink.Hop.Redirect(target)) as MapLink.Resolution.Found
        assertEquals("Foo@41.1,2.1", text(found.link))
        assertEquals(target, found.source)
        assertTrue(resolve("https://maps.app.goo.gl/x" to MapLink.Hop.Redirect("https://evil.com/maps?q=1,2")) is MapLink.Resolution.Lost)
        assertTrue((resolve() as MapLink.Resolution.Lost).network)
        val page = resolve("https://maps.app.goo.gl/x" to MapLink.Hop.Page(200, "<meta content=\"$target\" property=\"og:url\">")) as MapLink.Resolution.Found
        assertEquals("Foo@41.1,2.1", text(page.link))
        assertTrue(resolve("https://maps.app.goo.gl/x" to MapLink.Hop.Redirect("/x")) is MapLink.Resolution.Lost)
        assertNull(MapLink.redirectTarget("https://user:pw@www.google.com/maps", "https://goo.gl/a"))
    }

    @Test fun whatIsLookedForByName() {
        assertEquals(listOf("Bar Pepe, Carrer Major 1, Girona" to true, "Carrer Major 1, Girona" to true, "Bar Pepe" to true, "Bar Pepe, Carrer Major 1, Girona" to false, "Carrer Major 1, Girona" to false),
            MapLinkOpener.steps("Bar Pepe, Carrer Major 1, Girona", true))
        assertEquals(listOf("Olot, Girona" to false), MapLinkOpener.steps("Olot, Girona", false))
        assertEquals("Bar Pepe", MapLinkOpener.title("Bar Pepe\nhttps://maps.app.goo.gl/x"))
        assertNull(MapLinkOpener.title("https://maps.app.goo.gl/x"))
    }
}
