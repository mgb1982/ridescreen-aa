// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "Lift-off": the film the dash plays before setting off, only with the bike stopped. The bike's checks, the group, the
 * Earth from space and a dive to where the bike is, through the whole route when there is one. Here only its times, its
 * camera and its sums, with no Android types, so that they can be tested. Drawn by [LiftOffScene].
 */
internal object LiftOffPlan {
    /** Pictures a second of the filmed part. A dash takes 12 to 15: what goes between two of them is drawn ([between]). */
    const val FPS = 12
    const val BOOT_MS = 1_700L
    const val CHECK_MS = 5_600L
    const val TEAM_MS = 2_800L
    const val GLOBE_MS = 4_600L
    const val DIVE_MS = 6_400L
    const val FLY_MS = 5_000L
    const val DROP_MS = 2_200L
    const val ORBIT_MS = 4_400L
    /** Without a film (no internet): only the last words, over the stars. */
    const val PLAIN_END_MS = 2_600L
    /** The last words are on for this long, the end of the film. */
    const val WORDS_MS = 2_700L
    const val OUT_MS = 700L

    // The welcome: the globe with the hour's greeting and the weather, and a shorter fall. Fewer pictures, to have them sooner.
    const val HELLO_FPS = 10
    /** The greeting is on for this long at least, and while the film is not ready, up to [HELLO_MAX_MS]. */
    const val HELLO_MS = 3_200L
    const val HELLO_MAX_MS = 15_000L
    const val HELLO_DIVE_MS = 6_000L
    const val HELLO_ORBIT_MS = 3_400L
    /** How far the Earth has still to turn when it comes on: slowly, or on a dash it goes by leaps. */
    const val SPIN = 150.0
    /** What it turns under the greeting, always a little less, so that it can be on for long. */
    fun helloTurn(ms: Long): Double = 95 * (1 - Math.exp(-ms / 11_000.0))

    /** Zoom where the film takes over from the globe. */
    const val FROM_ZOOM = 2.6
    const val GROUND_ZOOM = 16.4
    private const val TILT = 60.0
    /** Metres a pixel at zoom 0 on the equator, with tiles of 512. */
    private const val MPP0 = 78_271.517
    const val EARTH_M = 6_371_000.0
    /** From this speed the bike is not stopped: no film, and one that is playing ends at once. */
    const val MOVING_KMH = 5.0

    enum class Part { HELLO, BOOT, CHECK, TEAM, GLOBE, FILM, OUT, DONE }
    class At(val part: Part, val ms: Long, val length: Long) { val share: Float get() = (ms.toFloat() / length).coerceIn(0f, 1f) }

    class Times(team: Boolean, filmMs: Long?, hello: Boolean = false) {
        /** How long the greeting is on. It can grow while it is the greeting that is on. */
        @Volatile var helloMs: Long = HELLO_MS
        private val rest = buildList {
            if (!hello) { add(Part.BOOT to BOOT_MS); add(Part.CHECK to CHECK_MS) }
            if (team && !hello) add(Part.TEAM to TEAM_MS)
            add(Part.GLOBE to GLOBE_MS); add(Part.FILM to (filmMs ?: PLAIN_END_MS)); add(Part.OUT to OUT_MS)
        }
        private val greets = hello
        private val parts: List<Pair<Part, Long>> get() = if (greets) listOf(Part.HELLO to helloMs) + rest else rest
        val total: Long get() = parts.sumOf { it.second }
        fun start(part: Part): Long {
            var at = 0L
            for ((p, ms) in parts) { if (p == part) return at; at += ms }
            return total
        }
        fun at(ms: Long): At {
            var left = ms.coerceAtLeast(0)
            for ((p, len) in parts) { if (left < len) return At(p, left, len); left -= len }
            return At(Part.DONE, 0, 1)
        }
    }

    fun filmMs(route: Boolean): Long = if (route) DIVE_MS + FLY_MS + DROP_MS + ORBIT_MS else DIVE_MS + ORBIT_MS

    fun moving(kmh: Double?): Boolean = kmh != null && kmh >= MOVING_KMH

    // ---- curves

