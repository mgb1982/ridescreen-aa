package dev.zanderp.opencfmoto

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "Your usual route": from the rider's own stored trips, the way to a destination that really takes least.
 *
 * Pure rules, shared with the iPhone app (reglas-ruta-habitual.md): which trips count, how they group into variants,
 * which variant wins and what time is shown. How the winner becomes guidance is each app's business.
 * Nothing here leaves the phone.
 */
object LearnedRoutes {
    const val START_RADIUS_M = 150.0
    const val END_RADIUS_M = 250.0
    const val MIN_POINTS = 30
    const val MIN_LENGTH_M = 500.0
    const val STILL_MS = 1.5
    const val MAX_PAUSE_S = 240L
    const val CELL_DEG = 0.002
    const val SAME_VARIANT = 0.6
    const val FIRST_FACTOR = 1.15
    const val FIRST_COUNT = 3
    const val FIRST_COUNT_FACTOR = 1.5
    const val PAUSE_DRIFT_M = 30.0
    const val START_SLACK_M = 30.0
    const val FILL_M = 50.0
    const val FILL_MAX_M = 2_000.0
    const val MAX_AGE_MS = 730L * 86_400_000L
    const val KNOWN_SHARE = 0.6
    private const val EARTH_M = 6_371_000.0

    /** The part of a stored trip that goes from where the rider is to the destination. */
    class Section(val tripId: String, val tripStart: Long, val points: List<TrackPoint>) {
        val seconds: Long get() = (points.last().time - points.first().time) / 1000L
        val cells: Set<Long> by lazy { cellsAlong(points.map { it.lat to it.lon }) }
    }

    class Variant(val sections: List<Section>) {
        val count: Int get() = sections.size
        /** Median from three trips on; the best of one or two. */
        val seconds: Long
            get() {
                val s = sections.map { it.seconds }.sorted()
                return if (s.size >= 3) s[s.size / 2] else s.first()
            }
        val minutes: Int get() = minutesOf(seconds)
        val latest: Section get() = sections.maxByOrNull { it.tripStart }!!
        val cells: Set<Long> get() = sections.first().cells
    }

    fun minutesOf(seconds: Long): Int = floor(seconds / 60.0 + 0.5).toInt().coerceAtLeast(1)

    fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun cell(lat: Double, lon: Double): Long =
        (floor(lat / CELL_DEG).toLong() shl 32) xor (floor(lon / CELL_DEG).toLong() and 0xffffffffL)

    fun cellsOf(points: List<Pair<Double, Double>>): Set<Long> = points.mapTo(HashSet()) { cell(it.first, it.second) }

    /** Cells of a line: its points and one more every [FILL_M] between them, so sparse fixes sign the same road. */
    fun cellsAlong(points: List<Pair<Double, Double>>): Set<Long> {
        val out = HashSet<Long>()
        for (i in points.indices) {
            val b = points[i]
            out += cell(b.first, b.second)
            if (i == 0) continue
            val a = points[i - 1]
            val d = metres(a.first, a.second, b.first, b.second)
            if (d <= FILL_M || d > FILL_MAX_M) continue          // a jump is not a road
            val n = floor(d / FILL_M).toInt()
            for (k in 1..n) {
                val f = k * FILL_M / d
                if (f >= 1.0) break
                out += cell(a.first + (b.first - a.first) * f, a.second + (b.second - a.second) * f)
            }
        }
        return out
    }

    fun jaccard(a: Set<Long>, b: Set<Long>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        return inter.toDouble() / (a.size + b.size - inter)
    }

    /** The section of [trip] that serves a ride from ([lat], [lon]) to ([toLat], [toLon]), or null. */
    fun section(trip: Trip, lat: Double, lon: Double, toLat: Double, toLon: Double): Section? {
        val pts = trip.points
        if (pts.size < MIN_POINTS || trip.archivedByMerge) return null
        val last = pts.last()
        if (metres(last.lat, last.lon, toLat, toLon) > END_RADIUS_M) return null
        val dist = DoubleArray(pts.size) { metres(pts[it].lat, pts[it].lon, lat, lon) }
        val best = dist.min()
        if (best > START_RADIUS_M) return null
        // The first pass by here, not a later one that happens to be a metre closer.
        var from = dist.indexOfFirst { it <= best + START_SLACK_M }
        while (from + 1 < pts.size && dist[from + 1] < dist[from]) from++
        if (from >= pts.size - 1) return null
        val part = pts.subList(from, pts.size)
        var length = 0.0
        var pause = 0L
        var anchor = part[0]
        for (i in 1 until part.size) {
            val a = part[i - 1]; val b = part[i]
            val d = metres(a.lat, a.lon, b.lat, b.lon)
            length += d
            val ms = b.time - a.time
            if (ms <= 0L) continue
            // Standing still: slow, and not getting anywhere. A jam crawls on; an errand does not.
            if (d / (ms / 1000.0) < STILL_MS && metres(anchor.lat, anchor.lon, b.lat, b.lon) <= PAUSE_DRIFT_M) {
                pause += ms
                if (pause > MAX_PAUSE_S * 1000L) return null
            } else { pause = 0L; anchor = b }
        }
        if (length < MIN_LENGTH_M) return null
        return Section(trip.id, trip.start, part)
    }

