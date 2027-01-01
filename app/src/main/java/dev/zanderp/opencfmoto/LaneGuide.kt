// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The lanes at the junctions of a route. OSRM says them, Valhalla, ORS and the saved roads do not, and the route shown before
 * setting off is usually Valhalla's. `assets/lanes/junctions.dat` has the ones that can be trusted, made by our own program from
 * OpenStreetMap's `turn:lanes` (data (c) OpenStreetMap contributors, ODbL 1.0); the same file and the same rules as in the
 * iPhone app. All of it happens in the phone. In doubt, no lanes: a wrong one is worse than none.
 *
 * These are the junctions of one route.
 */
class LaneData(junctions: List<Junction>) {
    /** One way into a junction: where it ends, the direction one arrives in (0 = north, clockwise) and its lanes. */
    data class Junction(
        val at: SafetyPoint,
        val bearing: Double,
        /**
         * Left to right, as OpenStreetMap says them: "left|through|!through;right" ("!" = not for a motorbike: bus, bike). "?": it says
         * something that does not add up; it is kept so that the lanes of the junction next to it are not taken for its own.
         */
        val lanes: String,
        /** A motorway, a trunk road or one of their ramps: maps put their forks tens of metres apart. */
        val fast: Boolean,
        /** The country rides on the left. */
        val leftHand: Boolean = false,
    )

    val count = junctions.size
    private val cells: Map<Long, List<Junction>> = junctions.groupBy { square(it.at.latitude, it.at.longitude, CELL) }

    /** The junctions of the square of [p] and the ones around it. */
    fun near(p: SafetyPoint): List<Junction> {
        val out = ArrayList<Junction>()
        val row = part(p.latitude, CELL); val column = part(p.longitude, CELL)
        for (i in -1..1) for (j in -1..1) cells[key(row + i, column + j)]?.let { out.addAll(it) }
        return out
    }

    companion object {
        /** Side of the squares the junctions are kept in (degrees, some 500 m): more than the farthest one may be. */
        const val CELL = 0.005

        internal fun key(row: Int, column: Int): Long = (row.toLong() shl 32) or (column.toLong() and 0xffffffffL)
        private fun part(degrees: Double, side: Double): Int = floor(degrees / side).toInt()
        internal fun square(lat: Double, lon: Double, side: Double): Long = key(part(lat, side), part(lon, side))
    }
}

/**
 * The file of the app. First a line of JSON, then eight bytes a junction, square by square: latitude and longitude inside the square
 * (1e-5 degrees), direction (plus 512 when fast and 1024 when the country rides on the left) and the place of its lanes in `values`;
 * 16 bits each, low byte first. Only the squares of a route are read: it stays small in memory with many countries.
 */
class LaneFile private constructor(private val bytes: ByteArray, internal val values: List<String>, private val squares: Map<Long, IntRange>) {
    val count = squares.values.sumOf { it.last - it.first + 1 } / ROW

    /** The junctions of the squares those places are in, or next to. */
    fun around(places: List<SafetyPoint>): LaneData {
        val margin = 2 * LaneData.CELL
        val wanted = LinkedHashSet<Long>()
        for (p in places) for (lat in doubleArrayOf(p.latitude - margin, p.latitude + margin)) {
            for (lon in doubleArrayOf(p.longitude - margin, p.longitude + margin)) wanted.add(LaneData.square(lat, lon, SQUARE))
        }
        return LaneData(wanted.flatMap(::junctions))
    }

    private fun junctions(square: Long): List<LaneData.Junction> = squares[square]?.step(ROW)?.mapNotNull { i ->
        val direction = number(i + 4)
        val lanes = values.getOrNull(number(i + 6)) ?: return@mapNotNull null
        LaneData.Junction(
            SafetyPoint((square shr 32).toInt() * SQUARE + number(i) / 1e5, square.toInt() * SQUARE + number(i + 2) / 1e5),
            (direction and 511).toDouble(), lanes, fast = direction and 512 != 0, leftHand = direction and 1024 != 0,
        )
    }.orEmpty()

