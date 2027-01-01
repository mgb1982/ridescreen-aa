// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.location.Location
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import java.util.Locale
import kotlin.math.floor

/** Something to draw on the map at its place, with its own picture: a camera or what there is on the road. */
sealed interface MapRoadPin {
    val lat: Double
    val lon: Double
    /** The same for all the ones with the same picture. */
    val picture: String
    /** [radius] of a disc, in pixels. */
    fun bitmap(radius: Float): android.graphics.Bitmap
}

/** A camera to draw on the map, with the picture of its kind ([CameraIcon]). */
data class MapCameraPin(override val lat: Double, override val lon: Double, val kind: SpeedCamera.Kind) : MapRoadPin {
    override val picture: String get() = CameraIcon.key(kind)
    override fun bitmap(radius: Float) = CameraIcon.bitmap(kind, radius)
}

/** Works, a closed road, a jam… on the map ([RoadEventIcon]). */
data class MapEventPin(override val lat: Double, override val lon: Double, val look: RoadEventIcon.Look) : MapRoadPin {
    override val picture: String get() = look.key
    override fun bitmap(radius: Float) = RoadEventIcon.bitmap(look, radius)
}

/** What the map screen shows for one GPS fix, already decided. */
data class MapSafetyUi(
    /** The safety switch is on (the Overpass speed-limit fallback of the map stays off only then). */
    val active: Boolean = false,
    /** Number of the round limit sign in the rider's units, or null when the road is unknown. */
    val limitText: String? = null,
    /** Above the road limit (or the limit of the camera ahead) plus the tolerance: the speed turns red. */
    val over: Boolean = false,
    /** Text of the warning card (camera ahead and/or section in progress), or null. */
    val card: String? = null,
    /** New markers for the map, only when the set to draw changed since the last fix. */
    val pins: List<MapCameraPin>? = null,
)

/** The words of the warning card, from the string resources (tests pass plain text). */
data class MapSafetyLabels(
    val radar: String,
    val sectionRadar: String,
    val redLight: String,
    val section: String,
    val average: String,
)

/** Pure decisions of the map safety layer: texts, units and which cameras to draw. No Android classes. */
object MapSafetyText {
    /** At most this many markers on the map, the nearest ones. */
    const val maxPins = 60
    private const val kmhToMph = 0.621371

    /** A speed in the rider's units, whole number. */
    fun speed(kmh: Double, units: MapUnits): String = when (units) {
        MapUnits.METRIC -> "${roundHalfAway(kmh).toInt()}"
        MapUnits.IMPERIAL -> "${roundHalfAway(kmh * kmhToMph).toInt()}"
    }

    /** Text of the round limit sign. */
    fun limitSign(limitKmh: Double?, units: MapUnits): String? =
        limitKmh?.takeIf { it > 0 }?.let { speed(it, units) }

    /** A distance for the card: 10 m steps, "1.2 km"; in imperial 10 ft steps, "0.3 mi". Locale-independent. */
    fun distance(meters: Double, units: MapUnits): String = when (units) {
        MapUnits.METRIC ->
            if (meters >= 1000) String.format(Locale.ROOT, "%.1f km", meters / 1000.0)
            else "${(roundHalfAway(meters / 10.0) * 10).toInt()} m"
        MapUnits.IMPERIAL -> {
            val miles = meters / 1609.344
            if (miles >= 0.1) String.format(Locale.ROOT, "%.1f mi", miles)
            else "${(roundHalfAway(meters * 3.28084 / 10.0) * 10).toInt()} ft"
        }
    }

    /** A distance to speak, in whole units ("350"), and whether it is metres (true) or feet. */
    fun spokenDistance(meters: Double, units: MapUnits): Pair<Int, Boolean> = when (units) {
        MapUnits.METRIC -> Pair((roundHalfAway(meters / 50.0) * 50).toInt().coerceAtLeast(50), true)
        MapUnits.IMPERIAL -> Pair((roundHalfAway(meters * 3.28084 / 100.0) * 100).toInt().coerceAtLeast(100), false)
    }

    private fun kindLabel(kind: SpeedCamera.Kind, l: MapSafetyLabels): String = when (kind) {
        SpeedCamera.Kind.AVERAGE -> l.sectionRadar
        SpeedCamera.Kind.RED_LIGHT -> l.redLight
        else -> l.radar
    }

