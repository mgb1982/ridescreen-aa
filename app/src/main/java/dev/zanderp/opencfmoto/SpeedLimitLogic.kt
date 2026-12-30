// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** OSM `maxspeed` values: plain numbers, mph, implicit country values ("ES:urban") and lists. */
object OsmSpeedLimit {
    /**
     * Implicit values (`maxspeed=CC:type`) for the countries the rider is most likely to be in.
     * Motorways without a limit (DE) are left out on purpose: no number is better than a wrong one.
     */
    val implicitKmh: Map<String, Double> = mapOf(
        "es:urban" to 50.0, "es:rural" to 90.0, "es:trunk" to 100.0, "es:motorway" to 120.0,
        "es:living_street" to 20.0, "es:zone30" to 30.0,
        "de:urban" to 50.0, "de:rural" to 100.0, "de:living_street" to 7.0, "de:zone30" to 30.0,
        // No fr:rural: it is 80 or 90 depending on the department and the road. 80 warned for nothing where it is 90, and
        // 90 would show a limit that is not true elsewhere (a number written on the road's own maxspeed is still used).
        "fr:urban" to 50.0, "fr:trunk" to 110.0, "fr:motorway" to 130.0,
        "fr:living_street" to 20.0, "fr:zone30" to 30.0,
        "it:urban" to 50.0, "it:rural" to 90.0, "it:trunk" to 110.0, "it:motorway" to 130.0, "it:zone30" to 30.0,
        "pt:urban" to 50.0, "pt:rural" to 90.0, "pt:trunk" to 100.0, "pt:motorway" to 120.0, "pt:zone30" to 30.0,
    )

    /** "50" -> 50, "50 mph" -> 80.5, "ES:urban" -> 50, "50;70" -> 50, "none" / "signals" / unknown -> null. */
    fun kmh(text: String?): Double? {
        var raw = text?.trim()?.lowercase(Locale.ROOT)
        if (raw.isNullOrEmpty()) return null
        val semicolon = raw.indexOf(';')
        if (semicolon >= 0) raw = raw.substring(0, semicolon).trim()
        implicitKmh[raw]?.let { return it }
        // "XX:zone30" is 30 everywhere; any other implicit value we do not know stays unknown.
        if (raw.contains(":")) return if (raw.endsWith(":zone30")) 30.0 else null
        val mph = raw.contains("mph")
        val first = raw.splitBy { c -> !c.isDigit() && c != '.' }.firstOrNull { it.isNotEmpty() } ?: return null
        val number = first.toDoubleOrNull() ?: return null
        if (number < 5 || number > 200) return null
        return if (mph) number * 1.609_344 else number
    }

    /** Limit for one travel direction: `maxspeed:forward` / `maxspeed:backward` first, else plain `maxspeed`. */
    fun kmh(tags: Map<String, String>, forward: Boolean): Double? {
        val key = if (forward) "maxspeed:forward" else "maxspeed:backward"
        tags[key]?.let { return kmh(it) }
        return kmh(tags["maxspeed"])
    }

    private inline fun String.splitBy(isSeparator: (Char) -> Boolean): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (c in this) {
            if (isSeparator(c)) {
                out.add(sb.toString())
                sb.setLength(0)
            } else {
                sb.append(c)
            }
        }
        out.add(sb.toString())
        return out
    }
}

/** How fast over the limit counts as speeding: a percentage of the limit, with a minimum in km/h. */
object SpeedLimitTolerance {
    const val percentKey = "dash.limit.tolerancePercent"
    const val minimumKey = "dash.limit.toleranceMinKmh"
    const val defaultPercent = 5.0
    const val defaultMinimumKmh = 3.0
    /** What the settings screen lets the rider pick (the stored value is clamped to the same range). */
    val percentRange: ClosedFloatingPointRange<Double> = 0.0..15.0
    val minimumRange: ClosedFloatingPointRange<Double> = 0.0..10.0

    data class Value(val percent: Double, val minimumKmh: Double)

    val default = Value(defaultPercent, defaultMinimumKmh)

