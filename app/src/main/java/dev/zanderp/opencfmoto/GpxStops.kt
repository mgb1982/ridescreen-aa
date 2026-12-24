// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.cos
import kotlin.math.hypot

/**
 * A stop of a GPX route: a named point the rider means to reach on the way (a `wpt`, or a named `rtept`).
 * [alongM] is where it falls along the track and [offsetM] how far from the track it is.
 */
data class GpxStop(
    /** Stable for the same file whatever the order of the list (see [GpxStops.id]). */
    val id: String,
    val name: String?,
    val lat: Double,
    val lon: Double,
    val alongM: Double,
    val offsetM: Double,
) {
    /** A restaurant 300 m from the road is a stop of the route; one 1.5 km away is shown as off the route. */
    val onRoute: Boolean get() = offsetM <= GpxStops.ON_ROUTE_M
}

/**
 * The stops of a route in the order the rider meets them, and which one comes next. Same figures as the iPhone app.
 *
 * Before, the "next stop" was the nearest in a straight line among those not yet passed (and the nearest of all once
 * every one was passed), each fix walked the whole track once per stop, and a stop beside a road ridden both ways
 * could be tied to the way back.
 */
object GpxStops {
    /** Up to here from the track a stop is on the route (m). */
    const val ON_ROUTE_M = 500.0
    /** Beyond here a point of the file is not a stop of this route (m). */
    const val SHOWN_M = 2_000.0
    /** This close, the rider has reached the stop (m). */
    const val REACHED_M = 40.0
    /** This far along the track beyond the stop's point, it is behind (m). */
    const val PASSED_M = 20.0
    /** At most this many stops in a route: the nearest to the track are kept. Same cap and tie-break as the iPhone app. */
    const val MAX_STOPS = 200
    /** A stop beside a road ridden twice belongs to the first pass that is this close to the nearest one (m). */
    const val SAME_PASS_M = 30.0

    /**
     * FNV-1a (32 bit) of "name|lat|lon" with five decimals, as eight hex digits; a second stop with the same three
     * gets "-2", a third "-3", in route order. Example of the text hashed: `Mirador|42.12345|1.98765`.
     */
    fun id(name: String?, lat: Double, lon: Double, seen: MutableMap<String, Int>): String {
        val text = key(name, lat, lon)
        var h = 0x811C9DC5.toInt()
        for (b in text.toByteArray(Charsets.UTF_8)) { h = h xor (b.toInt() and 0xFF); h *= 0x01000193 }
        val base = String.format(java.util.Locale.ROOT, "%08x", h)
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        return if (n == 1) base else "$base-$n"
    }

    /** A stop's name keeps at most this many Unicode code points (not "visible characters": those differ by platform). */
    const val NAME_MAX_CODE_POINTS = 40