    fun ease(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
    fun out(x: Double): Double { val t = 1 - x.coerceIn(0.0, 1.0); return 1 - t * t * t }
    /** Goes past its end and comes back: things that land. */
    fun land(x: Double): Double { val t = x.coerceIn(0.0, 1.0) - 1; return 1 + 2.4 * t * t * t + 1.4 * t * t }
    fun mix(a: Double, b: Double, t: Double) = a + (b - a) * t
    /** How much of the way to the Earth: from standing still to the speed the film begins with, so that it does not brake between them. */
    fun near(t: Double): Double { val u = ((t - 0.42) / 0.58).coerceIn(0.0, 1.0); return ease(u) + 0.82 * u * u * (u - 1) }

    // ---- globe

    /** Radius in pixels of a globe with the scale the map has at [zoom] in the latitude [lat]. */
    fun radiusAt(zoom: Double, lat: Double): Double = 512 * 2.0.pow(zoom) / (2 * PI * cos(Math.toRadians(lat)).coerceAtLeast(0.1))
    /** How high the eye is over a picture [h] pixels tall with [metresPerPixel]. */
    fun altitude(metresPerPixel: Double, h: Int): Double = metresPerPixel * h * 1.5
    fun metresPerPixel(zoom: Double, lat: Double): Double = MPP0 * cos(Math.toRadians(lat)) / 2.0.pow(zoom)

    /** Latitude and longitude, in degrees, of the place with the sun right above. A degree or so of error. */
    fun sunAt(epochMs: Long): Pair<Double, Double> {
        val days = epochMs / 86_400_000.0
        val year = 2 * PI * ((days - 0.0) % 365.2422) / 365.2422
        val decl = -23.44 * cos(year + 2 * PI * 10 / 365.2422)
        val hours = (days - Math.floor(days)) * 24
        val eqMin = 9.87 * sin(2 * (year - 2 * PI * 80 / 365.2422)) - 7.53 * cos(year - 2 * PI * 80 / 365.2422) - 1.5 * sin(year - 2 * PI * 80 / 365.2422)
        val lon = (12 - hours - eqMin / 60) * 15
        return decl to ((lon + 540) % 360 - 180)
    }

    /** [lat],[lon] seen from over ([lat0],[lon0]): right, up and towards the eye, in radii. */
    fun seen(lat: Double, lon: Double, lat0: Double, lon0: Double): Triple<Double, Double, Double> {
        val a = Math.toRadians(lat); val b = Math.toRadians(lat0); val d = Math.toRadians(lon - lon0)
        return Triple(cos(a) * sin(d), sin(a) * cos(b) - cos(a) * sin(b) * cos(d), sin(a) * sin(b) + cos(a) * cos(b) * cos(d))
    }

    // ---- camera

    data class Spot(val lat: Double, val lon: Double)
    data class Cam(val lat: Double, val lon: Double, val zoom: Double, val bearing: Double, val tilt: Double, val onRider: Boolean)

    fun metres(a: Spot, b: Spot): Double {
        val dLat = Math.toRadians(b.lat - a.lat); val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    private fun course(a: Spot, b: Spot): Double {
        val x = (b.lon - a.lon) * cos(Math.toRadians((a.lat + b.lat) / 2))
        return Math.toDegrees(atan2(x, b.lat - a.lat))
    }

    /** [n]+1 places at equal distances along [line]. */
    fun even(line: List<Spot>, n: Int): List<Spot> {
        val along = DoubleArray(line.size)
        for (i in 1 until line.size) along[i] = along[i - 1] + metres(line[i - 1], line[i])
        val total = along.last()
        var j = 1
        return (0..n).map { k ->
            val want = total * k / n
            while (j < line.size - 1 && along[j] < want) j++
            val gap = along[j] - along[j - 1]
            val t = if (gap <= 0) 0.0 else ((want - along[j - 1]) / gap).coerceIn(0.0, 1.0)
            Spot(mix(line[j - 1].lat, line[j].lat, t), mix(line[j - 1].lon, line[j].lon, t))
        }
    }

    /** A route worth flying over: long enough, and it begins about where the bike is. */
    fun flyable(rider: Spot, route: List<Spot>?): Boolean {
        if (route == null || route.size < 2) return false
        val length = route.zipWithNext().sumOf { (a, b) -> metres(a, b) }
        return length >= 1_500 && route.minOf { metres(rider, it) } < maxOf(2_000.0, length * 0.2)
    }

    /** The zoom at which flying [lengthM] in [frames] pictures can still be followed by eye. */
    fun flyZoom(lengthM: Double, frames: Int, lat: Double): Double =
        (ln(MPP0 * cos(Math.toRadians(lat)) * frames * 24 / lengthM.coerceAtLeast(1.0)) / ln(2.0)).coerceIn(8.0, 14.2)

    /** Every picture of the film. [route] from the bike to where it is going, already found [flyable]; it is flown backwards. */
    fun cameras(rider: Spot, heading: Double, route: List<Spot>?, hello: Boolean = false): List<Cam> {
        fun n(ms: Long) = (ms * (if (hello) HELLO_FPS else FPS) / 1000).toInt()
        val out = ArrayList<Cam>()
        val fly = if (route == null) null else n(FLY_MS).let { k ->
            // From the destination to the bike, with the corners of the road taken away: a plane, not a car.
            val raw = even(route.reversed(), k * 4)
            val wide = k / 3
            raw.indices.step(4).map { i ->
                val w = minOf(wide, i, raw.size - 1 - i)
                val near = raw.subList(i - w, i + w + 1)
                Spot(near.sumOf { it.lat } / near.size, near.sumOf { it.lon } / near.size)
            }
        }
        val length = route?.zipWithNext()?.sumOf { (a, b) -> metres(a, b) } ?: 0.0
        val mid = if (fly == null) GROUND_ZOOM else flyZoom(length, n(FLY_MS), rider.lat)
        val first = fly?.first() ?: rider
        val course0 = if (fly == null) short(heading).let { it - (if (it < 0) -1 else 1) * (40 + abs(it) / 9) } else short(course(fly[0], fly[fly.size / 8]))
        val dive = n(if (hello) HELLO_DIVE_MS else DIVE_MS)
        for (i in 0 until dive) {
            val t = i.toDouble() / dive
            val e = 0.35 * t + 0.65 * ease(t)
            val z = mix(FROM_ZOOM, mid, e)
            // It begins like the globe, north up, and turns as it falls. The place is reached while the whole country is still in sight: then it does not look like a jump.
            val p = ease(((z - FROM_ZOOM) / 3.2))
            val down = ease((z - (mid - 5.5)) / 5.0)
            out += Cam(mix(rider.lat, first.lat, p), mix(rider.lon, first.lon, p), z, course0 * ease(t), TILT * down, fly == null)
        }
        if (fly != null) {
            val k = n(FLY_MS)
            for (i in 0 until k) {
                val here = fly[i]
                val ahead = fly[minOf(i + maxOf(3, k / 8), fly.size - 1)]
                val c = if (i >= fly.size - 4) out.last().bearing else course(here, ahead)
                out += Cam(here.lat, here.lon, mid, c, TILT, false)
            }
            val d = n(DROP_MS)
            val from = fly[minOf(k, fly.size - 1)]
            for (i in 0 until d) {
                val t = i.toDouble() / d
                out += Cam(mix(from.lat, rider.lat, ease(t * 2)), mix(from.lon, rider.lon, ease(t * 2)), mix(mid, GROUND_ZOOM, ease(t)), out.last().bearing, TILT, t > 0.4)
            }
        }
        val k = n(if (hello) HELLO_ORBIT_MS else ORBIT_MS)
        // A walk round the bike, to end looking where it looks.
        for (i in 0 until k) {
            val t = (i + 1.0) / k
            out += Cam(rider.lat, rider.lon, mix(GROUND_ZOOM, GROUND_ZOOM + 0.7, ease(t)), Double.NaN, TILT, true)
        }
        return turned(out, out.size - k, heading)
    }

    /** Bearings without jumps: the short way round each time, softened, and the last [from].. a walk round that ends at [heading]. */
    private fun turned(cams: List<Cam>, from: Int, heading: Double): List<Cam> {
        val b = DoubleArray(cams.size)
        for (i in 0 until from) b[i] = if (i == 0) cams[0].bearing else b[i - 1] + short(cams[i].bearing - b[i - 1])
        val start = b[from - 1]
        var turn = short(heading - start)
        if (Math.abs(turn) < 40) turn = if (turn < 0) -40.0 else 40.0
        for (i in from until cams.size) b[i] = start + turn * (0.25 * (i - from + 1.0) / (cams.size - from) + 0.75 * ease((i - from + 1.0) / (cams.size - from)))
        val soft = DoubleArray(b.size) { i ->
            val w = minOf(9, i, b.size - 1 - i)
            var s = 0.0
            for (j in i - w..i + w) s += b[j]
            s / (2 * w + 1)
        }
        return cams.mapIndexed { i, c -> c.copy(bearing = ((soft[i] % 360) + 360) % 360) }
    }

    /** The welcome is for setting off: not on the way back from a cut in the middle of a ride. */
    fun greets(kmh: Double?, riddenM: Double?, sinceLastMs: Long?): Boolean =
        !moving(kmh) && (riddenM ?: 0.0) < 300 && (sinceLastMs == null || sinceLastMs > 10 * 60_000L)

    fun short(deg: Double): Double = ((deg % 360) + 540) % 360 - 180

    /** The camera between two pictures of [cams]. */
    fun between(cams: List<Cam>, x: Double): Cam {
        val i = Math.floor(x).toInt().coerceIn(0, cams.size - 1)
        val a = cams[i]; val b = cams[minOf(i + 1, cams.size - 1)]
        val t = (x - i).coerceIn(0.0, 1.0)
        return Cam(mix(a.lat, b.lat, t), mix(a.lon, b.lon, t), mix(a.zoom, b.zoom, t), a.bearing + short(b.bearing - a.bearing) * t, mix(a.tilt, b.tilt, t), a.onRider)
    }

    /**
     * How a picture taken from [from] has to be moved to look as if taken from [to], nearly: size, turn in degrees, and
     * right and down in pixels of a map with its scale. Exact looking straight down, good near the middle when tilted.
     */
    fun moved(from: Cam, to: Cam): DoubleArray {
        val mpp = metresPerPixel(to.zoom, to.lat)
        val east = (from.lon - to.lon) * 111_195 * cos(Math.toRadians(to.lat)) / mpp
        val north = (from.lat - to.lat) * 111_195 / mpp
        val b = Math.toRadians(to.bearing)
        return doubleArrayOf(2.0.pow(to.zoom - from.zoom), -short(to.bearing - from.bearing), east * cos(b) - north * sin(b), -(east * sin(b) + north * cos(b)) * cos(Math.toRadians(to.tilt)))
    }

    /** In which order the pictures are made: one after another, or [sketch]: every other one first. */
    fun order(n: Int, sketch: Boolean): IntArray = if (!sketch) IntArray(n) { it } else ((0 until n step 2) + (1 until n step 2)).toIntArray()

    /** Whether the film can start: by the time its first filmed picture is due, will the rest keep ahead of the eye? */
    fun ready(done: Int, all: Int, msPerFrame: Double, untilFilmMs: Long, fps: Int = FPS): Boolean {
        if (done >= all) return true
        if (done < 12) return false
        val needed = (all - done) * msPerFrame * 1.25
        return needed <= untilFilmMs + all * 1000.0 / fps * 0.5
    }

    /** Softens the last figures of the altimeter: 30.580 km, 4.010 km, 312 km, 9,4 km, 812 m. */
    fun altitudeParts(m: Double): Pair<Double, Boolean> = when {
        m >= 10_000_000 -> Math.round(m / 100_000) * 100.0 to true
        m >= 100_000 -> Math.round(m / 10_000) * 10.0 to true
        m >= 10_000 -> Math.round(m / 1_000).toDouble() to true
        m >= 1_000 -> Math.round(m / 100) / 10.0 to true
        else -> Math.round(m).toDouble() to false
    }

}
