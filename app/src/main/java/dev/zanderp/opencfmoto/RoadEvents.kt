// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/** Something on a road right now, as the public sources tell it. The list and its fields: road-events/README.md. */
data class RoadEvent(
    val id: String,
    val kind: Kind,
    /** Nobody gets through, in the direction told. */
    val closed: Boolean = false,
    /** "N-340", or the name of the street. */
    val road: String = "",
    /** One point, or the stretch in the direction of travel. */
    val line: List<SafetyPoint> = emptyList(),
    val both: Boolean = false,
    /** For a single point: which way the affected side goes. */
    val bearing: Double? = null,
    /** Since and until (s). */
    val since: Long? = null,
    val until: Long? = null,
    /** Only at these minutes of the day. */
    val hours: Pair<Int, Int>? = null,
    /** How bad a jam is, 1 to 3. */
    val level: Int = 0,
) {
    enum class Kind(val tag: String) { ACCIDENT("accident"), JAM("jam"), SNOW("snow"), HAZARD("hazard"), WEATHER("weather"), WORKS("works") }

    /** In force when the rider gets there. */
    fun activeAt(ms: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val s = ms / 1000
        if (since != null && s < since || until != null && s > until) return false
        val (from, to) = hours ?: return true
        val now = Instant.ofEpochMilli(ms).atZone(zone).let { it.hour * 60 + it.minute }
        return if (from <= to) now in from..to else now >= from || now <= to
    }
}

/** An event and where it is on a route. */
data class RoadEventAhead(
    val event: RoadEvent,
    /** Metres from the start of the route to where it begins and ends. */
    val fromM: Double,
    val toM: Double,
    /** It is known to be on the rider's side of the road. */
    val sure: Boolean = true,
) {
    /** The route cannot be ridden. A closed side that may be the other one is not enough to send anybody around. */
    val blocks: Boolean get() = event.closed && sure

    /** What comes first when there is no time for all: 0 is a closed road. */
    val rank: Int
        get() = when {
            blocks -> 0
            event.kind == RoadEvent.Kind.ACCIDENT -> 1
            event.kind == RoadEvent.Kind.JAM && event.level >= 3 -> 2
            event.kind == RoadEvent.Kind.SNOW -> 3
            event.kind == RoadEvent.Kind.HAZARD -> 4
            event.kind == RoadEvent.Kind.JAM -> 5
            event.kind == RoadEvent.Kind.WORKS -> 6
            else -> 7
        }

    /** About what a jam adds to the time of the router, which knows nothing of it (s). */
    val delayS: Double
        get() = if (event.kind != RoadEvent.Kind.JAM) 0.0 else {
            val m = maxOf(toM - fromM, 150.0)
            maxOf(0.0, m / (if (event.level >= 3) 2.2 else 4.2) - m / 9.0)
        }
}

/** Reads the list of the server and finds what is on a route. Plain arithmetic (unit-tested). */
object RoadEvents {
    data class Feed(val source: String, val atS: Long, val events: List<RoadEvent>)

    fun parse(text: String): List<Feed> {
        val feeds = JSONObject(text).optJSONArray("feeds") ?: return emptyList()
        return (0 until feeds.length()).mapNotNull { i ->
            val f = feeds.optJSONObject(i) ?: return@mapNotNull null
            val list = f.optJSONArray("events") ?: JSONArray()
            Feed(f.optString("source"), f.optLong("at"), (0 until list.length()).mapNotNull { event(list.optJSONObject(it)) })
        }
    }

    private fun event(o: JSONObject?): RoadEvent? {
        val kind = RoadEvent.Kind.entries.firstOrNull { it.tag == o?.optString("k") } ?: return null
        val p = o!!.optJSONArray("p") ?: return null
        val line = (0 until p.length() / 2).map { SafetyPoint(p.optDouble(it * 2), p.optDouble(it * 2 + 1)) }
        if (line.isEmpty() || line.any { it.latitude.isNaN() || it.longitude.isNaN() }) return null
        fun seconds(key: String) = if (o.has(key)) o.optLong(key) else null
        return RoadEvent(
            id = o.optString("id"), kind = kind, closed = o.optInt("x") == 1, road = o.optString("r").trim(), line = line,
            both = o.optInt("b") == 1, bearing = if (o.has("g")) o.optDouble("g") else null,
            since = seconds("s"), until = seconds("e"),
            hours = o.optJSONArray("h")?.takeIf { it.length() == 2 }?.let { it.optInt(0) to it.optInt(1) },
            level = o.optInt("n"),
        )
    }