    /** "Radar · 350 m · 90" or "Semáforo con cámara · 200 m" (no limit when the camera has none). */
    fun cameraLine(card: DashSafetyHUD.CameraCard, units: MapUnits, l: MapSafetyLabels): String =
        buildString {
            append(kindLabel(card.kind, l)).append(" · ").append(distance(card.distance, units))
            card.limitKmh?.let { append(" · ").append(speed(it.toDouble(), units)) }
        }

    /** "Tramo · media 87 / 90"; the average is a dash in the first seconds; no limit, no "/ 90". */
    fun sectionLine(card: DashSafetyHUD.SectionCard, units: MapUnits, l: MapSafetyLabels): String =
        buildString {
            append(l.section)
            val avg = card.averageKmh?.let { speed(it.toDouble(), units) }
            val limit = card.limitKmh?.let { speed(it.toDouble(), units) }
            if (avg != null || limit != null) {
                append(" · ").append(l.average).append(' ').append(avg ?: "–")
                if (limit != null) append(" / ").append(limit)
            }
        }

    /** The warning card text: the camera ahead first, the section in progress under it; null when neither. */
    fun card(hud: DashSafetyHUD, units: MapUnits, l: MapSafetyLabels): String? {
        val lines = ArrayList<String>(2)
        hud.camera?.let { lines.add(cameraLine(it, units, l)) }
        hud.section?.let { lines.add(sectionLine(it, units, l)) }
        return if (lines.isEmpty()) null else lines.joinToString("\n")
    }

    /** The [maxPins] cameras nearest to `here`, nearest first. */
    fun selectCameras(cameras: List<SpeedCamera>, here: SafetyPoint, max: Int = maxPins): List<SpeedCamera> =
        if (cameras.size <= max) cameras.sortedBy { PlanarGeo.distance(here, it.coordinate) }
        else cameras.sortedBy { PlanarGeo.distance(here, it.coordinate) }.take(max)

    fun pin(c: SpeedCamera): MapCameraPin =
        MapCameraPin(c.latitude, c.longitude, c.kind)

    /** What identifies a set of markers, to redraw the map only when it changes (order does not matter). */
    fun pinsKey(cameras: List<SpeedCamera>): String = cameras.map { it.id }.sorted().joinToString("|")

    /** Distance rounded to 50 m for the log line (no coordinates). */
    fun logDistance(meters: Double): Int = floor(meters / 50.0 + 0.5).toInt() * 50
}

/** The short beep when the limit is crossed. Never throws. */
private object LimitBeep {
    fun play() {
        try {
            val gen = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            gen.startTone(ToneGenerator.TONE_PROP_BEEP2, 250)
            Handler(Looper.getMainLooper()).postDelayed({
                try { gen.release() } catch (_: Throwable) {}
            }, 600)
        } catch (_: Throwable) {
        }
    }
}

/**
 * Glue between the own map screen and the safety data: owns the [SafetyDataService], the camera warning
 * state and the limit beep, and turns every GPS fix into a [MapSafetyUi]. Everything it decides with is in
 * [MapSafetyText] and the pure logic; this class only reads the fix and does the side effects (voice, beep, log).
 *
 * The phone preview of the map and the map projected to the dash can be alive together: they share one
 * [SafetyDataService] (one download, one disk cache), and while a projected map is alive the preview stays quiet
 * (no voice, no beep, no log line), so nothing is announced twice. Call from the main thread.
 */
