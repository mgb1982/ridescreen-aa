// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.hypot

/** A stop of a shared route as it travels: coordinates as whole numbers (degrees x 1e5), metres as whole numbers. */
data class SharedStop(val id: String, val name: String, val latE5: Int, val lonE5: Int, val alongM: Int, val offM: Int) {
    val lat: Double get() = latE5 / 1e5
    val lon: Double get() = lonE5 / 1e5
}

/**
 * The route the creator of a group shares (docs/GROUP-RIDES.md, "Shared route"). The line is the track simplified;
 * [m] is, for each point of the line, the metres from the start along the FULL track, so a rider projected on the
 * line is placed in the same scale as the stops' [SharedStop.alongM] (one scale factor for the whole route would be
 * kilometres off where a winding stretch follows a straight one). Stops are used as they arrive: nobody projects,
 * caps or names them again.
 */
data class SharedRoute(
    val name: String?,
    /** Points of the line, degrees x 1e5. */
    val line: List<Pair<Int, Int>>,
    val m: List<Int>,
    val stops: List<SharedStop>,
) {
    val lenM: Int get() = m.lastOrNull() ?: 0
}

object GroupRouteLogic {
    const val MAX_POINTS = 6_000
    const val MAX_LINE_CHARS = 40_000
    const val MAX_M_CHARS = 24_000
    const val MAX_LEN_M = 3_000_000
    const val MAX_BODY_BYTES = 112 * 1024
    /** The line keeps within this of the track (m); more only if the route would not fit in [MAX_POINTS]. */
    const val SIMPLIFY_M = 20.0
    private val ID = Regex("^[0-9a-f]{8}(-[2-9]|-[1-9][0-9]{1,2})?$")

    /** What is cut off each end of a route before it is shared: many start or end at the door of who recorded them. */
    const val TRIM_M = 300.0
    /** A track shorter than this is shared whole. */
    const val TRIM_FROM_M = 2_000.0

    /** The route as it goes out, whether its ends were cut, and the names of the stops that were in them. */
    class ToShare(val route: SharedRoute, val trimmed: Boolean, val stopsLeftOut: List<String>)

    /** The points of a track between [fromM] and [toM] along it; the two new ends are interpolated in degrees. */
    fun cut(points: List<GpxPoint>, cumM: DoubleArray, fromM: Double, toM: Double): List<GpxPoint> {
        fun at(metres: Double): GpxPoint {
            var i = 0
            while (i < points.size - 2 && cumM[i + 1] <= metres) i++
            val span = cumM[i + 1] - cumM[i]
            val t = if (span <= 0.0) 0.0 else ((metres - cumM[i]) / span).coerceIn(0.0, 1.0)
            val a = points[i]; val z = points[i + 1]
            return GpxPoint(a.lat + (z.lat - a.lat) * t, a.lon + (z.lon - a.lon) * t)
        }
        val out = ArrayList<GpxPoint>()
        out += at(fromM)
        for (i in points.indices) if (cumM[i] > fromM && cumM[i] < toM) out += GpxPoint(points[i].lat, points[i].lon)
        out += at(toM)
        return out
    }

    /**
     * The route a creator shares from one of his own: without its first and last [TRIM_M], nor the stops that are in
     * them (a stop there would send the very place the cut is meant to keep). A route received from a group is not
     * built again: it goes on as it came.
     */
    fun toShare(track: GpxTrack, nav: GpxNav): ToShare? {
        val length = nav.totalM
        if (track.points.size < 2 || length < TRIM_FROM_M) return build(track, nav)?.let { ToShare(it, false, emptyList()) }
        val points = cut(track.points, nav.cumDistM, TRIM_M, length - TRIM_M)
        val cutTrack = GpxTrack(track.name, points, emptyList())
        val cutNav = GpxNav(cutTrack)
        val base = build(cutTrack, cutNav) ?: return null
        val whole = GpxStops.metres(length)
        val (inside, ends) = nav.stops.partition { it.alongM >= TRIM_M && it.alongM <= whole - TRIM_M }
        val stops = inside.mapNotNull { s ->
            val off = GpxStops.metres(GpxStops.project(points, cutNav.cumDistM, GpxPoint(s.lat, s.lon)).second)
            if (off > GpxStops.SHOWN_M) null
            else SharedStop(s.id, s.name.orEmpty(), RouteCodec.e5(s.lat), RouteCodec.e5(s.lon),
                (s.alongM - TRIM_M).toInt().coerceIn(0, base.lenM), off.toInt())
        }.sortedBy { it.alongM }          // stable: stops that tie keep the order they had
        return ToShare(base.copy(stops = stops), true, ends.map { it.name.orEmpty() })
    }