    /**
     * The name of a stop as it is shown, hashed and sent, the same on every phone. In this order:
     * a) every white space of the closed list below becomes a space; b) control and format characters (Unicode
     * categories Cc and Cf: bidi marks, invisible ones, soft hyphen, tags) are dropped, except U+200C and U+200D,
     * which join letters and emoji; c) runs of spaces become one and the ends are trimmed; d) at most
     * [NAME_MAX_CODE_POINTS] code points, then no space or joiner left hanging at the end. Empty without a name.
     *
     * The white space is a fixed list (Unicode White_Space) and not the language's own test, which differs between
     * Kotlin, Swift and Python on U+0085 and U+001C..U+001F: one would turn it into a space, another drop it.
     */
    fun cleanName(name: String?): String {
        val text = name.orEmpty()
        val out = StringBuilder()
        var pendingSpace = false
        var count = 0
        var i = 0
        while (i < text.length && count < NAME_MAX_CODE_POINTS) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (isWhiteSpace(cp)) { pendingSpace = out.isNotEmpty(); continue }
            val type = Character.getType(cp)
            val dropped = (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()) && cp != 0x200C && cp != 0x200D
            if (dropped) continue
            if (pendingSpace) {
                out.append(' '); count++; pendingSpace = false
                if (count >= NAME_MAX_CODE_POINTS) break
            }
            out.appendCodePoint(cp); count++
        }
        var end = out.length
        while (end > 0 && (out[end - 1] == ' ' || out[end - 1] == '‌' || out[end - 1] == '‍')) end--
        return out.substring(0, end)
    }

    /** Unicode White_Space, written out. */
    fun isWhiteSpace(cp: Int): Boolean =
        cp in 0x0009..0x000D || cp == 0x0020 || cp == 0x0085 || cp == 0x00A0 || cp == 0x1680 || cp in 0x2000..0x200A ||
            cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000

    /** Five decimals with a point whatever the phone's language; a value that rounds to zero is never "-0.00000". */
    private fun fixed5(v: Double) = RouteCodec.fixed5(RouteCodec.e5(v))

    /**
     * Projects every waypoint on the track once (when the route is loaded) and returns the stops in route order.
     * [cumM] is the distance from the start to each point of [points].
     */
    fun build(points: List<GpxPoint>, cumM: DoubleArray, waypoints: List<GpxPoint>): List<GpxStop> {
        if (points.size < 2 || waypoints.isEmpty()) return emptyList()
        synchronized(built) { built.firstOrNull { it.points.get() === points && it.waypoints.get() === waypoints }?.let { return it.stops } }
        val stops = compute(points, cumM, waypoints)
        synchronized(built) {
            built.addFirst(Built(java.lang.ref.WeakReference(points), java.lang.ref.WeakReference(waypoints), stops))
            while (built.size > KEEP_BUILT) built.removeLast()
        }
        return stops
    }

    /**
     * The stops of the last tracks, by the very same lists: the route screen works them out in the background and the
     * map, which opens in the main thread, takes them from here.
     */
    private class Built(
        val points: java.lang.ref.WeakReference<List<GpxPoint>>,
        val waypoints: java.lang.ref.WeakReference<List<GpxPoint>>,
        val stops: List<GpxStop>,
    )
    private const val KEEP_BUILT = 6
    private val built = ArrayDeque<Built>()

    private fun compute(points: List<GpxPoint>, cumM: DoubleArray, waypoints: List<GpxPoint>): List<GpxStop> {
        val out = ArrayList<GpxStop>(waypoints.size)
        for (w in distinct(waypoints)) {
            val (along, offset) = project(points, cumM, w)
            // Whole metres from here on, so that the cut at 2 km, the cap and the order are the same on every phone.
            val off = metres(offset)
            if (off > SHOWN_M) continue
            out.add(GpxStop("", cleanName(w.name).takeIf { it.isNotEmpty() }, w.lat, w.lon, metres(along), off))
        }
        val kept = cap(out)
        // Ids in route order; "-2" only when two different stops share a hash.
        val seen = HashMap<String, Int>()
        return kept.map { it.copy(id = id(it.name, it.lat, it.lon, seen)) }
    }

    /** The text that names a stop: clean name and coordinates with five decimals. */
    fun key(name: String?, lat: Double, lon: Double): String = "${cleanName(name)}|${fixed5(lat)}|${fixed5(lon)}"

    /** The same text is the same stop (a planner often writes a point twice): the first of the file stays. */
    fun distinct(waypoints: List<GpxPoint>): List<GpxPoint> {
        val seen = HashSet<String>()
        return waypoints.filter { seen.add(key(it.name, it.lat, it.lon)) }
    }

    /** Nearest whole metre, half up. */
    fun metres(v: Double): Double = Math.floor(v + 0.5)

    /**
     * Where [w] falls on the track (m from its start) and how far from it (m). On a road ridden twice the stop belongs
     * to the first pass that comes within [SAME_PASS_M] of the nearest one, at that pass's own nearest point (the
     * walk goes on while the track keeps getting nearer).
     */
    fun project(points: List<GpxPoint>, cumM: DoubleArray, w: GpxPoint): Pair<Double, Double> {
        val mLat = 111_320.0
        val mLon = 111_320.0 * cos(Math.toRadians(w.lat))
        val n = points.size - 1
        val d = DoubleArray(n)
        val t = DoubleArray(n)
        var nearest = Double.MAX_VALUE
        for (i in 0 until n) {
            val a = points[i]; val b = points[i + 1]
            val ti = along(a, b, w, mLat, mLon)
            val di = offset(a, b, w, mLat, mLon, ti)
            d[i] = di; t[i] = ti
            if (di < nearest) nearest = di
        }
        var i = 0
        while (i < n && d[i] > nearest + SAME_PASS_M) i++
        while (i + 1 < n && d[i + 1] < d[i]) i++
        return (cumM[i] + t[i] * (cumM[i + 1] - cumM[i])) to d[i]
    }

    /**
     * In route order, at most [MAX_STOPS]: by distance to the track (whole metres), then by place along it, then by
     * order in the file. [stops] comes in file order.
     */
    internal fun cap(stops: List<GpxStop>): List<GpxStop> {
        val chosen = if (stops.size <= MAX_STOPS) stops else stops.withIndex()
            .sortedWith(compareBy({ it.value.offsetM }, { it.value.alongM }, { it.index }))
            .take(MAX_STOPS).map { it.value }
        return chosen.withIndex().sortedWith(compareBy({ it.value.alongM }, { it.index })).map { it.value }
    }

    /** How many points of the file are within reach of the track but left out by the cap. */
    fun leftOut(points: List<GpxPoint>, cumM: DoubleArray, waypoints: List<GpxPoint>): Int =
        if (waypoints.size <= MAX_STOPS) 0 else (waypoints.size - MAX_STOPS).coerceAtLeast(0).let { over ->
            // Those beyond 2 km were never stops: only what the cap itself removed counts.
            val within = waypoints.size - (waypoints.size - buildUncapped(points, cumM, waypoints))
            (within - MAX_STOPS).coerceIn(0, over)
        }

    private fun buildUncapped(points: List<GpxPoint>, cumM: DoubleArray, waypoints: List<GpxPoint>): Int {
        if (points.size < 2) return 0
        var n = 0
        for (w in distinct(waypoints)) {
            val mLat = 111_320.0
            val mLon = 111_320.0 * cos(Math.toRadians(w.lat))
            var nearest = Double.MAX_VALUE
            for (i in 0 until points.size - 1) {
                val a = points[i]; val b = points[i + 1]
                nearest = minOf(nearest, offset(a, b, w, mLat, mLon, along(a, b, w, mLat, mLon)))
            }
            if (metres(nearest) <= SHOWN_M) n++
        }
        return n
    }

    /** Where along the segment a-b (0..1) the point nearest to [w] is. Plain numbers, no objects: it runs for every
     *  stop and every point of the track (300 stops on 100,000 points are 30 million times). */
    private fun along(a: GpxPoint, b: GpxPoint, w: GpxPoint, mLat: Double, mLon: Double): Double {
        val bx = (b.lon - a.lon) * mLon
        val by = (b.lat - a.lat) * mLat
        val px = (w.lon - a.lon) * mLon
        val py = (w.lat - a.lat) * mLat
        val len2 = bx * bx + by * by
        return if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
    }

    /** Distance (m) from [w] to the point of the segment a-b at [t]. */
    private fun offset(a: GpxPoint, b: GpxPoint, w: GpxPoint, mLat: Double, mLon: Double, t: Double): Double {
        val bx = (b.lon - a.lon) * mLon
        val by = (b.lat - a.lat) * mLat
        val px = (w.lon - a.lon) * mLon
        val py = (w.lat - a.lat) * mLat
        return hypot(px - t * bx, py - t * by)
    }

    /** What happened to a stop at a fix. */
    sealed class Event {
        abstract val stop: GpxStop
        /** The rider is at the stop: one notice, and the route goes on by itself. */
        data class Reached(override val stop: GpxStop) : Event()
        /**
         * The stop is behind without the rider having gone to it. One on the route: no notice. One off the route
         * ([GpxStop.onRoute] false): a short notice, it is usually where the rider had to turn off.
         */
        data class Passed(override val stop: GpxStop) : Event()
    }

    /** Which stop is next, fix by fix. Stops are only ever left behind, never brought back. */
    class Follow(private val stops: List<GpxStop>) {
        private var index = 0

        val next: GpxStop? get() = stops.getOrNull(index)
        val remaining: Int get() = (stops.size - index).coerceAtLeast(0)

        /**
         * [doneM]: how far along the track the rider is; [straightTo]: metres in a straight line from the rider to a
         * stop. Starting half way along a route leaves the stops before that point behind, in silence.
         */
        fun update(doneM: Double, straightTo: (GpxStop) -> Double): List<Event> {
            var events: MutableList<Event>? = null
            while (index < stops.size) {
                val s = stops[index]
                val e = when {
                    straightTo(s) <= REACHED_M -> Event.Reached(s)
                    doneM > s.alongM + PASSED_M -> Event.Passed(s)
                    else -> null
                } ?: break
                (events ?: ArrayList<Event>().also { events = it }).add(e)
                index++
            }
            return events ?: emptyList()
        }

        /** What the dash shows: the road left to the stop's point on the track, plus the way off the track to it. */
        fun distanceToNext(doneM: Double): Double? = next?.let { (it.alongM - doneM).coerceAtLeast(0.0) + it.offsetM }
    }
}
