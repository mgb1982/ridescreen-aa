// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import dev.zanderp.opencfmoto.aa.AaInput

/**
 * Shared Map / GPX dash chrome: binds [R.layout.presentation_gpx] for bike Presentation
 * or phone Dash-view preview (no bike required).
 */
class GpxDashUi(
    private val context: Context,
    private val root: View,
    private val log: (String) -> Unit,
    private val isAlive: () -> Boolean,
    /** True when this dash is projected to the bike HUD: hide the phone-only back/Hub chrome. */
    private val projected: Boolean = false,
) {
    private val main = Handler(Looper.getMainLooper())
    private var dash: DashMapEngine? = null
    private var voice: GpxVoice? = null
    private var mapSafety: MapSafety? = null
    /** This map in [GpxNavSync], so the phone's and the dash's follow the same navigation. */
    private var navPeer: NavSync.Peer<MapPlace, OsrmRouter.Route>? = null
    private fun bendText(w: SharpBendAlert.Warning): Int =
        if (w.series) R.string.bend_series else if (w.bend.right) R.string.bend_right else R.string.bend_left
    /** Display cutout / system bar insets — applied to chrome margins, not the map (edge-to-edge). */
    private var insetL = 0
    private var insetT = 0
    private var insetR = 0
    private var insetB = 0
    private var lastNavigating = false
    private var onPlace: (() -> Unit)? = null
    /** The closest the map goes on the dash. */
    private val DASH_MAX_ZOOM = 16.6
    private val REROUTE_WAIT_MS = 15_000L
    /** A notice of the road is long: this far from a turn (s), or the turn would cut it. */
    private val ROAD_TURN_GAP_S = 10.0
    private val REROUTE_WAIT_MAX_MS = 60_000L
    private val THEME_LOOK_MS = 30_000L
    /** The speed on the map without a new GPS reading; the dashboards' is the same ([DashPhone]). */
    private val SPEED_MAX_AGE_MS = 5_000L
    private var locationListener: LocationListener? = null
    private var locationManager: LocationManager? = null
    private var sensorManager: SensorManager? = null
    private var compassListener: SensorEventListener? = null
    private var released = false
    private val lapTimer = LapTimer()

    /**
     * Inflate-ready [root] must be [R.layout.presentation_gpx].
     * @return false if session/track invalid (caller should show a placeholder).
     */
    fun bind(): Boolean {
        if (!GpxSession.active) {
            log("[GPX] session inactive")
            return false
        }
        val mode = GpxSession.mode
        var track = GpxSession.trackFile?.let { f ->
            runCatching { GpxTrackCache.get(f) }.getOrElse { err ->
                log("[GPX] parse failed: $err"); null
            }
        }?.let { if (GpxSession.gpxReversed) GpxTrackCache.reversed(it) else it }
        // A route received from the group has no file: it is followed as it came.
        val sharedRoute = GpxSession.sharedRoute?.takeIf { mode == GpxSession.Mode.GPX && track == null }
        if (sharedRoute != null) track = GroupRouteLogic.toTrack(sharedRoute, GpxSession.trackName)
        if (mode == GpxSession.Mode.GPX && track == null) {
            log("[GPX] no track")
            return false
        }
        var gpxOriented = mode != GpxSession.Mode.GPX

        val voiceLocal = GpxVoice(context).also { voice = it }
        var units = MapPrefs.units(context)
        var showNextStop = MapPrefs.showNextStop(context)
        var voiceOn = MapPrefs.voicePrompts(context)
        var autoFinish = MapPrefs.autoFinishOnArrive(context)
        var buildings3d = MapPrefs.buildings3d(context)
        val safetyPrefs = SafetyDataAndroid.prefs(context)
        val safety = MapSafety(context, projected, speak = { if (voiceOn) voiceLocal.speak(it, logged = it) }, units = { units })
            .also { mapSafety = it; it.start() }
        var destArrivedSpoken = false
        var liveMode = mode
        var liveNav = track?.let { GpxNav(it, null, sharedRoute) }
        var liveDest = GpxSession.destination
        /** Distance to dest when nav first got a GPS fix — blocks fake "Arrived" on reopen. */
        var navStartDistM: Double? = null
        var navEngageElapsedRealtime = if (mode == GpxSession.Mode.NAV_TO && GpxSession.navStartedAtMs > 0L) {
            android.os.SystemClock.elapsedRealtime()
        } else {
            0L
        }
        var lastLoc: Location? = null
        var osrmRequested = false
        /** Number of the last road request: an answer that comes after a newer request was made is dropped. */
        var osrmSeq = 0
        /** The last road request has not been answered yet. */
        var osrmBusy = false
        /** Change of the stops the last request was made for, and when, to ask again if nobody answered. */
        var stopsAskedRev = -1
        var stopsAskedMs = 0L
        var bends = SharpBendAlert()
        var bendToSay: SharpBendAlert.Warning? = null
        var stopNotice: String? = null
        var stopNoticeUntil = 0L
        /** Closures, works, jams… on the route being ridden ([RoadNotices]). */
        val road = RoadGuide { android.os.SystemClock.elapsedRealtime() }
        var roadFor: GpxNav? = null
        var roadNear: RoadGuide.Near? = null
        var roadNotice: String? = null
        var roadNoticeUntil = 0L
        var cameraPins: List<MapRoadPin> = emptyList()
        var roadPins: List<MapRoadPin> = emptyList()
        /** Taking a navigation another map started: do not tell it back. */
        var adopting = false
        voiceLocal.muted = { navPeer?.let { GpxNavSync.passive(it) } == true }
        var lastSpeedFetchMs = 0L
        val offRoute = OffRoute()
        var lastAutoRerouteMs = 0L
        /** New routes asked for one soon after another: each waits longer, and only the first is told aloud. */
        var reroutesInARow = 0
        /** The GPX followed has been ridden from far from its end: getting there is arriving. */
        var onWayToEnd = false
        var rerouteWaitMs = REROUTE_WAIT_MS
        val statusColorNormal = 0xFFC8D0D8.toInt()
        val statusColorOff = 0xFFFF8A80.toInt()
        /** Handlebar focus hint: "end" | "go" | "default" (filled after focus nav arms). */
        var onChromeFocus: ((prefer: String) -> Unit)? = null

        root.setBackgroundColor(MapPrefs.chrome(context).color)
        // Map goes edge-to-edge; chrome cards get cutout margins so we don't leave a black strip.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                SafeInsets.BARS or WindowInsetsCompat.Type.displayCutout(),
            )
            insetL = bars.left
            insetT = bars.top
            insetR = bars.right
            insetB = bars.bottom
            v.setPadding(0, 0, 0, 0)
            adaptChromeLayout(lastNavigating)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        // A dashboard went up, came down or changed: the map is in another rectangle.
        if (projected) {
            val again = Runnable { if (!released) adaptChromeLayout(lastNavigating) }
            onPlace = { root.removeCallbacks(again); root.post(again) }
            DashOnMap.onPlace = onPlace
            root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) onPlace?.invoke() }
            // In a design's rectangle the camera's warning goes under the turn, which has one line or two.
            // On a portrait dash that warning is under the turn and the gauge over the bottom panel.
            val portrait = root.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            for (id in intArrayOf(R.id.gpx_hud, R.id.gpx_hud_bottom)) root.findViewById<View>(id)?.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
                if ((portrait || (DashOnMap.windowed && id == R.id.gpx_hud)) && b - t != ob - ot) onPlace?.invoke()
            }
        }
        val mapHost = root.findViewById<FrameLayout>(R.id.gpx_map_host)
        val dashLocal = DashMapEngine(context, mapHost).also { dash = it }
        dashLocal.setBuildings3d(buildings3d)
        dashLocal.onCreate(null)
        dashLocal.onResume()

        val titleView = root.findViewById<TextView>(R.id.gpx_title)
        val statusView = root.findViewById<TextView>(R.id.gpx_status)
        val nextView = root.findViewById<TextView>(R.id.gpx_next)
        val cueView = root.findViewById<TextView>(R.id.gpx_cue)
        val cueIcon = root.findViewById<ImageView>(R.id.gpx_cue_icon)
        /** The banner's icon. What the route does not tell (which way round) goes by the country's side of the road. */
        /** What each picture of the turn card shows, not to make it again at every fix. */
        var iconShown: Any? = null
        var nextShown: Any? = null
        fun showManeuver(dir: GpxNav.TurnDir, turn: GpxNav.TurnCue? = null) {
            val what = listOf(dir, turn?.round, turn?.uturnToRight)
            if (what != iconShown || cueIcon.drawable == null) {
                iconShown = what
                cueIcon.setImageDrawable(ManeuverIcon.of(context, dir, turn?.round, turn?.uturnToRight))
            }
        }
        fun showFlag() {
            if (iconShown == "flag") return
            iconShown = "flag"
            cueIcon.setImageResource(R.drawable.ic_man_arrive)
        }
        val cueDist = root.findViewById<TextView>(R.id.gpx_cue_dist)
        val maneuverRow = root.findViewById<View>(R.id.gpx_maneuver_row)
        val laneView = root.findViewById<TextView>(R.id.gpx_lane)
        /** The lanes under the turn, and at its side the turn that comes right after. */
        fun showLanes(turn: GpxNav.TurnCue?) {
            val lanes = turn?.let(GpxNav::lanesToShow)
            laneView.visibility = if (lanes != null) View.VISIBLE else View.GONE
            if (turn != null && lanes != null && (laneView.compoundDrawables[0] as? LaneRow)?.lanes !== lanes) {
                laneView.text = ""
                laneView.setCompoundDrawablesWithIntrinsicBounds(LaneRow(lanes, turn.dir, (laneView.textSize * if (projected && !DashOnMap.windowed) 2.8f else 2f).toInt(), DrivingSide.isLeft(context)), null, null, null)
            }
            // In a design's rectangle, or beside the lanes on an upright dash, there is only room for the turn itself.
            val next = turn?.then?.takeIf { turn.distanceFromRiderM <= 1_000.0 && !DashOnMap.windowed && (lanes == null || root.width > root.height) }
            nextView.visibility = if (next != null) View.VISIBLE else View.GONE
            if (next != null && next != nextShown) {
                nextShown = next
                nextView.text = MapPhrases.current().then
                val size = (nextView.textSize * if (projected) 2.9f else 2.1f).toInt()
                nextView.setCompoundDrawables(null, null, null, ManeuverIcon.of(context, next.dir, next.round, next.uturnToRight)?.apply { setBounds(0, 0, size, size) })
            }
        }
        val lSpeed = root.findViewById<TextView>(R.id.gpx_l_speed)
        val lAlt = root.findViewById<TextView>(R.id.gpx_l_alt)
        val lLimit = root.findViewById<TextView>(R.id.gpx_l_limit)
        val wSpeed = root.findViewById<TextView>(R.id.gpx_w_speed)
        val wTime = root.findViewById<TextView>(R.id.gpx_w_time)
        val wLeft = root.findViewById<TextView>(R.id.gpx_w_left)
        val wEta = root.findViewById<TextView>(R.id.gpx_w_eta)
        val wAlt = root.findViewById<TextView>(R.id.gpx_w_alt)
        val wLimit = root.findViewById<TextView>(R.id.gpx_w_limit)

        fun altitudeText(progAlt: Double?, loc: Location): String = when {
            progAlt != null -> GpxNav.formatAltitude(progAlt, units)
            loc.hasAltitude() -> GpxNav.formatAltitude(loc.altitude, units)
            else -> "—"
        }
        val rideStats = GpxRideStats()

        fun applyUnitLabels() {
            lSpeed.text = GpxNav.speedUnitLabel(units)
            lAlt.text = if (units == MapUnits.IMPERIAL) context.getString(R.string.map_dash_alt_ft) else context.getString(R.string.map_dash_alt_m)
            lLimit.text = if (units == MapUnits.IMPERIAL) context.getString(R.string.map_dash_limit_mph) else context.getString(R.string.map_dash_limit)
            root.findViewById<TextView>(R.id.gpx_chip_speed_unit)?.text = GpxNav.speedUnitLabel(units)
        }
        var nightShown: Boolean? = null
        fun applyMapTheme() {
            val night = NightPrefs.isNightNow(context)
            nightShown = night
            dashLocal.applyTheme(night)
            dashLocal.setBuildings3d(buildings3d)
        }
        fun refreshTitle() {
            val nav = liveNav
            titleView.text = when (liveMode) {
                GpxSession.Mode.FREE_RIDE -> context.getString(R.string.map_dash_free_ride)
                GpxSession.Mode.NAV_TO -> "→ ${liveDest?.name ?: GpxSession.trackName}"
                GpxSession.Mode.GPX -> buildString {
                    append(GpxSession.trackName)
                    if (nav != null && nav.totalM > 0) {
                        append(" · ").append(GpxNav.formatDistance(nav.totalM, units))
                    }
                    if (nav != null && nav.hasElevation) {
                        append(" · ").append(GpxNav.formatAscent(nav.totalAscentM, units))
                    }
                }
            }
        }
        fun collectPins(): List<MapPlace> {
            val out = ArrayList<MapPlace>()
            // Always read MapPlaces live so Clear/Delete from hub updates without map restart.
            MapPlaces.home(context)?.let { out.add(it) }
            MapPlaces.parked(context)?.let { out.add(it) }
            out.addAll(MapPlaces.markers(context))
            out.addAll(MapPlaces.favorites(context))
            track?.waypoints?.forEach { w ->
                out.add(MapPlace(w.name ?: context.getString(R.string.map_dash_waypoint), w.lat, w.lon, "wpt"))
            }
            RoutePlan.stops.filter { !it.pass }.forEach { s ->
                out.add(MapPlace("${s.number}. ${s.name}".trim(' ', '.'), s.lat, s.lon, "wpt"))
            }
            // Corridor / session-only overlays. Skip stale MapPlaces snapshots
            // (older builds stuffed home/parked/markers into overlayPlaces).
            for (p in GpxSession.overlayPlaces) {
                if (p.category == "home" || p.category == "pin") continue
                if (p.name == "Parked" || p.subtitle.contains("Parked", ignoreCase = true)) continue
                out.add(p)
            }
            lapTimer.gate?.let { out.add(MapPlace("S/F", it.lat, it.lon, "lap")) }
            return out.distinctBy { "${"%.5f".format(it.lat)},${"%.5f".format(it.lon)}|${it.name}" }
        }
        var seenPlacesRev = MapPlaces.revision
        var seenPlanRev = -1
        // Group ride: a marker per rider (coloured circle, initials, distance); nothing without a group.
        var seenGroupRev = -1
        var groupShown = false
        var groupNear: List<Double> = emptyList()
        var zoomNow = 0.0
        // The turn that comes next, and how much closer than by the speed the map is because of it.
        var turnAheadM: Double? = null
        var closer = 0.0
        var closerAt = 0L
        val routeBar = root.findViewById<View>(R.id.gpx_hud_bottom)
        fun refreshGroup() {
            seenGroupRev = GroupRide.revision
            val g = GroupRide.dashMarks()
            if (g.marks.isEmpty() && !groupShown) return
            groupShown = g.marks.isNotEmpty()
            groupNear = g.marks.filter { !it.lost }.map { it.distanceMeters }
            dashLocal.setGroup(g.marks, g.more)
        }
        fun refreshPins() {
            seenPlacesRev = MapPlaces.revision
            seenPlanRev = RoutePlan.revision
            dashLocal.setPins(collectPins())
            dashLocal.setDestination(liveDest)
            refreshGroup()
        }
        // Reassigned after showIdle exists so hub Clear/Delete updates the open map live.
        var syncPlacesIfChanged: () -> Unit = {
            if (MapPlaces.revision != seenPlacesRev || RoutePlan.revision != seenPlanRev) refreshPins()
            else if (GroupRide.revision != seenGroupRev) refreshGroup()
        }
        /** Closer chase on the bike HUD (Waze-like); phone keeps the standard ladder. */
        fun followZoom(speedKmh: Float): Double {
            if (!projected) return GpxNav.zoomForSpeedKmh(speedKmh)
            // A portrait dash: 300 m across at low speed instead of 450, with as much road ahead as the others.
            val across = if (TallLayout.isTall(root.width, root.height)) 600 else 800
            val z = GpxNav.dashZoom(speedKmh, lastLoc?.latitude ?: 41.0, across)
            // With the classic tiles the closest zoom stops short of the level at which they fill with traffic lights,
            // shop and bus-stop icons and house numbers: a rider needs the streets, not the furniture.
            val bySpeed = if (dashLocal.ownStyle) z else z.coerceAtMost(DASH_MAX_ZOOM)
            // On the way somewhere the turn rules the zoom, unless a design next to the map tells the rest.
            val free = liveMode == GpxSession.Mode.FREE_RIDE || DashOnMap.windowed
            if (!free) {
                // What is seen in front of the rider: over the bar, and under the card where it goes from side to side.
                val cover = if (routeBar.visibility == View.VISIBLE && routeBar.height > 0) (mapHost.height - routeBar.top).coerceAtLeast(0) else 0
                val card = if (TallLayout.isTall(root.width, root.height) && maneuverRow.visibility == View.VISIBLE) maneuverRow.bottom else 0
                val ahead = (Glide.riderY(mapHost.height, cover) - card).toInt()
                val to = GpxNav.turnZoom(z, turnAheadM, lastLoc?.latitude ?: 41.0, ahead, across).let { if (dashLocal.ownStyle) it else it.coerceAtMost(DASH_MAX_ZOOM) }
                // Little by little, there and back.
                val t = SystemClock.elapsedRealtime()
                val share = if (closerAt == 0L) 1.0 else 1 - Math.exp(-(t - closerAt) / 6_000.0)
                closerAt = t
                closer += (maxOf(0.0, to - bySpeed) - closer) * share
                zoomNow = 0.0
                return bySpeed + closer
            }
            if (groupNear.isEmpty()) { zoomNow = 0.0; return bySpeed }
            val wanted = GpxNav.groupZoom(bySpeed, lastLoc?.latitude ?: 41.0, minOf(mapHost.width, mapHost.height), groupNear)
            // Little by little: a rider who joins or drops out must not make the map jump.
            zoomNow = if (zoomNow == 0.0) wanted else zoomNow + (wanted - zoomNow) * 0.3
            return zoomNow
        }
        applyUnitLabels()
        refreshTitle()
        applyMapTheme()

        fun drawPins(events: List<MapRoadPin>) {
            roadPins = events
            dashLocal.setCameras(cameraPins + events)
        }
        fun roadClear() {
            road.clear(); roadFor = null; roadNear = null; roadNotice = null
            if (roadPins.isNotEmpty()) drawPins(emptyList())
        }
        fun applyRoadRoute(route: OsrmRouter.Route, name: String, fresh: Boolean) {
            val nav = GpxNav(OsrmRouter.toTrack(name, route), route.steps)
            liveNav = nav
            roadFor = nav
            roadNear = null
            if (RoadNotices.enabled(context) && !route.straight) {
                road.take(route, fresh)
                drawPins(RoadDetour.pins(route, road.events))
            } else roadClear()
            ActiveRoute.set(name, route)
            RoutePlan.placed(route.points)
            // Without its turns (the rider's usual way, a straight line) the bends are the guidance already.
            bends = SharpBendAlert(if (route.straight || route.steps.isEmpty()) emptyList() else SharpBends.find(route.points, nav.turnAlongs()))
            bendToSay = null
            offRoute.reset()
            val pts = route.points.map { it.lat to it.lon }
            dashLocal.clearPreviewRoute()
            dashLocal.setRouteRemain(pts)
            dashLocal.clearToDest()
            // On nav start/reroute go straight into heading-up 3D follow on the
            // rider; only show the whole-route overview when there's no fix yet.
            val loc = lastLoc
            if (loc != null) {
                val moving = loc.hasSpeed() && loc.speed > 1.2f
                val brng = if (loc.hasBearing() && moving) loc.bearing else 0f
                dashLocal.setMe(loc.latitude, loc.longitude, brng)
                dashLocal.follow(
                    loc.latitude, loc.longitude, brng,
                    followZoom(loc.speed * 3.6f),
                    headingUp = true,
                    moving = moving,
                )
            } else {
                dashLocal.zoomToRoute(pts)
            }
            refreshTitle()
        }
        var requestAgain: ((Location, String) -> Unit)? = null
        fun requestOsrm(from: Location, reason: String) {
            val dest = liveDest ?: return
            // A loop ends where it starts: asking the way to its pin would swap the whole ride for the way home.
            if (dest.isLoop && liveNav != null) return
            statusView.text = context.getString(R.string.map_dash_routing)
            val seq = ++osrmSeq
            osrmBusy = true
            // The answer comes in half a second: said only when it is late, not before every new route.
            if (voiceOn && reason == "recalc" && reroutesInARow <= 1 && rerouteWaitMs == REROUTE_WAIT_MS) main.postDelayed({
                if (isAlive() && !released && osrmBusy && seq == osrmSeq) voiceLocal.say(R.string.map_dash_voice_rerouting)
            }, 2_500L)
            val through = RoutePlan.stops
            stopsAskedRev = RoutePlan.revision
            stopsAskedMs = System.currentTimeMillis()
            OfflineRouter.routeAsync(
                context,
                from.latitude, from.longitude, dest.lat, dest.lon,
                onResult = { route ->
                    main.post {
                        if (!isAlive() || released) return@post
                        if (seq != osrmSeq) { log("[GPX] route $reason: old answer dropped"); return@post }
                        osrmBusy = false
                        if (through.map { it.id to it.pass } != RoutePlan.stops.map { it.id to it.pass }) {
                            // A stop was reached or changed meanwhile: this road still goes to the old ones.
                            requestAgain?.invoke(lastLoc ?: from, reason)
                            return@post
                        }
                        if (route.straight && reason != "start" && (liveNav?.totalM ?: 0.0) > 0.0) {
                            // Off the route with no network: the road already drawn is worth more than a straight line
                            // over the houses. Asked again later, each time less often.
                            rerouteWaitMs = (rerouteWaitMs * 2).coerceAtMost(REROUTE_WAIT_MAX_MS)
                            log("[GPX] no router answered: the route stays, next try in ${rerouteWaitMs / 1000} s")
                            return@post
                        }
                        rerouteWaitMs = REROUTE_WAIT_MS
                        applyRoadRoute(route, dest.name, fresh = reason == "start")
                        navPeer?.let { GpxNavSync.routed(it, route) }
                        statusView.text =
                            context.getString(R.string.map_dash_route_dist, GpxNav.formatDistance(route.distanceM, units))
                        // Don't announce a "ready" trip that's basically already the pin.
                        val worthAnnounce = route.distanceM >= 150.0
                        if (voiceOn && (reason == "recalc" && reroutesInARow <= 1 || reason == "stops") && worthAnnounce) {
                            voiceLocal.say(R.string.map_dash_voice_route_updated)
                        } else if (voiceOn && reason == "start" && worthAnnounce) {
                            voiceLocal.say(R.string.map_dash_voice_route_ready)
                        }
                        log(
                            "[GPX] route $reason ${route.points.size} pts " +
                                "${route.distanceM.toInt()}m" + if (through.isEmpty()) "" else ", ${through.size} stops",
                        )
                    }
                },
                onError = { err ->
                    main.post {
                        if (!isAlive() || released) return@post
                        if (seq != osrmSeq) return@post
                        osrmBusy = false
                        statusView.text = context.getString(R.string.map_dash_no_road_route)
                        log("[GPX] route failed ($reason): $err")
                    }
                },
                vias = through.map { FunRoutePlanner.LatLon(it.lat, it.lon, it.pass) },
                heading = if (from.hasBearing() && from.hasSpeed() && from.speed > 3f) from.bearing else null,
                riding = reason != "start",
            )
        }
        requestAgain = { loc, why -> requestOsrm(loc, why) }
        val arriveCard = root.findViewById<View>(R.id.gpx_arrive_card)
        val arriveTitle = root.findViewById<TextView>(R.id.gpx_arrive_title)
        val arriveMeta = root.findViewById<TextView>(R.id.gpx_arrive_meta)
        fun hideArriveCard() {
            arriveCard?.visibility = View.GONE
        }
        fun showArriveCard(destName: String?) {
            arriveTitle?.text = if (destName.isNullOrBlank()) context.getString(R.string.map_dash_arrived_title) else context.getString(R.string.map_dash_arrived_at, destName)
            arriveMeta?.text = context.getString(R.string.map_dash_arrived_meta)
            arriveCard?.visibility = View.VISIBLE
            root.findViewById<View>(R.id.gpx_preview_card)?.visibility = View.GONE
        }
        fun finishToFreeRideUi(message: Int, offerParking: Boolean = false, aloud: Boolean = true) {
            if (liveMode == GpxSession.Mode.FREE_RIDE && !offerParking) return
            val arrivedName = liveDest?.name
            GpxSession.finishToFreeRide()
            if (!adopting) navPeer?.let { GpxNavSync.finished(it) }
            liveMode = GpxSession.Mode.FREE_RIDE
            liveNav = null
            liveDest = null
            navStartDistM = null
            navEngageElapsedRealtime = 0L
            dashLocal.clearRoutes()
            dashLocal.setDestination(null)
            roadClear()
            maneuverRow.visibility = View.GONE
            laneView.visibility = View.GONE
            nextView.visibility = View.GONE
            wTime.text = "—"
            wLeft.text = "—"
            wEta.text = "—"
            statusView.setTextColor(statusColorNormal)
            refreshTitle()
            statusView.text = context.getString(message)
            if (voiceOn && aloud && message != R.string.map_dash_already_nearby) voiceLocal.say(message)
            log("[GPX] finished → free ride")
            if (offerParking) showArriveCard(arrivedName) else hideArriveCard()
            // Drop nav chrome immediately (refreshChrome is declared later in bind()).
            root.findViewById<View>(R.id.gpx_hud)?.visibility = View.GONE
            root.findViewById<View>(R.id.gpx_hud_bottom)?.visibility = View.GONE
            root.findViewById<View>(R.id.gpx_preview_card)?.visibility = View.GONE
            root.findViewById<View>(R.id.gpx_search_pill)?.visibility = View.VISIBLE
            if (!offerParking) hideArriveCard()
        }
        fun noteStart(distM: Double) {
            if (liveMode == GpxSession.Mode.NAV_TO && navStartDistM == null) navStartDistM = distM
        }
        /**
         * Real arrival only: we must have started farther away and ridden for a bit.
         * Opening the app / resuming a killed Campina trip while already nearby must NOT flash Arrived.
         */
        fun canDeclareArrival(distM: Double): Boolean {
            if (liveMode != GpxSession.Mode.NAV_TO) return false
            // Where it began is noted at the first fix ([noteStart]). It was noted here, that is, on arriving: always a few
            // metres away, so no arrival was ever told (ride of 31 Dec 2026).
            val start = navStartDistM ?: return false
            if (start < 200.0) {
                destArrivedSpoken = true // suppress later popups
                log("[GPX] near dest at nav start (${start.toInt()}m) — no Arrived sheet")
                main.post {
                    if (!isAlive() || released) return@post
                    finishToFreeRideUi(R.string.map_dash_already_nearby, offerParking = false)
                }
                return false
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - navEngageElapsedRealtime
            val progressed = start - distM >= 80.0
            if (elapsed < 15_000L && !progressed) return false
            return true
        }
        val initialRoutePts = track?.points?.takeIf { it.isNotEmpty() }?.map { it.lat to it.lon }
        if (initialRoutePts != null) {
            dashLocal.setRouteRemain(initialRoutePts)
        }
        refreshPins()
        // Defer camera until MapView is laid out (avoids crash when swapping GPX into preview).
        root.post {
            if (!isAlive() || released) return@post
            try {
                when {
                    initialRoutePts != null -> dashLocal.zoomToRoute(initialRoutePts)
                    liveDest != null -> dashLocal.setCenter(liveDest!!.lat, liveDest!!.lon, 15.5)
                }
            } catch (e: Exception) {
                log("[GPX] initial camera failed: $e")
            }
        }

        var follow = true
        var headingUp = true
        var speedZoom = true
        var inPreview = false
        /** Long-press pin: save/home/marker only — no route / Go until opened from search. */
        var pinSetupOnly = false
        var lastMapBearing = 0f
        // Magnetometer/rotation-vector heading (device facing), used when stopped or
        // when GPS course is unavailable, so the compass reacts to physically turning.
        var deviceHeading = 0f
        var haveDeviceHeading = false
        // On the bike's dash the phone rides in a pocket or a bag, so where it points says nothing
        // about where the bike points: there the last GPS course is kept while stopped or crawling.
        var lastCourse: Float? = null
        var pendingPlace: MapPlace? = null
        var pendingRoute: OsrmRouter.Route? = null
        /** The stops the previewed roads go through. */
        var pendingStops: List<RouteStop> = emptyList()
        // Route options (Google/Waze-style alternatives) shown in the preview; index 0 = recommended.
        var pendingRoutes: List<OsrmRouter.Route> = emptyList()
        var selectedRouteIdx = 0
        // Assigned once search-result rendering helpers exist below (avoids forward-reference).
        var showIdle: () -> Unit = {}
        val followBtn = root.findViewById<Button>(R.id.gpx_follow)
        val muteBtn = root.findViewById<Button>(R.id.gpx_mute)
        val northBtn = root.findViewById<Button>(R.id.gpx_north)
        val dimmer = root.findViewById<View>(R.id.gpx_dimmer)
        val menuPanel = root.findViewById<View>(R.id.gpx_menu_panel)
        val searchPanel = root.findViewById<View>(R.id.gpx_search_panel)
        val searchPill = root.findViewById<View>(R.id.gpx_search_pill)
        val searchPillText = root.findViewById<TextView>(R.id.gpx_search_pill_text)
        val quickBar = root.findViewById<View>(R.id.gpx_quick_bar)
        val hud = root.findViewById<View>(R.id.gpx_hud)
        val hudBottom = root.findViewById<View>(R.id.gpx_hud_bottom)
        val speedChip = root.findViewById<View>(R.id.gpx_speed_chip)
        val chipSpeed = root.findViewById<TextView>(R.id.gpx_chip_speed)
        val chipSpeedUnit = root.findViewById<TextView>(R.id.gpx_chip_speed_unit)
        val chipLimit = root.findViewById<TextView>(R.id.gpx_chip_limit)
        val chipSafety = root.findViewById<TextView>(R.id.gpx_chip_safety)
        chipSpeedUnit?.text = GpxNav.speedUnitLabel(units)
        val previewCard = root.findViewById<View>(R.id.gpx_preview_card)
        val previewName = root.findViewById<TextView>(R.id.gpx_preview_name)
        val previewMeta = root.findViewById<TextView>(R.id.gpx_preview_meta)
        val previewNotices = root.findViewById<TextView>(R.id.gpx_preview_road)
        val previewAlts = root.findViewById<LinearLayout>(R.id.gpx_preview_alts)
        val searchInput = root.findViewById<EditText>(R.id.gpx_search_input)
        val searchStatus = root.findViewById<TextView>(R.id.gpx_search_status)
        val searchResults = root.findViewById<LinearLayout>(R.id.gpx_search_results)
        val searchChips = root.findViewById<LinearLayout>(R.id.gpx_search_chips)
        val recordBtn = root.findViewById<Button>(R.id.gpx_record)

        fun applyPreviewModeChrome() {
            val go = root.findViewById<View>(R.id.gpx_preview_go)
            val circuit = root.findViewById<View>(R.id.gpx_preview_circuit)
            val home = root.findViewById<View>(R.id.gpx_preview_home)
            val marker = root.findViewById<View>(R.id.gpx_preview_marker)
            val altsHost = root.findViewById<View>(R.id.gpx_preview_alts)?.parent as? View
            if (pinSetupOnly) {
                // Dropped-pin sheet: Save / Home / Marker / Done only.
                go?.visibility = View.GONE
                circuit?.visibility = View.GONE
                home?.visibility = View.VISIBLE
                marker?.visibility = View.VISIBLE
                previewAlts.visibility = View.GONE
                altsHost?.visibility = View.GONE
                root.findViewById<TextView>(R.id.gpx_preview_cancel)?.text = context.getString(R.string.map_dash_done)
            } else {
                // Trip preview: Go / Save / Circuit / Cancel — Home & Marker are pin-only.
                go?.visibility = View.VISIBLE
                circuit?.visibility = View.VISIBLE
                home?.visibility = View.GONE
                marker?.visibility = View.GONE
                altsHost?.visibility = View.VISIBLE
                root.findViewById<TextView>(R.id.gpx_preview_cancel)?.text = context.getString(R.string.map_dash_cancel)
            }
        }
        // The bar of a route covers the bottom of the dash map: the rider is kept above it.
        fun syncCover() {
            if (projected) dashLocal.setBottomCover(
                if (hudBottom.visibility == View.VISIBLE && hudBottom.height > 0 && mapHost.height > 0) (mapHost.height - hudBottom.top).coerceAtLeast(0) else 0,
            )
        }
        hudBottom.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncCover() }
        fun refreshChrome() {
            hudBottom.post { syncCover() }
            syncPlacesIfChanged()
            val navigating = !inPreview && liveMode != GpxSession.Mode.FREE_RIDE
            searchPill.visibility = if (navigating) View.GONE else View.VISIBLE
            hud.visibility = if (navigating) View.VISIBLE else View.GONE
            hudBottom.visibility = if (navigating) View.VISIBLE else View.GONE
            previewCard.visibility = if (inPreview) View.VISIBLE else View.GONE
            if (inPreview) {
                hideArriveCard()
                applyPreviewModeChrome()
            }
            if (!navigating) {
                searchPillText.text = pendingPlace?.name?.takeIf { inPreview } ?: context.getString(R.string.map_dash_search_here)
            } else if (maneuverRow.visibility != View.VISIBLE || cueView.text.isNullOrBlank()) {
                // Never leave an empty black top bar while riding — seed destination until GPS fills turns.
                maneuverRow.visibility = View.VISIBLE
                showFlag()
                if (cueDist.text.isNullOrBlank() || cueDist.text == "…") cueDist.text = "GPS"
                cueView.text = context.getString(R.string.map_dash_to_dest, liveDest?.name ?: GpxSession.trackName)
                laneView.visibility = View.GONE
            }
            lastNavigating = navigating
            adaptChromeLayout(navigating)
        }
        fun <T> highlight(selected: T, vararg pairs: Pair<Int, T>) {
            val onColor = RideColors.of(context, R.color.brand_orange)
            val onText = RideColors.of(context, R.color.on_brand)
            val offColor = RideColors.of(context, R.color.surface_high)
            val offText = ContextCompat.getColor(context, R.color.text_primary)
            for ((id, value) in pairs) {
                val btn = root.findViewById<MaterialButton>(id) ?: continue
                val on = value == selected
                btn.backgroundTintList = ColorStateList.valueOf(if (on) onColor else offColor)
                btn.setTextColor(if (on) onText else offText)
                btn.fitWords()
            }
        }
        fun refreshSettingsLabels() {
            highlight(
                units,
                R.id.gpx_units_metric to MapUnits.METRIC,
                R.id.gpx_units_imperial to MapUnits.IMPERIAL,
            )
            highlight(
                NightPrefs.theme(context),
                R.id.gpx_theme_auto to MapTheme.AUTO,
                R.id.gpx_theme_day to MapTheme.DAY,
                R.id.gpx_theme_night to MapTheme.NIGHT,
            )
            highlight(
                voiceOn,
                R.id.gpx_voice_on to true,
                R.id.gpx_voice_off to false,
            )
            highlight(
                showNextStop,
                R.id.gpx_next_stop_on to true,
                R.id.gpx_next_stop_off to false,
            )
            highlight(
                autoFinish,
                R.id.gpx_auto_finish_on to true,
                R.id.gpx_auto_finish_off to false,
            )
            highlight(
                MapPrefs.chrome(context),
                R.id.gpx_chrome_dark to MapChrome.DARK,
                R.id.gpx_chrome_black to MapChrome.BLACK,
                R.id.gpx_chrome_slate to MapChrome.SLATE,
                R.id.gpx_chrome_forest to MapChrome.FOREST,
            )
            highlight(
                buildings3d,
                R.id.gpx_buildings_on to true,
                R.id.gpx_buildings_off to false,
            )
            highlight(
                MapPrefs.dashModern(context),
                R.id.gpx_dashmap_classic to false,
                R.id.gpx_dashmap_modern to true,
            )
            highlight(
                MapPrefs.routeMode(context),
                R.id.gpx_route_fast to RouteMode.FAST,
                R.id.gpx_route_fun to RouteMode.FUN,
            )
            highlight(
                MapPrefs.avoidTolls(context),
                R.id.gpx_avoid_tolls_on to true,
                R.id.gpx_avoid_tolls_off to false,
            )
            highlight(
                MapPrefs.avoidHighways(context),
                R.id.gpx_avoid_hwy_on to true,
                R.id.gpx_avoid_hwy_off to false,
            )
            highlight(
                MapPrefs.curvyRoute(context),
                R.id.gpx_curvy_on to true,
                R.id.gpx_curvy_off to false,
            )
            root.findViewById<View>(R.id.gpx_road_box)?.visibility = if (RoadNotices.available) View.VISIBLE else View.GONE
            highlight(
                MapPrefs.roadNotices(context),
                R.id.gpx_road_on to true,
                R.id.gpx_road_off to false,
            )
            val circuitKm = when (MapPrefs.funCircuitKm(context)) {
                in 0..45 -> 30
                in 46..80 -> 60
                else -> 100
            }
            highlight(
                circuitKm,
                R.id.gpx_circuit_30 to 30,
                R.id.gpx_circuit_60 to 60,
                R.id.gpx_circuit_100 to 100,
            )
            muteBtn.text = if (voiceOn) context.getString(R.string.map_dash_voice_on) else context.getString(R.string.map_dash_voice_muted)
            followBtn.text = if (follow) context.getString(R.string.map_dash_follow_on) else context.getString(R.string.map_dash_free_pan)
            northBtn.text = if (headingUp) context.getString(R.string.map_dash_heading_up) else context.getString(R.string.map_dash_north_up)
            recordBtn.text =
                if (TripLogger.current?.recording == true) context.getString(R.string.map_dash_record_stop) else context.getString(R.string.map_dash_record_start)
            // Auto-log (Setup ▸ Log trips) already runs while this UI is live; the button is a
            // manual override for riders who turned that setting off.
            root.findViewById<Button>(R.id.gpx_create_circuit)?.text = context.getString(R.string.map_dash_circuit)
            root.findViewById<TextView>(R.id.gpx_preview_circuit)?.text = context.getString(R.string.map_dash_circuit)
        }
        fun hideSheets() {
            menuPanel.visibility = View.GONE
            searchPanel.visibility = View.GONE
            dimmer.visibility = View.GONE
            quickBar.visibility = View.VISIBLE
            try {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
            } catch (_: Exception) {}
        }
        fun showMenu() {
            searchPanel.visibility = View.GONE
            quickBar.visibility = View.GONE
            syncPlacesIfChanged()
            refreshSettingsLabels()
            dimmer.visibility = View.VISIBLE
            menuPanel.visibility = View.VISIBLE
            menuPanel.bringToFront()
        }
        fun showSearch() {
            menuPanel.visibility = View.GONE
            quickBar.visibility = View.GONE
            dimmer.visibility = View.GONE
            // Keep the search header below the punch-hole / status bar.
            searchPanel.setPadding(0, insetT, 0, 0)
            searchPanel.visibility = View.VISIBLE
            searchPanel.bringToFront()
            syncPlacesIfChanged()
            showIdle()
            if (projected) {
                // Presentation / VirtualDisplay has no IME — type on the phone home field.
                searchInput.hint = context.getString(R.string.map_dash_type_phone_hint)
                searchInput.isFocusable = false
                searchInput.isFocusableInTouchMode = false
                searchStatus.setTextColor(0xFFE65100.toInt())
                searchStatus.textSize = 16f
                searchStatus.text = context.getString(R.string.map_dash_type_phone_status)
                if (!DashRemote.requestTypeOnPhone()) {
                    searchStatus.text = context.getString(R.string.map_dash_open_app_on_phone)
                } else if (voiceOn) {
                    try { voiceLocal.say(R.string.map_dash_voice_type_on_phone) } catch (_: Exception) {}
                }
            } else {
                searchInput.hint = context.getString(R.string.map_dash_search_hint)
                searchInput.isFocusable = true
                searchInput.isFocusableInTouchMode = true
                searchStatus.setTextColor(0xFF5F6368.toInt())
                searchStatus.textSize = 13f
                searchInput.requestFocus()
                searchInput.post {
                    try {
                        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
                    } catch (_: Exception) {}
                }
            }
        }
        val recenter = object : Runnable {
            override fun run() {
                if (!isAlive() || released) return
                if (!follow) {
                    follow = true
                    followBtn.text = context.getString(R.string.map_dash_follow_on)
                    log("[GPX] auto-recenter (follow on)")
                }
            }
        }
        fun bumpFreePan() {
            follow = false
            followBtn.text = context.getString(R.string.map_dash_free_pan)
            main.removeCallbacks(recenter)
            main.postDelayed(recenter, 12_000L)
        }
        /** What there is on the route previewed. Null: nothing yet, and the map as it was. */
        fun previewRoad(route: OsrmRouter.Route?) {
            val told = route?.notices
            val text = told?.let { RoadEventText.line(context, it.events, it.avoided) }.orEmpty()
            previewNotices.text = text
            previewNotices.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            val pins = if (route != null) RoadDetour.pins(route, told?.events.orEmpty()) else road.route?.let { RoadDetour.pins(it, road.events) }.orEmpty()
            if (pins.isNotEmpty() || roadPins.isNotEmpty()) drawPins(pins)
        }
        fun cancelPreview() {
            inPreview = false
            previewRoad(null)
            pinSetupOnly = false
            pendingPlace = null
            pendingRoute = null
            pendingRoutes = emptyList()
            selectedRouteIdx = 0
            previewAlts.removeAllViews()
            previewAlts.visibility = View.GONE
            dashLocal.clearPreviewRoute()
            dashLocal.setDestination(liveDest)
            refreshChrome()
        }
        fun startNavigationTo(place: MapPlace, adopted: OsrmRouter.Route? = null) {
            // The road of a preview is only for the place previewed and its stops: one picked elsewhere meanwhile has its own.
            previewNotices.visibility = View.GONE
            val cached = adopted ?: pendingRoute?.takeIf { RoutePlan.same(pendingPlace, place) && pendingStops == RoutePlan.stopsTo(place) }
            inPreview = false
            pinSetupOnly = false
            pendingPlace = null
            pendingRoute = null
            pendingRoutes = emptyList()
            selectedRouteIdx = 0
            previewAlts.removeAllViews()
            previewAlts.visibility = View.GONE
            if (!adopting && !place.isLoop) MapPlaces.pushHistory(context, place)
            GpxSession.prepareNavTo(place, GpxSession.overlayPlaces)
            liveMode = GpxSession.Mode.NAV_TO
            liveDest = place
            destArrivedSpoken = false
            navStartDistM = null
            navEngageElapsedRealtime = android.os.SystemClock.elapsedRealtime()
            follow = true
            speedZoom = true
            headingUp = true // Waze-style chase on Go (overview was north-up only for preview)
            hideSheets()
            hideArriveCard()
            refreshPins()
            // Reuse preview route immediately — do NOT wait on a second OSRM round-trip.
            if (cached != null && cached.points.size >= 2) {
                osrmRequested = true
                applyRoadRoute(cached, place.name, fresh = true)
                statusView.text =
                    context.getString(R.string.map_dash_route_dist, GpxNav.formatDistance(cached.distanceM, units))
                lastLoc?.let { loc ->
                    val moving = loc.hasSpeed() && loc.speed > 1.2f
                    val brng = if (loc.hasBearing() && moving) loc.bearing else 0f
                    dashLocal.setMe(loc.latitude, loc.longitude, brng)
                    dashLocal.follow(
                        loc.latitude, loc.longitude, brng,
                        followZoom(loc.speed * 3.6f),
                        headingUp = true,
                        moving = moving,
                    )
                }
            } else {
                liveNav = null
                roadClear()
                osrmRequested = false
                dashLocal.clearPreviewRoute()
                dashLocal.clearRoutes()
                val loc = lastLoc
                if (adopting) {
                    // The map that started it is fetching the route and will pass it on.
                    osrmRequested = true
                    statusView.text = context.getString(R.string.map_dash_routing)
                } else if (loc != null) {
                    // Marked as asked: the next fix used to ask a second time and "Route ready" was said twice.
                    osrmRequested = true
                    requestOsrm(loc, "start")
                } else {
                    statusView.text = context.getString(R.string.map_dash_gps_navigate_to, place.name)
                    dashLocal.setCenter(place.lat, place.lon, 16.0)
                }
            }
            refreshTitle()
            refreshChrome()
            onChromeFocus?.invoke("end")
            if (voiceOn) voiceLocal.say(R.string.map_dash_voice_navigating_to, place.name)
            log("[GPX] Go → a place (${PrivateNames.letters(place.name)}, cached=${cached != null}${if (adopting) ", from the other map" else ""}, ${if (projected) "dash" else "phone"})")
            if (!adopting) navPeer?.let { GpxNavSync.started(it, place, cached) }
        }
        navPeer = object : NavSync.Peer<MapPlace, OsrmRouter.Route> {
            override val projected: Boolean get() = this@GpxDashUi.projected
            private inline fun adopt(block: () -> Unit) {
                if (released || !isAlive()) return
                adopting = true
                try { block() } finally { adopting = false }
            }
            override fun adoptStart(place: MapPlace, route: OsrmRouter.Route?) = adopt { startNavigationTo(place, route) }
            override fun adoptRoute(route: OsrmRouter.Route) = adopt {
                val dest = liveDest
                if (liveMode == GpxSession.Mode.NAV_TO && dest != null) {
                    applyRoadRoute(route, dest.name, fresh = liveNav == null)
                    statusView.text =
                        context.getString(R.string.map_dash_route_dist, GpxNav.formatDistance(route.distanceM, units))
                    log("[GPX] route from the other map ${route.points.size} pts ${route.distanceM.toInt()}m (${if (projected) "dash" else "phone"})")
                }
            }
            override fun startOwn(place: MapPlace) { if (!released && isAlive()) startNavigationTo(place) }
            override fun adoptFinish() = adopt {
                finishToFreeRideUi(R.string.map_dash_navigation_finished, offerParking = false)
            }
        }.also { GpxNavSync.join(it) }
        // Pick which route option is shown highlighted; redraw + refresh the summary/chips.
        fun selectRoute(index: Int, loc: android.location.Location, place: MapPlace) {
            val routes = pendingRoutes
            if (routes.isEmpty()) return
            val idx = index.coerceIn(0, routes.lastIndex)
            selectedRouteIdx = idx
            val route = routes[idx]
            pendingRoute = route
            // Freeze follow/3D chase while previewing — otherwise GPS keep-alive zooms back in
            // and you only see a stub of the route (not a Google/Waze overview).
            follow = false
            speedZoom = false
            headingUp = false // overview is ALWAYS north-up
            // Drop the temporary yellow me→dest line once a real (or fallback) geometry lands.
            dashLocal.clearToDest()
            dashLocal.resetNorth()
            val selPts = route.points.map { it.lat to it.lon }
            val altPts = routes.filterIndexed { i, _ -> i != idx }.map { r -> r.points.map { it.lat to it.lon } }
            dashLocal.setPreviewRoutes(selPts, altPts)
            // Fit every alternative + the me→dest pair so start and finish are always on screen.
            val overview = routes.map { r -> r.points.map { it.lat to it.lon } } +
                listOf(listOf(loc.latitude to loc.longitude, place.lat to place.lon))
            dashLocal.zoomToRoutes(overview)
            val etaSec = GpxNav.tripSeconds(route.distanceM, route.durationSec)
            val isDirect = route.label.equals("Direct", ignoreCase = true) ||
                route.steps.any { it.roadName.contains("offline", ignoreCase = true) }
            previewMeta.text = buildString {
                if (isDirect) append(context.getString(R.string.map_dash_straight_line)).append(" · ")
                append(GpxNav.formatDistance(route.distanceM, units))
                append(" · ")
                append(GpxNav.formatArrival(etaSec))
                if (place.subtitle.isNotBlank()) append(" · ").append(place.subtitle)
            }
            previewRoad(route)
            // Chips: Google-style options with mode tag + ETA + distance.
            previewAlts.removeAllViews()
            if (routes.isEmpty()) {
                previewAlts.visibility = View.GONE
            } else {
                previewAlts.visibility = View.VISIBLE
                routes.forEachIndexed { i, r ->
                    val sel = i == idx
                    val eta = GpxNav.tripSeconds(r.distanceM, r.durationSec)
                    // The routers name them in English.
                    val tag = when {
                        r.label == "Fast" || r.label.isBlank() && i == 0 -> context.getString(R.string.map_dash_route_fast)
                        r.label == "Alt" || r.label.isBlank() -> context.getString(R.string.map_dash_route_alt)
                        else -> r.label
                    }
                    val label = "${if (RoadDetour.blocked(r)) "⛔ " else ""}$tag · ${GpxNav.formatArrival(eta)} · ${GpxNav.formatDistance(r.distanceM, units)}"
                    val chip = TextView(context).apply {
                        text = if (sel) "★ $label" else label
                        textSize = 13f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setTextColor(if (sel) 0xFFFFFFFF.toInt() else 0xFFC8D0D8.toInt())
                        setBackgroundResource(if (sel) R.drawable.bg_route_chip_sel else R.drawable.bg_route_chip)
                        setPadding(28, 14, 28, 14)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { selectRoute(i, loc, place) }
                    }
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { rightMargin = 16 }
                    previewAlts.addView(chip, lp)
                }
            }
            onChromeFocus?.invoke("go")
        }
        fun showPinSetup(place: MapPlace) {
            pinSetupOnly = true
            previewRoad(null)
            pendingPlace = place
            pendingRoute = null
            pendingRoutes = emptyList()
            selectedRouteIdx = 0
            previewAlts.removeAllViews()
            previewAlts.visibility = View.GONE
            inPreview = true
            follow = false
            speedZoom = false
            hideSheets()
            hideArriveCard()
            dashLocal.setDestination(place)
            dashLocal.clearRoutes()
            dashLocal.clearToDest()
            dashLocal.clearPreviewRoute()
            previewName.text = place.name.ifBlank { context.getString(R.string.map_dash_dropped_pin) }
            previewMeta.text = place.subtitle.ifBlank {
                String.format("%.5f, %.5f", place.lat, place.lon)
            }
            dashLocal.setCenter(place.lat, place.lon, 16.0)
            refreshChrome()
            onChromeFocus?.invoke("go")
            statusView.text = context.getString(R.string.map_dash_save_pin_status)
        }
        /** Builds the loop again (set once startCircuit exists). */
        var rebuildLoop: (() -> Unit)? = null
        fun previewPlace(place: MapPlace) {
            if (place.isLoop) { rebuildLoop?.invoke(); return }
            pinSetupOnly = false
            previewRoad(null)
            pendingPlace = place
            pendingRoute = null
            pendingRoutes = emptyList()
            selectedRouteIdx = 0
            previewAlts.removeAllViews()
            previewAlts.visibility = View.GONE
            inPreview = true
            follow = false
            speedZoom = false
            headingUp = false // overview is ALWAYS north-up
            hideSheets()
            hideArriveCard()
            dashLocal.setDestination(place)
            dashLocal.clearRoutes()
            dashLocal.resetNorth()
            previewName.text = place.name
            previewMeta.text = if (place.subtitle.isNotBlank()) place.subtitle else context.getString(R.string.map_dash_getting_route)
            if (!AppHttp.hasInternetPin()) {
                previewMeta.text = listOfNotNull(
                    previewMeta.text?.toString()?.takeIf { it.isNotBlank() },
                    context.getString(R.string.map_dash_no_mobile_data),
                ).joinToString(" · ")
            }
            refreshChrome()
            onChromeFocus?.invoke("go")
            val loc = lastLoc
            if (loc == null) {
                previewMeta.text = listOfNotNull(
                    place.subtitle.takeIf { it.isNotBlank() },
                    context.getString(R.string.map_dash_waiting_gps),
                ).joinToString(" · ")
                dashLocal.setCenter(place.lat, place.lon, 16.0)
                return
            }
            // Immediate me→dest frame while the road route loads (so the map isn't stuck on me).
            dashLocal.setToDest(loc.latitude, loc.longitude, place.lat, place.lon)
            dashLocal.zoomToRoutes(
                listOf(listOf(loc.latitude to loc.longitude, place.lat to place.lon)),
            )
            val through = RoutePlan.stopsTo(place)
            OfflineRouter.routeAlternativesDetailedAsync(
                context,
                loc.latitude, loc.longitude, place.lat, place.lon,
                vias = through.map { FunRoutePlanner.LatLon(it.lat, it.lon, it.pass) },
                onResult = { result ->
                    // The rider's own usual way there, from the stored trips; worked out off the main thread.
                    val offered = if (through.isNotEmpty()) result.routes else runCatching {
                        RoadNotices.withKnown(context, LearnedRouteOffer.merge(context, result.routes, loc.latitude, loc.longitude, place.lat, place.lon))
                    }.getOrElse { log("[GPX] usual route failed: ${it.javaClass.simpleName}"); result.routes }
                    main.post {
                        if (!isAlive() || released || pendingPlace != place || pinSetupOnly) return@post
                        if (offered.isEmpty()) return@post
                        pendingRoutes = offered
                        pendingStops = through
                        selectRoute(0, loc, place)
                        if (!result.avoidHonored || result.warning != null) {
                            val warn = result.warning ?: context.getString(R.string.map_dash_avoid_not_applied)
                            previewMeta.text = listOfNotNull(
                                previewMeta.text?.toString()?.takeIf { it.isNotBlank() },
                                warn,
                            ).joinToString(" · ")
                            statusView.text = warn
                            log("[GPX] $warn")
                        }
                    }
                },
                onError = { err ->
                    main.post {
                        if (!isAlive() || released || pendingPlace != place || pinSetupOnly) return@post
                        pendingRoute = null
                        dashLocal.setToDest(loc.latitude, loc.longitude, place.lat, place.lon)
                        dashLocal.setCenter(place.lat, place.lon, 15.0)
                        previewMeta.text = context.getString(R.string.map_dash_no_road_route)
                        log("[GPX] preview route failed: $err")
                    }
                },
            )
        }
        fun showSearchResults(list: List<MapPlace>) {
            searchResults.removeAllViews()
            searchResults.clipChildren = true
            searchResults.clipToPadding = true
            if (list.isEmpty()) {
                searchStatus.setTextColor(0xFF5F6368.toInt())
                searchStatus.textSize = 13f
                searchStatus.text = context.getString(R.string.map_dash_no_results)
                return
            }
            searchStatus.setTextColor(0xFF5F6368.toInt())
            searchStatus.textSize = 13f
            searchStatus.text = context.resources.getQuantityString(R.plurals.map_dash_places, list.size, list.size)
            for (p in list) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(48, 36, 48, 36)
                    setBackgroundColor(0xFFFFFFFF.toInt())
                    isClickable = true
                    isFocusable = true
                    clipChildren = true
                    clipToPadding = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    setOnClickListener { previewPlace(p) }
                }
                row.addView(
                    TextView(context).apply {
                        text = p.name
                        setTextColor(0xFF202124.toInt())
                        textSize = 16f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    },
                )
                if (p.subtitle.isNotBlank() || p.category.isNotBlank()) {
                    row.addView(
                        TextView(context).apply {
                            text = listOf(p.category, p.subtitle)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                            setTextColor(0xFF5F6368.toInt())
                            textSize = 13f
                            setPadding(0, 6, 0, 0)
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                        },
                    )
                }
                // Save / Marker quick actions (Google-style row affordances).
                val actions = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 14, 0, 0)
                }
                fun actionChip(label: String, onTap: () -> Unit): TextView =
                    TextView(context).apply {
                        text = label
                        setTextColor(0xFF1A73E8.toInt())
                        textSize = 14f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setPadding(0, 8, 40, 8)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { onTap() }
                    }
                // v2.3: a visible "Go" — riders didn't find that tapping the name opens the route
                // card (Zontes 125X user, 18 Oct 2026).
                actions.addView(actionChip("➤ ${context.getString(R.string.main_go)}") {
                    startNavigationTo(p)
                }.also { it.setTextColor(0xFF188038.toInt()) })
                actions.addView(actionChip(context.getString(R.string.map_dash_chip_save)) {
                    MapPlaces.addFavorite(context, p)
                    searchStatus.text = context.getString(R.string.map_dash_saved_to_favorites, p.name)
                })
                actions.addView(actionChip(context.getString(R.string.map_dash_chip_marker)) {
                    MapPlaces.addMarker(context, p)
                    refreshPins()
                    searchStatus.text = context.getString(R.string.map_dash_marker_added_for, p.name)
                })
                val isSavedMarker = MapPlaces.markers(context).any {
                    kotlin.math.abs(it.lat - p.lat) < 1e-5 && kotlin.math.abs(it.lon - p.lon) < 1e-5
                } || p.category == "pin" || p.category == "parking" || p.category == "home"
                val isFav = MapPlaces.favorites(context).any {
                    kotlin.math.abs(it.lat - p.lat) < 1e-5 && kotlin.math.abs(it.lon - p.lon) < 1e-5
                }
                // History ghosts (e.g. cleared Parked) still need a Delete affordance.
                val canDelete = isSavedMarker || isFav || MapPlaces.isParked(context, p) ||
                    p.category == "parking" || p.category == "home" ||
                    MapPlaces.history(context).any {
                        kotlin.math.abs(it.lat - p.lat) < 1e-5 &&
                            kotlin.math.abs(it.lon - p.lon) < 1e-5
                    }
                if (canDelete) {
                    actions.addView(actionChip(context.getString(R.string.map_dash_chip_delete)) {
                        MapPlaces.deletePlace(context, p)
                        refreshPins()
                        searchStatus.text = context.getString(R.string.map_dash_deleted, p.name)
                        showIdle()
                    }.also { it.setTextColor(0xFFD93025.toInt()) })
                }
                row.addView(actions)
                searchResults.addView(row)
                searchResults.addView(
                    View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, 1,
                        )
                        setBackgroundColor(0xFFDADCE0.toInt())
                    },
                )
            }
        }
        showIdle = {
            val home = listOfNotNull(MapPlaces.home(context))
            val parked = listOfNotNull(MapPlaces.parked(context))
            val favs = MapPlaces.favorites(context)
            val marks = MapPlaces.markers(context)
            val hist = MapPlaces.history(context)
                .filter {
                    it.category != "mode" &&
                        it.category != "parking" && // parked shown via MapPlaces.parked only
                        !(it.lat == 0.0 && it.lon == 0.0)
                }
            val seen = HashSet<String>()
            val idle = (home + parked + favs + marks + hist).filter { p ->
                seen.add("${p.name}|${"%.4f".format(p.lat)}|${"%.4f".format(p.lon)}")
            }.take(12)
            if (idle.isEmpty()) {
                searchResults.removeAllViews()
                searchStatus.setTextColor(0xFF5F6368.toInt())
                searchStatus.textSize = 13f
                searchStatus.text = if (projected) {
                    context.getString(R.string.map_dash_type_phone_or_category)
                } else {
                    context.getString(R.string.map_dash_search_or_category)
                }
            } else {
                showSearchResults(idle)
                searchStatus.text = context.getString(R.string.map_dash_recent_favorites)
            }
        }
        syncPlacesIfChanged = {
            if (MapPlaces.revision != seenPlacesRev) {
                refreshPins()
                if (searchInput.text.isNullOrBlank()) showIdle()
            } else if (RoutePlan.revision != seenPlanRev) refreshPins()
            else if (GroupRide.revision != seenGroupRev) refreshGroup()
        }
        var askedText = ""
        var dashSearch = 0   // an answer to older letters never covers a newer search, whichever kind they are
        /** [typing]: only the server that allows it is asked, one letter after another; the button and Enter ask everything. */
        fun runDashSearch(query: String, typing: Boolean = false) {
            val q = query.trim()
            // The same text comes twice from the phone's keyboard, and Enter may come before the pause of the last letter is over.
            if (typing && q == askedText) return
            askedText = q
            val mine = ++dashSearch
            if (q.isEmpty()) {
                showIdle()
                return
            }
            searchStatus.text = context.getString(R.string.map_dash_searching)
            searchResults.removeAllViews()
            val nearLat = lastLoc?.latitude
            val nearLon = lastLoc?.longitude
            // Always hit online (Photon/Nominatim) for place names so big nearby cities
            // rank above offline pack hits / tiny name collisions. Offline is fallback only.
            fun offline(orElse: () -> Unit) = Thread({
                val found = try { OfflinePoiIndex.search(context, q, nearLat, nearLon) } catch (_: Exception) { emptyList() }
                main.post {
                    if (!isAlive() || released || mine != dashSearch) return@post
                    if (found.isNotEmpty()) showSearchResults(found) else orElse()
                }
            }, "offline-search").start()
            NominatimSearch.searchAsync(
                q, nearLat, nearLon,
                liveOnly = typing,
                source = "dash_map",
                onResult = { list -> main.post {
                    if (!isAlive() || released || mine != dashSearch) return@post
                    if (list.isNotEmpty()) showSearchResults(list) else offline { showSearchResults(list) }
                } },
                onError = { err -> main.post {
                    if (!isAlive() || released || mine != dashSearch) return@post
                    offline { searchStatus.text = err }
                } },
            )
        }
        // Tag a nearby-POI list with its distance from the rider (nearest first) for display.
        fun withDistance(list: List<MapPlace>, loc: android.location.Location, label: String): List<MapPlace> =
            list.map { p ->
                val dM = OverpassClient.approxMetres(loc.latitude, loc.longitude, p.lat, p.lon)
                val dist = GpxNav.formatDistance(dM, units)
                val sub = listOf(dist, p.subtitle).filter { it.isNotBlank() }.joinToString(" · ")
                p.copy(category = label, subtitle = sub)
            }.sortedBy { OverpassClient.approxMetres(loc.latitude, loc.longitude, it.lat, it.lon) }
        fun runDashPoi(chip: NominatimSearch.PoiChip) {
            val loc = lastLoc
            if (loc == null) {
                searchStatus.text = context.getString(R.string.map_dash_need_gps_poi)
                return
            }
            dashSearch++
            searchStatus.text = context.getString(R.string.map_dash_finding_nearby, chip.label)
            searchResults.removeAllViews()
            // Offline area first (instant, no data). Then a real Overpass "around me" tag search —
            // actual fuel stations / cafes near you, sorted by distance, not a name search.
            // Both off the main thread: reading a big downloaded area froze the map.
            Thread({
            val offline = try {
                OfflinePoiIndex.nearbyCategory(context, chip.label, loc.latitude, loc.longitude)
            } catch (_: Exception) { emptyList() }
            if (offline.isNotEmpty()) {
                main.post { if (isAlive() && !released) showSearchResults(withDistance(offline, loc, chip.label)) }
                return@Thread
            }
            OverpassClient.nearbyByTagAsync(
                chip.query, loc.latitude, loc.longitude,
                onResult = { list ->
                    main.post {
                        if (!isAlive() || released) return@post
                        if (list.isEmpty()) {
                            searchStatus.text = context.getString(R.string.map_dash_none_found_nearby, chip.label.lowercase())
                        } else {
                            searchStatus.text = context.getString(R.string.map_dash_count_nearby, list.size, chip.label.lowercase())
                            showSearchResults(withDistance(list, loc, chip.label))
                        }
                    }
                },
                onError = { err -> main.post {
                    if (!isAlive() || released) return@post
                    searchStatus.text = err
                } },
            )
            }, "offline-poi").start()
        }

        muteBtn.text = if (voiceOn) context.getString(R.string.map_dash_voice_on) else context.getString(R.string.map_dash_voice_muted)
        refreshSettingsLabels()
        statusView.text = when (liveMode) {
            GpxSession.Mode.FREE_RIDE -> context.getString(R.string.map_dash_gps_free_ride)
            GpxSession.Mode.NAV_TO -> context.getString(R.string.map_dash_gps_navigate_to, liveDest?.name ?: "?")
            GpxSession.Mode.GPX -> {
                val nav = liveNav
                if (nav != null && nav.totalM > 0) {
                    context.getString(R.string.map_dash_gps_track, GpxNav.formatDistance(nav.totalM, units))
                } else "GPS…"
            }
        }
        wLeft.text = when {
            liveNav != null && liveNav!!.totalM > 0 ->
                GpxNav.formatDistance(liveNav!!.totalM, units)
            else -> "—"
        }

        searchChips.removeAllViews()
        for (chip in NominatimSearch.POI_CHIPS) {
            searchChips.addView(
                TextView(context).apply {
                    text = chip.label
                    setTextColor(0xFF3C4043.toInt())
                    textSize = 14f
                    setPadding(36, 18, 36, 18)
                    setBackgroundResource(R.drawable.bg_chip_pill)
                    isClickable = true
                    isFocusable = true
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.marginEnd = 16 }
                    layoutParams = lp
                    setOnClickListener { runDashPoi(chip) }
                },
            )
        }

        root.findViewById<View>(R.id.gpx_open_menu).setOnClickListener { showMenu() }
        searchPill.setOnClickListener { showSearch() }
        if (projected) {
            // On the dash nobody types: the bar is only the way in from the phone's dash view. A magnifier is enough.
            root.findViewById<View>(R.id.gpx_search_pill_text)?.visibility = View.GONE
            root.findViewById<View>(R.id.gpx_pill_circuit)?.visibility = View.GONE
            root.findViewById<View>(R.id.gpx_pill_lap)?.visibility = View.GONE
            // Circuit and Lap are one touch further away: in the head of the search panel that the magnifier opens
            // (from the phone's dash view).
            (root.findViewById<View>(R.id.gpx_search_close)?.parent as? LinearLayout)?.let { head ->
                for ((label, pill) in listOf(R.string.gpx_circuit to R.id.gpx_pill_circuit, R.string.gpx_lap to R.id.gpx_pill_lap)) {
                    head.addView(TextView(context).apply {
                        setText(label)
                        setTextColor(0xFFE65100.toInt())
                        textSize = 15f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        gravity = android.view.Gravity.CENTER
                        val pad = (10 * resources.displayMetrics.density).toInt()
                        setPadding(pad, pad, pad, pad)
                        isClickable = true
                        setOnClickListener {
                            searchPanel.visibility = View.GONE
                            root.findViewById<View>(pill)?.performClick()
                        }
                    })
                }
            }
        }
        val quickMute = root.findViewById<View>(R.id.gpx_btn_mute)
        val quickNorth = root.findViewById<View>(R.id.gpx_btn_north)
        fun syncQuickLabels() {
            quickMute.alpha = if (voiceOn) 1f else 0.4f
            // Compass needle points to true north: rotate opposite the map bearing when heading-up.
            quickNorth.rotation = if (headingUp) -lastMapBearing else 0f
            quickNorth.alpha = if (headingUp) 1f else 0.55f
            northBtn.text = if (headingUp) context.getString(R.string.map_dash_heading_up) else context.getString(R.string.map_dash_north_up)
        }
        // Best available heading: GPS course while riding, else compass, else last known.
        fun bestBearing(): Float {
            val loc = lastLoc
            val moving = loc?.let { it.hasSpeed() && it.speed > 1.2f } ?: false
            return when {
                loc != null && loc.hasBearing() && moving -> loc.bearing
                projected -> lastCourse ?: lastMapBearing
                haveDeviceHeading -> deviceHeading
                else -> lastMapBearing
            }
        }
        // Filled after applyProgress exists — compass ticks refresh off-road turn arrows.
        var onHeadingTick: (() -> Unit)? = null
        syncQuickLabels()

        // Real compass: rotation-vector sensor drives the needle, and (while stopped in
        // heading-up mode) rotates the map to where the device is physically pointing.
        run {
            val smgr = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val rotSensor = smgr?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (smgr != null && rotSensor != null) {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val rotMat = FloatArray(9)
                val adjusted = FloatArray(9)
                val orient = FloatArray(3)
                var smoothSin = 0.0
                var smoothCos = 0.0
                var haveSmooth = false
                var lastApplyMs = 0L
                val cl = object : SensorEventListener {
                    override fun onSensorChanged(e: SensorEvent) {
                        if (released || !isAlive()) return
                        SensorManager.getRotationMatrixFromVector(rotMat, e.values)
                        @Suppress("DEPRECATION")
                        val disp = wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
                        val (ax, ay) = when (disp) {
                            Surface.ROTATION_90 ->
                                SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                            Surface.ROTATION_180 ->
                                SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                            Surface.ROTATION_270 ->
                                SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                        }
                        SensorManager.remapCoordinateSystem(rotMat, ax, ay, adjusted)
                        SensorManager.getOrientation(adjusted, orient)
                        val r = orient[0].toDouble() // azimuth, radians
                        if (!haveSmooth) {
                            smoothSin = Math.sin(r); smoothCos = Math.cos(r); haveSmooth = true
                        } else {
                            val a = 0.15
                            smoothSin += a * (Math.sin(r) - smoothSin)
                            smoothCos += a * (Math.cos(r) - smoothCos)
                        }
                        var az = Math.toDegrees(Math.atan2(smoothSin, smoothCos)).toFloat()
                        if (az < 0f) az += 360f
                        deviceHeading = az
                        haveDeviceHeading = true

                        val now = SystemClock.uptimeMillis()
                        if (now - lastApplyMs < 120) return
                        lastApplyMs = now
                        val moving = lastLoc?.let { it.hasSpeed() && it.speed > 1.2f } ?: false
                        // Off-road arrow follows the phone even while standing still.
                        onHeadingTick?.invoke()
                        if (moving) return // GPS course drives the map/needle while riding
                        if (projected) return // a pocketed phone is no compass for the bike
                        if (headingUp) {
                            lastMapBearing = az
                            quickNorth.rotation = -az
                            val loc = lastLoc
                            if (follow && !inPreview && loc != null) {
                                dashLocal.follow(
                                    loc.latitude, loc.longitude, az,
                                    if (speedZoom) followZoom(0f) else if (projected) DASH_MAX_ZOOM else 16.0,
                                    headingUp = true,
                                    moving = false,
                                )
                            }
                        } else {
                            quickNorth.rotation = 0f
                        }
                    }

                    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
                }
                runCatching {
                    smgr.registerListener(cl, rotSensor, SensorManager.SENSOR_DELAY_UI)
                }
                sensorManager = smgr
                compassListener = cl
            }
        }
        val closePill = root.findViewById<View>(R.id.gpx_pill_close)
        val hubPill = root.findViewById<View>(R.id.gpx_pill_hub)
        val circuitPill = root.findViewById<View>(R.id.gpx_pill_circuit)
        if (projected) {
            // On the bike HUD there's no "back" and no Hub — those are phone-only, and starting an
            // Activity from the Presentation's display context crashes. Hide them entirely.
            closePill.visibility = View.GONE
            hubPill.visibility = View.GONE
            // Only the magnifier is left of the bar on the dash (rc8 ride, 11 Dec 2026): it took a third of the map.
            circuitPill?.visibility = View.GONE
        } else {
            // On the phone map the back arrow already returns to the hub, so the separate Hub
            // button is redundant — keep just the back arrow + Circuit.
            hubPill.visibility = View.GONE
            circuitPill?.visibility = View.VISIBLE
            closePill.setOnClickListener { (context as? Activity)?.finish() }
        }
        root.findViewById<View>(R.id.gpx_btn_recenter).setOnClickListener {
            follow = true
            followBtn.text = context.getString(R.string.map_dash_follow_on)
            main.removeCallbacks(recenter)
            val loc = lastLoc
            if (loc != null) {
                val moving = loc.hasSpeed() && loc.speed > 1.2f
                val brng = if (headingUp) bestBearing() else 0f
                lastMapBearing = brng
                dashLocal.follow(
                    loc.latitude, loc.longitude, brng,
                    followZoom(loc.speed * 3.6f),
                    headingUp = headingUp,
                    moving = moving,
                )
                syncQuickLabels()
                statusView.text = context.getString(R.string.map_dash_centered_gps)
            } else {
                statusView.text = context.getString(R.string.map_dash_no_gps_yet)
            }
        }
        root.findViewById<View>(R.id.gpx_btn_overview).setOnClickListener {
            bumpFreePan()
            follow = false
            headingUp = false
            dashLocal.resetNorth()
            syncQuickLabels()
            val remain = liveNav?.let { n ->
                val loc = lastLoc
                if (loc != null) {
                    val prog = n.progress(
                        loc.latitude, loc.longitude, loc.speed,
                        if (loc.hasAltitude()) loc.altitude else null, units,
                    )
                    if (prog != null) n.pointsRemain(prog.nearestIndex).map { it.lat to it.lon }
                    else n.pointsRemain(0).map { it.lat to it.lon }
                } else n.pointsRemain(0).map { it.lat to it.lon }
            } ?: initialRoutePts
            if (remain != null && remain.size >= 2) {
                dashLocal.zoomToRoute(remain)
                statusView.text = context.getString(R.string.map_dash_route_overview)
            } else {
                liveDest?.let { dashLocal.setCenter(it.lat, it.lon, 14.0) }
                    ?: lastLoc?.let { dashLocal.setCenter(it.latitude, it.longitude, 14.0) }
                statusView.text = context.getString(R.string.map_dash_overview)
            }
        }
        root.findViewById<View>(R.id.gpx_btn_zoom_in).setOnClickListener {
            bumpFreePan()
            speedZoom = false
            dashLocal.zoomBy(1.0)
        }
        root.findViewById<View>(R.id.gpx_btn_zoom_out).setOnClickListener {
            bumpFreePan()
            speedZoom = false
            dashLocal.zoomBy(-1.0)
        }
        root.findViewById<View>(R.id.gpx_btn_mute).setOnClickListener {
            voiceOn = !voiceOn
            MapPrefs.setVoicePrompts(context, voiceOn)
            refreshSettingsLabels()
            syncQuickLabels()
        }
        root.findViewById<View>(R.id.gpx_btn_north).setOnClickListener {
            headingUp = !headingUp
            val loc = lastLoc
            if (!headingUp) {
                dashLocal.resetNorth()
                lastMapBearing = 0f
            } else {
                // Adopt the current heading immediately so the needle and map agree.
                val brng = bestBearing()
                lastMapBearing = brng
                if (follow && loc != null) {
                    val moving = loc.hasSpeed() && loc.speed > 1.2f
                    dashLocal.follow(
                        loc.latitude, loc.longitude, brng,
                        followZoom(loc.speed * 3.6f),
                        headingUp = true,
                        moving = moving,
                    )
                }
            }
            syncQuickLabels()
            statusView.text = if (headingUp) context.getString(R.string.map_dash_heading_up) else context.getString(R.string.map_dash_north_up)
        }
        root.findViewById<View>(R.id.gpx_menu_close).setOnClickListener { hideSheets() }
        root.findViewById<View>(R.id.gpx_search_close).setOnClickListener { hideSheets() }
        dimmer.setOnClickListener { hideSheets() }
        // Phone → dash search bridge: the phone keyboard types into this (projected) search.
        DashRemote.setHandler { q, typing ->
            main.post {
                if (!isAlive() || released) return@post
                menuPanel.visibility = View.GONE
                quickBar.visibility = View.GONE
                dimmer.visibility = View.GONE
                searchPanel.visibility = View.VISIBLE
                searchPanel.bringToFront()
                searchInput.setText(q)
                searchInput.setSelection(q.length)
                runDashSearch(q, typing)
            }
        }
        root.findViewById<View>(R.id.gpx_search_go).setOnClickListener {
            runDashSearch(searchInput.text?.toString().orEmpty())
        }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runDashSearch(searchInput.text?.toString().orEmpty()); true
            } else false
        }
        val suggestRunnable = Runnable {
            if (!isAlive() || released) return@Runnable
            if (searchPanel.visibility != View.VISIBLE) return@Runnable
            val q = searchInput.text?.toString()?.trim().orEmpty()
            if (q.length >= 2) runDashSearch(q, typing = true)
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                main.removeCallbacks(suggestRunnable)
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 2) {
                    dashSearch++; askedText = ""
                    showIdle()
                    return
                }
                searchStatus.text = context.getString(R.string.map_dash_suggestions)
                main.postDelayed(suggestRunnable, 350)
            }
        })
        root.findViewById<Button>(R.id.gpx_preview_go).setOnClickListener {
            val place = pendingPlace ?: return@setOnClickListener
            startNavigationTo(place)
        }
        fun wirePreviewAction(id: Int, onTap: () -> Unit) {
            root.findViewById<View>(id)?.apply {
                isClickable = true
                isFocusable = true
                setOnClickListener { onTap() }
            }
        }
        wirePreviewAction(R.id.gpx_preview_cancel) { cancelPreview() }
        wirePreviewAction(R.id.gpx_preview_save) {
            val p = pendingPlace ?: return@wirePreviewAction
            MapPlaces.addFavorite(context, p)
            refreshPins()
            statusView.text = context.getString(R.string.map_dash_saved_to_favorites, p.name)
            if (voiceOn) voiceLocal.say(R.string.map_dash_voice_saved)
            if (pinSetupOnly) cancelPreview()
        }
        wirePreviewAction(R.id.gpx_preview_home) {
            val p = pendingPlace ?: return@wirePreviewAction
            MapPlaces.setHome(context, p.copy(name = if (p.name == "Dropped pin") "Home" else p.name))
            refreshPins()
            statusView.text = context.getString(R.string.map_dash_home_set)
            if (voiceOn) voiceLocal.say(R.string.map_dash_home_set)
            if (pinSetupOnly) cancelPreview()
        }
        wirePreviewAction(R.id.gpx_preview_marker) {
            val p = pendingPlace ?: return@wirePreviewAction
            MapPlaces.addMarker(context, p)
            refreshPins()
            statusView.text = context.getString(R.string.map_dash_marker_added)
            if (voiceOn) voiceLocal.say(R.string.map_dash_marker_added)
            if (pinSetupOnly) cancelPreview()
        }
        root.findViewById<Button>(R.id.gpx_arrive_park)?.setOnClickListener {
            val loc = lastLoc
            if (loc == null) {
                statusView.text = context.getString(R.string.map_dash_no_gps_parking)
                return@setOnClickListener
            }
            val place = MapPlace(
                "Parked", loc.latitude, loc.longitude, "parking", context.getString(R.string.map_dash_marked_on_arrival),
            )
            MapPlaces.setParked(context, place)
            refreshPins()
            hideArriveCard()
            statusView.text = context.getString(R.string.map_dash_parking_marked)
            if (voiceOn) voiceLocal.say(R.string.map_dash_parking_marked)
        }
        root.findViewById<Button>(R.id.gpx_arrive_find)?.setOnClickListener {
            hideArriveCard()
            showSearch()
            val parking = NominatimSearch.POI_CHIPS.firstOrNull {
                it.label.equals("Parking", ignoreCase = true)
            }
            if (parking != null) runDashPoi(parking)
            else runDashSearch("parking")
        }
        root.findViewById<Button>(R.id.gpx_arrive_done)?.setOnClickListener {
            hideArriveCard()
            statusView.text = context.getString(R.string.map_dash_free_ride)
        }
        refreshChrome()

        followBtn.setOnClickListener {
            follow = !follow
            followBtn.text = if (follow) context.getString(R.string.map_dash_follow_on) else context.getString(R.string.map_dash_free_pan)
            main.removeCallbacks(recenter)
        }
        northBtn.setOnClickListener {
            headingUp = !headingUp
            val loc = lastLoc
            if (!headingUp) {
                dashLocal.resetNorth()
                lastMapBearing = 0f
            } else {
                val brng = bestBearing()
                lastMapBearing = brng
                if (follow && loc != null) {
                    val moving = loc.hasSpeed() && loc.speed > 1.2f
                    dashLocal.follow(
                        loc.latitude, loc.longitude, brng,
                        followZoom(loc.speed * 3.6f),
                        headingUp = true,
                        moving = moving,
                    )
                }
            }
            syncQuickLabels()
        }
        muteBtn.setOnClickListener {
            voiceOn = !voiceOn
            MapPrefs.setVoicePrompts(context, voiceOn)
            refreshSettingsLabels()
            syncQuickLabels()
        }
        root.findViewById<Button>(R.id.gpx_zoom_in).setOnClickListener {
            bumpFreePan()
            speedZoom = false
            dashLocal.zoomBy(1.0)
        }
        root.findViewById<Button>(R.id.gpx_zoom_out).setOnClickListener {
            bumpFreePan()
            speedZoom = false
            dashLocal.zoomBy(-1.0)
        }
        fun endRouteNow() {
            if (inPreview) {
                cancelPreview()
                return
            }
            if (liveMode == GpxSession.Mode.FREE_RIDE) {
                statusView.text = context.getString(R.string.map_dash_already_free_ride)
                hideSheets()
                return
            }
            // Manual stop ≠ arrival — never flash "Arrived at …" / parking sheet.
            finishToFreeRideUi(R.string.map_dash_navigation_finished, offerParking = false)
            refreshChrome()
            hideSheets()
            onChromeFocus?.invoke("default")
        }
        root.findViewById<Button>(R.id.gpx_end).setOnClickListener { endRouteNow() }
        root.findViewById<Button>(R.id.gpx_end_bar).setOnClickListener { endRouteNow() }
        root.findViewById<Button>(R.id.gpx_park).setOnClickListener {
            val loc = lastLoc
            if (loc == null) {
                statusView.text = context.getString(R.string.map_dash_no_gps_parking)
                return@setOnClickListener
            }
            val existing = MapPlaces.parked(context)
            if (existing != null &&
                GpxNav.haversineM(loc.latitude, loc.longitude, existing.lat, existing.lon) < 40.0
            ) {
                // Same spot → clear. Farther away → replace with a new parking pin.
                MapPlaces.clearParked(context)
                refreshPins()
                statusView.text = context.getString(R.string.map_dash_parking_cleared_status)
                if (voiceOn) voiceLocal.say(R.string.map_dash_voice_parking_cleared)
                hideSheets()
                return@setOnClickListener
            }
            val place = MapPlace(
                "Parked", loc.latitude, loc.longitude, "parking", context.getString(R.string.map_dash_marked_on_dash),
            )
            MapPlaces.setParked(context, place)
            refreshPins()
            statusView.text = if (existing != null) context.getString(R.string.map_dash_parking_updated) else context.getString(R.string.map_dash_parking_marked)
            if (voiceOn) voiceLocal.say(if (existing != null) R.string.map_dash_parking_updated else R.string.map_dash_parking_marked)
            hideSheets()
        }
        root.findViewById<Button>(R.id.gpx_go_home)?.setOnClickListener {
            val home = MapPlaces.home(context)
            if (home == null) {
                statusView.text = context.getString(R.string.map_dash_no_home)
                hideSheets()
                return@setOnClickListener
            }
            hideSheets()
            previewPlace(home)
        }
        root.findViewById<Button>(R.id.gpx_set_home)?.setOnClickListener {
            val loc = lastLoc
            if (loc == null) {
                statusView.text = context.getString(R.string.map_dash_no_gps_home)
                return@setOnClickListener
            }
            val place = MapPlace("Home", loc.latitude, loc.longitude, "home", context.getString(R.string.map_dash_set_on_dash))
            MapPlaces.setHome(context, place)
            refreshPins()
            statusView.text = context.getString(R.string.map_dash_home_set_here)
            if (voiceOn) voiceLocal.say(R.string.map_dash_home_set)
            hideSheets()
        }
        root.findViewById<Button>(R.id.gpx_recalc).setOnClickListener {
            follow = true
            followBtn.text = context.getString(R.string.map_dash_follow_on)
            main.removeCallbacks(recenter)
            units = MapPrefs.units(context)
            showNextStop = MapPrefs.showNextStop(context)
            autoFinish = MapPrefs.autoFinishOnArrive(context)
            buildings3d = MapPrefs.buildings3d(context)
            root.setBackgroundColor(MapPrefs.chrome(context).color)
            applyUnitLabels()
            applyMapTheme()
            refreshTitle()
            refreshSettingsLabels()
            val loc = lastLoc
            when {
                liveMode == GpxSession.Mode.NAV_TO && liveDest != null && loc != null -> {
                    requestOsrm(loc, "recalc")
                }
                liveNav != null && loc != null -> {
                    val prog = liveNav!!.progress(
                        loc.latitude, loc.longitude, loc.speed,
                        if (loc.hasAltitude()) loc.altitude else null, units,
                    )
                    if (prog != null) {
                        val pts = liveNav!!.pointsRemain(prog.nearestIndex)
                        if (pts.isNotEmpty()) {
                            dashLocal.setCenter(pts.first().lat, pts.first().lon, 15.0)
                        }
                        statusView.setTextColor(statusColorNormal)
                        statusView.text = context.getString(R.string.map_dash_snap_back)
                        if (voiceOn) voiceLocal.say(R.string.map_dash_voice_back_on_track)
                    }
                }
                loc != null -> {
                    dashLocal.setCenter(loc.latitude, loc.longitude)
                    statusView.text = context.getString(R.string.map_dash_recentered)
                    if (voiceOn) voiceLocal.say(R.string.map_dash_voice_centered)
                }
                else -> statusView.text = context.getString(R.string.map_dash_no_gps)
            }
            hideSheets()
        }

        fun wireSeg(id: Int, action: () -> Unit) {
            root.findViewById<MaterialButton>(id)?.setOnClickListener { action() }
        }
        wireSeg(R.id.gpx_units_metric) {
            units = MapUnits.METRIC
            MapPrefs.setUnits(context, units)
            applyUnitLabels()
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_units_imperial) {
            units = MapUnits.IMPERIAL
            MapPrefs.setUnits(context, units)
            applyUnitLabels()
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_theme_auto) {
            NightPrefs.setTheme(context, MapTheme.AUTO)
            applyMapTheme()
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_theme_day) {
            NightPrefs.setTheme(context, MapTheme.DAY)
            applyMapTheme()
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_theme_night) {
            NightPrefs.setTheme(context, MapTheme.NIGHT)
            applyMapTheme()
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_voice_on) {
            voiceOn = true
            MapPrefs.setVoicePrompts(context, true)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_voice_off) {
            voiceOn = false
            MapPrefs.setVoicePrompts(context, false)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_next_stop_on) {
            showNextStop = true
            MapPrefs.setShowNextStop(context, true)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_next_stop_off) {
            showNextStop = false
            MapPrefs.setShowNextStop(context, false)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_auto_finish_on) {
            autoFinish = true
            MapPrefs.setAutoFinishOnArrive(context, true)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_auto_finish_off) {
            autoFinish = false
            MapPrefs.setAutoFinishOnArrive(context, false)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_chrome_dark) {
            MapPrefs.setChrome(context, MapChrome.DARK)
            root.setBackgroundColor(MapPrefs.chrome(context).color)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_chrome_black) {
            MapPrefs.setChrome(context, MapChrome.BLACK)
            root.setBackgroundColor(MapPrefs.chrome(context).color)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_chrome_slate) {
            MapPrefs.setChrome(context, MapChrome.SLATE)
            root.setBackgroundColor(MapPrefs.chrome(context).color)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_chrome_forest) {
            MapPrefs.setChrome(context, MapChrome.FOREST)
            root.setBackgroundColor(MapPrefs.chrome(context).color)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_buildings_on) {
            buildings3d = true
            MapPrefs.setBuildings3d(context, true)
            dashLocal.setBuildings3d(true)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_dashmap_classic) {
            MapPrefs.setDashModern(context, false)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_dashmap_modern) {
            MapPrefs.setDashModern(context, true)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_buildings_off) {
            buildings3d = false
            MapPrefs.setBuildings3d(context, false)
            dashLocal.setBuildings3d(false)
            refreshSettingsLabels()
        }
        wireSeg(R.id.gpx_route_fast) {
            MapPrefs.setRouteMode(context, RouteMode.FAST)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_route_fun) {
            MapPrefs.setRouteMode(context, RouteMode.FUN)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_avoid_tolls_on) {
            MapPrefs.setAvoidTolls(context, true)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_avoid_tolls_off) {
            MapPrefs.setAvoidTolls(context, false)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_avoid_hwy_on) {
            MapPrefs.setAvoidHighways(context, true)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_avoid_hwy_off) {
            MapPrefs.setAvoidHighways(context, false)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_curvy_on) {
            MapPrefs.setCurvyRoute(context, true)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_curvy_off) {
            MapPrefs.setCurvyRoute(context, false)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_road_on) {
            MapPrefs.setRoadNotices(context, true)
            refreshSettingsLabels()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_road_off) {
            MapPrefs.setRoadNotices(context, false)
            refreshSettingsLabels()
            roadClear()
            pendingPlace?.let { previewPlace(it) }
        }
        wireSeg(R.id.gpx_circuit_30) {
            MapPrefs.setFunCircuitKm(context, 30)
            refreshSettingsLabels()
            if (pendingPlace?.isLoop == true) rebuildLoop?.invoke()
        }
        wireSeg(R.id.gpx_circuit_60) {
            MapPrefs.setFunCircuitKm(context, 60)
            refreshSettingsLabels()
            if (pendingPlace?.isLoop == true) rebuildLoop?.invoke()
        }
        wireSeg(R.id.gpx_circuit_100) {
            MapPrefs.setFunCircuitKm(context, 100)
            refreshSettingsLabels()
            if (pendingPlace?.isLoop == true) rebuildLoop?.invoke()
        }
        fun startCircuit() {
            val loc = lastLoc
            if (loc == null) {
                statusView.text = context.getString(R.string.map_dash_need_gps_circuit)
                hideSheets()
                return
            }
            // With a destination: there and back to it (its distance decides the length). Without one: a loop of the
            // length chosen in the menu (30/60/100 km) from the current position.
            val chosen = pendingPlace?.takeIf { !it.isLoop }
            val loopKm = if (chosen == null) MapPrefs.funCircuitKm(context).coerceIn(10, 300) else 0
            // The pin of a loop is where it starts and ends: the rider.
            val place = chosen ?: MapPlace(
                context.getString(R.string.map_dash_loop_name, loopKm), loc.latitude, loc.longitude, category = MapPlace.LOOP,
            )
            val sameSpot = loopKm == 0 && GpxNav.haversineM(
                loc.latitude, loc.longitude, place.lat, place.lon,
            ) < 120.0
            if (sameSpot) {
                statusView.text = context.getString(R.string.map_dash_pick_away_circuit)
                hideSheets()
                return
            }
            hideSheets()
            statusView.text = if (loopKm > 0) {
                context.getString(R.string.map_dash_building_loop, loopKm)
            } else {
                context.getString(R.string.map_dash_building_circuit, place.name)
            }
            pendingPlace = place
            pendingRoute = null
            pendingRoutes = emptyList()
            selectedRouteIdx = 0
            inPreview = true
            follow = false
            speedZoom = false
            dashLocal.setDestination(place)
            dashLocal.clearRoutes()
            previewName.text = place.name
            previewRoad(null)
            previewMeta.text = if (loopKm > 0) context.getString(R.string.map_dash_building_loop, loopKm) else context.getString(R.string.map_dash_there_back_returning)
            refreshChrome()
            val onCircuitResult: (List<OsrmRouter.Route>) -> Unit = { routes ->
                    main.post {
                        if (!isAlive() || released || pendingPlace != place) return@post
                        if (routes.isEmpty()) {
                            previewMeta.text = context.getString(R.string.map_dash_no_circuit)
                            return@post
                        }
                        pendingRoutes = routes
                        selectRoute(0, loc, place)
                        previewMeta.text = listOfNotNull(
                            previewMeta.text?.toString()?.takeIf { it.isNotBlank() },
                            context.getString(R.string.map_dash_there_back_returns).takeIf { loopKm == 0 },
                        ).joinToString(" · ")
                    }
                }
            val onCircuitError: (String) -> Unit = { err ->
                    main.post {
                        if (!isAlive() || released) return@post
                        previewMeta.text = err
                        statusView.text = err
                    }
                }
            if (loopKm > 0) {
                OfflineRouter.loopCircuitAsync(context, loc.latitude, loc.longitude, loopKm, onCircuitResult, onCircuitError)
            } else {
                OfflineRouter.circuitAlternativesAsync(
                    context, loc.latitude, loc.longitude, place.lat, place.lon, onCircuitResult, onCircuitError,
                )
            }
            if (voiceOn) voiceLocal.say(R.string.map_dash_voice_building_circuit)
        }
        rebuildLoop = { startCircuit() }
        root.findViewById<Button>(R.id.gpx_create_circuit)?.setOnClickListener { startCircuit() }
        wirePreviewAction(R.id.gpx_preview_circuit) { startCircuit() }
        root.findViewById<View>(R.id.gpx_pill_circuit)?.setOnClickListener { startCircuit() }
        val lapTick = object : Runnable {
            override fun run() {
                if (released || !lapTimer.isOn) return
                paintLapHud()
                main.postDelayed(this, 100)
            }
            fun paintLapHud() {
                val card = root.findViewById<View>(R.id.gpx_lap_card) ?: return
                val currentTv = root.findViewById<TextView>(R.id.gpx_lap_current) ?: return
                val metaTv = root.findViewById<TextView>(R.id.gpx_lap_meta) ?: return
                val pill = root.findViewById<TextView>(R.id.gpx_pill_lap)
                val h = lapTimer.hud(System.currentTimeMillis())
                if (!h.on) {
                    card.visibility = View.GONE
                    pill?.text = context.getString(R.string.gpx_lap)
                    return
                }
                card.visibility = View.VISIBLE
                pill?.text = context.getString(R.string.gpx_lap_stop)
                currentTv.text = if (h.waiting) context.getString(R.string.gpx_lap_pass_sf)
                else context.getString(R.string.map_dash_lap_current, h.lap, LapTimer.formatMs(h.currentMs))
                val last = h.lastMs?.let { LapTimer.formatMs(it) } ?: "—"
                val best = h.bestMs?.let { LapTimer.formatMs(it) } ?: "—"
                metaTv.text = context.getString(R.string.map_dash_lap_last_best, last, best)
            }
        }
        fun paintLapHud() = lapTick.paintLapHud()
        root.findViewById<View>(R.id.gpx_pill_lap)?.setOnClickListener {
            if (lapTimer.isOn) {
                lapTimer.stop()
                main.removeCallbacks(lapTick)
                paintLapHud()
                refreshPins()
                statusView.text = context.getString(R.string.map_dash_lap_timer_off)
            } else {
                val loc = lastLoc
                if (loc == null) {
                    statusView.text = context.getString(R.string.map_dash_need_gps_lap)
                    return@setOnClickListener
                }
                lapTimer.arm(loc.latitude, loc.longitude)
                paintLapHud()
                refreshPins()
                main.removeCallbacks(lapTick)
                main.post(lapTick)
                statusView.text = context.getString(R.string.map_dash_lap_armed_status)
                if (voiceOn) voiceLocal.say(R.string.map_dash_voice_lap_armed)
                log("[LAP] armed")
            }
        }
        if (GpxSession.pendingCircuit) {
            GpxSession.pendingCircuit = false
            main.postDelayed({
                if (!isAlive() || released) return@postDelayed
                startCircuit() // with a destination: there and back; without: a loop of the chosen length
            }, 600)
        }
        // Legacy cycle buttons (gone in layout) — keep working if an old layout is inflated.
        root.findViewById<Button>(R.id.gpx_set_units)?.setOnClickListener {
            units = MapPrefs.cycleUnits(context)
            applyUnitLabels()
            refreshSettingsLabels()
        }
        root.findViewById<Button>(R.id.gpx_set_theme)?.setOnClickListener {
            NightPrefs.cycle(context)
            applyMapTheme()
            refreshSettingsLabels()
        }
        root.findViewById<Button>(R.id.gpx_set_voice)?.setOnClickListener {
            voiceOn = !voiceOn
            MapPrefs.setVoicePrompts(context, voiceOn)
            refreshSettingsLabels()
        }
        root.findViewById<Button>(R.id.gpx_set_next)?.setOnClickListener {
            showNextStop = !showNextStop
            MapPrefs.setShowNextStop(context, showNextStop)
            refreshSettingsLabels()
        }
        root.findViewById<Button>(R.id.gpx_set_arrive)?.setOnClickListener {
            autoFinish = !autoFinish
            MapPrefs.setAutoFinishOnArrive(context, autoFinish)
            refreshSettingsLabels()
        }
        root.findViewById<Button>(R.id.gpx_set_chrome)?.setOnClickListener {
            MapPrefs.cycleChrome(context)
            root.setBackgroundColor(MapPrefs.chrome(context).color)
            refreshSettingsLabels()
        }
        root.findViewById<Button>(R.id.gpx_set_3d)?.setOnClickListener {
            buildings3d = !buildings3d
            MapPrefs.setBuildings3d(context, buildings3d)
            dashLocal.setBuildings3d(buildings3d)
            refreshSettingsLabels()
        }
        recordBtn.setOnClickListener {
            val rec = TripLogger.get(context)
            if (rec.recording) {
                rec.stopAndSave()
                statusView.text = context.getString(R.string.map_dash_rec_saved)
                if (voiceOn) voiceLocal.say(R.string.map_dash_voice_rec_saved)
            } else {
                val ok = rec.start()
                statusView.text = if (ok) context.getString(R.string.map_dash_rec_running) else context.getString(R.string.map_dash_rec_failed)
                if (ok && voiceOn) voiceLocal.say(R.string.map_dash_voice_rec_started)
            }
            refreshSettingsLabels()
        }

        dashLocal.setOnLongPress { lat, lon ->
            main.post {
                if (!isAlive() || released) return@post
                hideSheets()
                val place = MapPlace(
                    "Dropped pin", lat, lon, "pin",
                    String.format("%.5f, %.5f", lat, lon),
                )
                if (voiceOn) voiceLocal.say(R.string.map_dash_voice_pin_dropped)
                showPinSetup(place)
            }
        }

        GpxSession.setTouchTarget(root)

        // Handlebar / Controls pad → same ButtonMap actions as AA (knob = focus, Select = OK).
        if (projected) {
            var focusIdx = 0
            var focusedView: View? = null
            val focusColor = 0xFFFF9800.toInt()
            val focusFill = 0x66FF9800
            val endBar = root.findViewById<View>(R.id.gpx_end_bar)
            fun clearFocusPaint(v: View?) {
                if (v == null) return
                // Never scale focus — 1.18× dragged place names / chips outside the panel.
                v.scaleX = 1f
                v.scaleY = 1f
                v.elevation = 0f
                v.translationZ = 0f
                v.alpha = 1f
                try {
                    v.foreground = null
                } catch (_: Exception) {
                }
            }
            fun paintFocus(v: View) {
                clearFocusPaint(focusedView)
                focusedView = v
                v.scaleX = 1f
                v.scaleY = 1f
                v.elevation = 12f
                v.translationZ = 8f
                v.alpha = 1f
                try {
                    val d = context.resources.displayMetrics.density
                    val ring = android.graphics.drawable.GradientDrawable().apply {
                        setColor(focusFill)
                        setStroke((5 * d).toInt(), focusColor)
                        cornerRadius = 12 * d
                    }
                    v.foreground = ring
                } catch (_: Exception) {
                }
                try {
                    // Keep focused row inside the ScrollView without expanding past edges.
                    v.requestRectangleOnScreen(
                        android.graphics.Rect(0, 0, v.width.coerceAtLeast(1), v.height.coerceAtLeast(1)),
                        true,
                    )
                } catch (_: Exception) {
                }
            }
            fun collectFocusables(): List<View> {
                val out = ArrayList<View>()
                fun add(v: View?) {
                    if (v == null) return
                    if (v.visibility != View.VISIBLE || !v.isShown || !v.isEnabled) return
                    if (!v.isClickable && !v.isFocusable) return
                    out.add(v)
                }
                fun addChildren(host: ViewGroup?) {
                    if (host == null || host.visibility != View.VISIBLE) return
                    for (i in 0 until host.childCount) add(host.getChildAt(i))
                }
                when {
                    arriveCard.visibility == View.VISIBLE -> {
                        add(root.findViewById(R.id.gpx_arrive_park))
                        add(root.findViewById(R.id.gpx_arrive_find))
                        add(root.findViewById(R.id.gpx_arrive_done))
                    }
                    previewCard.visibility == View.VISIBLE -> {
                        add(root.findViewById(R.id.gpx_preview_go))
                        add(root.findViewById(R.id.gpx_preview_circuit))
                        add(root.findViewById(R.id.gpx_preview_cancel))
                        add(root.findViewById(R.id.gpx_preview_save))
                        add(root.findViewById(R.id.gpx_preview_home))
                        add(root.findViewById(R.id.gpx_preview_marker))
                        addChildren(previewAlts)
                    }
                    searchPanel.visibility == View.VISIBLE -> {
                        addChildren(searchChips)
                        addChildren(searchResults)
                        add(root.findViewById(R.id.gpx_search_go))
                        add(root.findViewById(R.id.gpx_search_close))
                    }
                    menuPanel.visibility == View.VISIBLE -> {
                        add(root.findViewById(R.id.gpx_end))
                        add(root.findViewById(R.id.gpx_park))
                        add(root.findViewById(R.id.gpx_go_home))
                        add(root.findViewById(R.id.gpx_set_home))
                        add(root.findViewById(R.id.gpx_recalc))
                        add(recordBtn)
                        add(root.findViewById(R.id.gpx_create_circuit))
                        add(followBtn)
                        add(northBtn)
                        add(muteBtn)
                        add(root.findViewById(R.id.gpx_zoom_out))
                        add(root.findViewById(R.id.gpx_zoom_in))
                        add(root.findViewById(R.id.gpx_menu_close))
                    }
                    else -> {
                        // Navigating: End first so Select stops the route without hunting.
                        if (hudBottom.visibility == View.VISIBLE) add(endBar)
                        if (searchPill.visibility == View.VISIBLE) {
                            add(searchPill)
                            if (circuitPill?.visibility == View.VISIBLE) add(circuitPill)
                        }
                        add(root.findViewById(R.id.gpx_btn_recenter))
                        add(root.findViewById(R.id.gpx_btn_overview))
                        add(root.findViewById(R.id.gpx_btn_zoom_in))
                        add(root.findViewById(R.id.gpx_btn_zoom_out))
                        add(root.findViewById(R.id.gpx_btn_mute))
                        add(root.findViewById(R.id.gpx_btn_north))
                        add(root.findViewById(R.id.gpx_open_menu))
                    }
                }
                return out
            }
            val goBtn = root.findViewById<View>(R.id.gpx_preview_go)
            fun ensureFocus(prefer: String = "default") {
                val list = collectFocusables()
                if (list.isEmpty()) {
                    clearFocusPaint(focusedView)
                    focusedView = null
                    return
                }
                when (prefer) {
                    "go" -> {
                        val i = goBtn?.let { list.indexOf(it) } ?: -1
                        if (i >= 0) focusIdx = i
                    }
                    "end" -> {
                        val i = endBar?.let { list.indexOf(it) } ?: -1
                        if (i >= 0) focusIdx = i
                    }
                    else -> if (focusedView !in list) focusIdx = 0
                }
                focusIdx = focusIdx.coerceIn(0, list.lastIndex)
                paintFocus(list[focusIdx])
            }
            fun moveFocus(delta: Int) {
                val list = collectFocusables()
                if (list.isEmpty()) return
                val cur = focusedView?.let { list.indexOf(it) } ?: -1
                focusIdx = if (cur >= 0) {
                    (cur + delta).mod(list.size)
                } else {
                    0
                }
                paintFocus(list[focusIdx])
            }
            fun defaultPrefer(): String = when {
                previewCard.visibility == View.VISIBLE -> "go"
                liveMode != GpxSession.Mode.FREE_RIDE && !inPreview -> "end"
                else -> "default"
            }
            fun toggleMenu() {
                if (menuPanel.visibility == View.VISIBLE) {
                    hideSheets()
                    ensureFocus(defaultPrefer())
                } else {
                    showMenu()
                    ensureFocus()
                }
            }
            fun toggleSearch() {
                if (searchPanel.visibility == View.VISIBLE) {
                    hideSheets()
                    ensureFocus(defaultPrefer())
                } else {
                    showSearch()
                    ensureFocus()
                }
            }
            fun handleMapKey(code: Int) {
                if (released || !isAlive()) return
                when (code) {
                    AaInput.KEY_ENTER -> {
                        ensureFocus()
                        val v = focusedView
                        if (v != null) v.performClick() else log("[GPX] Select — nothing focused")
                    }
                    AaInput.KEY_BACK -> {
                        when {
                            arriveCard.visibility == View.VISIBLE -> hideArriveCard()
                            previewCard.visibility == View.VISIBLE -> cancelPreview()
                            searchPanel.visibility == View.VISIBLE ||
                                menuPanel.visibility == View.VISIBLE -> hideSheets()
                            else -> log("[GPX] Back — idle")
                        }
                        ensureFocus(defaultPrefer())
                    }
                    // Universal map: ×2 → D-pad ←/→ (focus). HOME (Select hold) = menu.
                    AaInput.KEY_HOME -> toggleMenu()
                    AaInput.KEY_ASSISTANT -> toggleSearch()
                    AaInput.KEY_LEFT, AaInput.KEY_UP -> moveFocus(-1)
                    AaInput.KEY_RIGHT, AaInput.KEY_DOWN -> moveFocus(+1)
                    else -> log("[GPX] unused key $code")
                }
            }
            MapInputBridge.scrollSink = { delta ->
                main.post {
                    if (released || !isAlive()) return@post
                    moveFocus(delta)
                }
            }
            MapInputBridge.keySink = { code ->
                main.post {
                    if (released || !isAlive()) return@post
                    handleMapKey(code)
                }
            }
            onChromeFocus = { prefer ->
                main.post {
                    if (released || !isAlive()) return@post
                    ensureFocus(prefer)
                }
            }
            main.post { ensureFocus(defaultPrefer()) }
            log("[GPX] handlebar focus nav armed (ButtonMap → Map)")
        }

        log(
            "[GPX] dash map — mode=$liveMode " +
                "pts=${track?.points?.size ?: 0} wpt=${track?.waypoints?.size ?: 0} " +
                "len=${liveNav?.let { GpxNav.formatDistance(it.totalM, units) } ?: "—"}",
        )

        // The speed on the map is as good as its GPS reading: 5 s without one and it goes, as on the dashboards. It used to
        // stay at the last one: 45 km/h for as long as the GPS was away.
        var speedAt = 0L
        var speedGone = false
        /** Only the GPS (or the OBD in a tunnel) knows the speed; a position from the network has none and would paint a 0. */
        fun knowsSpeed(loc: Location) = loc.hasSpeed() || loc.provider == LocationManager.GPS_PROVIDER
        fun paintSpeed(speedKmh: Float) {
            chipSpeed.text = GpxNav.formatSpeed(speedKmh, units)
            chipSpeedUnit?.text = GpxNav.speedUnitLabel(units)
        }
        fun dropOldSpeed(obdMs: Double?) {
            if (speedAt == 0L || android.os.SystemClock.elapsedRealtime() - speedAt <= SPEED_MAX_AGE_MS) return
            if (obdMs != null) {
                paintSpeed((obdMs * 3.6).toFloat())
                wSpeed.text = chipSpeed.text
                speedGone = false
                return
            }
            if (speedGone) return
            speedGone = true
            log("[MAP] no GPS for ${SPEED_MAX_AGE_MS / 1000} s: the old speed goes (${if (projected) "dash" else "phone"})")
            chipSpeed.text = "—"
            chipSpeed.setTextColor(0xFFFFFFFF.toInt())
            chipSpeedUnit?.text = context.getString(R.string.map_dash_no_gps)
            wSpeed.text = "—"
            statusView.text = context.getString(R.string.map_dash_no_gps)
        }

        fun applyProgress(prog: GpxNav.Progress?, speedKmh: Float, loc: Location) {
            if (knowsSpeed(loc)) wSpeed.text = GpxNav.formatSpeed(speedKmh, units)
            val nav = liveNav
            val dest = liveDest
            if (prog != null && nav != null) {
                noteStart(maxOf(prog.remainM, dest?.let { GpxNav.haversineM(loc.latitude, loc.longitude, it.lat, it.lon) } ?: 0.0))
                dashLocal.setRouteRemain(nav.pointsAhead(prog).map { it.lat to it.lon })
                wTime.text = GpxNav.formatEta(prog.etaSec)
                wEta.text = GpxNav.formatArrival(prog.etaSec)
                wLeft.text = GpxNav.formatDistance(prog.remainM, units)
                wAlt.text = altitudeText(prog.altitudeM, loc)
                statusView.setTextColor(
                    if (prog.offTrackM > 80) statusColorOff else statusColorNormal,
                )
                // The maneuver card always carries content while navigating (Google-style).
                // Off the road: compass vs bearing-to-snap → turn left / right / go ahead
                // until back on the route; then normal turn-by-turn.
                val turn = prog.upcomingTurn
                maneuverRow.visibility = View.VISIBLE
                when {
                    // To a destination a new route is on its way: pointing at the old one meanwhile only confuses. With no
                    // answer (no network) the way back to it is all there is.
                    offRoute.leaving && liveMode == GpxSession.Mode.NAV_TO && dest?.isLoop != true && rerouteWaitMs == REROUTE_WAIT_MS -> {
                        showManeuver(GpxNav.TurnDir.STRAIGHT)
                        cueDist.text = GpxNav.formatDistance(prog.remainM, units)
                        cueView.text = context.getString(R.string.map_dash_routing)
                        showLanes(null)
                    }
                    prog.offTrackM > GpxNav.OFF_ROUTE_GUIDE_M -> {
                        val toSnap = GpxNav.bearingDeg(
                            loc.latitude, loc.longitude, prog.snapLat, prog.snapLon,
                        )
                        val dir = GpxNav.dirToFace(bestBearing(), toSnap)
                        showManeuver(dir)
                        cueDist.text = GpxNav.formatDistance(prog.offTrackM, units)
                        cueView.text = GpxNav.joinRouteWord(dir)
                        showLanes(null)
                        // To a destination the route is recalculated from where the rider is, so "turn towards the
                        // route, 41 m" only adds noise (heard as "route 41", "route 54": rc5 ride, 9 Dec). On a GPX
                        // track there is no recalculation and the spoken way back is the guidance.
                        if (voiceOn && liveMode != GpxSession.Mode.NAV_TO) voiceLocal.onJoinRoute(dir, prog.offTrackM, units)
                    }
                    turn != null -> {
                        showManeuver(turn.dir, turn)
                        cueDist.text = GpxNav.formatDistance(turn.distanceFromRiderM, units)
                        cueView.text = turn.title ?: maneuverWord(turn.dir)
                        showLanes(turn)
                        if (voiceOn) voiceLocal.onProgress(prog, units, loc.speed)
                    }
                    else -> {
                        // On route, no turn ahead → show the run-in to the destination.
                        showFlag()
                        cueDist.text = GpxNav.formatDistance(prog.remainM, units)
                        cueView.text = context.getString(R.string.map_dash_to_dest, dest?.name ?: GpxSession.trackName)
                        showLanes(null)
                        if (voiceOn) voiceLocal.onProgress(prog, units, loc.speed)
                    }
                }
                // The end of a GPX was never told either. Said once each time it is ridden to: a circuit has several laps.
                if (liveMode == GpxSession.Mode.GPX && prog.offTrackM <= 80.0) {
                    if (prog.remainM > 200.0) onWayToEnd = true
                    else if (prog.atEnd && onWayToEnd) {
                        onWayToEnd = false
                        log("[GPX] end of the track")
                        GpxSession.routeRidden()
                        if (voiceOn) voiceLocal.say(R.string.map_dash_voice_destination_reached)
                    }
                }
                if (prog.atEnd && !destArrivedSpoken && canDeclareArrival(prog.remainM)) {
                    destArrivedSpoken = true
                    log("[GPX] arrived")
                    if (voiceOn) voiceLocal.say(R.string.map_dash_voice_destination_reached)
                    if (autoFinish) {
                        main.postDelayed({
                            finishToFreeRideUi(R.string.map_dash_arrived, offerParking = true, aloud = false)
                            refreshChrome()
                        }, 2_000L)
                    } else {
                        showArriveCard(dest?.name)
                    }
                }
            } else if (dest != null) {
                val dM = GpxNav.haversineM(loc.latitude, loc.longitude, dest.lat, dest.lon)
                noteStart(dM)
                // In a straight line and with no road yet, any arrival time would be made up.
                wTime.text = "—"
                wEta.text = "—"
                wLeft.text = GpxNav.formatDistance(dM, units)
                wAlt.text = altitudeText(null, loc)
                dashLocal.setToDest(loc.latitude, loc.longitude, dest.lat, dest.lon)
                // No road polyline yet — compass toward the pin (same left/right/ahead).
                val toDest = GpxNav.bearingDeg(
                    loc.latitude, loc.longitude, dest.lat, dest.lon,
                )
                val dir = GpxNav.dirToFace(bestBearing(), toDest)
                maneuverRow.visibility = View.VISIBLE
                showManeuver(dir)
                cueDist.text = GpxNav.formatDistance(dM, units)
                cueView.text = when (dir) {
                    GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> context.getString(R.string.map_dash_go_ahead)
                    else -> GpxNav.joinRouteWord(dir)
                }
                showLanes(null)
                if (osrmBusy) {
                    showFlag()
                    cueView.text = context.getString(R.string.map_dash_routing)
                }
                // Only when no road came back: it said "turn left toward the route, 54 kilometres" before every route.
                if (voiceOn && osrmRequested && !osrmBusy && dM > GpxNav.OFF_ROUTE_GUIDE_M) {
                    voiceLocal.onJoinRoute(dir, dM, units)
                }
                // A round trip ends where it starts: with stops ahead, being next to the destination is not arriving.
                if (dM < 80 && !destArrivedSpoken && RoutePlan.stops.isEmpty() && canDeclareArrival(dM)) {
                    destArrivedSpoken = true
                    if (voiceOn) voiceLocal.say(R.string.map_dash_voice_arriving_at, dest.name)
                    if (autoFinish) {
                        main.postDelayed({
                            finishToFreeRideUi(R.string.map_dash_arrived, offerParking = true, aloud = false)
                            refreshChrome()
                        }, 2_500L)
                    } else {
                        showArriveCard(dest.name)
                    }
                }
            } else {
                wTime.text = "—"
                wLeft.text = "—"
                wEta.text = "—"
                wAlt.text = altitudeText(null, loc)
                maneuverRow.visibility = View.GONE
                laneView.visibility = View.GONE
                nextView.visibility = View.GONE
                statusView.setTextColor(statusColorNormal)
            }
        }

        // Compass turns update the join-route arrow without waiting for a GPS tick.
        onHeadingTick = headingTick@{
            if (released || !isAlive() || inPreview) return@headingTick
            val loc = lastLoc ?: return@headingTick
            val nav = liveNav
            val prog = nav?.progress(
                loc.latitude, loc.longitude, loc.speed,
                if (loc.hasAltitude()) loc.altitude else null, units,
            )
            val needGuide = when {
                prog != null && prog.offTrackM > GpxNav.OFF_ROUTE_GUIDE_M -> true
                prog == null && liveDest != null -> true
                else -> false
            }
            if (needGuide) applyProgress(prog, loc.speed * 3.6f, loc)
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        locationManager = lm
        val realListener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                if (!isAlive() || released) return
                lastLoc = loc
                // The style was chosen when there was no position yet: at the first fix, look again (mainland China).
                if (ChinaMap.noteFirstFix(context, loc.latitude, loc.longitude)) {
                    log("[MAP] first fix in mainland China: map style applied again")
                    applyMapTheme()
                }
                syncPlacesIfChanged()
                if (knowsSpeed(loc)) {
                    speedAt = loc.elapsedRealtimeNanos / 1_000_000L
                    speedGone = false
                    paintSpeed(loc.speed * 3.6f)
                }
                rideStats.onLocation(loc.latitude, loc.longitude, loc.speed)
                if (lapTimer.onFix(loc.latitude, loc.longitude, loc.time.takeIf { it > 0L }
                        ?: System.currentTimeMillis())
                ) {
                    val h = lapTimer.hud(System.currentTimeMillis())
                    val last = h.lastMs?.let { LapTimer.formatMs(it) } ?: ""
                    statusView.text = context.getString(R.string.map_dash_lap_status, h.finished, last)
                    if (voiceOn) voiceLocal.say(R.string.map_dash_voice_lap, h.finished)
                    log("[LAP] finished #${h.finished} $last best=${h.bestMs?.let { LapTimer.formatMs(it) }}")
                }
                paintLapHud()
                val alt = if (loc.hasAltitude()) loc.altitude else null
                val dest = liveDest
                // The way round is the rider's choice in the preview ("Reverse"). It used to be guessed here at the
                // first fix and the track flipped without asking; riding against the chosen way is "off the route".
                val nav = liveNav
                if (liveMode == GpxSession.Mode.NAV_TO && dest != null && nav == null && !osrmRequested) {
                    osrmRequested = true
                    requestOsrm(loc, "start")
                }
                val now = System.currentTimeMillis()
                // Radares, tramos and the road limit from the safety data; off: the Overpass fallback below.
                val sui = safety.onFix(loc, safety.routeFor(nav) { nav?.pointsRemain(0).orEmpty() })
                chipSpeed.setTextColor(if (sui.over) 0xFFFF5252.toInt() else 0xFFFFFFFF.toInt())
                sui.pins?.let { cameraPins = it; dashLocal.setCameras(it + roadPins) }
                if (sui.active) {
                    wLimit.text = sui.limitText ?: "—"
                    chipLimit.text = sui.limitText.orEmpty()
                    chipLimit.visibility = if (sui.limitText != null) View.VISIBLE else View.GONE
                }
                if (!sui.active && now - lastSpeedFetchMs > 12_000L) {
                    lastSpeedFetchMs = now
                    OverpassClient.maxspeedAsync(loc.latitude, loc.longitude) { lim ->
                        main.post {
                            if (!isAlive() || released) return@post
                            val label = OverpassClient.formatLimit(lim, units)
                            wLimit.text = label
                            // EU-style round sign: just the number (no yellow "LIMIT" text).
                            if (label.isNotBlank() && label != "—") {
                                chipLimit.visibility = View.VISIBLE
                                chipLimit.text = label
                            } else {
                                chipLimit.visibility = View.GONE
                            }
                        }
                    }
                }
                val fix = nav?.progress(loc.latitude, loc.longitude, loc.speed, alt, units)
                val follows = navPeer?.let { GpxNavSync.passive(it) } == true
                // Arriving counts from the last stop: a round trip has its destination next to where it set off.
                if (liveMode == GpxSession.Mode.NAV_TO && dest != null && RoutePlan.stops.isNotEmpty()) {
                    navStartDistM = maxOf(200.0, GpxNav.haversineM(loc.latitude, loc.longitude, dest.lat, dest.lon))
                }
                // The stops of a route to a destination: the map in charge takes them off the list as they are reached.
                if (liveMode == GpxSession.Mode.NAV_TO && !follows) {
                    RoutePlan.advance(
                        loc.latitude, loc.longitude, if (loc.hasSpeed()) loc.speed.toDouble() else null,
                        fix?.takeIf { it.offTrackM <= RouteStopRules.ON_ROUTE_M }?.doneM,
                    ).forEach { s ->
                        log("[GPX] ${if (s.pass) "point ridden through" else "stop ${s.number} reached"}, ${RoutePlan.stops.size} left")
                        if (!s.pass) {
                            val text = MapPhrases.current().stopReached(s.name.ifBlank { null })
                            stopNotice = text
                            stopNoticeUntil = android.os.SystemClock.elapsedRealtime() + 10_000L
                            if (voiceOn) voiceLocal.speak(text, logged = "stop reached")
                        }
                    }
                }
                val prog = RoutePlan.next?.takeIf { liveMode == GpxSession.Mode.NAV_TO }?.let { s ->
                    fix?.copy(
                        nextWaypoint = GpxPoint(s.lat, s.lon, null, s.name.ifBlank { context.getString(R.string.stop_generic, s.number) }),
                        nextWaypointM = RoutePlan.metresToNext(fix.doneM)?.takeIf { fix.offTrackM <= RouteStopRules.ON_ROUTE_M }
                            ?: GpxNav.haversineM(loc.latitude, loc.longitude, s.lat, s.lon),
                    )
                } ?: fix
                val bend = if (prog != null && prog.offTrackM <= GpxNav.OFF_ROUTE_GUIDE_M && loc.hasSpeed() &&
                    SafetySettings.isOn(safetyPrefs.getBoolean(SafetySettings.bendsKey))
                ) bends.update(prog.doneM, loc.speed.toDouble()) else null
                if (bend == null) bendToSay = null
                else if (bend.isNew) {
                    bendToSay = bend.warning
                    if (!follows) log("[SAFETY] sharp bend in ${bend.warning.distance.toInt()} m, radius ${bend.warning.bend.radius.toInt()} m${if (bend.warning.series) ", several" else ""}")
                }
                // A track to follow has its closures too; the route to a destination brings them (applyRoadRoute).
                if (liveMode == GpxSession.Mode.GPX && nav != null && roadFor !== nav && RoadNotices.enabled(context)) {
                    roadFor = nav
                    road.take(OsrmRouter.Route(nav.pointsRemain(0), nav.totalM, nav.totalM / 14.0, emptyList()), fresh = true)
                }
                // On the route, or about to set off: where the rider is along it.
                val roadM = prog?.takeIf { it.offTrackM <= GpxNav.OFF_ROUTE_GUIDE_M }?.doneM
                val near = roadM?.let { road.near(it, if (loc.hasSpeed()) loc.speed.toDouble() else 0.0) }
                if (near == null) roadNear = null
                else if (near.isNew) {
                    roadNear = near
                    if (!follows) log("[road] ${near.ahead.event.kind.tag}${if (near.ahead.blocks) ", closed" else ""} in ${near.metres.toInt()} m")
                }
                if (roadM != null && road.timeToLook()) road.route?.let { r ->
                    RoadNotices.lookAgainAsync(context, r) { list ->
                        main.post {
                            if (!isAlive() || released || road.route !== r) return@post
                            val closed = road.looked(list, roadM)
                            if (!inPreview) drawPins(RoadDetour.pins(r, road.events))
                            val to = liveDest
                            if (closed && liveMode == GpxSession.Mode.NAV_TO && to != null && !to.isLoop && !osrmBusy && navPeer?.let { GpxNavSync.passive(it) } != true) {
                                log("[road] a road ahead has been closed: looking for another way")
                                requestOsrm(lastLoc ?: loc, "closed")
                            }
                        }
                    }
                }
                // All of it when setting off, for a quarter of a minute; then, each one on getting near.
                if (roadM != null) road.toShow(roadM)?.let { n ->
                    roadNotice = RoadEventText.line(context, n.events, n.avoided, between = "\n")?.let { "⚠ $it" }
                    roadNoticeUntil = android.os.SystemClock.elapsedRealtime() + 15_000L
                }
                if (android.os.SystemClock.elapsedRealtime() > roadNoticeUntil) roadNotice = null
                val card = listOfNotNull(sui.card, bend?.warning?.let { w ->
                    val what = context.getString(bendText(w))
                    "${if (w.bend.right) "↱" else "↰"} ${MapSafetyText.distance(w.distance, units)} · $what"
                }, (roadNotice ?: near?.let { n ->
                    "⚠ ${if (n.metres >= 50) "${MapSafetyText.distance(n.metres, units)} · " else ""}${RoadEventText.name(context, n.ahead)}"
                })).joinToString("\n")
                chipSafety?.let { c ->
                    // Across the top of the dash it shares the row with the turn: in what that one leaves, or under it when the
                    // name of an exit takes it all.
                    val turn = root.findViewById<View>(R.id.gpx_hud)
                    val at = c.layoutParams as? ViewGroup.MarginLayoutParams
                    if (root.width > root.height && !DashOnMap.windowed && turn != null && turn.height > 0 && at != null) {
                        val d = root.resources.displayMetrics.density
                        val turning = turn.visibility == View.VISIBLE
                        val left = root.width - at.rightMargin - (12 * d).toInt() - if (turning) turn.right else 0
                        val under = turning && left < 190 * d
                        // Under it, clear of the arrow in the middle.
                        c.maxWidth = (if (under) root.width / 2 - at.rightMargin - (30 * d).toInt() else left).coerceIn((170 * d).toInt(), (320 * d).toInt())
                        val top = if (under) turn.bottom + (8 * d).toInt() else turn.top
                        if (at.topMargin != top) { at.topMargin = top; c.layoutParams = at }
                    }
                    c.text = card
                    c.visibility = if (card.isNotEmpty()) View.VISIBLE else View.GONE
                }
                val speedKmh = loc.speed * 3.6f
                // Stops: a notice at each one (and at one off the route when its point is passed); the route goes on.
                nav?.takeStopEvents()?.forEach { e ->
                    val ph = MapPhrases.current()
                    val text = when (e) {
                        is GpxStops.Event.Reached -> ph.stopReached(e.stop.name)
                        is GpxStops.Event.Passed ->
                            if (e.stop.onRoute) null else ph.stopOffRoute(e.stop.name, GpxNav.formatDistance(e.stop.offsetM, units))
                    }
                    log("[GPX] stop ${e.stop.id} ${if (e is GpxStops.Event.Reached) "reached" else "passed"}${if (e.stop.onRoute) "" else " (off route ${e.stop.offsetM.toInt()} m)"}")
                    if (text != null) {
                        stopNotice = text
                        stopNoticeUntil = android.os.SystemClock.elapsedRealtime() + 10_000L
                        if (voiceOn) voiceLocal.speak(text, logged = "stop ${if (e is GpxStops.Event.Reached) "reached" else "off the route"}")
                    }
                }
                val noticeNow = stopNotice?.takeIf { android.os.SystemClock.elapsedRealtime() < stopNoticeUntil }
                statusView.text = when {
                    noticeNow != null -> noticeNow
                    nav != null -> GpxNav.formatHud(
                        speedKmh, rideStats.avgKmh(), prog, nav.totalM, units, showNextStop,
                    )
                    dest != null -> {
                        val dM = GpxNav.haversineM(
                            loc.latitude, loc.longitude, dest.lat, dest.lon,
                        )
                        context.getString(R.string.map_dash_hud_to_dest, GpxNav.formatSpeed(speedKmh, units), GpxNav.speedUnitLabel(units), GpxNav.formatDistance(dM, units), dest.name, GpxNav.formatSpeed(rideStats.avgKmh(), units))
                    }
                    else ->
                        context.getString(R.string.map_dash_hud_free_ride, GpxNav.formatSpeed(speedKmh, units), GpxNav.speedUnitLabel(units), GpxNav.formatSpeed(rideStats.avgKmh(), units))
                }
                if (speedGone) statusView.text = context.getString(R.string.map_dash_no_gps)
                turnAheadM = prog?.takeIf { it.offTrackM < 40 }?.upcomingTurn?.takeIf { it.exact }?.distanceFromRiderM
                applyProgress(prog, speedKmh, loc)
                // After the turns, which are worth more: with one about to be said, or being said, the bend is only drawn or waits.
                bendToSay?.let { w ->
                    val turnM = prog?.upcomingTurn?.distanceFromRiderM
                    if (turnM != null && GpxVoice.turnDue(turnM, loc.speed, SharpBendAlert.TURN_GAP_S)) bendToSay = null
                    else if (!voiceLocal.speaking) {
                        bendToSay = null
                        if (voiceOn) voiceLocal.say(bendText(w))
                    }
                }
                // What there is on the way, aloud: once the map has finished saying where it goes, and away from a turn.
                val roadTurn = prog?.upcomingTurn?.distanceFromRiderM?.let { GpxVoice.turnDue(it, loc.speed, ROAD_TURN_GAP_S) } == true
                // While another way is being looked for, the closed road waits: with one, it is told once, as gone around.
                if (roadM != null && road.hasNews() && !voiceLocal.speaking && !roadTurn && !osrmBusy) road.news(roadM)?.let { n ->
                    if (voiceOn) RoadEventText.aloud(spokenTexts(context), n, roadM, units)?.let { voiceLocal.speak(it, logged = "on the route: ${n.events.size}${if (n.avoided != null) ", goes around a closed road" else ""}") }
                }
                roadNear?.let { n ->
                    if (!voiceLocal.speaking && !roadTurn) {
                        roadNear = null
                        if (voiceOn && roadM != null) voiceLocal.speak(RoadEventText.ahead(spokenTexts(context), n.ahead, n.ahead.fromM - roadM, units), logged = "road: ${n.ahead.event.kind.tag}")
                    }
                }
                if (liveMode == GpxSession.Mode.NAV_TO && dest != null && !dest.isLoop && RoutePlan.waiting && !follows && !osrmBusy &&
                    (stopsAskedRev != RoutePlan.revision || now - stopsAskedMs > rerouteWaitMs)
                ) requestOsrm(loc, "stops")
                // Away from the route, or on it the other way: a new one from here ([OffRoute]). A loop keeps its line: the map
                // guides back to it.
                if (liveMode == GpxSession.Mode.NAV_TO && dest != null && !dest.isLoop && prog != null && loc.hasAccuracy() && loc.accuracy < 60f) {
                    val course = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1.5f) loc.bearing else null
                    val why = offRoute.update(prog.offTrackM, prog.trackBearingDeg, course, loc.speed, loc.accuracy)
                    val inARow = if (now - lastAutoRerouteMs < 60_000L) reroutesInARow else 0
                    val waitMs = if (rerouteWaitMs > REROUTE_WAIT_MS) rerouteWaitMs else OffRoute.waitMs(inARow)
                    if (why != null && now - lastAutoRerouteMs > waitMs && !follows) {
                        reroutesInARow = inARow + 1
                        lastAutoRerouteMs = now
                        log("[GPX] auto-reroute (${if (why == OffRoute.Why.WRONG_WAY) "the other way" else "off ${prog.offTrackM.toInt()}m, ${offRoute.away} fixes"})")
                        requestOsrm(loc, "recalc")
                    }
                }
                val moving = loc.hasSpeed() && loc.speed > 1.2f
                val brng = when {
                    loc.hasBearing() && moving -> loc.bearing.also { lastCourse = it }
                    projected && lastCourse != null -> lastCourse!!
                    headingUp && haveDeviceHeading && !projected -> deviceHeading
                    prog != null -> prog.trackBearingDeg
                    dest != null -> GpxNav.bearingDeg(
                        loc.latitude, loc.longitude, dest.lat, dest.lon,
                    )
                    else -> 0f
                }
                // Glue the puck to the route line when we're clearly on it — smooth, no
                // hopping between sparse points or landing ahead/behind the road.
                val onRoute = prog != null && prog.offTrackM < 40.0
                val meLat = if (onRoute) prog!!.snapLat else loc.latitude
                val meLon = if (onRoute) prog!!.snapLon else loc.longitude
                dashLocal.setMe(meLat, meLon, brng)
                if (follow && !inPreview) {
                    val z = if (speedZoom) followZoom(speedKmh) else if (projected) DASH_MAX_ZOOM else 16.0
                    dashLocal.follow(
                        meLat, meLon, brng, z,
                        headingUp = headingUp,
                        moving = moving,
                    )
                    lastMapBearing = if (headingUp) brng else 0f
                    quickNorth.rotation = if (headingUp) -lastMapBearing else 0f
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        // Without GPS (a tunnel) and with an OBD adapter, the position goes on with the OBD speed, as on iOS:
        // the map, the camera warnings and the average of a speed section do not stop at the tunnel mouth.
        val reckoning = DeadReckoning()
        val where = if (projected) "dash" else "phone"
        fun obdSpeedMs(): Double? = ObdLive.latest?.let {
            DeadReckoning.obdSpeedMs(it.speed, (System.currentTimeMillis() - it.wallTimeMs) / 1000.0)
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                val now = SafetyClock.nowSeconds()
                val age = (android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1e9
                if (DeadReckoning.isGood(if (loc.hasAccuracy()) loc.accuracy.toDouble() else null, age)) {
                    if (reckoning.isEstimating) log("[POS] GPS back after ${reckoning.meters.toInt()} m estimated with the OBD speed ($where)")
                    val course = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1.5f) loc.bearing.toDouble() else null
                    reckoning.trust(SafetyPoint(loc.latitude, loc.longitude), course, now)
                } else if (obdSpeedMs() != null && reckoning.canEstimate(now)) {
                    return   // a bad fix (tunnel: ±40…2000 m) would throw the map around; the estimate takes over
                }
                realListener.onLocationChanged(loc)
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        // Dusk on the road: the map on the dash used to keep the light it was opened with.
        val themeTick = object : Runnable {
            override fun run() {
                if (released) return
                main.postDelayed(this, THEME_LOOK_MS)
                if (!isAlive()) return
                if (NightPrefs.isNightNow(context) != nightShown) {
                    log("[MAP] day/night changed: the map follows")
                    applyMapTheme()
                }
            }
        }
        if (projected) main.postDelayed(themeTick, THEME_LOOK_MS)
        val reckonTick = object : Runnable {
            override fun run() {
                if (released) return
                main.postDelayed(this, 1_000L)
                if (!isAlive()) return
                dropOldSpeed(obdSpeedMs())
                val was = reckoning.isEstimating
                val nav = liveNav
                val route = safety.routeFor(nav) { nav?.pointsRemain(0).orEmpty() } ?: safety.sectionRoute()
                val e = reckoning.step(obdSpeedMs(), SafetyClock.nowSeconds()) { p, c, m -> RoadFollow.advance(p, c, m, route, safety.ways()) }
                if (e == null) {
                    if (was) log("[POS] estimate stopped after ${reckoning.meters.toInt()} m (no OBD speed, or too long without GPS) ($where)")
                    return
                }
                if (!was) log("[POS] no GPS: position estimated with the OBD speed ($where)")
                realListener.onLocationChanged(Location("obd").apply {
                    latitude = e.position.latitude
                    longitude = e.position.longitude
                    accuracy = e.accuracyMeters.toFloat()
                    bearing = e.courseDegrees.toFloat()
                    speed = e.speedMs.toFloat()
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                })
            }
        }
        main.postDelayed(reckonTick, 1_000L)
        locationListener = listener
        try {
            val ok = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_FINE_LOCATION,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (ok) {
                val provider = when {
                    lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                    else -> null
                }
                val specs = ArrayList<LocationFanout.Spec>()
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    // Standing still counts too: with a minimum distance the speed stayed at the last one ridden.
                    specs.add(LocationFanout.Spec(LocationManager.GPS_PROVIDER, 800L, 0f))
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    specs.add(LocationFanout.Spec(LocationManager.NETWORK_PROVIDER, 2_000L, 5f))
                }
                var subscribed = false
                if (specs.isNotEmpty()) {
                    if (!LocationHub.subscribe(context, this, specs, listener, Looper.getMainLooper())) {
                        throw IllegalStateException("location subscribe failed")
                    }
                    subscribed = true
                }
                if (subscribed) {
                    listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                        .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                        .maxByOrNull { it.time }
                        ?.let { listener.onLocationChanged(it) }
                } else {
                    statusView.text = context.getString(R.string.map_dash_no_gps_lower)
                }
            } else {
                statusView.text = context.getString(R.string.map_dash_location_off)
            }
        } catch (e: Exception) {
            log("[GPX] location failed: $e")
            statusView.text = context.getString(R.string.map_dash_gps_error)
        }
        // Same auto-log path as AA projection — rides on the built-in map land in Saved trips.
        TripAutoLog.setMapUiLive(context, true)
        return true
    }

    private fun maneuverWord(dir: GpxNav.TurnDir): String = when (dir) {
        GpxNav.TurnDir.LEFT -> context.getString(R.string.map_dash_man_left)
        GpxNav.TurnDir.RIGHT -> context.getString(R.string.map_dash_man_right)
        GpxNav.TurnDir.SHARP_LEFT -> context.getString(R.string.map_dash_man_sharp_left)
        GpxNav.TurnDir.SHARP_RIGHT -> context.getString(R.string.map_dash_man_sharp_right)
        GpxNav.TurnDir.SLIGHT_LEFT -> context.getString(R.string.map_dash_man_slight_left)
        GpxNav.TurnDir.SLIGHT_RIGHT -> context.getString(R.string.map_dash_man_slight_right)
        GpxNav.TurnDir.UTURN -> context.getString(R.string.map_dash_man_uturn)
        GpxNav.TurnDir.ROUNDABOUT -> context.getString(R.string.map_dash_man_roundabout)
        GpxNav.TurnDir.MERGE_LEFT, GpxNav.TurnDir.MERGE_RIGHT -> context.getString(R.string.map_dash_man_merge)
        GpxNav.TurnDir.FORK_LEFT -> context.getString(R.string.map_dash_man_keep_left)
        GpxNav.TurnDir.FORK_RIGHT -> context.getString(R.string.map_dash_man_keep_right)
        GpxNav.TurnDir.EXIT_LEFT, GpxNav.TurnDir.EXIT_RIGHT -> MapPhrases.current().exitTitle(null)
        GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> context.getString(R.string.map_dash_man_continue)
        GpxNav.TurnDir.ARRIVE -> context.getString(R.string.map_dash_man_arrive)
    }

    fun applyTheme() {
        dash?.applyTheme(NightPrefs.isNightNow(context))
    }

    /** Phone keeps configChanges so layout-land isn't re-inflated on rotate — adapt here. */
    fun onConfigurationChanged() {
        if (released) return
        val navigating = root.findViewById<View>(R.id.gpx_hud)?.visibility == View.VISIBLE
        adaptChromeLayout(navigating)
    }

    /**
     * Waze-style chrome that works on any size:
     * - Portrait: full-width top banner + full-width bottom metrics.
     * - Landscape: compact left cards with a hard max width + FAB lane on the right,
     *   FABs parked bottom-right so they never sit under the bars.
     */
    private fun adaptChromeLayout(navigating: Boolean = false) {
        // Projected: the bike's dash lays its own strip over the bottom of the picture (higher on the right, under its
        // speed readout), so everything anchored to the bottom goes above it. 9 Dec 2026, on the bike: the speed gauge
        // and the bottom figures were under that strip.
        val pictureH = root.height.takeIf { it > 0 } ?: root.resources.displayMetrics.heightPixels
        val pictureW = root.width.takeIf { it > 0 } ?: root.resources.displayMetrics.widthPixels
        // Speed and limit sit just above the strip. The taller reserve of the far right corner left them in the
        // middle of the map (rc8 ride, 11 Dec 2026).
        // In a dashboard ([DashOnMap.place]) there are no buttons on the right, and a design's rectangle may end above the
        // strip: until 3.0-rc4 the limit kept both margins and was in the middle of the rectangle (ride of 16 Dec 2026).
        val place = if (projected) DashOnMap.place else null
        val windowed = place?.windowed == true
        val insetBRight = this.insetB + when { place != null -> place.cover.right; projected -> MapCover.bottomPx(pictureH, pictureW); else -> 0 }
        val insetB = this.insetB + when { place != null -> place.cover.left; projected -> MapCover.bottomPx(pictureH, pictureW); else -> 0 }
        val hud = root.findViewById<LinearLayout>(R.id.gpx_hud) ?: return
        val bottom = root.findViewById<LinearLayout>(R.id.gpx_hud_bottom) ?: return
        val fabs = root.findViewById<LinearLayout>(R.id.gpx_quick_bar) ?: return
        val searchPill = root.findViewById<View>(R.id.gpx_search_pill)
        val speedChip = root.findViewById<View>(R.id.gpx_speed_chip)
        val cue = root.findViewById<TextView>(R.id.gpx_cue)
        val cueDist = root.findViewById<TextView>(R.id.gpx_cue_dist)
        val altCol = (root.findViewById<View>(R.id.gpx_l_alt)?.parent as? View)
        val wTime = root.findViewById<TextView>(R.id.gpx_w_time)
        val wLeft = root.findViewById<TextView>(R.id.gpx_w_left)
        val wEta = root.findViewById<TextView>(R.id.gpx_w_eta)
        val wAlt = root.findViewById<TextView>(R.id.gpx_w_alt)
        val d = root.resources.displayMetrics.density
        // A design's rectangle has the compact cards on a portrait dash too: it is wider than tall there.
        val land = windowed || root.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val edge = (8 * d).toInt()
        val fabLane = if (place != null) edge else (88 * d).toInt()

        fun lpOf(v: View): FrameLayout.LayoutParams {
            val cur = v.layoutParams
            val lp = if (cur is FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams(cur) // copy — mutating in place sometimes ignores gravity
            } else {
                FrameLayout.LayoutParams(cur?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                    cur?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            v.layoutParams = lp
            return lp
        }

        // Bottom bar always: TIME · ARRIVE · LEFT · ALT (speed/limit live on the gauge). A design's rectangle has room
        // for two: when one arrives and how far it is.
        for (v in listOf(altCol, wTime?.parent as? View, root.findViewById<View>(R.id.gpx_end_bar))) v?.visibility = if (windowed) View.GONE else View.VISIBLE

        // Keep search pill + search sheet clear of the punch-hole / status bar.
        searchPill?.let {
            lpOf(it).apply {
                gravity = Gravity.TOP or Gravity.START
                marginStart = (12 * d).toInt() + insetL
                topMargin = insetT + edge
                marginEnd = (12 * d).toInt() + insetR
            }
        }
        root.findViewById<View>(R.id.gpx_search_panel)?.setPadding(
            0, insetT, 0, 0,
        )

        if (land) {
            // Bike projection: denser chrome so FABs/speed don't cover TIME/ARRIVE/LEFT.
            val metricSp = if (windowed) 20f else if (projected) 26f else 32f
            val leftSp = if (windowed) 22f else if (projected) 30f else 38f
            val cueSp = if (windowed) 15f else if (projected) 18f else 22f
            val cueDistSp = if (windowed) 26f else if (projected) 38f else 36f
            // On the dash the arrow is read at a glance and from a metre away.
            root.findViewById<View>(R.id.gpx_cue_icon)?.let { v ->
                val side = ((if (projected && !windowed) 88 else 64) * d).toInt()
                if (v.layoutParams.width != side) v.layoutParams = v.layoutParams.apply { width = side; height = side }
            }
            val fabEnd = if (projected) (6 * d).toInt() + insetR else (12 * d).toInt() + insetR
            val speedBottom = if (projected) {
                // Clear the metrics card (~72dp) + gap so the gauge sits above TIME/ARRIVE/LEFT.
                (88 * d).toInt() + insetB
            } else {
                (12 * d).toInt() + insetB
            }

            // Left cards — roomy, content centered in each cell; leave FAB lane on the right.
            hud.setBackgroundResource(R.drawable.bg_nav_card)
            bottom.setBackgroundResource(R.drawable.bg_nav_card)
            hud.gravity = Gravity.CENTER_VERTICAL
            lpOf(hud).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                gravity = Gravity.TOP or Gravity.START
                marginStart = edge + insetL
                topMargin = edge + insetT
                marginEnd = fabLane + insetR
                leftMargin = marginStart
                rightMargin = marginEnd
            }
            if (windowed) hud.setPadding((10 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            else hud.setPadding(
                (18 * d).toInt(), (14 * d).toInt(), (22 * d).toInt(), (14 * d).toInt(),
            )
            // Plenty of width in landscape — don't clip road names early.
            cue?.maxWidth = if (windowed) (root.width - (130 * d).toInt()).coerceIn((120 * d).toInt(), (420 * d).toInt()) else (420 * d).toInt()
            cue?.maxEms = 24
            cue?.includeFontPadding = false
            cueDist?.includeFontPadding = false
            cueDist?.textSize = cueDistSp
            cue?.textSize = cueSp
            root.findViewById<View>(R.id.gpx_maneuver_row)?.let { row ->
                if (row is LinearLayout) row.gravity = Gravity.CENTER_VERTICAL
            }

            lpOf(bottom).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                gravity = Gravity.BOTTOM or Gravity.START
                marginStart = edge + insetL
                bottomMargin = edge + insetB
                marginEnd = fabLane + insetR
                leftMargin = marginStart
                rightMargin = marginEnd
            }
            if (windowed) bottom.setPadding((14 * d).toInt(), (7 * d).toInt(), (6 * d).toInt(), (7 * d).toInt())
            else bottom.setPadding(
                (22 * d).toInt(), (14 * d).toInt(), (22 * d).toInt(), (14 * d).toInt(),
            )
            listOfNotNull(wTime, wEta, wAlt).forEach {
                it.textSize = metricSp
                it.includeFontPadding = false
                it.gravity = Gravity.CENTER_HORIZONTAL
            }
            wLeft?.textSize = leftSp
            wLeft?.includeFontPadding = false
            wLeft?.gravity = Gravity.CENTER_HORIZONTAL
            // Equal, centered columns with breathing room (also when portrait XML is reused
            // after rotate because HudViewActivity keeps configChanges).
            val colGap = ((if (projected) 20 else 32) * d).toInt()
            val colMin = ((if (projected) 80 else 100) * d).toInt()
            listOfNotNull(wTime, wEta, wLeft, wAlt).forEachIndexed { i, tv ->
                val col = tv.parent as? LinearLayout ?: return@forEachIndexed
                col.gravity = Gravity.CENTER_HORIZONTAL
                col.orientation = LinearLayout.VERTICAL
                val lp = (col.layoutParams as? LinearLayout.LayoutParams)
                    ?: LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                lp.marginEnd = if (windowed) (12 * d).toInt() else if (i < 3) colGap else (24 * d).toInt()
                col.minimumWidth = if (windowed) (62 * d).toInt() else if (tv === wLeft) ((if (projected) 90 else 110) * d).toInt() else colMin
                col.layoutParams = lp
            }
            (bottom.getChildAt(0) as? LinearLayout)?.gravity = Gravity.CENTER_VERTICAL
            // Status line under the metrics adds empty vertical space — fold into the row via End.
            root.findViewById<View>(R.id.gpx_status)?.visibility = View.GONE

            // FABs flush END on the bike (same fix as phone portrait); phone landscape keeps a small inset.
            lpOf(fabs).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                gravity = Gravity.TOP or Gravity.END
                marginEnd = fabEnd
                rightMargin = fabEnd
                topMargin = edge + insetT
                bottomMargin = 0
                marginStart = 0
                leftMargin = 0
            }
            // Horizontal speed + limit, flush with the metrics bar bottom, left of the FAB lane.
            speedChip?.visibility = View.VISIBLE
            val gauge = speedChip?.findViewById<View>(R.id.gpx_chip_speed)?.parent as? View
            if (projected && gauge != null) {
                val glp = gauge.layoutParams
                glp.width = (84 * d).toInt()
                glp.height = (84 * d).toInt()
                gauge.layoutParams = glp
            }
            root.findViewById<TextView>(R.id.gpx_chip_speed)?.textSize = if (projected) 32f else 36f
            root.findViewById<TextView>(R.id.gpx_chip_speed_unit)?.textSize = if (projected) 11f else 12f
            val limitTv = root.findViewById<TextView>(R.id.gpx_chip_limit)
            limitTv?.textSize = if (projected) 20f else 22f
            (limitTv?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { mlp ->
                mlp.topMargin = 0
                mlp.marginStart = (12 * d).toInt()
                limitTv.layoutParams = mlp
            }
            (speedChip as? LinearLayout)?.orientation = LinearLayout.HORIZONTAL
            (speedChip as? LinearLayout)?.gravity = Gravity.CENTER_VERTICAL
            speedChip?.let {
                lpOf(it).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    // Clear the FAB column on the right; sits in the corner where the dash's strip is higher.
                    marginEnd = fabLane + insetR
                    rightMargin = marginEnd
                    bottomMargin = edge + insetBRight
                    topMargin = 0
                    marginStart = 0
                    leftMargin = 0
                }
            }
        } else {
            // Portrait: bar paints under the punch-hole; content padded below the camera.
            hud.setBackgroundResource(R.drawable.bg_nav_top_edge)
            bottom.setBackgroundResource(R.drawable.bg_nav_bottom_edge)
            hud.gravity = Gravity.CENTER
            lpOf(hud).apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                marginStart = 0
                marginEnd = 0
                leftMargin = 0
                rightMargin = 0
                topMargin = 0 // extend under cutout
            }
            hud.setPadding(
                (16 * d).toInt() + insetL,
                insetT + (10 * d).toInt(), // text/icons clear of punch-hole
                (16 * d).toInt() + insetR,
                (12 * d).toInt(),
            )
            cue?.maxWidth = (420 * d).toInt()
            cue?.maxEms = 20
            cueDist?.textSize = 32f
            cue?.textSize = 20f

            lpOf(bottom).apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                marginStart = 0
                marginEnd = 0
                leftMargin = 0
                rightMargin = 0
                bottomMargin = insetB
            }
            bottom.setPadding(
                (12 * d).toInt() + insetL,
                (10 * d).toInt(),
                (12 * d).toInt() + insetR,
                (10 * d).toInt(),
            )
            // Compact metrics so "12.3 km" fits; End lives on the row below.
            listOfNotNull(wTime, wEta, wAlt).forEach {
                it.textSize = 22f
                it.maxLines = 1
                it.ellipsize = android.text.TextUtils.TruncateAt.END
                it.gravity = Gravity.CENTER_HORIZONTAL
                it.includeFontPadding = false
            }
            wLeft?.textSize = 24f
            wLeft?.maxLines = 1
            wLeft?.ellipsize = android.text.TextUtils.TruncateAt.END
            wLeft?.gravity = Gravity.CENTER_HORIZONTAL
            wLeft?.includeFontPadding = false
            listOfNotNull(wTime, wEta, wLeft, wAlt).forEach { tv ->
                val col = tv.parent as? LinearLayout ?: return@forEach
                col.gravity = Gravity.CENTER_HORIZONTAL
                col.minimumWidth = 0
                val lp = (col.layoutParams as? LinearLayout.LayoutParams)
                    ?: LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                lp.width = 0
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.weight = if (tv === wLeft) 1.2f else 1f
                lp.marginEnd = 0
                col.layoutParams = lp
            }
            (bottom.getChildAt(0) as? LinearLayout)?.gravity = Gravity.CENTER_VERTICAL
            root.findViewById<View>(R.id.gpx_status)?.visibility = View.VISIBLE

            // Pin FABs flush to the right edge (clear any leftover left margins from land).
            lpOf(fabs).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginStart = 0
                leftMargin = 0
                marginEnd = (8 * d).toInt() + insetR
                rightMargin = marginEnd
                topMargin = 0
                bottomMargin = 0
            }
            fabs.bringToFront()
            // Gauge sits under the top banner while navigating (banner is full-bleed).
            speedChip?.visibility = View.VISIBLE
            root.findViewById<TextView>(R.id.gpx_chip_speed)?.textSize = 36f
            root.findViewById<TextView>(R.id.gpx_chip_speed_unit)?.textSize = 12f
            root.findViewById<TextView>(R.id.gpx_chip_limit)?.textSize = 20f
            if (projected) (speedChip as? LinearLayout)?.let { chip ->
                // On a portrait dash: a column over the bottom panel, on the left. Under the turn it covered its second line,
                // and the limit went behind the buttons.
                chip.orientation = LinearLayout.VERTICAL
                chip.gravity = Gravity.CENTER_HORIZONTAL
                chip.findViewById<View>(R.id.gpx_chip_limit)?.let { v ->
                    (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.marginStart = 0; it.topMargin = (6 * d).toInt(); v.layoutParams = it }
                }
            }
            speedChip?.let {
                lpOf(it).apply {
                    if (projected) {
                        gravity = Gravity.BOTTOM or Gravity.START
                        marginStart = edge + insetL
                        leftMargin = marginStart
                        bottomMargin = edge + insetB + if (navigating) (bottom.height.takeIf { h -> h > 0 } ?: (110 * d).toInt()) else 0
                        marginEnd = 0
                        rightMargin = 0
                        topMargin = 0
                    } else if (navigating) {
                        gravity = Gravity.TOP or Gravity.END
                        marginStart = 0
                        leftMargin = 0
                        marginEnd = (8 * d).toInt() + insetR
                        rightMargin = marginEnd
                        // Banner = cutout padding + ~content height.
                        topMargin = insetT + (100 * d).toInt()
                        bottomMargin = 0
                    } else {
                        gravity = Gravity.BOTTOM or Gravity.START
                        marginStart = (12 * d).toInt() + insetL
                        leftMargin = marginStart
                        bottomMargin = (12 * d).toInt() + insetB
                        marginEnd = 0
                        rightMargin = 0
                        topMargin = 0
                    }
                }
            }
        }
        // Camera / section card: landscape top-right (left of the FAB lane), portrait under the banner,
        // left of the speed gauge — clear of the maneuver card and the limit sign.
        root.findViewById<TextView>(R.id.gpx_chip_safety)?.let { sc ->
            lpOf(sc).apply {
                if (land) {
                    gravity = Gravity.TOP or Gravity.END
                    marginEnd = fabLane + insetR
                    // Next to the turn there is no room for it in a design's rectangle: under it.
                    topMargin = edge + insetT + if (windowed && navigating) (hud.height.takeIf { it > 0 } ?: (80 * d).toInt()) + edge else 0
                    marginStart = 0
                } else {
                    gravity = Gravity.TOP or Gravity.START
                    marginStart = (12 * d).toInt() + insetL
                    topMargin = insetT + if (projected) edge + (if (navigating) hud.height.takeIf { it > 0 } ?: (110 * d).toInt() else 0) else (104 * d).toInt()
                    marginEnd = 0
                }
                leftMargin = marginStart
                rightMargin = marginEnd
            }
            sc.maxWidth = if (windowed) (root.width - 2 * edge).coerceIn((120 * d).toInt(), (320 * d).toInt())
            else if (land) (320 * d).toInt()
            else (root.resources.displayMetrics.widthPixels - (190 * d).toInt() - insetL).coerceAtLeast((140 * d).toInt())
        }
        hud.requestLayout()
        bottom.requestLayout()
        fabs.requestLayout()
        speedChip?.requestLayout()
    }

    fun release() {
        if (released) return
        released = true
        if (DashOnMap.onPlace === onPlace) DashOnMap.onPlace = null   // another session may have its own by now
        navPeer?.let { GpxNavSync.leave(it) }
        navPeer = null
        lapTimer.stop()
        MapInputBridge.clear()
        DashRemote.setHandler(null)
        main.removeCallbacksAndMessages(null)
        if (locationListener != null) LocationHub.unsubscribe(this)
        locationListener = null
        compassListener?.let { cl ->
            try { sensorManager?.unregisterListener(cl) } catch (_: Exception) {}
        }
        compassListener = null
        sensorManager = null
        try { mapSafety?.stop() } catch (_: Exception) {}
        mapSafety = null
        try { voice?.shutdown() } catch (_: Exception) {}
        voice = null
        try {
            dash?.onPause()
            dash?.onStop()
            dash?.onDestroy()
        } catch (_: Exception) {}
        dash = null
        GpxSession.clearTouchTarget()
        // End map-side auto-log unless AA is still streaming (shared recorder stays up then).
        TripAutoLog.setMapUiLive(context, false)
    }
}