    /**
     * The tolerance to use, from the stored values (null = nothing stored, so the default), clamped to the
     * settings range. Swift reads UserDefaults here; the caller reads SharedPreferences and passes the values.
     */
    fun current(storedPercent: Double? = null, storedMinimumKmh: Double? = null): Value {
        val pct = storedPercent ?: defaultPercent
        val minimum = storedMinimumKmh ?: defaultMinimumKmh
        return Value(
            min(max(pct, percentRange.start), percentRange.endInclusive),
            min(max(minimum, minimumRange.start), minimumRange.endInclusive),
        )
    }

    /** The first whole km/h that counts as speeding at `limit` ("at 50 km/h it warns from 54"). */
    fun firstWarningSpeed(limit: Double, percent: Double, minimumKmh: Double): Int =
        floor(limit + allowance(limit, percent, minimumKmh)).toInt() + 1

    /** km/h above the limit that is still tolerated. */
    fun allowance(limit: Double, percent: Double, minimumKmh: Double): Double =
        max(limit * percent / 100, minimumKmh)

    fun isOver(speed: Double, limit: Double, percent: Double, minimumKmh: Double): Boolean =
        speed > limit + allowance(limit, percent, minimumKmh)
}

/** Rider switches for the safety data (all on by default). */
object SafetySettings {
    /** Off: nothing is downloaded and no camera, section, incident or limit is used. */
    const val dataEnabledKey = "dash.safety.enabled"
    /** Off: the spoken camera announcements ("Radar en 350 metros"); the beep and the card stay. */
    const val cameraVoiceKey = "dash.safety.voiceCameras"
    /** Off: the spoken "slow down" reminders (close to a camera, and when crossing the road limit). */
    const val slowDownVoiceKey = "dash.limit.voiceSlowDown"
    /** Off: no card and no voice for the sharp bends of the route. */
    const val bendsKey = "dash.safety.bends"

    /** `stored` is the saved value, null when nothing is saved: a switch defaults to on. */
    fun isOn(stored: Boolean?): Boolean = stored ?: true
}

/** Douglas-Peucker simplification of a road's geometry in a local planar projection. */
object WayGeometry {
    /** Tolerance used when ways are loaded (m): well under the GPS error, enough to drop most of a curve's points. */
    const val toleranceMeters = 4.0

    /** Keeps the first and last point and drops the ones that are within `toleranceMeters` of the simplified line. */
    fun simplify(points: List<SafetyPoint>, toleranceMeters: Double): List<SafetyPoint> {
        if (points.size <= 2 || toleranceMeters <= 0) return points
        val plane = LocalPlane(points[0])
        val xy = points.map { plane.xy(it) }
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val stack = ArrayList<IntArray>()
        stack.add(intArrayOf(0, points.size - 1))
        while (stack.isNotEmpty()) {
            val range = stack.removeAt(stack.size - 1)
            val lo = range[0]
            val hi = range[1]
            if (hi - lo <= 1) continue
            var farthest = -1.0
            var farthestIndex = lo
            val a = xy[lo]
            val b = xy[hi]
            for (i in (lo + 1) until hi) {
                val d = PlanarGeo.pointToSegment(xy[i].x, xy[i].y, a.x, a.y, b.x, b.y).distance
                if (d > farthest) {
                    farthest = d
                    farthestIndex = i
                }
            }
            if (farthest > toleranceMeters) {
                keep[farthestIndex] = true
                stack.add(intArrayOf(lo, farthestIndex))
                stack.add(intArrayOf(farthestIndex, hi))
            }
        }
        val out = ArrayList<SafetyPoint>(points.size)
        for (i in points.indices) if (keep[i]) out.add(points[i])
        return out
    }
}

/**
 * Grid of the roads of an area: each cell lists the ways that pass through it, so one GPS fix only looks at
 * the ways in the rider's cell and the eight around it instead of at every way of the tile.
 */
class RoadWayIndex(ways: List<RoadWay>, cellMeters: Double = Companion.cellMeters) {
    private val plane: LocalPlane
    private val cell: Double = cellMeters
    private val cells = HashMap<Long, MutableList<Int>>()
    val wayCount: Int = ways.size

