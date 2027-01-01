// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Road-snapped navigate-to via the public OSRM demo server (driving profile).
 * Needs phone internet before / during link. Offline GraphHopper packs replace this when installed.
 *
 * Note: the public demo has no avoid-tolls / avoid-highway flags — those go through [OrsRouter].
 */
object OsrmRouter {
    /** One turn lane: which turns it allows + whether it's usable here. [wanted]: which of them is the one to follow, when it is known. */
    data class Lane(val valid: Boolean, val indications: List<String>, val wanted: String? = null)

    /** A single guidance step: the maneuver to take and the road you travel afterwards. */
    data class RouteStep(
        val maneuverType: String,
        val modifier: String?,
        val roadName: String,
        val maneuverLat: Double,
        val maneuverLon: Double,
        val distanceM: Double,
        val exit: Int?,
        val lanes: List<Lane>?,
        /** A U-turn by the right (true) or by the left (false), when the service says it. */
        val uturnToRight: Boolean? = null,
        /** What the sign over the exit or the junction says, when there is one. */
        val sign: RoadSign? = null,
        /** The number of the road after it ("AP-7"): shorter than its name, and what the signs of a motorway say. */
        val ref: String? = null,
        /** The router's time for this stretch (s); 0 when it does not say. */
        val durationSec: Double = 0.0,
    )

    /** What there is on a route right now ([RoadNotices]). */
    data class Notices(
        /** Closures, works, accidents and jams on the way, in order. */
        val events: List<RoadEventAhead> = emptyList(),
        /** The closed road that this route goes around. */
        val avoided: RoadEventAhead? = null,
    )

    data class Route(
        val points: List<GpxPoint>,
        val distanceM: Double,
        val durationSec: Double,
        val steps: List<RouteStep> = emptyList(),
        /** Chip label: Fast / Fun / Alt / Circuit. */
        val label: String = "",
        /** Not a road: the straight line shown when no router answered. */
        val straight: Boolean = false,
        /** Null when nobody has looked at it. */
        val notices: Notices? = null,
    ) {
        fun withLabel(label: String): Route = copy(label = label)
    }

    fun routeAsync(
        fromLat: Double,
        fromLon: Double,
        toLat: Double,
        toLon: Double,
        onResult: (Route) -> Unit,
        onError: (String) -> Unit,
    ) {
        thread(name = "osrm") {
            val result = try {
                route(fromLat, fromLon, toLat, toLon)
            } catch (e: Throwable) {   // an odd answer (bad JSON, empty list...) must not end the app
                onError(e.message ?: "Routing failed")
                return@thread
            }
            onResult(result)
        }
    }