    /** The route to send, from a track read on this phone. Null when there is nothing to share. */
    fun build(track: GpxTrack, nav: GpxNav): SharedRoute? {
        val pts = track.points
        if (pts.size < 2 || nav.totalM < 1.0) return null
        var tolerance = SIMPLIFY_M
        var keep = simplify(pts, tolerance)
        while (keep.size > MAX_POINTS) { tolerance *= 1.5; keep = simplify(pts, tolerance) }
        val line = ArrayList<Pair<Int, Int>>(keep.size)
        val m = ArrayList<Int>(keep.size)
        for (i in keep) {
            val p = RouteCodec.e5(pts[i].lat) to RouteCodec.e5(pts[i].lon)
            val metres = GpxStops.metres(nav.cumDistM[i]).toInt()
            if (line.isEmpty()) { line.add(p); m.add(0); continue }
            // A point the server would refuse is left out: it must be at least 0.95 of the straight distance beyond
            // the one before in the scale of the full track (it always is, bar rounding on points a metre apart).
            if (!farEnough(line.last(), p, metres - m.last())) continue
            line.add(p); m.add(metres)
        }
        // The end of the track is always the end of the line.
        val end = RouteCodec.e5(pts.last().lat) to RouteCodec.e5(pts.last().lon)
        val total = GpxStops.metres(nav.totalM).toInt()
        if (line.last() != end || m.last() != total) {
            while (line.size > 1 && !farEnough(line.last(), end, total - m.last())) { line.removeAt(line.size - 1); m.removeAt(m.size - 1) }
            if (line.last() != end) { line.add(end); m.add(total) } else m[m.size - 1] = total
        }
        if (line.size < 2 || total < 1) return null
        val stops = nav.stops.map {
            SharedStop(it.id, it.name.orEmpty(), RouteCodec.e5(it.lat), RouteCodec.e5(it.lon), it.alongM.toInt().coerceIn(0, total), it.offsetM.toInt())
        }
        return SharedRoute(GpxStops.cleanName(track.name).takeIf { it.isNotEmpty() }, line, m, stops)
    }

    private fun farEnough(a: Pair<Int, Int>, b: Pair<Int, Int>, deltaM: Int): Boolean {
        if (a == b) return false
        val straight = GpxNav.haversineM(a.first / 1e5, a.second / 1e5, b.first / 1e5, b.second / 1e5)
        return deltaM >= 0 && deltaM >= 0.95 * straight
    }

