package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Looper

/**
 * Puts the rider's usual way ([LearnedRoutes]) among the engine's routes in the preview. The stored trips are read
 * on the caller's thread (never the main one) and kept until a trip is added or removed.
 */
object LearnedRouteOffer {
    /** Points of the tracks kept for matching (newest first); more than this and the oldest rides are left out. */
    private const val MAX_KEPT_POINTS = 400_000
    private var cached: List<Trip> = emptyList()
    private var cachedKey = ""
    private var ridden: Set<Long> = emptySet()
    private var lights: List<LearnedRoutes.Light> = emptyList()

    @Synchronized
    private fun trips(ctx: Context): List<Trip> {
        val index = TripStore.summaries(ctx)
        val key = "${index.size}:${index.maxOfOrNull { it.start } ?: 0L}"
        if (key != cachedKey) {
            // 3.2: the tracks are read one at a time; the cells ridden come from ALL of them, the tracks kept for
            // matching a trip are the newest ones inside a point budget (a heavy rider's whole history is not held).
            val keep = ArrayList<Trip>()
            val cells = HashSet<Long>()
            var kept = 0
            try {
                TripStore.forEachTrack(ctx) { t ->
                    cells += LearnedRoutes.cellsAlong(t.points.map { it.lat to it.lon })
                    if (kept + t.points.size <= MAX_KEPT_POINTS) { keep += t; kept += t.points.size }
                }
            } catch (_: OutOfMemoryError) { LogBus.log("[GPX] learned routes: out of memory, using what was read") }
            cached = keep; cachedKey = key
            ridden = cells
            lights = runCatching {
                TrafficLights.known(ctx).mapNotNull { a ->
                    val wait = LearnedRoutes.expectedWait(a.passes, a.stops, a.waitS)
                    if (wait > 0.0) LearnedRoutes.Light(a.junction.lat, a.junction.lon, a.dir, wait) else null
                }
            }.getOrElse { emptyList() }
        }
        return cached
    }

    /** The usual way as a route to follow as it was ridden: its own line, its measured time, no engine steps. */
    fun route(ctx: Context, usual: LearnedRoutes.Variant): OsrmRouter.Route {
        val line = ArrayList<GpxPoint>()
        var length = 0.0
        var last: TrackPoint? = null
        for (p in usual.latest.points) {
            val l = last
            if (l != null) {
                val d = LearnedRoutes.metres(l.lat, l.lon, p.lat, p.lon)
                if (d < 5.0) continue                                 // standing at a light is not a line
                length += d
            }
            line += GpxPoint(p.lat, p.lon); last = p
        }
        return OsrmRouter.Route(line, length, usual.seconds.toDouble(), emptyList(), label(ctx, usual))
    }

    fun label(ctx: Context, usual: LearnedRoutes.Variant): String = ctx.getString(R.string.map_usual_route, usual.count)

    /** The engine's routes with the rider's own waits at the lights counted in: the order may change, the times shown do not. */
    private fun byLights(engine: List<OsrmRouter.Route>): List<OsrmRouter.Route> {
        if (engine.size < 2 || lights.isEmpty()) return engine
        val scored = engine.mapIndexed { i, r ->
            val line = r.points.map { it.lat to it.lon }
            LearnedRoutes.Scored(i, LearnedRoutes.wholeSeconds(r.durationSec), LearnedRoutes.waitOn(line, lights),
                LearnedRoutes.knownShare(LearnedRoutes.cellsAlong(line), ridden))
        }
        val order = LearnedRoutes.order(scored)
        if (order != engine.indices.toList()) LogBus.log("[GPX] lights reorder the routes: " + scored.joinToString { "${it.seconds}+${it.waitSeconds}s" } + " -> $order")
        return order.map { engine[it] }
    }

    /** [engine] with the usual way where the common rules put it; [engine] itself if there is none. */
    fun merge(ctx: Context, engine: List<OsrmRouter.Route>, lat: Double, lon: Double, toLat: Double, toLon: Double): List<OsrmRouter.Route> {
        if (engine.isEmpty() || Looper.myLooper() == Looper.getMainLooper()) return engine
        val trips = trips(ctx)
        val engine = byLights(engine)
        val usual = LearnedRoutes.variants(trips, lat, lon, toLat, toLon, System.currentTimeMillis()).firstOrNull() ?: return engine
        val first = engine.first()
        val cells = LearnedRoutes.cellsAlong(first.points.map { it.lat to it.lon })
        return when (LearnedRoutes.place(usual, cells, LearnedRoutes.wholeSeconds(first.durationSec))) {
            // The engine's first choice is the rider's way: it keeps its steps and shows the time really taken.
            LearnedRoutes.Place.IS_FIRST_ROUTE ->
                listOf(first.copy(durationSec = usual.seconds.toDouble(), label = label(ctx, usual))) + engine.drop(1)
            LearnedRoutes.Place.FIRST -> listOf(route(ctx, usual)) + engine
            LearnedRoutes.Place.SECOND -> listOf(first, route(ctx, usual)) + engine.drop(1)
        }
    }
}