    /** Variants of the way from here to there, the winner first. */
    fun variants(trips: List<Trip>, lat: Double, lon: Double, toLat: Double, toLon: Double, nowMs: Long): List<Variant> {
        val groups = ArrayList<MutableList<Section>>()
        for (t in trips.sortedBy { it.start }) {
            if (nowMs - t.start > MAX_AGE_MS) continue             // the road may not be that road any more
            val s = section(t, lat, lon, toLat, toLon) ?: continue
            val home = groups.firstOrNull { jaccard(it.first().cells, s.cells) >= SAME_VARIANT }
            if (home != null) home += s else groups += mutableListOf(s)
        }
        return groups.map { Variant(it) }.sortedWith(
            compareBy<Variant> { it.seconds }.thenByDescending { it.count }.thenByDescending { it.latest.tripStart },
        )
    }

    enum class Place { IS_FIRST_ROUTE, FIRST, SECOND }

    /**
     * Where the usual way goes in the list, given the engine's first route ([engineCells] sampled every 50 m or less,
     * [engineSeconds] the estimate the rider is shown for it, without what the lights add). The engine's alternatives
     * are put in [order] before this.
     */
    fun place(usual: Variant, engineCells: Set<Long>, engineSeconds: Long): Place = when {
        jaccard(usual.cells, engineCells) >= SAME_VARIANT -> Place.IS_FIRST_ROUTE
        usual.seconds < engineSeconds * FIRST_FACTOR -> Place.FIRST
        usual.count >= FIRST_COUNT && usual.seconds <= engineSeconds * FIRST_COUNT_FACTOR -> Place.FIRST
        else -> Place.SECOND
    }

    /** An engine alternative with what the rider's own lights add to it. */
    class Scored(val index: Int, val seconds: Long, val waitSeconds: Long, val knownShare: Double) {
        val total: Long get() = seconds + waitSeconds
    }

    /**
     * Order of the engine's alternatives once the rider's lights count. An alternative only gets ahead of the engine's
     * first if the rider knows [KNOWN_SHARE] of it: an unknown road does not win for lack of data.
     */
    fun order(alternatives: List<Scored>): List<Int> {
        // Without a single known light there is nothing to say against the engine's own order.
        if (alternatives.size < 2 || alternatives.none { it.waitSeconds > 0 }) return alternatives.map { it.index }
        val first = alternatives.first()
        val ahead = alternatives.drop(1)
            .filter { it.knownShare >= KNOWN_SHARE && it.total < first.total }
            .sortedBy { it.total }
        val behind = alternatives.drop(1).filter { it !in ahead }
        return (ahead + first + behind).map { it.index }
    }

    /** The engine's estimate in whole seconds, the same in both apps. */
    fun wholeSeconds(seconds: Double): Long = kotlin.math.floor(seconds + 0.5).toLong()

    /** Share of [routeCells] the rider has been through. */
    fun knownShare(routeCells: Set<Long>, ridden: Set<Long>): Double =
        if (routeCells.isEmpty()) 0.0 else routeCells.count { it in ridden }.toDouble() / routeCells.size

    /** A light the rider knows: where it is, the way into it (0 north, 1 east, 2 south, 3 west) and the wait to expect. */
    class Light(val lat: Double, val lon: Double, val dir: Int, val waitSeconds: Double)

    const val LIGHT_REACH_M = 45.0

    /** 0 = heading north (315-45, lower bound included), 1 = east, 2 = south, 3 = west. */
    fun quadrant(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Int {
        val y = toLat - fromLat
        val x = (toLon - fromLon) * cos(Math.toRadians(fromLat))
        val deg = (Math.toDegrees(kotlin.math.atan2(x, y)) + 360) % 360
        return (((deg + 45) % 360) / 90).toInt()
    }

    /**
     * What the rider's own lights add to a planned [line]: each junction the line passes within [LIGHT_REACH_M] counts
     * once, with the wait of the way into it that the nearest segment of the line takes.
     */
    fun waitOn(line: List<Pair<Double, Double>>, lights: List<Light>): Long {
        if (line.size < 2 || lights.isEmpty()) return 0L
        var total = 0.0
        for ((_, ways) in lights.groupBy { it.lat to it.lon }) {
            val j = ways.first()
            val mLat = 111_320.0
            val mLon = 111_320.0 * cos(Math.toRadians(j.lat))
            val reachDeg = LIGHT_REACH_M / mLat * 1.5
            var best = Double.MAX_VALUE; var bestDir = -1
            for (i in 1 until line.size) {
                val a = line[i - 1]; val b = line[i]
                if ((a.first < j.lat - reachDeg && b.first < j.lat - reachDeg) || (a.first > j.lat + reachDeg && b.first > j.lat + reachDeg)) continue
                val ax = (a.second - j.lon) * mLon; val ay = (a.first - j.lat) * mLat
                val bx = (b.second - j.lon) * mLon; val by = (b.first - j.lat) * mLat
                val dx = bx - ax; val dy = by - ay
                val len2 = dx * dx + dy * dy
                if (len2 == 0.0) continue
                val t = (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
                val px = ax + dx * t; val py = ay + dy * t
                val d = sqrt(px * px + py * py)
                if (d < best) { best = d; bestDir = quadrant(a.first, a.second, b.first, b.second) }
            }
            if (best <= LIGHT_REACH_M) total += ways.firstOrNull { it.dir == bestDir }?.waitSeconds ?: 0.0
        }
        return floor(total + 0.5).toLong()
    }

    /** Expected wait at a light: how often the rider stops there times how long, from three passes on. */
    fun expectedWait(passes: Int, stops: Int, waitSeconds: Int): Double =
        if (passes < 3 || stops == 0) 0.0 else (stops.toDouble() / passes) * (waitSeconds.toDouble() / stops)
}