    private fun number(i: Int): Int = (bytes[i].toInt() and 255) or ((bytes[i + 1].toInt() and 255) shl 8)

    companion object {
        private const val FORMAT = 2
        private const val ROW = 8
        /** Side of the squares (degrees): its 1e-5 parts have to fit in 16 bits. */
        private const val SQUARE = 0.5

        /** `squares`: three numbers each, in the order of the rows: row, column and how many junctions. Null when it is not the file this version reads. */
        fun parse(bytes: ByteArray): LaneFile? = runCatching {
            val end = bytes.indexOf('\n'.code.toByte())
            require(end > 0)
            val o = JSONObject(String(bytes, 0, end, Charsets.UTF_8))
            require(o.getInt("format") == FORMAT)
            val a = o.getJSONArray("squares")
            require(a.length() % 3 == 0)
            var at = end + 1
            val squares = HashMap<Long, IntRange>()
            for (i in 0 until a.length() step 3) {
                val n = a.getInt(i + 2)
                require(n > 0 && n <= (bytes.size - at) / ROW)
                squares[LaneData.key(a.getInt(i), a.getInt(i + 1))] = at until at + n * ROW
                at += n * ROW
            }
            require(at == bytes.size)
            LaneFile(bytes, o.getJSONArray("values").let { v -> List(v.length()) { v.getString(it) } }, squares)
        }.getOrNull()
    }
}

/** Which lanes of a junction are good for a turn. No Android here (unit-tested). */
object LaneChoice {
    private val LEFTS = setOf("slight_left", "left")
    private val RIGHTS = setOf("slight_right", "right")
    private val AHEAD = setOf("through", "none")

    /** What OpenStreetMap paints, in the words of the routers ([GpxNav.laneDir]). A lane with nothing painted, or one that ends, goes straight on. */
    private val WORDS = mapOf(
        "left" to "left", "right" to "right", "slight_left" to "slight left", "slight_right" to "slight right", "sharp_left" to "sharp left",
        "sharp_right" to "sharp right", "reverse" to "uturn", "through" to "straight", "none" to "straight", "merge_to_left" to "straight", "merge_to_right" to "straight",
    )

    private class Painted(val arrows: List<String>, val usable: Boolean)

    /** Null for a text with an arrow that is not known ("?" too). */
    internal fun readable(text: String): Boolean = parse(text) != null

    private fun parse(text: String): List<Painted>? = text.split('|').map { lane ->
        val arrows = lane.removePrefix("!").split(';').map { it.ifEmpty { "none" } }
        if (!WORDS.keys.containsAll(arrows)) return null
        Painted(arrows, !lane.startsWith("!"))
    }

    /** The arrows that lead to the turn; empty when the lanes do not settle it. [ramp]: an exit or a ramp, whose router does not say how much it turns. */
    private fun wanted(dir: GpxNav.TurnDir, painted: Set<String>, fast: Boolean, ramp: Boolean): Set<String> {
        /** The first of the groups that is painted. Two different arrows of one group are two different ways: not settled. */
        fun first(vararg groups: Set<String>): Set<String> = groups.map { it intersect painted }.firstOrNull { it.isNotEmpty() }?.takeIf { it.size == 1 }.orEmpty()
        fun branch(left: Boolean): Set<String> {
            val mine = if (left) LEFTS else RIGHTS; val other = if (left) RIGHTS else LEFTS
            return when {
                // In town a full arrow next to a straight one is the turn at the corner, not the branch.
                !fast && "through" in painted && (if (left) "left" else "right") in painted -> emptySet()
                painted.any { it in mine } -> first(mine)
                // The branch that goes on has no arrow of its own side: the lanes that go straight on, when the others leave to the other.
                painted.any { it in other } -> AHEAD intersect painted
                else -> emptySet()
            }
        }
        return when (dir) {
            GpxNav.TurnDir.EXIT_LEFT -> first(LEFTS)
            GpxNav.TurnDir.EXIT_RIGHT -> first(RIGHTS)
            GpxNav.TurnDir.FORK_LEFT -> branch(left = true)
            GpxNav.TurnDir.FORK_RIGHT -> branch(left = false)
            GpxNav.TurnDir.LEFT -> if (ramp) first(LEFTS) else first(setOf("left"), setOf("slight_left", "sharp_left"))
            GpxNav.TurnDir.RIGHT -> if (ramp) first(RIGHTS) else first(setOf("right"), setOf("slight_right", "sharp_right"))
            GpxNav.TurnDir.SLIGHT_LEFT -> first(setOf("slight_left"), setOf("left"))
            GpxNav.TurnDir.SLIGHT_RIGHT -> first(setOf("slight_right"), setOf("right"))
            GpxNav.TurnDir.SHARP_LEFT -> first(setOf("sharp_left"), setOf("left"))
            GpxNav.TurnDir.SHARP_RIGHT -> first(setOf("sharp_right"), setOf("right"))
            GpxNav.TurnDir.UTURN -> first(setOf("reverse"))
            else -> emptySet()
        }
    }