    init {
        plane = LocalPlane(ways.firstOrNull()?.coordinates?.firstOrNull() ?: SafetyPoint(0.0, 0.0))
        // Every segment is walked in steps of half a cell and each step's cell gets the way, so a point of the
        // segment is always within cell/4 of a step; with a reach of 45 m and 150 m cells the rider's own cell
        // and its neighbours still hold every way within reach.
        val step = cellMeters / 2
        for ((id, way) in ways.withIndex()) {
            var previous = plane.xy(way.coordinates[0])
            add(id, previous.x, previous.y)
            for (i in 1 until way.coordinates.size) {
                val next = plane.xy(way.coordinates[i])
                val length = hypot(next.x - previous.x, next.y - previous.y)
                val steps = max(1, kotlin.math.ceil(length / step).toInt())
                for (s in 1..steps) {
                    val t = s.toDouble() / steps.toDouble()
                    add(id, previous.x + (next.x - previous.x) * t, previous.y + (next.y - previous.y) * t)
                }
                previous = next
            }
        }
    }

    private fun cellIndex(v: Double): Int {
        val r = floor(v / cell)
        return if (r.isFinite() && abs(r) < 1e9) r.toInt() else 0   // a broken coordinate must never trap
    }

    private fun add(id: Int, x: Double, y: Double) {
        val k = key(cellIndex(x), cellIndex(y))
        val list = cells.getOrPut(k) { ArrayList() }
        if (list.lastOrNull() != id) list.add(id)
    }

    /** Indexes (into the list the index was built from, ascending, no repeats) of the ways near `p`. */
    fun candidateIndices(p: SafetyPoint): List<Int> {
        if (wayCount <= 0) return emptyList()
        val xy = plane.xy(p)
        val cx = cellIndex(xy.x)
        val cy = cellIndex(xy.y)
        val found = ArrayList<Int>()
        for (dx in -1..1) {
            for (dy in -1..1) {
                cells[key(cx + dx, cy + dy)]?.let { found.addAll(it) }
            }
        }
        found.sort()
        val out = ArrayList<Int>(found.size)
        var last = -1
        for (id in found) {
            if (id != last) {
                out.add(id)
                last = id
            }
        }
        return out
    }

    companion object {
        /** Cell side (m). Must be at least the matcher's reach plus half the sampling step. */
        const val cellMeters = 150.0

        private fun key(ix: Int, iy: Int): Long = (ix.toLong() shl 32) xor (iy.toLong() and 0xFFFF_FFFFL)
    }
}

/** One OSM road with the limit in each direction and which directions may be driven. */
class RoadWay private constructor(
    val id: Long,
    val coordinates: List<SafetyPoint>,
    /** Limit when travelling along the way's digitised direction / against it (null = unknown or unlimited). */
    val forwardKmh: Double?,
    val backwardKmh: Double?,
    val allowsForward: Boolean,
    val allowsBackward: Boolean,
) {
    val minLat: Double = coordinates.minOfOrNull { it.latitude } ?: 0.0
    val maxLat: Double = coordinates.maxOfOrNull { it.latitude } ?: 0.0
    val minLon: Double = coordinates.minOfOrNull { it.longitude } ?: 0.0
    val maxLon: Double = coordinates.maxOfOrNull { it.longitude } ?: 0.0

    fun limit(forward: Boolean): Double? = if (forward) forwardKmh else backwardKmh

    /** Same road with fewer points (Douglas-Peucker); the ends and the limits stay as they were. */
    fun simplified(toleranceMeters: Double = WayGeometry.toleranceMeters): RoadWay {
        val points = WayGeometry.simplify(coordinates, toleranceMeters)
        if (points.size >= coordinates.size) return this
        return of(id, points, forwardKmh, backwardKmh, allowsForward, allowsBackward) ?: this
    }

    companion object {
        /** Null for fewer than two points (Swift `RoadWay.init?`). */
        fun of(
            id: Long,
            coordinates: List<SafetyPoint>,
            forwardKmh: Double?,
            backwardKmh: Double?,
            allowsForward: Boolean = true,
            allowsBackward: Boolean = true,
        ): RoadWay? {
            if (coordinates.size < 2) return null
            return RoadWay(id, coordinates, forwardKmh, backwardKmh, allowsForward, allowsBackward)
        }

        /**
         * From OSM tags and the way's geometry. `oneway=yes`, motorways and roundabouts only go forward;
         * `oneway=-1` only backward.
         */
        fun make(id: Long, coordinates: List<SafetyPoint>, tags: Map<String, String>): RoadWay? {
            val highway = tags["highway"] ?: ""
            var forward = true
            var backward = true
            val oneway = (tags["oneway"] ?: "").lowercase(Locale.ROOT)
            if (oneway in listOf("yes", "true", "1")) {
                backward = false
            } else if (oneway in listOf("-1", "reverse")) {
                forward = false
            } else if (oneway != "no") {
                val implicit = highway == "motorway" || highway == "motorway_link" ||
                    (tags["junction"] ?: "") in listOf("roundabout", "circular")
                if (implicit) backward = false
            }
            return of(
                id, coordinates,
                OsmSpeedLimit.kmh(tags, true), OsmSpeedLimit.kmh(tags, false),
                forward, backward,
            )
        }
    }
}