    /** What is still worth telling of each list: a jam of half an hour ago is no news, works of yesterday are still there. */
    fun fresh(feeds: List<Feed>, nowMs: Long): List<RoadEvent> = feeds.flatMap { f ->
        val age = nowMs / 1000 - f.atS
        f.events.filter { age <= if (it.kind == RoadEvent.Kind.JAM || it.kind == RoadEvent.Kind.ACCIDENT) 30 * 60 else 24 * 3600 }
    }

    /** The ones on [route], in the order they come. [nowMs] is when the rider sets off. */
    fun along(route: OsrmRouter.Route, events: List<RoadEvent>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<RoadEventAhead> {
        val path = RoutePath.of(route.points.map { SafetyPoint(it.lat, it.lon) }) ?: return emptyList()
        val roads = Roads(route, path.lengthMeters)
        // A thousand events and a route of ten thousand points: first the ones in the square it is in.
        val lats = route.points.minOf { it.lat } - 0.001..route.points.maxOf { it.lat } + 0.001
        val lons = route.points.minOf { it.lon } - 0.001..route.points.maxOf { it.lon } + 0.001
        val (counters, rest) = events.filter { e -> e.line.any { it.latitude in lats && it.longitude in lons } }.partition(::isCounter)
        val found = rest.mapNotNull { place(it, path, roads) } + queues(counters, path)
        fun arrival(m: Double) = nowMs + (route.durationSec * m / path.lengthMeters * 1000).toLong()
        return merge(found.filter { it.event.activeAt(arrival(it.fromM), zone) })
    }

    /** A counter of Madrid: one point of a street, with no side. */
    private fun isCounter(e: RoadEvent) = e.kind == RoadEvent.Kind.JAM && e.line.size == 1 && !RoadSign.isRef(e.road)

    private fun place(e: RoadEvent, path: RoutePath, roads: Roads): RoadEventAhead? {
        if (e.line.size == 1) {
            val at = path.project(e.line[0])
            // A point next to the route may be of the road that crosses over it: the name has to be the same.
            if (at.offsetMeters > POINT_M || roads.match(e.road, at.alongMeters) != true) return null
            if (!e.both && e.bearing != null && PlanarGeo.angleDifference(e.bearing, at.bearingDegrees) > 90) return null
            return RoadEventAhead(e, at.alongMeters, at.alongMeters, sure = e.both || e.bearing != null)
        }
        val first = path.project(e.line.first())
        val last = path.project(e.line.last())
        val straight = PlanarGeo.distance(e.line.first(), e.line.last())
        val near = if (e.line.size > 2) STREET_M else LINE_M
        if (first.offsetMeters <= near && last.offsetMeters <= near) {
            val from = first.alongMeters
            val to = last.alongMeters
            if (to <= from && !e.both) return null   // the other side of the road
            val length = abs(to - from)
            // By that road all the way, however much it bends. If not, a longer way is one that leaves it and comes back.
            if (length > straight * 1.3 + 150 && roads.share(e.road, minOf(from, to), maxOf(from, to)) < 0.85) return null
            if (e.line.size > 2 && e.line.any { path.project(it).offsetMeters > near }) return null
            val same = roads.match(e.road, (from + to) / 2)
            val close = first.offsetMeters <= 25 && last.offsetMeters <= 25 && length >= 300
            if (same == false && !close || same == null && e.line.size == 2 && length < 150) return null
            return RoadEventAhead(e, minOf(from, to), maxOf(from, to))
        }
        // Only one end is on the route: it joins that road, or leaves it, half way.
        val end = if (first.offsetMeters <= near) first else if (last.offsetMeters <= near) last else return null
        if (roads.match(e.road, end.alongMeters) != true) return null
        val way = PlanarGeo.bearing(
            (e.line.last().longitude - e.line.first().longitude) * kotlin.math.cos(Math.toRadians(e.line.first().latitude)),
            e.line.last().latitude - e.line.first().latitude,
        )
        val turn = PlanarGeo.angleDifference(way, end.bearingDegrees)
        if (!e.both && turn > 90) return null
        // Ahead of this end or behind it: what is left of the stretch on this side of it.
        val ahead = (end === first) == (turn <= 90)
        val m = end.alongMeters
        return if (ahead) RoadEventAhead(e, m, roads.leaves(e.road, m, minOf(m + straight, path.lengthMeters)))
        else RoadEventAhead(e, roads.joins(e.road, m, maxOf(0.0, m - straight)), m)
    }

    /** One counter says little, and may be of the street that crosses: two or more along it are a queue. */
    private fun queues(counters: List<RoadEvent>, path: RoutePath): List<RoadEventAhead> {
        val on = counters.mapNotNull { e -> path.project(e.line[0]).takeIf { it.offsetMeters <= COUNTER_M }?.let { e to it.alongMeters } }.sortedBy { it.second }
        val groups = ArrayList<MutableList<Pair<RoadEvent, Double>>>()
        for (x in on) if (groups.isNotEmpty() && x.second - groups.last().last().second <= 900) groups.last().add(x) else groups.add(mutableListOf(x))
        return groups.filter { it.last().second - it.first().second >= QUEUE_M }.map { g ->
            val worst = g.maxBy { it.first.level }.first
            RoadEventAhead(worst, g.first().second, g.last().second)
        }
    }

    /** The same thing told twice (two sources, or one notice for each measure) is told once. */
    internal fun merge(list: List<RoadEventAhead>): List<RoadEventAhead> {
        val out = ArrayList<RoadEventAhead>()
        for (x in list.sortedBy { it.fromM }) {
            val i = out.indexOfLast { o ->
                (o.event.kind == x.event.kind || o.blocks && x.blocks) && x.fromM - o.toM <= SAME_M &&
                    (o.event.road.isBlank() || x.event.road.isBlank() || key(o.event.road) == key(x.event.road))
            }
            if (i < 0) { out.add(x); continue }
            val o = out[i]
            val worst = if (x.rank < o.rank || x.rank == o.rank && x.event.level > o.event.level) x else o
            // A closed stretch keeps its own ends: the works around it can be ridden.
            out[i] = if (o.blocks != x.blocks) worst
            else worst.copy(event = worst.event.copy(road = worst.event.road.ifBlank { o.event.road.ifBlank { x.event.road } }), fromM = minOf(o.fromM, x.fromM), toM = maxOf(o.toM, x.toM))
        }
        return out
    }

    /** "N-340a" and "N 340A" are the same road. */
    internal fun key(road: String): String = road.filter { it.isLetterOrDigit() }.uppercase()

    /** Which road each metre of a route goes by, from its steps. */
    private class Roads(route: OsrmRouter.Route, lengthM: Double) {
        private class Piece(val from: Double, val to: Double, val ref: String, val name: String) {
            /** "Urgell" is how Barcelona calls "Carrer del Comte d'Urgell". A number has to be the same: the N-34 is not the N-340. */
            fun isOn(wanted: String) = ref == wanted || name == wanted || wanted.length >= 4 && wanted.none { it.isDigit() } && name.contains(wanted)
        }

        private val pieces: List<Piece>

        init {
            val total = route.steps.sumOf { it.distanceM }.takeIf { it > 0 } ?: 1.0
            var at = 0.0
            pieces = route.steps.map { s ->
                val from = at
                at += s.distanceM * lengthM / total
                Piece(from, at, key(s.ref ?: s.roadName.takeIf(RoadSign::isRef).orEmpty()), key(s.roadName))
            }
        }

        /** Whether the route goes by [road] around [m]; null when the router does not say by which one. */
        fun match(road: String, m: Double): Boolean? {
            val wanted = key(road).ifEmpty { return null }
            val here = pieces.filter { it.from <= m + AROUND_M && it.to >= m - AROUND_M }
            if (here.any { it.isOn(wanted) }) return true
            // "E-15" is another name for the AP-7: it says nothing.
            return if (here.any { it.ref.isNotEmpty() && !EUROPEAN.matches(it.ref) } && RoadSign.isRef(road)) false else null
        }

        fun leaves(road: String, from: Double, limit: Double): Double = pieces.firstOrNull { it.to > from + AROUND_M && !on(it, road) }?.from?.coerceIn(from, limit) ?: limit
        fun joins(road: String, to: Double, limit: Double): Double = pieces.lastOrNull { it.from < to - AROUND_M && !on(it, road) }?.to?.coerceIn(limit, to) ?: limit
        private fun on(p: Piece, road: String) = p.isOn(key(road))

        /** How much of the route between [from] and [to] goes by [road], 0 to 1. */
        fun share(road: String, from: Double, to: Double): Double {
            val wanted = key(road).ifEmpty { return 0.0 }
            return pieces.filter { it.isOn(wanted) }.sumOf { maxOf(0.0, minOf(it.to, to) - maxOf(it.from, from)) } / maxOf(1.0, to - from)
        }

        private companion object {
            const val AROUND_M = 150.0
            val EUROPEAN = Regex("E\\d{1,3}")
        }
    }

    private const val POINT_M = 45.0
    private const val LINE_M = 60.0
    private const val STREET_M = 30.0
    private const val COUNTER_M = 20.0
    private const val QUEUE_M = 150.0
    private const val SAME_M = 800.0
}