    /** The lanes to draw, or null when they say nothing: none is good, or all of them are. */
    fun lanes(text: String, dir: GpxNav.TurnDir, fast: Boolean = false, ramp: Boolean = false): List<OsrmRouter.Lane>? {
        val lanes = parse(text) ?: return null
        val wanted = wanted(dir, lanes.filter { it.usable }.flatMapTo(HashSet()) { it.arrows }, fast, ramp)
        val out = lanes.map { lane ->
            val good = if (lane.usable) lane.arrows.firstOrNull { it in wanted } else null
            OsrmRouter.Lane(good != null, lane.arrows.map(WORDS::getValue).distinct(), good?.let(WORDS::getValue))
        }
        return out.takeIf { l -> l.any { it.valid } && l.any { !it.valid } }
    }
}

/** Finds the junction of each turn of a route, and puts its lanes in it. */
object LaneGuide {
    private const val ASSET = "lanes/junctions.dat"

    /**
     * How far along the route from the turn the way into the junction may end (m). Before it: a turn that crosses the other direction (to
     * the left, where one rides on the right) is on the far side of a wide junction; the other one is on the near side, and farther back
     * is the street before. After it, little. On fast roads each map puts the fork at a different place of the same wedge.
     */
    private const val CROSSING_M = 30.0
    private const val CORNER_M = 15.0
    private const val AFTER_M = 12.0
    private const val FAST_M = 60.0
    /** And to the side of the route (m): less than to the other carriageway or the service road next to it. */
    private const val SIDE_M = 9.0
    private const val MAX_ANGLE = 25.0
    /** Two junctions with different lanes that fit about as well (m): none of them. */
    private const val DOUBT_M = 6.0

    private var reading: FutureTask<LaneFile?>? = null

    /** Opens the file, once, while the routers think. */
    @Synchronized fun prepare(ctx: Context): FutureTask<LaneFile?> = reading ?: FutureTask {
        val t0 = SystemClock.elapsedRealtime()
        ctx.assets.open(ASSET).use { LaneFile.parse(it.readBytes()) }
            .also { LogBus.log("[lanes] ${it?.count ?: "no"} junctions, opened in ${SystemClock.elapsedRealtime() - t0} ms") }
    }.also { task -> reading = task; thread(name = "lanes", isDaemon = true) { task.run() } }

    /** The routes with the lanes their router did not say. [waitMs]: what the file may still take; the route does not wait more for it. Not on the main thread. */
    fun fill(ctx: Context, routes: List<OsrmRouter.Route>, waitMs: Long = 2_000L): List<OsrmRouter.Route> = routes.map { route ->
        if (route.straight || route.steps.isEmpty()) return@map route
        try {
            val filled = fill(route, prepare(ctx).get(waitMs, TimeUnit.MILLISECONDS) ?: return routes)
            LogBus.log("[lanes] ${filled.steps.count { it.lanes != null }} of ${route.steps.size} steps with lanes, ${route.steps.count { it.lanes != null }} of them the router's")
            filled
        } catch (e: Exception) {
            LogBus.log("[lanes] left out: ${e.javaClass.simpleName}")
            route
        }
    }

