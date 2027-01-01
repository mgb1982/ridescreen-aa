// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * What is closed or in works on the roads of Spain, from our list of public sources (road-events/): it is read at the same time
 * as the routers think, and a closed road is left out if there is another way ([RoadDetour]). Whatever fails here, the route is
 * the one of always.
 *
 * The whole list comes, and it is looked at in the phone: nobody is told where the rider goes. And nothing of this goes into the
 * log but what it is and the kilometre: the names of the roads tell where the rider is.
 */
object RoadNotices {
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "road-events").apply { isDaemon = true } }

    private fun base() = BuildConfig.ROAD_EVENTS_URL.trim().trimEnd('/')
    val available: Boolean get() = base().isNotEmpty()
    fun enabled(ctx: Context): Boolean = available && MapPrefs.roadNotices(ctx)

    /** The list only has Spain: elsewhere it is not even read. */
    internal fun covers(lat: Double, lon: Double): Boolean = lat in 35.1..43.9 && lon in -9.5..4.5 || lat in 27.5..29.5 && lon in -18.3..-13.3

    private class Kept(val atMs: Long, val events: List<RoadEvent>)
    @Volatile private var kept: Kept? = null
    @Volatile private var failedMs = 0L

    /** What there is on the roads, read at most every five minutes. Empty when it is not known. Not on the main thread. */
    @Synchronized private fun events(): List<RoadEvent> {
        val now = SystemClock.elapsedRealtime()
        kept?.takeIf { now - it.atMs < EVENTS_MS }?.let { return it.events }
        if (failedMs != 0L && now - failedMs < RETRY_MS) return last(now)
        return try {
            val feeds = RoadEvents.parse(AppHttp.getText(base() + "/events", connectTimeoutMs = 5_000, readTimeoutMs = 8_000, maxBytes = MAX_BYTES))
            val list = RoadEvents.fresh(feeds, System.currentTimeMillis())
            kept = Kept(now, list)
            failedMs = 0L
            LogBus.log("[road] ${list.size} events (${feeds.joinToString { "${it.source} ${it.events.size}" }})")
            list
        } catch (e: Exception) {
            failedMs = now
            LogBus.log("[road] events failed: ${e.javaClass.simpleName}")
            last(now)
        }
    }

    /** With no network, the list of a while ago is better than nothing; the one of the morning is not. */
    private fun last(now: Long): List<RoadEvent> = kept?.takeIf { now - it.atMs < OLD_MS }?.events.orEmpty()

    /** What is ahead on a route already taken, with the list of now. For the map, every few minutes. */
    fun lookAgainAsync(ctx: Context, route: OsrmRouter.Route, onResult: (List<RoadEventAhead>) -> Unit) {
        if (!enabled(ctx) || route.points.none { covers(it.lat, it.lon) }) return
        pool.execute {
            runCatching { RoadEvents.along(route, events(), System.currentTimeMillis()) }.onSuccess(onResult)
                .onFailure { LogBus.log("[road] look again failed: ${it.javaClass.simpleName}") }
        }
    }

    /** The closures of a moment ago on routes that nobody has looked at (the rider's usual way). Closed ones go last. */
    fun withKnown(ctx: Context, routes: List<OsrmRouter.Route>): List<OsrmRouter.Route> {
        if (!enabled(ctx)) return routes
        val list = last(SystemClock.elapsedRealtime()).ifEmpty { return routes }
        val now = System.currentTimeMillis()
        return routes.map { if (it.notices == null) RoadDetour.withEvents(listOf(it), list, now).first() else it }.sortedBy { RoadDetour.blocked(it) }
    }

    /** The list, asked for while the routers think. Null when the rider has it off, or there is nothing to ask. */
    fun ask(ctx: Context, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Ask? =
        if (enabled(ctx) && (covers(fromLat, fromLon) || covers(toLat, toLon))) Ask(pool.submit(Callable { events() })) else null

    class Ask internal constructor(private val events: Future<List<RoadEvent>>) {
        /**
         * The routes to offer. [waitMs]: what the list may still take once the routers have answered; on the move the rider is
         * waiting at a junction. [around]: a route that keeps off some points.
         */
        fun finish(routes: List<OsrmRouter.Route>, waitMs: Long, around: (List<FunRoutePlanner.LatLon>) -> OsrmRouter.Route?): List<OsrmRouter.Route> = try {
            val list = events.get(waitMs, TimeUnit.MILLISECONDS)
            val now = System.currentTimeMillis()
            val seen = RoadDetour.order(RoadDetour.withEvents(routes, list, now))
            val first = seen.firstOrNull()
            val best = if (first != null && RoadDetour.blocked(first)) goAround(first, seen, list, now, around) else seen
            best.firstOrNull()?.notices?.let { n ->
                LogBus.log("[road] on the route: ${n.events.joinToString { "${it.event.kind.tag}${if (it.blocks) "!" else ""} km ${(it.fromM / 1000).toInt()}" }.ifEmpty { "nothing" }}${if (n.avoided != null) ", goes around a closed road" else ""}")
            }
            best
        } catch (e: Exception) {
            LogBus.log("[road] left out: ${e.javaClass.simpleName}")
            routes
        }

        private fun goAround(
            closed: OsrmRouter.Route, all: List<OsrmRouter.Route>, list: List<RoadEvent>, now: Long, around: (List<FunRoutePlanner.LatLon>) -> OsrmRouter.Route?,
        ): List<OsrmRouter.Route> {
            val points = RoadDetour.around(closed).ifEmpty { return all }
            val way = runCatching { around(points) }.onFailure { LogBus.log("[road] no way around: ${it.javaClass.simpleName}") }.getOrNull() ?: return all
            val seen = RoadDetour.withEvents(listOf(way), list, now).first()
            if (!RoadDetour.worthIt(seen, closed)) { LogBus.log("[road] the way around is not worth it (${seen.durationSec.toInt()} s, closed=${RoadDetour.blocked(seen)})"); return all }
            val led = seen.copy(label = closed.label, notices = (seen.notices ?: OsrmRouter.Notices()).copy(avoided = closed.notices?.events?.firstOrNull { it.blocks }))
            return listOf(led) + all.map { if (it === closed) it.withLabel("Alt") else it }.take(3)
        }
    }

    private const val EVENTS_MS = 5 * 60_000L
    private const val RETRY_MS = 60_000L
    private const val OLD_MS = 60 * 60_000L
    private const val MAX_BYTES = 3_000_000
}
