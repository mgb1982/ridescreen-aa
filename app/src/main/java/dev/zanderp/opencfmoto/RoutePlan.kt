// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.concurrent.atomic.AtomicLong

/** A place on the way to the destination. [pass]: it only shapes the route and is ridden through without a word. */
data class RouteStop(
    val name: String,
    val lat: Double,
    val lon: Double,
    val subtitle: String = "",
    val pass: Boolean = false,
    /** The number on its marker. Given when the list is made, so it does not change as the stops go by. */
    val number: Int = 1,
    val id: Long = ids.incrementAndGet(),
) {
    fun place() = MapPlace(name, lat, lon, subtitle = subtitle)

    companion object {
        private val ids = AtomicLong()
        fun of(p: MapPlace, pass: Boolean = false) = RouteStop(p.name, p.lat, p.lon, p.subtitle, pass)
    }
}

/** The rules of a route with stops. The same numbers as the iPhone app. */
object RouteStopRules {
    const val MAX_STOPS = 8
    /** The start of a shared route is a stop of its own only when the rider is farther than this from it. */
    const val ORIGIN_M = 1_000.0
    const val REACHED_M = 40.0
    /** Parked next to it: behind the building, in the street at the back. This long, so a traffic light is not a stop. */
    const val PARKED_M = 150.0
    const val PARKED_SPEED = 1.0
    const val PARKED_S = 120.0
    /** The place along the route only counts for a rider who is on it. */
    const val ON_ROUTE_M = 80.0

    /** Numbers the stops that are announced; the ones ridden through have no marker of their own. */
    fun numbered(stops: List<RouteStop>): List<RouteStop> {
        var next = 1
        return stops.map { s -> s.copy(number = next).also { if (!s.pass) next++ } }
    }

    /**
     * Metres of the route at which each stop is, in their order: each one is looked for from the one before. On a road that is
     * ridden there and back, the first time it goes by.
     */
    fun alongs(stops: List<RouteStop>, line: List<GpxPoint>): List<Double> {
        if (stops.isEmpty() || line.size < 2) return stops.map { 0.0 }
        val step = 10.0
        val lat = DoubleArray(line.size) { line[it].lat }
        val lon = DoubleArray(line.size) { line[it].lon }
        val length = RouteCurvature.lengthMeters(lat, lon)
        val points = RouteCurvature.resample(lat, lon, step)
        var from = 0
        return stops.map { s ->
            val here = SafetyPoint(s.lat, s.lon)
            val near = DoubleArray(points.size - from) { PlanarGeo.distance(SafetyPoint(points[from + it].first, points[from + it].second), here) }
            val best = near.min()
            var i = near.indexOfFirst { it <= best + 30 }
            while (i + 1 < near.size && near[i + 1] < near[i]) i++
            from += i
            minOf(from * step, length)
        }
    }

    /**
     * Whether the rider has done with the next stop. [straight]: metres in a straight line. [ahead]: metres of route to it
     * (negative once behind), null when the rider is not on the route. [stillFor]: seconds without moving.
     */
    fun isReached(stop: RouteStop, straight: Double, ahead: Double?, stillFor: Double): Boolean {
        if (ahead != null && ahead <= REACHED_M) return true
        // Only by riding the route: in a straight line, the other side of a road ridden there and back would count.
        if (stop.pass) return false
        return straight <= REACHED_M || (stillFor >= PARKED_S && straight <= PARKED_M)
    }

    /**
     * The steps of a route with stops as those of a single one. The router ends a leg at each stop: that "you have arrived" and
     * the start of the next leg are not turns, and their metres go to the step before.
     */
    fun joinLegs(steps: List<OsrmRouter.RouteStep>): List<OsrmRouter.RouteStep> {
        val out = ArrayList<OsrmRouter.RouteStep>(steps.size)
        for ((i, s) in steps.withIndex()) {
            val between = (s.maneuverType == "arrive" && i < steps.lastIndex) || (s.maneuverType == "depart" && i > 0)
            if (between && out.isNotEmpty()) out[out.lastIndex] = out.last().let { it.copy(distanceM = it.distanceM + s.distanceM, durationSec = it.durationSec + s.durationSec) }
            else out.add(s)
        }
        return out
    }
}