    internal fun fill(route: OsrmRouter.Route, file: LaneFile): OsrmRouter.Route =
        fill(route, file.around(route.steps.map { SafetyPoint(it.maneuverLat, it.maneuverLon) }))

    internal fun fill(route: OsrmRouter.Route, data: LaneData): OsrmRouter.Route {
        if (data.count == 0) return route
        val path = RoutePath.of(route.points.map { SafetyPoint(it.lat, it.lon) }) ?: return route
        val cum = DoubleArray(route.points.size) { path.cumulativeMeters(it) }
        val at = StepPlacer.place(cum.size, route.steps.size, route.steps.map { it.distanceM }, cum) { s, i ->
            GpxNav.haversineM(route.steps[s].maneuverLat, route.steps[s].maneuverLon, route.points[i].lat, route.points[i].lon)
        }
        return route.copy(steps = route.steps.mapIndexed { i, step ->
            if (step.lanes != null || !GpxNav.isDecision(step.maneuverType, step.modifier)) return@mapIndexed step
            val dir = GpxNav.dirFor(step.maneuverType, step.modifier, step.sign)
            val junction = junction(cum[at[i]], path, data, dir) ?: return@mapIndexed step
            step.copy(lanes = LaneChoice.lanes(junction.lanes, dir, junction.fast, ramp = step.maneuverType.endsWith(" ramp", ignoreCase = true)))
        })
    }

    /** The way the route takes into the junction that is [along] metres from its start. */
    internal fun junction(along: Double, path: RoutePath, data: LaneData, dir: GpxNav.TurnDir): LaneData.Junction? {
        if (along <= CROSSING_M) return null
        val here = path.pointAt(along) ?: return null
        var best: LaneData.Junction? = null
        var score = Double.POSITIVE_INFINITY
        var doubt = Double.POSITIVE_INFINITY
        for (j in data.near(here)) {
            val before = if (j.fast) FAST_M else if (crosses(dir, j.leftHand)) CROSSING_M else CORNER_M
            val after = if (j.fast) FAST_M else AFTER_M
            if (PlanarGeo.distance(j.at, here) > before + SIDE_M) continue
            val spot = path.project(j.at, along - before, along + after)
            val off = spot.alongMeters - along
            if (spot.offsetMeters > SIDE_M || off < -before || off > after) continue
            val arriving = direction(min(spot.alongMeters, along), path) ?: continue
            if (PlanarGeo.angleDifference(arriving, j.bearing) > MAX_ANGLE) continue
            val mine = abs(off) + spot.offsetMeters
            if (best != null && j.lanes != best.lanes) doubt = min(doubt, abs(mine - score))
            if (mine < score) { best = j; score = mine }
        }
        return best.takeIf { doubt >= DOUBT_M }
    }

    /** The turn goes across the traffic that comes the other way. */
    private fun crosses(dir: GpxNav.TurnDir, leftHand: Boolean): Boolean = dir == GpxNav.TurnDir.UTURN || dir.name.endsWith(if (leftHand) "RIGHT" else "LEFT")

    /** The direction of the route over the last metres before [along], without the corner itself. */
    private fun direction(along: Double, path: RoutePath): Double? {
        val a = path.pointAt(max(0.0, along - 20)) ?: return null
        val b = path.pointAt(max(0.0, along - 3)) ?: return null
        val dx = (b.longitude - a.longitude) * cos(a.latitude * Math.PI / 180); val dy = b.latitude - a.latitude
        return if (dx == 0.0 && dy == 0.0) null else PlanarGeo.bearing(dx, dy)
    }
}