    fun route(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Route =
        routes(fromLat, fromLon, toLat, toLon, alternatives = 0).first()

    /**
     * One or several road routes through optional [vias] (lon/lat pairs between start and end).
     * [alternatives] is the OSRM count of *extra* options (3 → up to 4 total).
     */
    fun routes(
        fromLat: Double,
        fromLon: Double,
        toLat: Double,
        toLon: Double,
        alternatives: Int = 3,
        vias: List<FunRoutePlanner.LatLon> = emptyList(),
        label: String = "",
        heading: Float? = null,
    ): List<Route> {
        val coords = buildString {
            append("$fromLon,$fromLat")
            for (v in vias) append(";${v.lon},${v.lat}")
            append(";$toLon,$toLat")
        }
        val altCount = alternatives.coerceIn(0, 4)
        // annotations=true balloons the JSON on long trips and often times out the public demo.
        val baseQuery = "?overview=full&geometries=geojson&steps=true"
        // Riding: the way the bike faces, so that a new route goes on from there and does not begin with a U-turn or on the
        // other carriageway. Only the first point has one.
        val facing = heading?.let { "&bearings=${it.toInt().mod(360)},$HEADING_TOLERANCE" + ";".repeat(vias.size + 1) }.orEmpty()
        // Public OSRM demo server: keep requests spaced out so we stay a courteous guest.
        AppHttp.throttle("router.project-osrm.org", 600)
        AppHttp.ensureCellularUplink()
        if (!AppHttp.hasInternetPin()) {
            LogBus.log("[route] OSRM: no cellular/internet pin — request may fail on bike Wi‑Fi")
        }
        fun fetch(altParam: String, simplified: Boolean, facing: String = ""): List<Route> {
            // Long trips: full overview+steps often times out or exceeds body size on the public demo.
            val query = if (simplified) {
                "?overview=simplified&geometries=geojson&steps=false"
            } else {
                baseQuery
            }
            val url = "https://router.project-osrm.org/route/v1/driving/$coords$query$altParam$facing"
            val root = JSONObject(
                AppHttp.getText(
                    url,
                    connectTimeoutMs = 25_000,
                    readTimeoutMs = if (simplified) 45_000 else 60_000,
                    maxBytes = AppHttp.MAX_ROUTE_BYTES,
                ),
            )
            if (root.optString("code") != "Ok") {
                error(root.optString("message", root.optString("code", "No route")))
            }
            val routes = root.getJSONArray("routes")
            if (routes.length() == 0) error("No route")
            val out = ArrayList<Route>(routes.length())
            for (i in 0 until routes.length()) {
                runCatching { parseRoute(routes.getJSONObject(i), label) }.getOrNull()?.let { out.add(it) }
            }
            if (out.isEmpty()) error("Route too short")
            return out
        }
        val altParam = if (altCount <= 0) "&alternatives=false" else "&alternatives=$altCount"
        if (facing.isNotEmpty()) {
            // No road that way within reach (a car park, a poor fix): asked again without it.
            runCatching { return fetch(altParam, simplified = false, facing) }.onFailure { LogBus.log("[route] OSRM with the heading failed (${it.message})") }
        }
        return try {
            fetch(altParam, simplified = false)
        } catch (e: Exception) {
            // Long hauls frequently fail with alternatives — one solid road route is better than a beeline.
            if (altCount > 0) {
                LogBus.log("[route] OSRM alts failed (${e.message}) — retry single")
                try {
                    return fetch("&alternatives=false", simplified = false)
                } catch (e2: Exception) {
                    LogBus.log("[route] OSRM single failed (${e2.message}) — simplified fallback")
                    return fetch("&alternatives=false", simplified = true)
                }
            }
            LogBus.log("[route] OSRM full failed (${e.message}) — simplified fallback")
            fetch("&alternatives=false", simplified = true)
        }
    }

    internal fun parseRoute(r0: JSONObject, label: String): Route {
        val coords = r0.getJSONObject("geometry").getJSONArray("coordinates")
        val pts = buildList {
            for (i in 0 until coords.length()) {
                val c = coords.getJSONArray(i)
                add(GpxPoint(lat = c.getDouble(1), lon = c.getDouble(0)))
            }
        }
        if (pts.size < 2) error("Route too short")
        return Route(
            points = pts,
            distanceM = r0.optDouble("distance", 0.0),
            durationSec = r0.optDouble("duration", 0.0),
            steps = RouteStopRules.joinLegs(parseSteps(r0)),
            label = label,
        )
    }

    internal fun parseSteps(route: JSONObject): List<RouteStep> {
        val out = ArrayList<RouteStep>()
        val legs = route.optJSONArray("legs") ?: return out
        for (li in 0 until legs.length()) {
            val steps = legs.getJSONObject(li).optJSONArray("steps") ?: continue
            for (si in 0 until steps.length()) {
                val step = steps.getJSONObject(si)
                val man = step.optJSONObject("maneuver") ?: continue
                val loc = man.optJSONArray("location")
                val lat = loc?.optDouble(1) ?: continue
                val lon = loc.optDouble(0)
                val exit = when {
                    man.has("exit") -> man.optInt("exit")
                    step.has("exit") -> step.optInt("exit")
                    else -> null
                }
                out.add(
                    RouteStep(
                        maneuverType = man.optString("type", "continue"),
                        modifier = man.optString("modifier").takeIf { it.isNotBlank() },
                        roadName = step.optString("name", ""),
                        maneuverLat = lat,
                        maneuverLon = lon,
                        distanceM = step.optDouble("distance", 0.0),
                        exit = exit,
                        lanes = parseLanes(step),
                        sign = RoadSign.osrm(step.optString("exits"), step.optString("destinations")),
                        ref = RoadSign.firstRef(step.optString("ref")),
                        durationSec = step.optDouble("duration", 0.0),
                    ),
                )
            }
        }
        return out
    }

    /**
     * The lanes of the turn: those of the first intersection of its step, which is the turn itself. The ones after it are of
     * junctions further on, and were shown as the lanes of this turn.
     */
    internal fun parseLanes(step: JSONObject): List<Lane>? {
        val lanesArr = step.optJSONArray("intersections")?.optJSONObject(0)?.optJSONArray("lanes") ?: return null
        val lanes = ArrayList<Lane>(lanesArr.length())
        for (j in 0 until lanesArr.length()) {
            val l = lanesArr.getJSONObject(j)
            val indArr = l.optJSONArray("indications")
            val inds = if (indArr != null) {
                buildList { for (k in 0 until indArr.length()) add(indArr.optString(k)) }
            } else emptyList()
            lanes.add(Lane(valid = l.optBoolean("valid", false), indications = inds))
        }
        return lanes.takeIf { it.isNotEmpty() }
    }

    /** How far from the bike's heading the first road may run (degrees). */
    private const val HEADING_TOLERANCE = 60

    fun toTrack(name: String, route: Route): GpxTrack =
        GpxTrack(name = name, points = route.points, waypoints = emptyList())
}