    /** Douglas-Peucker without recursion: the indices of [points] that stay, first and last always. */
    fun simplify(points: List<GpxPoint>, toleranceM: Double): List<Int> {
        val n = points.size
        if (n <= 2) return points.indices.toList()
        val keep = BooleanArray(n)
        keep[0] = true; keep[n - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to n - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b <= a + 1) continue
            val pa = points[a]; val pb = points[b]
            val mLat = 111_320.0
            val mLon = 111_320.0 * cos(Math.toRadians((pa.lat + pb.lat) / 2))
            val bx = (pb.lon - pa.lon) * mLon; val by = (pb.lat - pa.lat) * mLat
            val len2 = bx * bx + by * by
            var worst = -1.0; var at = -1
            for (i in a + 1 until b) {
                val px = (points[i].lon - pa.lon) * mLon; val py = (points[i].lat - pa.lat) * mLat
                val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
                val d = hypot(px - t * bx, py - t * by)
                if (d > worst) { worst = d; at = i }
            }
            if (worst > toleranceM && at > 0) { keep[at] = true; stack.addLast(a to at); stack.addLast(at to b) }
        }
        return (0 until n).filter { keep[it] }
    }

    fun toJson(r: SharedRoute): JSONObject = JSONObject().apply {
        put("name", r.name ?: JSONObject.NULL)
        put("len", r.lenM)
        put("line", RouteCodec.encodeE5(r.line))
        put("m", RouteCodec.encodeSeries(r.m))
        put("stops", JSONArray().apply {
            for (s in r.stops) put(
                JSONObject().put("id", s.id).put("n", s.name).put("lat", s.latE5).put("lon", s.lonE5).put("along", s.alongM).put("off", s.offM),
            )
        })
    }

    /**
     * A route received (the answer of route-get, or one kept on this phone). Null for anything that is not a whole,
     * coherent route: it comes from another rider through the server, so every limit is checked here again.
     */
    fun parse(text: String?): SharedRoute? {
        val o = try { JSONObject(text ?: return null) } catch (_: Exception) { return null }
        val lineText = o.opt("line") as? String ?: return null
        val mText = o.opt("m") as? String ?: return null
        if (lineText.length > MAX_LINE_CHARS || mText.length > MAX_M_CHARS) return null
        val line = RouteCodec.decodeE5(lineText) ?: return null
        val m = RouteCodec.decodeSeries(mText) ?: return null
        if (line.size !in 2..MAX_POINTS || m.size != line.size || m[0] != 0) return null
        if (line.any { it.first < -9_000_000 || it.first > 9_000_000 || it.second < -18_000_000 || it.second > 18_000_000 }) return null
        for (i in 1 until m.size) if (m[i] < m[i - 1]) return null
        val len = m.last()
        if (len !in 1..MAX_LEN_M || (o.opt("len") as? Number)?.toInt() != len) return null
        val stops = ArrayList<SharedStop>()
        val list = o.optJSONArray("stops")
        if (list != null) {
            if (list.length() > GpxStops.MAX_STOPS) return null
            val seen = HashSet<String>()
            var last = 0
            for (i in 0 until list.length()) {
                val s = list.optJSONObject(i) ?: return null
                val id = s.opt("id") as? String ?: return null
                if (!ID.matches(id) || !seen.add(id)) return null
                val n = s.opt("n") as? String ?: ""
                if (n != GpxStops.cleanName(n)) return null       // not in the clean form: not from one of our apps
                val lat = (s.opt("lat") as? Int) ?: return null
                val lon = (s.opt("lon") as? Int) ?: return null
                val along = (s.opt("along") as? Int) ?: return null
                val off = (s.opt("off") as? Int) ?: return null
                if (lat < -9_000_000 || lat > 9_000_000 || lon < -18_000_000 || lon > 18_000_000) return null
                if (along < last || along > len || off < 0 || off > GpxStops.SHOWN_M.toInt()) return null
                last = along
                stops.add(SharedStop(id, n, lat, lon, along, off))
            }
        }
        val name = (o.opt("name") as? String)?.takeIf { it.isNotEmpty() && it == GpxStops.cleanName(it) }
        return SharedRoute(name, line, m, stops)
    }

    /** Wait before asking for a route again after a failed fetch: 10, 20, 40, then 60 s. */
    fun retryMs(tries: Int): Long = when {
        tries <= 1 -> 10_000L
        tries == 2 -> 20_000L
        tries == 3 -> 40_000L
        else -> 60_000L
    }

    /** What an answer to "share" or "stop sharing" means for the creator. */
    fun sent(status: Int, error: String?, retryMs: Long?, hasResult: Boolean): GroupRide.RouteSent = when {
        status in 200..299 && hasResult -> GroupRide.RouteSent.Done
        status == 429 && error == "slow_down" -> GroupRide.RouteSent.Wait((retryMs ?: 30_000L).coerceIn(1_000L, 60_000L))
        status == 429 && error == "route_limit" -> GroupRide.RouteSent.NoMoreChanges
        status == 403 -> GroupRide.RouteSent.NotCreator
        else -> GroupRide.RouteSent.Failed
    }

    /** The line as a track to draw and follow; its stops ride along as waypoints, for the pins of the map. */
    fun toTrack(r: SharedRoute, fallbackName: String): GpxTrack = GpxTrack(
        r.name ?: fallbackName,
        r.line.map { GpxPoint(it.first / 1e5, it.second / 1e5) },
        r.stops.map { GpxPoint(it.lat, it.lon, null, it.name.takeIf { n -> n.isNotEmpty() }) },
    )

    const val COUNTS_WITHIN_M = 2_000.0
    const val COUNTS_UNTIL_M = 2_500.0
    const val SAME_PASS_M = 30.0

    /** A rider on the line: metres along the full track and metres to the line. */
    class Place(val along: Double, val off: Double)

    /**
     * Nearest point of the line to a rider. Where the line passes the same place twice, the passes no more than
     * [SAME_PASS_M] farther than the nearest are candidates: the one nearest the rider's [previous] along wins, the
     * first one without it.
     */
    fun placeOf(r: SharedRoute, lat: Double, lon: Double, previous: Double? = null): Place? {
        if (r.line.size < 2 || r.m.size != r.line.size) return null
        val mLat = 111_320.0
        val mLon = 111_320.0 * cos(Math.toRadians(lat))
        val n = r.line.size - 1
        val off = DoubleArray(n); val along = DoubleArray(n)
        for (i in 0 until n) {
            val a = r.line[i]; val b = r.line[i + 1]
            val bx = (b.second - a.second) / 1e5 * mLon; val by = (b.first - a.first) / 1e5 * mLat
            val px = (lon - a.second / 1e5) * mLon; val py = (lat - a.first / 1e5) * mLat
            val len2 = bx * bx + by * by
            val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val dx = px - t * bx; val dy = py - t * by
            off[i] = kotlin.math.sqrt(dx * dx + dy * dy)   // hypot is several times slower, and this runs for every rider
            along[i] = r.m[i] + t * (r.m[i + 1] - r.m[i])
        }
        val min = off.min()
        var best = -1
        for (i in 0 until n) {
            if (off[i] > min + SAME_PASS_M) continue
            if (best < 0) { best = i; if (previous == null) break; continue }
            if (kotlin.math.abs(along[i] - previous!!) < kotlin.math.abs(along[best] - previous)) best = i
        }
        return Place(along[best], off[best])
    }

    /** What is remembered between two answers of the group: who counts and where each rider was along the route. */
    data class CommonState(val counting: Set<String> = emptySet(), val along: Map<String, Double> = emptyMap())

    class Rider(val id: String, val lat: Double, val lon: Double)

    /**
     * The next stop of the whole group: the first one beyond the rider furthest back among those who count. A rider
     * counts when fresh (the caller passes only those) and nearer than 2 km to the line, and until 2.5 km once he
     * does. Nobody counting: no stop, never the first one.
     */
    fun commonStop(r: SharedRoute, fresh: List<Rider>, state: CommonState): Pair<SharedStop?, CommonState> {
        val counting = HashSet<String>(); val alongs = HashMap<String, Double>()
        var rear: Double? = null
        for (rider in fresh) {
            val place = placeOf(r, rider.lat, rider.lon, state.along[rider.id]) ?: continue
            alongs[rider.id] = place.along
            val counts = place.off < COUNTS_WITHIN_M || (rider.id in state.counting && place.off <= COUNTS_UNTIL_M)
            if (!counts) continue
            counting += rider.id
            if (rear == null || place.along < rear) rear = place.along
        }
        val back = rear
        val stop = if (back == null) null else r.stops.filter { it.alongM > back }.minByOrNull { it.alongM }
        return stop to CommonState(counting, alongs)
    }

    /** Where a rider at [lat], [lon] is along the full track (m), from the line and [SharedRoute.m]; null with no line. */
    fun alongOf(r: SharedRoute, lat: Double, lon: Double): Double? {
        if (r.line.size < 2) return null
        val mLat = 111_320.0
        val mLon = 111_320.0 * cos(Math.toRadians(lat))
        var best = Double.MAX_VALUE
        var along = 0.0
        for (i in 0 until r.line.size - 1) {
            val a = r.line[i]; val b = r.line[i + 1]
            val bx = (b.second - a.second) / 1e5 * mLon; val by = (b.first - a.first) / 1e5 * mLat
            val px = (lon - a.second / 1e5) * mLon; val py = (lat - a.first / 1e5) * mLat
            val len2 = bx * bx + by * by
            val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val d = hypot(px - t * bx, py - t * by)
            if (d < best) { best = d; along = r.m[i] + t * (r.m[i + 1] - r.m[i]) }
        }
        return along
    }
}