class MapSafety(
    context: Context,
    /** True for the map projected to the bike's dash; false for its preview on the phone. */
    private val projected: Boolean,
    /** Speaks a text (the caller checks its own voice switch). */
    private val speak: (String) -> Unit,
    private val units: () -> MapUnits,
    private val log: (String) -> Unit = { LogBus.log(it) },
    private val service: SafetyDataService = sharedService(context),
) {
    private val app = context.applicationContext
    private val labels = MapSafetyLabels(
        radar = app.getString(R.string.map_safety_radar),
        sectionRadar = app.getString(R.string.map_safety_section_radar),
        redLight = app.getString(R.string.map_safety_red_light),
        section = app.getString(R.string.map_safety_section),
        average = app.getString(R.string.map_safety_average),
    )
    private val cameraAlert = SpeedCameraAlertLogic()
    /** Cameras by order of appearance, for the log: their id is where they are, and so where the rider went. */
    private val cameraNumbers = HashMap<String, Int>()
    private val limitAlert = SpeedLimitAlertLogic()
    private var drawnKey: String? = null
    private var drawnVersion = -1
    private var started = false
    private var lastEnabled: Boolean? = null
    private var cachedNav: Any? = null
    private var cachedRoute: RoutePath? = null
    private var insideSection: SpeedSection? = null
    private var finishedSection: SpeedSection? = null
    private var finishedAt = 0.0

    /** The other map, the projected one, does the talking. */
    private val quiet: Boolean get() = !projected && projectedUsers > 0

    /** With the rider on the route: whether the route still goes by a point ahead. Null off the route or without one. */
    private fun routeReaches(route: RoutePath?, here: SafetyPoint): ((SafetyPoint) -> Boolean)? {
        val r = route ?: return null
        val me = r.project(here)
        if (me.offsetMeters > SpeedCameraLogic.onRouteMeters) return null
        return { p ->
            val q = r.project(p)
            q.offsetMeters <= SpeedSectionTracker.routeReachMeters && q.alongMeters >= me.alongMeters - 50
        }
    }

    /** The mapped roads around the rider (from the safety data), for following the road without GPS. */
    fun ways(): List<RoadWay> = service.tile?.ways ?: emptyList()

    /** The general switch ("dash.safety.enabled"), read live. */
    fun isEnabled(): Boolean = service.isEnabled()

    fun start() {
        if (started) return
        started = true
        users++
        if (projected) projectedUsers++
        service.active = true
        log("[SAFETY] map on (${if (projected) "dash" else "phone"}, $users in use)")
    }

    fun stop() {
        if (!started) return
        started = false
        users = (users - 1).coerceAtLeast(0)
        if (projected) projectedUsers = (projectedUsers - 1).coerceAtLeast(0)
        cameraAlert.reset()
        if (users == 0) {
            service.active = false
            service.endRide()
        }
        log("[SAFETY] map off (${if (projected) "dash" else "phone"}, $users in use)")
    }

    /** The route as a [RoutePath], rebuilt only when [nav] is another object ([points] is read then). */
    private var sectionLine: List<SafetyPoint> = emptyList()
    private var sectionRoute: RoutePath? = null

    /** Without a route, the road to follow with no GPS is the line of the section the rider is in, if it has one. */
    fun sectionRoute(): RoutePath? {
        val line = service.sectionPath()
        if (line !== sectionLine) { sectionLine = line; sectionRoute = if (line.size >= 2) RoutePath.of(line) else null }
        return sectionRoute
    }

    fun routeFor(nav: Any?, points: () -> List<GpxPoint>): RoutePath? {
        if (nav == null) { cachedNav = null; cachedRoute = null; return null }
        if (nav !== cachedNav) {
            cachedNav = nav
            cachedRoute = RoutePath.of(points().map { SafetyPoint(it.lat, it.lon) })
        }
        return cachedRoute
    }

    private var lastHeading = 0.0

    fun onFix(loc: Location, route: RoutePath?, now: Double = SafetyClock.nowSeconds()): MapSafetyUi {
        val enabled = service.isEnabled()
        if (enabled != lastEnabled) {
            if (lastEnabled != null && !quiet) log("[SAFETY] switch ${if (enabled) "on" else "off"}")
            lastEnabled = enabled
            if (!enabled) { cameraAlert.reset(); drawnKey = null }
        }
        val here = SafetyPoint(loc.latitude, loc.longitude)
        val speedKmh: Double? = if (loc.hasSpeed()) loc.speed * 3.6 else null
        // A fix without a course (stopped, or estimated) keeps the last one: north would put every camera behind.
        if (loc.hasBearing()) lastHeading = loc.bearing.toDouble()
        val heading: Double = lastHeading
        val result = service.update(
            here,
            if (loc.hasBearing()) heading else null,
            speedKmh,
            if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
            now,
            routeReaches(route, here),
            loc.provider == "obd",
        )
        val tol = service.tolerance()
        val u = units()
        val talk = !quiet
        // Switch off: nothing to draw or warn about, whatever the last download left.
        val cameras = if (enabled) sharedCameras else emptyList()
        val sections = if (enabled) sharedSections else emptyList()
        if (drawnVersion != sharedVersion) { drawnVersion = sharedVersion; drawnKey = null }

        // Road limit and the red speed / beep.
        val limit = result.limit?.limitKmh?.takeIf { it > 0 }
        var over = false
        if (limit != null && speedKmh != null) {
            over = SpeedLimitTolerance.isOver(roundHalfAway(speedKmh), limit, tol.percent, tol.minimumKmh)
        }
        if (speedKmh != null && limitAlert.exceeded(speedKmh, limit, tol.percent, tol.minimumKmh, now) && talk) {
            LimitBeep.play()
            if (service.voiceSlowDown()) speak(spokenTexts(app).getString(R.string.map_safety_voice_limit_exceeded))
            log("[SAFETY] limit exceeded")
        }

        // Cameras ahead: voice, card.
        val nowInside = result.section?.let { p -> sections.firstOrNull { it.id == p.sectionID } }
        if (nowInside == null && insideSection != null) { finishedSection = insideSection; finishedAt = now }
        insideSection = nowInside
        if (finishedSection != null && now - finishedAt > finishedQuietSeconds) finishedSection = null
        val state = SafetyMapState(
            cameras = cameras, routePath = route, sections = sections, section = result.section,
            finished = finishedSection,
        )
        val warnable = state.warnableCameras
        cameraAlert.nextWarning(here, heading, speedKmh, route, warnable, now, tol)?.takeIf { talk }?.let { w ->
            when (w.phase) {
                SpeedCameraWarning.Phase.ANNOUNCE -> {
                    log("[SAFETY] camera ${w.camera.kind.tag} announced at ${MapSafetyText.logDistance(w.distance)} m (#${cameraNumbers.getOrPut(w.camera.id) { cameraNumbers.size + 1 }})")
                    if (service.voiceCameras()) {
                        val (n, metres) = MapSafetyText.spokenDistance(w.distance, u)
                        val texts = spokenTexts(app)
                        val dist = texts.getString(if (metres) R.string.map_safety_voice_metres else R.string.map_safety_voice_feet, n)
                        val res = when (w.camera.kind) {
                            SpeedCamera.Kind.AVERAGE -> R.string.map_safety_voice_section_radar
                            SpeedCamera.Kind.RED_LIGHT -> R.string.map_safety_voice_red_light
                            else -> R.string.map_safety_voice_radar
                        }
                        speak(texts.getString(res, dist))
                    }
                }
                SpeedCameraWarning.Phase.CLOSER ->
                    if (service.voiceSlowDown()) speak(spokenTexts(app).getString(R.string.map_safety_voice_slow_down))
            }
        }
        val hud = DashSafetyHUD.make(state, here, heading, speedKmh, tol)
        if (hud.camera?.over == true) over = true
        // 3.2: the same answer for the watch (camera ahead, limit, over), only while the feature is on.
        if (enabled) WearSafety.update(hud.camera?.kind?.tag, hud.camera?.distance, limit?.let { Math.round(it).toInt() }, over) else WearSafety.clear()

        // Markers: only when the nearest set changed.
        var pins: List<MapCameraPin>? = null
        val chosen = MapSafetyText.selectCameras(cameras, here)
        val key = MapSafetyText.pinsKey(chosen)
        if (key != drawnKey) {
            drawnKey = key
            pins = chosen.map { MapSafetyText.pin(it) }
        }
        return MapSafetyUi(
            active = enabled,
            limitText = MapSafetyText.limitSign(limit, u),
            over = over,
            card = MapSafetyText.card(hud, u, labels),
            pins = pins,
        )
    }

    companion object {
        /** After a section ends, its other entries are not announced for this long (s). */
        const val finishedQuietSeconds = 600.0
        // One service for every map alive (main thread only). The service has a single camera callback, so the
        // cameras are kept here and each map notices a new set by [sharedVersion].
        private var shared: SafetyDataService? = null
        private var sharedCameras: List<SpeedCamera> = emptyList()
        private var sharedSections: List<SpeedSection> = emptyList()
        private var sharedVersion = 0
        private var users = 0
        private var projectedUsers = 0

        private fun sharedService(context: Context): SafetyDataService =
            shared ?: SafetyDataAndroid.create(context.applicationContext).also { s ->
                s.onCameras = { cams, secs ->
                    sharedCameras = cams
                    sharedSections = secs
                    sharedVersion++
                }
                shared = s
            }
    }
}