/**
 * The stops of the navigation in use, shared by every live map (the phone's and the dash's) and the Routes tab. Kept in memory
 * only: they are not saved, not in the copies and not told to the group. Written from the main thread.
 */
object RoutePlan {
    /** The stops still ahead, in order, without the destination. */
    @Volatile var stops: List<RouteStop> = emptyList()
        private set
    /** Grows with every change, for the screens to draw it again. */
    @Volatile var revision = 0
        private set
    /** The rider changed the stops and no route with them has come yet. */
    @Volatile var waiting = false
        private set

    private var destination: MapPlace? = null
    private var alongs: Map<Long, Double> = emptyMap()
    private var stillSince = 0L

    /** Chosen on the phone for a destination that has not started yet. */
    private class Armed(val to: MapPlace, val stops: List<RouteStop>, val at: Long)
    private var armed: Armed? = null

    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    fun same(a: MapPlace?, b: MapPlace?) =
        a != null && b != null && kotlin.math.abs(a.lat - b.lat) < 1e-5 && kotlin.math.abs(a.lon - b.lon) < 1e-5

    /** The next navigation to [to] goes through [list]. */
    fun arm(to: MapPlace, list: List<RouteStop>) {
        armed = Armed(to, RouteStopRules.numbered(list.take(RouteStopRules.MAX_STOPS)), clock())
    }

    private fun armedFor(place: MapPlace) = armed?.takeIf { same(it.to, place) && clock() - it.at < ARMED_MS }

    /** The stops a route to [place] has to go through: those of the navigation in use, or the ones waiting for it to start. */
    fun stopsTo(place: MapPlace): List<RouteStop> =
        armedFor(place)?.stops ?: if (same(destination, place)) stops else emptyList()

    /** A navigation to [place] starts. Every live map says so: the second time the stops stay as they are. */
    fun begin(place: MapPlace) {
        val a = armedFor(place)
        armed = null
        if (a == null && same(destination, place)) return
        destination = place
        set(a?.stops ?: emptyList())
    }

    fun clear() {
        destination = null
        if (stops.isNotEmpty() || waiting) set(emptyList())
    }

    /** The rider changed them on the way. */
    fun change(list: List<RouteStop>) {
        if (destination == null) return
        set(RouteStopRules.numbered(list.take(RouteStopRules.MAX_STOPS)))
        waiting = true
    }

    /** The rider will not go to the next stop after all. */
    fun skipNext() {
        val next = stops.indexOfFirst { !it.pass }
        if (next >= 0) change(stops.drop(next + 1))
    }

    /** A road route through [asked] is on the map: where the stops are along it. */
    fun placed(line: List<GpxPoint>) {
        alongs = stops.map { it.id }.zip(RouteStopRules.alongs(stops, line)).toMap()
        waiting = false
    }

    val next: RouteStop? get() = stops.firstOrNull { !it.pass }

    /** Metres of route from [doneM] to the next announced stop; null when it is not known yet. */
    fun metresToNext(doneM: Double): Double? = next?.let { alongs[it.id] }?.let { maxOf(0.0, it - doneM) }

    /** One fix. [doneM]: metres ridden of the route, null when off it. Returns the stops just reached, already off the list. */
    fun advance(lat: Double, lon: Double, speed: Double?, doneM: Double?): List<RouteStop> {
        if (stops.isEmpty()) return emptyList()
        val now = clock()
        if (speed == null || speed >= RouteStopRules.PARKED_SPEED) stillSince = 0L else if (stillSince == 0L) stillSince = now
        val still = if (stillSince == 0L) 0.0 else (now - stillSince) / 1000.0
        val here = SafetyPoint(lat, lon)
        val done = ArrayList<RouteStop>()
        var left = stops
        while (left.isNotEmpty()) {
            val s = left.first()
            val ahead = if (doneM == null || waiting) null else alongs[s.id]?.let { it - doneM }
            if (!RouteStopRules.isReached(s, PlanarGeo.distance(here, SafetyPoint(s.lat, s.lon)), ahead, still)) break
            done.add(s)
            left = left.drop(1)
        }
        if (done.isNotEmpty()) { stops = left; revision++ }
        return done
    }

    private fun set(list: List<RouteStop>) {
        stops = list
        alongs = emptyMap()
        stillSince = 0L
        waiting = false
        revision++
    }

    private const val ARMED_MS = 10 * 60_000L
}