/** The road the rider is on, as far as the map can tell. */
data class SpeedLimitMatch(
    val wayID: Long,
    val forward: Boolean,
    val limitKmh: Double?,
    val distanceMeters: Double,
)

/**
 * Local map matching: picks the road segment nearest the rider whose direction agrees with the heading,
 * and does not let go of it at a junction for a single odd fix. Times are seconds (see [SafetyClock]).
 */
class SpeedLimitMatcher {
    var ways: List<RoadWay> = emptyList()
        private set
    private var index = RoadWayIndex(emptyList())
    private var current: SpeedLimitMatch? = null
    private var currentSeen = Double.NEGATIVE_INFINITY
    private var challenger: Challenger? = null

    private class Challenger(val way: Long, val forward: Boolean, val count: Int)

    private class Candidate(val way: RoadWay, val forward: Boolean, val distance: Double, val score: Double)

    /**
     * The roads of the area. They are simplified once here (unless they already are) and indexed in a grid,
     * so a fix only checks the ways around the rider.
     */
    fun setWays(newWays: List<RoadWay>, simplify: Boolean = true) = install(prepare(newWays, simplify))

    /** The roads of an area ready to use: simplified and indexed. */
    class Prepared internal constructor(internal val ways: List<RoadWay>, internal val index: RoadWayIndex)

    /**
     * The heavy part of [setWays] (simplifying and indexing a whole tile): touches nothing of the matcher, so it can
     * run in a background thread; [install] then swaps the result in at once.
     */
    fun prepare(newWays: List<RoadWay>, simplify: Boolean = true): Prepared {
        val simplified = if (simplify) newWays.map { it.simplified() } else newWays
        return Prepared(simplified, RoadWayIndex(simplified))
    }

    /** Puts a [prepare]d area in use (cheap: two assignments; call it on the thread that calls [match]). */
    fun install(p: Prepared) {
        ways = p.ways
        index = p.index
    }

    fun reset() {
        current = null
        challenger = null
    }

    /** The matched road for this fix, or null (no sign is better than a wrong sign). */
    fun match(
        position: SafetyPoint,
        headingDegrees: Double?,
        speedKmh: Double?,
        accuracyMeters: Double? = null,
        now: Double = SafetyClock.nowSeconds(),
    ): SpeedLimitMatch? {
        val headingKnown = headingDegrees != null && (speedKmh ?: 0.0) >= minHeadingSpeedKmh
        val reach = min(maxReachMeters, max(minReachMeters, (accuracyMeters ?: 10.0) * 1.5))
        val found = candidates(position, if (headingKnown) headingDegrees else null, reach)

        if (!headingKnown) {
            // Stopped or crawling: do not re-decide, only keep or drop the current road.
            val cur = current
            if (cur != null) {
                val same = found.firstOrNull { it.way.id == cur.wayID && it.forward == cur.forward }
                if (same != null) {
                    currentSeen = now
                    current = matchFrom(same)
                    return current
                }
            }
            // Without a heading both directions fit; only pick when it makes no difference.
            if (current == null) {
                val best = found.minByOrNull { it.score }
                if (best != null) {
                    val other = found.firstOrNull { it.way.id == best.way.id && it.forward != best.forward }
                    if (other != null && other.way.limit(other.forward) == best.way.limit(best.forward)) {
                        return adopt(best, now)
                    }
                }
            }
            if (current != null && now - currentSeen > graceSeconds) current = null
            return current
        }

        val best = found.minByOrNull { it.score }
        if (best == null) {
            if (now - currentSeen > graceSeconds) {
                current = null
                challenger = null
            }
            return current
        }
        val cur = current
        if (cur != null) {
            val same = found.firstOrNull { it.way.id == cur.wayID && it.forward == cur.forward }
            if (same != null) {
                if ((best.way.id == same.way.id && best.forward == same.forward) ||
                    same.score <= best.score + switchMarginMeters
                ) {
                    challenger = null
                    currentSeen = now
                    current = matchFrom(same)
                    return current
                }
                // A clearly better road: switch after two fixes in a row, not on one stray reading.
                val ch = challenger
                challenger = if (ch != null && ch.way == best.way.id && ch.forward == best.forward) {
                    Challenger(ch.way, ch.forward, ch.count + 1)
                } else {
                    Challenger(best.way.id, best.forward, 1)
                }
                if ((challenger?.count ?: 0) >= 2) return adopt(best, now)
                currentSeen = now
                current = matchFrom(same)
                return current
            }
        }
        return adopt(best, now)
    }

