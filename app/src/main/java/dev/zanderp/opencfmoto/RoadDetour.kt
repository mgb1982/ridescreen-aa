// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * What to do with the routes of the routers, which know nothing of closures, once it is known what there is on them.
 * Decisions only, no network (unit-tested); [RoadNotices] asks.
 */
object RoadDetour {
    private fun path(r: OsrmRouter.Route) = RoutePath.of(r.points.map { SafetyPoint(it.lat, it.lon) })

    /** Each route with what the lists tell of it. */
    fun withEvents(routes: List<OsrmRouter.Route>, events: List<RoadEvent>, nowMs: Long): List<OsrmRouter.Route> = routes.map { r ->
        if (r.straight) r else r.copy(notices = OsrmRouter.Notices(RoadEvents.along(r, events, nowMs)))
    }

    fun blocked(r: OsrmRouter.Route): Boolean = r.notices?.events.orEmpty().any { it.blocks }

    /**
     * A road that is closed goes behind the ones that are open, and a long jam that somebody has told counts too. The one that
     * leads takes the name of the first.
     */
    fun order(routes: List<OsrmRouter.Route>): List<OsrmRouter.Route> {
        val first = routes.firstOrNull() ?: return routes
        fun cost(r: OsrmRouter.Route) = r.durationSec + r.notices?.events.orEmpty().sumOf { it.delayS }
        val jams = first.label != "Fun" && routes.any { cost(it) > it.durationSec }
        val quickest = if (jams) routes.filter { !blocked(it) }.minByOrNull(::cost) else null
        val lead = when {
            quickest != null && cost(quickest) < cost(first) - WORTH_S -> quickest
            !blocked(first) -> return routes
            else -> routes.firstOrNull { !blocked(it) } ?: return routes
        }
        if (lead === first) return routes
        val avoided = first.notices?.events?.firstOrNull { it.blocks }
        val led = lead.copy(label = first.label, notices = (lead.notices ?: OsrmRouter.Notices()).copy(avoided = avoided))
        return listOf(led) + routes.filter { it !== lead }.map { if (it === first) it.withLabel("Alt") else it }
    }

    /**
     * Where a route must not go to leave out what is closed on it: some points inside each stretch, away from its ends, where
     * the roads that go around it begin. Empty when the closed stretch is at the door of one end: no way around that.
     */
    fun around(r: OsrmRouter.Route): List<FunRoutePlanner.LatLon> {
        val p = path(r) ?: return emptyList()
        val closed = r.notices?.events.orEmpty().filter { it.blocks }
        if (closed.isEmpty() || closed.any { it.fromM < END_M || it.toM > p.lengthMeters - END_M }) return emptyList()
        return closed.take(5).flatMap { e -> (if (e.toM - e.fromM < 60) listOf(0.5) else listOf(0.25, 0.5, 0.75)).map { e.fromM + (e.toM - e.fromM) * it } }
            .mapNotNull { m -> at(p, m) }
    }

    /** Where to draw each event: at the place where it begins. */
    fun pins(r: OsrmRouter.Route, events: List<RoadEventAhead>): List<MapEventPin> {
        val p = (if (events.isEmpty()) null else path(r)) ?: return emptyList()
        return events.mapNotNull { e -> at(p, e.fromM.coerceIn(0.0, p.lengthMeters))?.let { MapEventPin(it.lat, it.lon, RoadEventIcon.look(e)) } }
    }

    private fun at(p: RoutePath, m: Double): FunRoutePlanner.LatLon? {
        val i = (0 until p.coordinates.size - 1).firstOrNull { p.cumulativeMeters(it + 1) >= m } ?: return null
        val piece = (p.cumulativeMeters(i + 1) - p.cumulativeMeters(i)).coerceAtLeast(0.01)
        val t = ((m - p.cumulativeMeters(i)) / piece).coerceIn(0.0, 1.0)
        val a = p.coordinates[i]
        val b = p.coordinates[i + 1]
        return FunRoutePlanner.LatLon(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t)
    }

    /**
     * The way around is worth it: open, and not a tour of the province. Little more time or little more road, either of the two:
     * each router counts the minutes its own way, and the same road takes a third longer in one than in the other.
     */
    fun worthIt(around: OsrmRouter.Route, closed: OsrmRouter.Route): Boolean =
        !around.straight && !blocked(around) && (around.durationSec <= closed.durationSec + maxOf(25 * 60.0, closed.durationSec * 0.6) ||
            around.distanceM <= closed.distanceM + maxOf(15_000.0, closed.distanceM * 0.6))

    /**
     * The way around that [ask] gives, with what the lists tell of it. It may leave the closed road by a junction halfway and use
     * the rest: then that piece is left out too and it is asked again, twice at most. Null when there is none.
     */
    fun find(closed: OsrmRouter.Route, events: List<RoadEvent>, nowMs: Long, ask: (List<FunRoutePlanner.LatLon>) -> OsrmRouter.Route?): OsrmRouter.Route? {
        var points = around(closed)
        var way: OsrmRouter.Route? = null
        for (turn in 1..3) {
            if (points.isEmpty()) return way
            way = withEvents(listOf(ask(points) ?: return way), events, nowMs).first()
            if (!blocked(way)) return way
            points = around(way).let { if (it.isEmpty()) it else points + it }
        }
        return way
    }

    private const val WORTH_S = 120.0
    private const val END_M = 300.0
}
