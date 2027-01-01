// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import kotlin.math.*

/** Ride maths for OpenCfMoto Map / GPX: ETA, elevation, turn and waypoint prompts on the dash. */
class GpxNav(
    private val track: GpxTrack,
    /** OSRM guidance steps for road routes; null/empty falls back to geometry turn inference. */
    private val steps: List<OsrmRouter.RouteStep>? = null,
    /**
     * A route received from the group: its distances are those of the creator's full track ([SharedRoute.m]), and
     * its stops are used as they came. Without it, distances are measured on [track] and stops projected here.
     */
    private val shared: SharedRoute? = null,
    private val pace: RidePace = RidePace.ride,
) {
    val cumDistM: DoubleArray
    val totalM: Double
    /** Cumulative ascent (m) at each index when elevation exists; else empty. */
    val cumAscentM: DoubleArray
    val hasElevation: Boolean
    val totalAscentM: Double
    /** Track index of each guidance step's maneuver point (parallel to [steps]). */
    private val stepIndex: IntArray
    /** Last snapped index — stay on the forward leg instead of hopping to a return loop. */
    private var cursor = 0
    private var lastRescanNs = 0L
    /** Metres of the creator's track per metre of the line, segment by segment; null for a track of one's own. */
    private val segScale: DoubleArray?
    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    /** The stops of the route in the order the rider meets them (empty for a calculated route). */
    val stops: List<GpxStop>
    private val follow: GpxStops.Follow
    private val stopEvents = ArrayList<GpxStops.Event>()
    private val routeId = routes.incrementAndGet()
    /** The router's seconds from each guidance step to the end; null when it gave none. */
    private val secondsFrom: DoubleArray?
    private val paceMark = RidePace.Mark()

    /** What happened to the stops since the last call (reached, or left behind): each is given once. */
    fun takeStopEvents(): List<GpxStops.Event> {
        if (stopEvents.isEmpty()) return emptyList()
        val out = ArrayList(stopEvents)
        stopEvents.clear()
        return out
    }

    init {
        val n = track.points.size
        cumDistM = DoubleArray(n)
        cumAscentM = DoubleArray(n)
        var acc = 0.0
        var asc = 0.0
        var elevCount = 0
        for (i in track.points.indices) {
            if (track.points[i].ele != null) elevCount++
            if (i > 0) {
                acc += haversineM(
                    track.points[i - 1].lat, track.points[i - 1].lon,
                    track.points[i].lat, track.points[i].lon,
                )
                val e0 = track.points[i - 1].ele
                val e1 = track.points[i].ele
                if (e0 != null && e1 != null && e1 > e0) asc += (e1 - e0)
            }
            cumDistM[i] = acc
            cumAscentM[i] = asc
        }
        if (shared != null && shared.m.size == n) {
            // The line is shorter than the track it was simplified from: every point carries its own metres.
            segScale = DoubleArray((n - 1).coerceAtLeast(0)) { i ->
                val onLine = cumDistM[i + 1] - cumDistM[i]
                if (onLine > 0.5) (shared.m[i + 1] - shared.m[i]) / onLine else 1.0
            }
            for (i in 0 until n) cumDistM[i] = shared.m[i].toDouble()
            totalM = shared.lenM.toDouble()
            stops = shared.stops.map { GpxStop(it.id, it.name.takeIf { s -> s.isNotEmpty() }, it.lat, it.lon, it.alongM.toDouble(), it.offM.toDouble()) }
        } else {
            segScale = null
            totalM = acc
            stops = GpxStops.build(track.points, cumDistM, track.waypoints)
        }
        follow = GpxStops.Follow(stops)
        hasElevation = elevCount >= (n / 2).coerceAtLeast(2)
        totalAscentM = asc
        // Snap each OSRM maneuver to the nearest track point so cues can be ordered along the ride.
        stepIndex = if (steps.isNullOrEmpty() || n == 0) {
            IntArray(0)
        } else {
            StepPlacer.place(
                n, steps.size, steps.map { it.distanceM }, cumDistM,
            ) { s, i -> haversineM(steps[s].maneuverLat, steps[s].maneuverLon, track.points[i].lat, track.points[i].lon) }
        }
        secondsFrom = steps?.takeIf { it.sumOf { s -> s.durationSec } > 0 && stepIndex.size == it.size }?.let { all ->
            DoubleArray(all.size).also { out ->
                var left = 0.0
                for (i in all.indices.reversed()) { left += all[i].durationSec; out[i] = left }
            }
        }
    }

    /**
     * The router's seconds left from [doneM] on. By the speed of the moment the arrival time jumped at every traffic light and roundabout;
     * the router knows what each stretch takes.
     */
    private fun plannedLeft(doneM: Double): Double {
        val left = (totalM - doneM).coerceAtLeast(0.0)
        if (left <= 0) return 0.0
        val from = secondsFrom ?: return left / CRUISE_MPS
        val all = steps.orEmpty()
        val s = all.indices.lastOrNull { cumDistM[stepIndex[it]] <= doneM } ?: 0
        val a = cumDistM[stepIndex[s]]
        val b = if (s < all.lastIndex) cumDistM[stepIndex[s + 1]] else totalM
        val ridden = if (b - a > 1) ((doneM - a) / (b - a)).coerceIn(0.0, 1.0) else 0.0
        return (from[s] - all[s].durationSec * ridden).coerceAtLeast(0.0)
    }

    enum class TurnDir {
        LEFT, RIGHT, SHARP_LEFT, SHARP_RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT,
        UTURN, ROUNDABOUT, MERGE_LEFT, MERGE_RIGHT, FORK_LEFT, FORK_RIGHT, EXIT_LEFT, EXIT_RIGHT,
        STRAIGHT, ARRIVE, CONTINUE
    }

    data class TurnCue(
        val index: Int,
        val distanceAlongM: Double,
        val distanceFromRiderM: Double,
        val dir: TurnDir,
        val speak: String,
        val shortLabel: String,
        /** Spoken instruction WITHOUT any distance prefix, e.g. "turn right onto Main St". */
        val instr: String = "",
        /** Road you turn onto (OSRM steps only). */
        val roadName: String? = null,
        /** The lanes of the turn, left to right, when the router gives them. */
        val lanes: List<OsrmRouter.Lane>? = null,
        /** [TurnDir.ROUNDABOUT]: where its exit is and which way round, for the icon. */
        internal val round: TurnShape.Round? = null,
        /** [TurnDir.UTURN]: by the right (true) or by the left (false); null when neither the service nor the line tells. */
        val uturnToRight: Boolean? = null,
        /** The same instruction without the road or the places: what is said at the turn itself. */
        val instrNow: String = instr,
        /** What the card says under the distance: the exit and where it goes, or the road. Null: the turn in words. */
        val title: String? = roadName,
        /** An exit or a fork: worth telling well ahead on a motorway. */
        val major: Boolean = false,
        /** Joining a road, or going straight on: told ahead, there is nothing to do at the place itself. */
        val once: Boolean = false,
        /** The turn that comes right after this one, when there is no time to say it apart. */
        val then: Then? = null,
        /** Which route it belongs to, and whether [index] names the turn in it (not so for the bends of a plain GPX). */
        val route: Int = 0,
        val exact: Boolean = false,
    )

    data class Then(val dir: TurnDir, val instr: String, internal val round: TurnShape.Round? = null, val uturnToRight: Boolean? = null)

    data class Progress(
        val nearestIndex: Int,
        val doneM: Double,
        val remainM: Double,
        val offTrackM: Double,
        /** GPS position projected onto the route line (smooth, road-snapped puck). */
        val snapLat: Double,
        val snapLon: Double,
        val nextWaypoint: GpxPoint?,
        /** To the next stop: the road left to its point on the track plus the way off the track to it. */
        val nextWaypointM: Double?,
        val trackBearingDeg: Float,
        val upcomingTurn: TurnCue?,
        /** GPS altitude if available, else track ele at nearest point. */
        val altitudeM: Double?,
        /** Ascent still ahead on the GPX (m), when elevation present. */
        val remainAscentM: Double?,
        /** Approx grade % over the next ~150 m of track. */
        val gradePct: Double?,
        /** Seconds to the end: the router's own time for the road left, or at the pace of the last minute. */
        val etaSec: Long?,
        /** The next stop of the route, in route order; null when none is left. */
        val nextStop: GpxStop? = null,
        /** First point of the track past the rider's position on it ([snapLat], [snapLon]). */
        val aheadIndex: Int = nearestIndex,
    ) {
        /**
         * At the end of the route, and really there: from far away the nearest point of the route can be its end too, and
         * that read as an arrival (the route asked from an old position, or a detour that passes the destination by).
         */
        val atEnd: Boolean get() = remainM < 40.0 && offTrackM <= 80.0
    }

    fun progress(
        lat: Double,
        lon: Double,
        speedMps: Float = 0f,
        gpsAltitudeM: Double? = null,
        units: MapUnits = MapUnits.METRIC,
        nowMs: Long = System.currentTimeMillis(),
    ): Progress? {
        if (track.points.isEmpty()) return null
        val n = track.points.size
        val searchFrom = (cursor - 8).coerceAtLeast(0)
        var bestI = cursor.coerceIn(0, n - 1)
        var bestD = Double.MAX_VALUE
        // Only the road just ahead: looking to the end of the file let the way back of an out-and-back route win
        // (it runs along the same road), and cost a walk of the whole track at every fix.
        val aheadLimit = cumDistM[bestI] + SEARCH_AHEAD_M
        // First, no farther than the rider can have gone since the fix before: what cannot have happened is to be
        // farther along than the distance moved. Any fixed reach lets a jump of that size through near the turn of
        // an out-and-back route. (Agreed with the iPhone app.)
        val moved = if (lastLat.isNaN()) -1.0 else haversineM(lastLat, lastLon, lat, lon)
        if (moved < 0 || moved >= 1.0) { lastLat = lat; lastLon = lon }
        var foundNear = false
        if (moved >= 0) {
            val reach = cumDistM[bestI] + moved + MOVED_MARGIN_M
            var k = searchFrom
            while (k < n && (k <= cursor + 1 || cumDistM[k] <= reach)) {
                val p = track.points[k]
                val d = haversineM(lat, lon, p.lat, p.lon)
                if (d < bestD) { bestD = d; bestI = k }
                k++
            }
            foundNear = bestD <= ON_TRACK_M
        }
        var i = if (foundNear) n else searchFrom
        while (i < n && (i <= bestI + SEARCH_MIN_POINTS || cumDistM[i] <= aheadLimit)) {
            val p = track.points[i]
            val d = haversineM(lat, lon, p.lat, p.lon)
            if (d < bestD) {
                bestD = d
                bestI = i
            }
            // On the road and already well past the nearest point: stop here. Near the turn of an out-and-back
            // route the way back is inside the window too, a few metres to one side, and must not win.
            if (bestD <= ON_TRACK_M && cumDistM[i] - cumDistM[bestI] > PAST_NEAREST_M) break
            i++
        }
        val nowNs = System.nanoTime()
        if (bestD > 80.0 && (lastRescanNs == 0L || nowNs - lastRescanNs > RESCAN_EVERY_NS)) {
            // Far from the road just ahead (a detour, or the ride starts half way): look at the whole track, at
            // most every few seconds, and prefer what lies ahead over a nearer point of a leg already ridden.
            lastRescanNs = nowNs
            var allD = Double.MAX_VALUE; var allI = bestI
            var aheadD = Double.MAX_VALUE
            for (k in track.points.indices) {
                val p = track.points[k]
                val d = haversineM(lat, lon, p.lat, p.lon)
                if (d < allD) { allD = d; allI = k }
                if (k >= searchFrom && d < aheadD) aheadD = d
            }
            if (aheadD <= allD + RESCAN_PREFER_AHEAD_M) {
                // The first pass ahead that comes about as near as the nearest one ahead, not a later one; and of that pass
                // its nearest point. Its first one put a rider half way along a long straight 98 m away from it.
                var found = false
                for (k in searchFrom until n) {
                    val p = track.points[k]
                    val d = haversineM(lat, lon, p.lat, p.lon)
                    if (d <= aheadD + 30.0) { if (!found || d < bestD) { bestI = k; bestD = d }; found = true }
                    else if (found) break
                }
            } else {
                bestI = allI; bestD = allD
            }
        } else if (bestI < cursor) {
            val backM = cumDistM[cursor] - cumDistM[bestI]
            if (backM > 40.0) bestI = cursor
        }
        cursor = bestI
        // Project onto the adjacent segments so the puck slides along the road (no hopping
        // between sparse points, no phantom "ahead/behind" jumps).
        val snap = snapToRoute(lat, lon, bestI)
        val offTrack = snap.dist
        // On a received route the metres between two points of the line are those of the creator's track.
        val scale = segScale?.let { sc -> sc.getOrNull(if (snap.along >= 0) bestI else bestI - 1) } ?: 1.0
        val done = (cumDistM[bestI] + snap.along * scale).coerceIn(0.0, totalM)
        val remain = (totalM - done).coerceAtLeast(0.0)
        val bearing = bearingAt(bestI)
        // A stop is left behind only from the road itself: on the way to the route its nearest point can be half way, or
        // the end, and the stops before it were lost for the whole ride.
        val passedTo = if (offTrack <= 80.0) done else 0.0
        if (stops.isNotEmpty()) stopEvents.addAll(follow.update(passedTo) { s -> haversineM(lat, lon, s.lat, s.lon) })
        val nextStop = follow.next
        // Away from the route the road left to the stop means nothing (0 m for one before the nearest point): straight there.
        val nextStopM = if (offTrack <= 80.0) follow.distanceToNext(done) else nextStop?.let { haversineM(lat, lon, it.lat, it.lon) }
        val turn = upcomingTurn(bestI, units = units, fromM = done)
        val alt = gpsAltitudeM ?: track.points[bestI].ele
        val remainAsc = if (hasElevation) (totalAscentM - cumAscentM[bestI]).coerceAtLeast(0.0) else null
        val grade = gradeAhead(bestI, 150.0)
        val planned = plannedLeft(done)
        pace.fix(paceMark, nowMs, planned, speedMps, onRoute = offTrack <= 60.0)
        val eta = pace.real(planned).roundToLong()
        return Progress(
            bestI, done, remain, offTrack,
            snap.lat, snap.lon,
            nextStop?.let { GpxPoint(it.lat, it.lon, null, it.name) }, nextStopM, bearing, turn,
            alt, remainAsc, grade, eta,
            nextStop = nextStop,
            aheadIndex = if (snap.along >= 0) bestI + 1 else bestI,
        )
    }

    private class Snap(val lat: Double, val lon: Double, val dist: Double, val along: Double)

    /** Project (lat,lon) onto the nearest of the two segments touching point [i]. */
    private fun snapToRoute(lat: Double, lon: Double, i: Int): Snap {
        var best = Snap(track.points[i].lat, track.points[i].lon, Double.MAX_VALUE, 0.0)
        if (track.points.size < 2) {
            return Snap(track.points[i].lat, track.points[i].lon, 0.0, 0.0)
        }
        // The same point twice in a row (the routers do it where two stretches meet) is no segment: the next one along.
        val before = (i - 1 downTo 0).firstOrNull { cumDistM[i] - cumDistM[it] > 0.5 }
        val after = (i + 1..track.points.lastIndex).firstOrNull { cumDistM[it] - cumDistM[i] > 0.5 }
        for ((ai, bi) in listOf(before to i, i to after)) {
            if (ai == null || bi == null) continue
            val a = track.points[ai]
            val b = track.points[bi]
            val mLat = 111_320.0
            val mLon = 111_320.0 * cos(Math.toRadians(a.lat))
            val bx = (b.lon - a.lon) * mLon
            val by = (b.lat - a.lat) * mLat
            val px = (lon - a.lon) * mLon
            val py = (lat - a.lat) * mLat
            val segLen2 = bx * bx + by * by
            val t = if (segLen2 <= 0.0) 0.0 else ((px * bx + py * by) / segLen2).coerceIn(0.0, 1.0)
            val projx = t * bx
            val projy = t * by
            val dist = hypot(px - projx, py - projy)
            if (dist < best.dist) {
                val plon = a.lon + projx / mLon
                val plat = a.lat + projy / mLat
                // Along-track offset from point [i] to the projection (signed for the i→i+1 leg).
                val along = if (ai == i) t * sqrt(segLen2)
                else -(1.0 - t) * sqrt(segLen2)
                best = Snap(plat, plon, dist, along)
            }
        }
        return best
    }

    /**
     * The line still to ride: from the rider's position on the road, not from the nearest point of the track, so nothing
     * is drawn behind. The ridden part is not drawn at all (3.2, as on the iPhone).
     */
    fun pointsAhead(p: Progress): List<GpxPoint> =
        if (track.points.isEmpty()) emptyList()
        else listOf(GpxPoint(p.snapLat, p.snapLon)) + track.points.subList(p.aheadIndex.coerceIn(0, track.points.size), track.points.size)

    fun pointsRemain(index: Int): List<GpxPoint> =
        if (track.points.isEmpty()) emptyList()
        else track.points.subList(index.coerceIn(0, track.points.size - 1), track.points.size)

    fun upcomingTurn(
        fromIndex: Int,
        lookAheadM: Double = 900.0,
        minTurnDeg: Float = 38f,
        units: MapUnits = MapUnits.METRIC,
        /** Metres ridden, when known: counted from the point of the track nearest to the rider, the turn came nearer in jumps. */
        fromM: Double? = null,
    ): TurnCue? {
        val stepCue = if (!steps.isNullOrEmpty()) stepCue(fromIndex, units, fromM) else null
        if (stepCue != null) return stepCue
        if (steps != null && steps.isNotEmpty()) return null // OSRM route: don't fake geometry turns
        if (fromIndex >= track.points.lastIndex) return null
        val startDist = cumDistM.getOrElse(fromIndex) { 0.0 }
        val endDist = startDist + lookAheadM
        var i = fromIndex
        var prevBrng = bearingAt(fromIndex)
        var lastSampleDist = startDist
        while (i < track.points.lastIndex && cumDistM[i] <= endDist) {
            i++
            val d = cumDistM[i]
            if (d - lastSampleDist < 40.0 && i < track.points.lastIndex) continue
            lastSampleDist = d
            val brng = bearingAt(i.coerceAtMost(track.points.lastIndex - 1))
            val delta = normalizeDelta(brng - prevBrng)
            if (abs(delta) >= minTurnDeg) {
                val dir = when {
                    delta > 100 -> TurnDir.SHARP_RIGHT
                    delta < -100 -> TurnDir.SHARP_LEFT
                    delta > 0 -> TurnDir.RIGHT
                    else -> TurnDir.LEFT
                }
                val distFromRider = (d - (fromM ?: startDist)).coerceAtLeast(0.0)
                val distLabel = formatDistance(distFromRider, units)
                val phrases = MapPhrases.current()
                val dirWord = phrases.bendWord(dir)
                val short = phrases.bendLabel(dir)
                return TurnCue(
                    index = i,
                    distanceAlongM = d,
                    distanceFromRiderM = distFromRider,
                    dir = dir,
                    speak = phrases.inDistance(distLabel, dirWord),
                    shortLabel = "$short · $distLabel",
                    instr = dirWord,
                    route = routeId,
                )
            }
            prevBrng = brng
        }
        return null
    }

    /** Metres of the route of the turns that are announced. Empty when the route came without its turns. */
    fun turnAlongs(): List<Double> = steps.orEmpty().mapIndexedNotNull { i, s ->
        cumDistM.getOrNull(stepIndex[i])?.takeIf {
            s.maneuverType != "depart" && s.maneuverType != "arrive" && isDecision(s.maneuverType, s.modifier) &&
                dirFor(s.maneuverType, s.modifier) !in setOf(TurnDir.STRAIGHT, TurnDir.CONTINUE)
        }
    }

    private val rounds = HashMap<Int, TurnShape.Round>()

    /** The roundabout of step [s]: the ring goes from its own point to that of the next step. Worked out once. */
    private fun roundAt(s: Int): TurnShape.Round = rounds.getOrPut(s) {
        val all = steps.orEmpty()
        if (all[s].maneuverType.equals("roundabout turn", ignoreCase = true)) TurnShape.small(all[s].modifier)
        else TurnShape.round(
            track.points, cumDistM, stepIndex[s],
            leave = if (s + 1 <= all.lastIndex && all[s + 1].maneuverType != "arrive") stepIndex[s + 1] else null,
            before = if (s > 0) stepIndex[s - 1] else 0,
            after = if (s + 2 <= all.lastIndex) stepIndex[s + 2] else track.points.lastIndex,
        )
    }

    /** Which way the route's roundabouts go round, from those that show it: for the ones too small to tell. */
    private val wayRound: Boolean? by lazy {
        val seen = steps.orEmpty().indices.filter { steps?.get(it)?.maneuverType?.lowercase() in RINGS }.mapNotNull { roundAt(it).clockwise }
        if (seen.isEmpty()) null else seen.count { it } * 2 > seen.size
    }

    /** Next OSRM maneuver ahead of [fromIndex], with real street name + lanes. */
    private fun stepCue(fromIndex: Int, units: MapUnits, fromM: Double?): TurnCue? {
        val steps = steps ?: return null
        if (steps.isEmpty() || stepIndex.isEmpty()) return null
        val startDist = fromM ?: cumDistM.getOrElse(fromIndex) { 0.0 }
        for (s in steps.indices) {
            val type = steps[s].maneuverType
            if (type == "depart") continue
            // Not a decision for the rider (the street changes its name, "continue straight"...): no banner, no voice.
            if (!isDecision(type, steps[s].modifier)) continue
            val idx = stepIndex[s]
            // Allow a small tolerance so a maneuver just behind the snapped point still shows.
            if (idx < fromIndex - 1) continue
            val dist = (cumDistM.getOrElse(idx) { startDist } - startDist)
            if (dist < -15.0) continue
            val step = steps[s]
            if (type == "arrive") {
                // Arrival is handled by the destination logic; skip as a turn banner.
                if (dist <= 25.0) continue else return null
            }
            val dir = dirFor(type, step.modifier, step.sign)
            val distFromRider = dist.coerceAtLeast(0.0)
            val distLabel = formatDistance(distFromRider, units)
            val road = roadOf(step)
            val sign = signOf(s)
            val instr = instruction(type, step.modifier, road, step.exit, sign)
            return TurnCue(
                index = idx,
                distanceAlongM = cumDistM.getOrElse(idx) { startDist },
                distanceFromRiderM = distFromRider,
                dir = dir,
                speak = MapPhrases.current().inDistance(distLabel, instr),
                shortLabel = buildString {
                    append(arrowFor(dir))
                    if (road != null) append(" ").append(road)
                    append(" · ").append(distLabel)
                },
                roadName = road,
                lanes = step.lanes,
                instr = instr,
                round = ringOf(s, dir),
                uturnToRight = uturnOf(s, dir),
                instrNow = instruction(type, step.modifier, null, step.exit, step.sign?.numberOnly()),
                title = titleOf(step, sign) ?: road,
                major = isExit(type, step.sign) || type == "fork",
                once = dir in ONCE,
                then = thenAfter(s),
                route = routeId,
                exact = true,
            )
        }
        return null
    }

    /** The sign of step [s], with the road the route takes first: "A5, A51" stands over the ramp to both. */
    private fun signOf(s: Int): RoadSign? {
        val all = steps.orEmpty()
        val sign = all[s].sign ?: return null
        if (sign.refs.size < 2) return sign
        fun plain(ref: String?) = ref?.filter { it.isLetterOrDigit() }?.uppercase()
        for (n in s..minOf(s + 4, all.lastIndex)) {
            val mine = sign.refs.firstOrNull { plain(it) == plain(all[n].ref) } ?: continue
            return sign.copy(refs = listOf(mine) + (sign.refs - mine))
        }
        return sign
    }

    private fun ringOf(s: Int, dir: TurnDir): TurnShape.Round? =
        if (dir == TurnDir.ROUNDABOUT) roundAt(s).let { it.copy(clockwise = it.clockwise ?: wayRound) } else null

    private fun uturnOf(s: Int, dir: TurnDir): Boolean? =
        if (dir == TurnDir.UTURN) steps.orEmpty()[s].uturnToRight ?: TurnShape.uturnToRight(track.points, cumDistM, stepIndex[s]) ?: wayRound else null

    /** The turn after step [s], when it comes so soon that there is no time to say it apart. */
    private fun thenAfter(s: Int): Then? {
        val all = steps.orEmpty()
        for (n in s + 1..all.lastIndex) {
            val next = all[n]
            val gap = cumDistM[stepIndex[n]] - cumDistM[stepIndex[s]]
            val seconds = secondsFrom?.let { it[s] - it[n] } ?: (gap / THEN_MPS)
            if (gap > THEN_MAX_M || (gap > THEN_MIN_M && seconds >= THEN_S) || next.maneuverType == "arrive") return null
            if (next.maneuverType == "depart" || next.maneuverType == "merge" || !isDecision(next.maneuverType, next.modifier)) continue
            val dir = dirFor(next.maneuverType, next.modifier, next.sign)
            if (dir == TurnDir.STRAIGHT || dir == TurnDir.CONTINUE) continue
            return Then(dir, instruction(if (next.maneuverType == "end of road") "turn" else next.maneuverType, next.modifier, null, next.exit, next.sign?.numberOnly()), ringOf(n, dir), uturnOf(n, dir))
        }
        return null
    }

    /** On a motorway the number of the road, which is what its signs say; in town the name of the street. */
    private fun roadOf(step: OsrmRouter.RouteStep): String? {
        val name = step.roadName.takeIf { it.isNotBlank() }
        return if (step.maneuverType in BY_NUMBER) step.ref ?: name else name ?: step.ref
    }

    /** What the card says of an exit or a signed junction: "Exit 21 · Terrassa". */
    private fun titleOf(step: OsrmRouter.RouteStep, sign: RoadSign?): String? {
        val to = sign?.towards.orEmpty()
        return if (isExit(step.maneuverType, step.sign)) (listOf(MapPhrases.current().exitTitle(step.sign?.number)) + to.ifEmpty { listOfNotNull(roadOf(step)) }).joinToString(" · ")
        else to.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun gradeAhead(fromIndex: Int, windowM: Double): Double? {
        if (!hasElevation) return null
        val start = cumDistM.getOrElse(fromIndex) { 0.0 }
        val e0 = track.points[fromIndex].ele ?: return null
        var i = fromIndex
        while (i < track.points.lastIndex && cumDistM[i] - start < windowM) i++
        val e1 = track.points[i].ele ?: return null
        val dist = (cumDistM[i] - start).coerceAtLeast(1.0)
        return ((e1 - e0) / dist) * 100.0
    }

    private fun bearingAt(index: Int): Float {
        val i = index.coerceIn(0, (track.points.size - 2).coerceAtLeast(0))
        if (track.points.size < 2) return 0f
        val a = track.points[i]
        val b = track.points[(i + 1).coerceAtMost(track.points.lastIndex)]
        return bearingDeg(a.lat, a.lon, b.lat, b.lon)
    }

    companion object {
        /** Steps that enter a roundabout and draw it on the line. */
        private val RINGS = setOf("roundabout", "rotary")
        /** Steps of a motorway, known by its number. */
        private val ONCE = setOf(TurnDir.MERGE_LEFT, TurnDir.MERGE_RIGHT, TurnDir.STRAIGHT, TurnDir.CONTINUE)
        private val BY_NUMBER = setOf("merge", "on ramp", "off ramp", "fork")
        /** A turn this near after another is said with it (m). */
        /** Less than 10 s from one turn to the next, by the router's times: both are said at once. The same as on the iPhone. */
        private const val THEN_S = 10.0
        private const val THEN_MIN_M = 120.0
        private const val THEN_MAX_M = 400.0
        private const val THEN_MPS = 15.0
        /** With no time from the router, a usual pace; what this ride really takes comes from [RidePace]. */
        private const val CRUISE_MPS = 50.0 / 3.6
        private val routes = java.util.concurrent.atomic.AtomicInteger()

        /** A way out of the road one is on. The router calls some of them forks, but the sign gives the number of an exit. */
        fun isExit(type: String, sign: RoadSign?): Boolean = type.equals("off ramp", ignoreCase = true) || sign?.number != null

        fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371000.0
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) + cos(p1) * cos(p2) * sin(dLon / 2).pow(2)
            return 2 * r * asin(min(1.0, sqrt(a)))
        }

        fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dLon = Math.toRadians(lon2 - lon1)
            val y = sin(dLon) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dLon)
            val brng = Math.toDegrees(atan2(y, x))
            return ((brng + 360.0) % 360.0).toFloat()
        }

        fun normalizeDelta(deg: Float): Float {
            var d = deg
            while (d > 180f) d -= 360f
            while (d < -180f) d += 360f
            return d
        }

        /**
         * Which way to turn (relative to [headingDeg]) to face [targetBearingDeg].
         * Used off-road: point the rider at the nearest route snap until they're back on it.
         */
        fun dirToFace(headingDeg: Float, targetBearingDeg: Float): TurnDir {
            val d = normalizeDelta(targetBearingDeg - headingDeg)
            return when {
                d > 150f || d < -150f -> TurnDir.UTURN
                d > 100f -> TurnDir.SHARP_RIGHT
                d < -100f -> TurnDir.SHARP_LEFT
                d > 35f -> TurnDir.RIGHT
                d < -35f -> TurnDir.LEFT
                d > 15f -> TurnDir.SLIGHT_RIGHT
                d < -15f -> TurnDir.SLIGHT_LEFT
                else -> TurnDir.STRAIGHT
            }
        }

        /** Short HUD label while walking/riding back onto the route. */
        fun joinRouteWord(dir: TurnDir): String = MapPhrases.current().joinRouteWord(dir)

        /** Spoken cue while off the road / joining the route. */
        fun joinRouteSpeak(dir: TurnDir): String = MapPhrases.current().joinRouteSpeak(dir)

        /** Off-route distance above which we guide by compass toward the snap point. */
        const val OFF_ROUTE_GUIDE_M = 40.0
        /** How far ahead of the last position the track is searched at each fix (m), and at least this many points. */
        const val SEARCH_AHEAD_M = 800.0
        const val SEARCH_MIN_POINTS = 30
        /** Within this of the track the rider is on it (m); this far past the nearest point, the search ends (m). */
        const val ON_TRACK_M = 60.0
        const val PAST_NEAREST_M = 200.0
        /** Added to the distance moved since the last fix when looking for the place on the track (m). */
        const val MOVED_MARGIN_M = 20.0
        /** Far from the road ahead, the whole track is searched at most this often. */
        const val RESCAN_EVERY_NS = 3_000_000_000L
        /** A point ahead wins over a nearer one behind unless it is this much farther (m). */
        const val RESCAN_PREFER_AHEAD_M = 150.0

        /** Map an OSRM maneuver type+modifier to our turn direction (for icon + arrow). */
        /**
         * Whether a routing step asks the rider to do something. The router also lists steps where there is nothing to
         * do: the street changes its name, a note, a lane hint, "continue straight", and leaving a roundabout (its
         * entry already says which exit). Announcing those made a 5 km city route talk all the time (9 Dec 2026).
         */
        fun isDecision(type: String, modifier: String?): Boolean {
            val m = modifier?.lowercase().orEmpty()
            val straight = m.isEmpty() || m == "straight"
            return when (type.lowercase()) {
                "new name", "notification", "use lane", "exit roundabout", "exit rotary" -> false
                "continue", "turn" -> !straight
                else -> true
            }
        }

        fun dirFor(type: String, modifier: String?, sign: RoadSign? = null): TurnDir {
            val m = modifier?.lowercase()
            // Leaving a road that goes on, or getting onto one: a real turn keeps its own arrow.
            val aside = m == null || m == "straight" || m.startsWith("slight")
            if (isExit(type, sign) || (type.equals("on ramp", ignoreCase = true) && m != null && m.startsWith("slight"))) {
                if (aside || type == "fork") return if (m?.contains("left") == true) TurnDir.EXIT_LEFT else TurnDir.EXIT_RIGHT
            }
            return when (type.lowercase()) {
                "roundabout", "rotary", "roundabout turn", "exit roundabout", "exit rotary" ->
                    TurnDir.ROUNDABOUT
                // Without a side: one comes in from the right, as where people drive on the right.
                "merge" -> if (m?.contains("right") == true) TurnDir.MERGE_RIGHT else TurnDir.MERGE_LEFT
                "fork" -> if (m?.contains("left") == true) TurnDir.FORK_LEFT else TurnDir.FORK_RIGHT
                "arrive" -> TurnDir.ARRIVE
                else -> when (m) {
                    "uturn" -> TurnDir.UTURN
                    "sharp left" -> TurnDir.SHARP_LEFT
                    "sharp right" -> TurnDir.SHARP_RIGHT
                    "slight left" -> TurnDir.SLIGHT_LEFT
                    "slight right" -> TurnDir.SLIGHT_RIGHT
                    "left" -> TurnDir.LEFT
                    "right" -> TurnDir.RIGHT
                    "straight" -> TurnDir.STRAIGHT
                    else -> TurnDir.CONTINUE
                }
            }
        }

        fun instruction(type: String, modifier: String?, road: String?, exit: Int?, sign: RoadSign? = null): String {
            // A street that turns keeping its name is a "continue left": it was read "go straight on" beside an arrow to the left.
            val kind = if (!type.equals("continue", ignoreCase = true) || !isDecision(type, modifier)) type
                else if (modifier.orEmpty().startsWith("slight", ignoreCase = true)) "fork" else "turn"
            return MapPhrases.current().instruction(kind, modifier, road, exit, sign)
        }

        fun arrowFor(dir: TurnDir): String = when (dir) {
            TurnDir.LEFT -> "←"
            TurnDir.RIGHT -> "→"
            TurnDir.SHARP_LEFT -> "↰"
            TurnDir.SHARP_RIGHT -> "↱"
            TurnDir.SLIGHT_LEFT -> "↖"
            TurnDir.SLIGHT_RIGHT -> "↗"
            TurnDir.UTURN -> "⤺"
            TurnDir.ROUNDABOUT -> "↻"
            TurnDir.MERGE_LEFT -> "⇜"
            TurnDir.MERGE_RIGHT -> "⇝"
            TurnDir.FORK_LEFT -> "⋔"
            TurnDir.FORK_RIGHT -> "⋔"
            TurnDir.EXIT_LEFT -> "↖"
            TurnDir.EXIT_RIGHT -> "↗"
            TurnDir.STRAIGHT, TurnDir.CONTINUE -> "↑"
            TurnDir.ARRIVE -> "◉"
        }

        /** The lanes are drawn from this near on, as on the iPhone. */
        private const val LANES_WITHIN_M = 1_000.0

        /** The lanes worth drawing, or null: two to eight, the turn near, and some of them good for it and others not. */
        fun lanesToShow(turn: TurnCue): List<OsrmRouter.Lane>? = turn.lanes?.takeIf { l ->
            turn.distanceFromRiderM <= LANES_WITHIN_M && l.size in 2..8 && l.any { it.valid } && l.any { !it.valid }
        }

        /** What a lane's arrow on the road means ("slight left"); null for a lane with none painted. */
        fun laneDir(indication: String): TurnDir? = when (val i = indication.lowercase()) {
            "", "none" -> null
            "uturn" -> TurnDir.UTURN
            else -> dirFor("turn", i).takeIf { it != TurnDir.CONTINUE }
        }

        fun formatKm(metres: Double): String = formatDistance(metres, MapUnits.METRIC)

        fun formatDistance(metres: Double, units: MapUnits): String = when (units) {
            MapUnits.METRIC ->
                if (metres >= 1000) String.format("%.1f km", metres / 1000.0)
                else String.format("%.0f m", metres)
            MapUnits.IMPERIAL -> {
                val miles = metres / 1609.344
                if (miles >= 0.1) String.format("%.1f mi", miles)
                else String.format("%.0f ft", metres * 3.28084)
            }
        }

        /**
         * Distance rounded to a natural spoken value ("in 300 meters", "in 1000 feet",
         * "in 1.2 kilometers") — like Google/Waze, so the pre-turn cue reads cleanly.
         */
        fun roundedSpokenDistance(metres: Double, units: MapUnits): String = when (units) {
            MapUnits.IMPERIAL -> {
                val miles = metres / 1609.344
                if (miles >= 0.2) MapPhrases.current().miles(miles)
                else MapPhrases.current().feet(nearest(metres * 3.28084))
            }
            MapUnits.METRIC -> {
                if (metres >= 950) MapPhrases.current().kilometers(metres / 1000.0)
                else MapPhrases.current().meters(nearest(metres))
            }
        }

        /** To the nearest 50, and from 300 on to the nearest 100. It was always rounded up: 560 m was "in 700 metres". */
        private fun nearest(v: Double): Int = (if (v < 275) Math.round(v / 50) * 50 else Math.round(v / 100) * 100).toInt().coerceAtLeast(50)

        fun formatSpeed(speedKmh: Float, units: MapUnits): String = when (units) {
            MapUnits.METRIC -> String.format("%.0f", speedKmh)
            MapUnits.IMPERIAL -> String.format("%.0f", speedKmh * 0.621371f)
        }

        fun speedUnitLabel(units: MapUnits): String = when (units) {
            MapUnits.METRIC -> "km/h"
            MapUnits.IMPERIAL -> "mph"
        }

        fun formatAltitude(metres: Double, units: MapUnits): String = when (units) {
            MapUnits.METRIC -> "${metres.roundToInt()}"
            MapUnits.IMPERIAL -> "${(metres * 3.28084).roundToInt()}"
        }

        fun formatAscent(metres: Double, units: MapUnits): String = when (units) {
            MapUnits.METRIC -> "↑${metres.roundToInt()}"
            MapUnits.IMPERIAL -> "↑${(metres * 3.28084).roundToInt()}"
        }

        /** Seconds a whole route takes, from the router's own ([RoutePlan] gives 0 when it has none). */
        fun tripSeconds(distanceM: Double, durationSec: Double): Long =
            RidePace.ride.real(if (durationSec > 0) durationSec else distanceM / CRUISE_MPS).roundToLong()

        fun formatEta(sec: Long?): String {
            if (sec == null) return "—"
            val m = sec / 60
            return when {
                m < 60 -> "${m}m"
                else -> String.format("%dh%02dm", m / 60, m % 60)
            }
        }

        fun formatArrival(etaSec: Long?): String {
            if (etaSec == null) return "—"
            val cal = java.util.Calendar.getInstance()
            cal.add(java.util.Calendar.SECOND, etaSec.toInt().coerceAtMost(48 * 3600))
            return String.format("%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
        }

        /**
         * Compact status line under the big dash widgets.
         * Remaining distance lives in the LEFT metric — do not repeat "left X km" here.
         */
        fun formatHud(
            speedKmh: Float,
            avgKmh: Float,
            p: Progress?,
            totalM: Double,
            units: MapUnits = MapUnits.METRIC,
            showNextStop: Boolean = true,
        ): String {
            if (p == null) return ""
            val tot = formatDistance(totalM, units)
            val ph = MapPhrases.current()
            val off = if (p.offTrackM > 40) "${ph.off} ${formatDistance(p.offTrackM, units)}" else ""
            val grade = p.gradePct?.let { g ->
                if (abs(g) >= 2) String.format("%+d%%", g.roundToInt()) else ""
            } ?: ""
            val avg = if (avgKmh >= 1f) "${ph.avg} ${formatSpeed(avgKmh, units)}" else ""
            val wpt = if (showNextStop) {
                p.nextWaypoint?.let { w ->
                    val n = w.name?.takeIf { it.isNotBlank() } ?: ph.waypointShort
                    val d = p.nextWaypointM?.let { formatDistance(it, units) } ?: ""
                    // "Next stop: name · distance", the distance by the road (and the way off it for one apart).
                    "${ph.nextStop}: $n · $d"
                } ?: ""
            } else ""
            return listOfNotNull(
                "${ph.route} · $tot".takeIf { totalM > 0 },
                off.takeIf { it.isNotEmpty() },
                grade.takeIf { it.isNotEmpty() },
                avg.takeIf { it.isNotEmpty() },
                wpt.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
        }

        /**
         * Zoom (256 px tiles) of the map on the bike's dash: 450 m of road across the dash up to 20 km/h, 1,800 m from
         * 110 km/h, growing evenly in between, as the iPhone app does. With the phone's ladder the dash showed two
         * kilometres across at 43 km/h and the rider's own street was a hair (seen on 15 Dec 2026).
         */
        fun dashZoom(speedKmh: Float, lat: Double, widthPx: Int = 800): Double {
            val share = ((speedKmh - 20f) / 90f).coerceIn(0f, 1f).toDouble()
            return zoomAcross(450.0 * Math.pow(4.0, share), lat, widthPx)
        }

        /**
         * On the way to a turn the map comes closer, down to the zoom of low speed, with the turn always in sight: the way to
         * it and a third more have to fit in the [aheadPx] in front of the rider. At 110 km/h an exit was a hair in a map of two
         * kilometres. By the width of the dash, as first tried, the turn was off the top of a low one until 100 m before it.
         */
        fun turnZoom(speedZoom: Double, turnM: Double?, lat: Double, aheadPx: Int, widthPx: Int = 800): Double =
            if (turnM == null || !turnM.isFinite() || turnM < 0 || aheadPx <= 0) speedZoom
            else maxOf(speedZoom, minOf(dashZoom(0f, lat, widthPx), zoomAcross(maxOf(1.0, turnM) * 1.33, lat, aheadPx)))

        private fun zoomAcross(meters: Double, lat: Double, widthPx: Int): Double =
            Math.log(156_543.034 * Math.cos(Math.toRadians(lat)) / (meters / widthPx.coerceAtLeast(1))) / Math.log(2.0)

        /**
         * The dash zoom in a group ride: [speedZoom] opened until the [nearest] three riders within [GROUP_REACH_M] fit in
         * the [shortPx] (short side) of the map, and never further than the zoom of 110 km/h, where a street still reads.
         * With the zoom of the speed alone a mate 200 m away was already off the map (seen on 15 Dec 2026).
         */
        fun groupZoom(speedZoom: Double, lat: Double, shortPx: Int, nearest: List<Double>): Double {
            val far = nearest.filter { it <= GROUP_REACH_M }.sorted().take(3).lastOrNull() ?: return speedZoom
            if (shortPx <= 0) return speedZoom
            val perPixel = far / (shortPx * 0.4)
            val fits = Math.log(156_543.034 * Math.cos(Math.toRadians(lat)) / perPixel.coerceAtLeast(0.01)) / Math.log(2.0)
            return minOf(speedZoom, maxOf(fits, dashZoom(110f, lat)))
        }

        private const val GROUP_REACH_M = 800.0

        /** Map zoom hint from speed. */
        /** Tighter follow zoom (closer at town speeds, still readable on highway). */
        fun zoomForSpeedKmh(speedKmh: Float): Double = when {
            speedKmh < 8f -> 17.8
            speedKmh < 20f -> 17.0
            speedKmh < 35f -> 16.2
            speedKmh < 55f -> 15.4
            speedKmh < 80f -> 14.6
            speedKmh < 110f -> 13.8
            else -> 13.0
        }
    }
}

/** Rolling ride averages for the average-speed HUD. */
class GpxRideStats {
    private var movingDistM = 0.0
    private var movingTimeMs = 0L
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastMs: Long = 0L

    fun onLocation(lat: Double, lon: Double, speedMps: Float, nowMs: Long = System.currentTimeMillis()) {
        val prevLat = lastLat
        val prevLon = lastLon
        val prevMs = lastMs
        lastLat = lat
        lastLon = lon
        lastMs = nowMs
        if (prevLat == null || prevLon == null || prevMs == 0L) return
        val dt = nowMs - prevMs
        if (dt <= 0L || dt > 10_000L) return
        if (speedMps < 1.0f) return // stopped — don't dilute average
        val d = GpxNav.haversineM(prevLat, prevLon, lat, lon)
        if (d > 80) return // GPS jump
        movingDistM += d
        movingTimeMs += dt
    }

    /** Average moving speed km/h. */
    fun avgKmh(): Float {
        if (movingTimeMs < 5_000L) return 0f
        val mps = movingDistM / (movingTimeMs / 1000.0)
        return (mps * 3.6).toFloat()
    }
}