    private fun adopt(c: Candidate, now: Double): SpeedLimitMatch {
        challenger = null
        currentSeen = now
        val m = matchFrom(c)
        current = m
        return m
    }

    private fun matchFrom(c: Candidate): SpeedLimitMatch =
        SpeedLimitMatch(c.way.id, c.forward, c.way.limit(c.forward), c.distance)

    /** Best segment of every way (per direction) within `reach` metres; with a heading, only those that agree. */
    private fun candidates(p: SafetyPoint, heading: Double?, reach: Double): List<Candidate> {
        val plane = LocalPlane(p)
        val dLat = reach / PlanarGeo.metersPerDegree
        val dLon = reach / (PlanarGeo.metersPerDegree * max(0.1, cos(p.latitude * Math.PI / 180)))
        val out = ArrayList<Candidate>()
        for (wayIndex in index.candidateIndices(p)) {
            val way = ways[wayIndex]
            if (p.latitude < way.minLat - dLat || p.latitude > way.maxLat + dLat ||
                p.longitude < way.minLon - dLon || p.longitude > way.maxLon + dLon
            ) continue
            var bestForward: Candidate? = null
            var bestBackward: Candidate? = null
            for (i in 0 until way.coordinates.size - 1) {
                val a = plane.xy(way.coordinates[i])
                val b = plane.xy(way.coordinates[i + 1])
                val distance = PlanarGeo.pointToSegment(0.0, 0.0, a.x, a.y, b.x, b.y).distance
                if (distance > reach) continue
                val bearing = PlanarGeo.bearing(b.x - a.x, b.y - a.y)
                for (forward in booleanArrayOf(true, false)) {
                    val allowed = if (forward) way.allowsForward else way.allowsBackward
                    if (!allowed) continue
                    var penalty = 0.0
                    if (heading != null) {
                        val travel = if (forward) bearing else (bearing + 180) % 360
                        val diff = PlanarGeo.angleDifference(heading, travel)
                        if (diff > headingToleranceDegrees) continue
                        penalty = diff * 0.25   // 40 degrees costs 10 m
                    }
                    val candidate = Candidate(way, forward, distance, distance + penalty)
                    if (forward) {
                        if (bestForward == null || candidate.score < bestForward.score) bestForward = candidate
                    } else {
                        if (bestBackward == null || candidate.score < bestBackward.score) bestBackward = candidate
                    }
                }
            }
            bestForward?.let { out.add(it) }
            bestBackward?.let { out.add(it) }
        }
        return out
    }

    companion object {
        /** A candidate road must be at most this far (m), grown to the GPS accuracy but capped. */
        const val minReachMeters = 25.0
        const val maxReachMeters = 45.0
        /** Heading and road direction may differ by this much (degrees): curves and GPS noise. */
        const val headingToleranceDegrees = 40.0
        /** Below this speed (km/h) the GPS heading means nothing. */
        const val minHeadingSpeedKmh = 7.0
        /** A new road replaces the current one when it is better by this many metres of score. */
        const val switchMarginMeters = 10.0
        /** Keep the last road this long (s) when nothing matches (a short GPS slip). */
        const val graceSeconds = 4.0
    }
}
