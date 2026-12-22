// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import kotlin.math.cos
import kotlin.math.sin

/**
 * Reliable dash map for Presentation / VirtualDisplay.
 * Uses osmdroid (Canvas tiles) — MapLibre GL often draws a blank surface on bike VD.
 */
class DashMapController(
    private val context: Context,
    host: FrameLayout,
) {
    private val map: MapView = GpxOsmdroid.createMapView(context).also { m ->
        host.addView(
            m,
            0,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        m.setTileSource(TileSourceFactory.MAPNIK)
        m.setMultiTouchControls(true)
        m.setUseDataConnection(true)
        m.isTilesScaledToDpi = true
        m.minZoomLevel = 5.0
        m.maxZoomLevel = 20.0
        m.controller.setZoom(16.0)
        m.setBackgroundColor(0xFF101418.toInt())
    }

    /**
     * Remaining route: a wide line over a contrasting casing, so it stands out from the roads of the map at a glance
     * (9 Dec 2026, on the bike: the 7 dp blue line could not be told from the map). The colours depend on the theme
     * ([applyNight]): at night the tiles are colour-inverted and their main roads turn blue, so blue is no good there.
     */
    private val remainCasing = Polyline(map).apply {
        outlinePaint.strokeWidth = dp(ROUTE_CASING_DP)
        outlinePaint.strokeCap = Paint.Cap.ROUND
        outlinePaint.strokeJoin = Paint.Join.ROUND
        outlinePaint.isAntiAlias = true
    }
    private val remainLine = Polyline(map).apply {
        outlinePaint.strokeWidth = dp(ROUTE_LINE_DP)
        outlinePaint.strokeCap = Paint.Cap.ROUND
        outlinePaint.strokeJoin = Paint.Join.ROUND
        outlinePaint.isAntiAlias = true
    }

    /** Completed path — muted grey so progress is obvious. */
    private val doneLine = Polyline(map).apply {
        outlinePaint.color = Color.parseColor("#9AA0A6")
        outlinePaint.strokeWidth = dp(5.5f)
        outlinePaint.strokeCap = Paint.Cap.ROUND
        outlinePaint.strokeJoin = Paint.Join.ROUND
        outlinePaint.isAntiAlias = true
        outlinePaint.alpha = 200
    }

    /** Preview route before tapping Go. */
    private val previewLine = Polyline(map).apply {
        outlinePaint.color = Color.parseColor("#34A853")
        outlinePaint.strokeWidth = dp(6.5f)
        outlinePaint.strokeCap = Paint.Cap.ROUND
        outlinePaint.strokeJoin = Paint.Join.ROUND
        outlinePaint.isAntiAlias = true
        outlinePaint.alpha = 220
    }

    /** Grey alternative routes under the selected green preview. */
    private val altPreviewLines = ArrayList<Polyline>()

    private val toDestLine = Polyline(map).apply {
        outlinePaint.color = Color.parseColor("#FBBC04")
        outlinePaint.strokeWidth = dp(3.5f)
        outlinePaint.strokeCap = Paint.Cap.ROUND
        outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(8f), dp(6f)), 0f)
        outlinePaint.isAntiAlias = true
    }

    private val me = Marker(map).apply {
        title = "You"
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        setFlat(true)
        icon = sizedDrawable(R.drawable.ic_nav_arrow, 48, 48)
    }

    private var destMarker: Marker? = null
    private val pinMarkers = ArrayList<Marker>()
    private val cameraMarkers = ArrayList<Marker>()
    private val cameraDot: Drawable by lazy { dotDrawable(Color.parseColor("#E53935")) }
    private val cameraDotSection: Drawable by lazy { dotDrawable(Color.parseColor("#FB8C00")) }
    private val groupMarkers = ArrayList<Marker>()
    private var buildings3d = true
    private var lastBearing = 0f
    private var onLongPress: ((Double, Double) -> Unit)? = null

    fun setOnLongPress(cb: (Double, Double) -> Unit) {
        onLongPress = cb
    }

    init {
        map.overlays.add(
            MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean = false
                override fun longPressHelper(p: GeoPoint?): Boolean {
                    if (p != null) onLongPress?.invoke(p.latitude, p.longitude)
                    return p != null
                }
            }),
        )
        map.overlays.add(doneLine)
        map.overlays.add(previewLine)
        map.overlays.add(remainCasing)
        map.overlays.add(remainLine)
        map.overlays.add(toDestLine)
        map.overlays.add(me)
        applyNight(NightPrefs.isNightNow(context))
    }

    fun onCreate(@Suppress("UNUSED_PARAMETER") savedInstanceState: Bundle?) {}
    fun onStart() {}
    fun onResume() { map.onResume() }
    fun onPause() { stopGlide(); map.onPause() }
    fun onStop() {}
    /**
     * After [onDestroy] osmdroid has let go of its MapView, and just creating a marker or a line crashes
     * (a precaution: no report of it so far). Positions, cameras and routes can still arrive from another thread by then.
     */
    private var destroyed = false

    fun onDestroy() {
        destroyed = true
        stopGlide()
        try { map.onDetach() } catch (_: Exception) {}
    }
    fun onLowMemory() {}

    fun setBuildings3d(enabled: Boolean) {
        buildings3d = enabled
    }

    fun applyTheme(night: Boolean) = applyNight(night)

    private fun applyNight(night: Boolean) {
        map.overlayManager.tilesOverlay.setColorFilter(if (night) NIGHT_TILES else null)
        remainLine.outlinePaint.color = if (night) ROUTE_NIGHT else ROUTE_DAY
        remainCasing.outlinePaint.color = if (night) ROUTE_NIGHT_CASING else ROUTE_DAY_CASING
        map.invalidate()
    }

    fun setRouteRemain(points: List<Pair<Double, Double>>) {
        previewLine.setPoints(emptyList())
        remainLine.setPoints(points.map { GeoPoint(it.first, it.second) })
        remainCasing.setPoints(remainLine.actualPoints)
        map.invalidate()
    }

    fun setRouteDone(points: List<Pair<Double, Double>>) {
        doneLine.setPoints(points.map { GeoPoint(it.first, it.second) })
        map.invalidate()
    }

    fun setPreviewRoute(points: List<Pair<Double, Double>>) {
        remainLine.setPoints(emptyList())
        remainCasing.setPoints(emptyList())
        doneLine.setPoints(emptyList())
        clearAltPreviews()
        previewLine.setPoints(points.map { GeoPoint(it.first, it.second) })
        map.invalidate()
    }

    /** Selected green + grey alternatives (Google-style preview). */
    fun setPreviewRoutes(
        selected: List<Pair<Double, Double>>,
        alternatives: List<List<Pair<Double, Double>>>,
    ) {
        if (destroyed) return
        remainLine.setPoints(emptyList())
        remainCasing.setPoints(emptyList())
        doneLine.setPoints(emptyList())
        clearAltPreviews()
        val selIdx = map.overlays.indexOf(previewLine).coerceAtLeast(0)
        for (alt in alternatives.take(4)) {
            if (alt.size < 2) continue
            val line = Polyline(map).apply {
                outlinePaint.color = Color.parseColor("#9AA0A6")
                outlinePaint.strokeWidth = dp(5f)
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                outlinePaint.isAntiAlias = true
                outlinePaint.alpha = 160
                setPoints(alt.map { GeoPoint(it.first, it.second) })
            }
            altPreviewLines.add(line)
            map.overlays.add(selIdx, line) // under the green selected route
        }
        previewLine.setPoints(selected.map { GeoPoint(it.first, it.second) })
        map.invalidate()
    }

    private fun clearAltPreviews() {
        for (line in altPreviewLines) {
            try { map.overlays.remove(line) } catch (_: Exception) {}
        }
        altPreviewLines.clear()
    }

    fun clearPreviewRoute() {
        clearAltPreviews()
        previewLine.setPoints(emptyList())
        map.invalidate()
    }

    fun setToDest(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double) {
        toDestLine.setPoints(listOf(GeoPoint(fromLat, fromLon), GeoPoint(toLat, toLon)))
        map.invalidate()
    }

    fun clearToDest() {
        toDestLine.setPoints(emptyList())
        map.invalidate()
    }

    fun clearRoutes() {
        remainLine.setPoints(emptyList())
        remainCasing.setPoints(emptyList())
        doneLine.setPoints(emptyList())
        clearAltPreviews()
        previewLine.setPoints(emptyList())
        toDestLine.setPoints(emptyList())
        map.invalidate()
    }

    private var meSizedFor = 0

    /**
     * The rider's arrow takes a sixth of the picture's height. In dp it came out a few pixels tall on the dash: with no
     * route line under it, the rider could not find himself on the map (rc8 ride, 11 Dec 2026).
     */
    private fun sizeMe() {
        val h = map.height
        if (h <= 0 || h == meSizedFor) return
        meSizedFor = h
        val px = (h / 6).coerceIn(40, 160)
        val src = ContextCompat.getDrawable(context, R.drawable.ic_nav_arrow)!!.mutate()
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        src.setBounds(0, 0, px, px)
        src.draw(Canvas(bmp))
        me.icon = BitmapDrawable(context.resources, bmp).apply { setTargetDensity(bmp.density) }
    }

    fun setMe(lat: Double, lon: Double, bearingDeg: Float = lastBearing) {
        sizeMe()
        lastBearing = bearingDeg
        // While the follow camera is gliding it places the arrow itself; putting it on the raw fix here
        // would make it jump ahead and come back ten times a second.
        if (glideOn) return
        me.position = GeoPoint(lat, lon)
        // Flat marker: rotation is relative to map north, and osmdroid counts it anticlockwise
        // (it draws at -rotation), so a compass bearing goes in negated. Given as it was, the arrow
        // came out mirrored: right when riding north or south, backwards when riding east or west.
        me.rotation = -bearingDeg
        map.invalidate()
    }

    fun setDestination(place: MapPlace?) {
        if (destroyed) return
        destMarker?.let { map.overlays.remove(it) }
        destMarker = null
        if (place == null || (place.lat == 0.0 && place.lon == 0.0)) {
            map.invalidate()
            return
        }
        val mk = Marker(map).apply {
            position = GeoPoint(place.lat, place.lon)
            title = place.name
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            icon = sizedDrawable(R.drawable.ic_dest_pin, 36, 44)
        }
        destMarker = mk
        map.overlays.add(mk)
        map.invalidate()
    }

    fun setPins(places: List<MapPlace>) {
        if (destroyed) return
        for (m in pinMarkers) map.overlays.remove(m)
        pinMarkers.clear()
        for (p in places) {
            if (p.lat == 0.0 && p.lon == 0.0) continue
            // Destination uses setDestination — skip duplicates by name/coords loosely.
            val mk = Marker(map).apply {
                position = GeoPoint(p.lat, p.lon)
                title = p.name
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                icon = sizedDrawable(R.drawable.ic_dest_pin, 28, 34)
            }
            pinMarkers.add(mk)
            map.overlays.add(mk)
        }
        // Keep rider + dest on top.
        map.overlays.remove(me)
        map.overlays.add(me)
        destMarker?.let {
            map.overlays.remove(it)
            map.overlays.add(it)
        }
        map.invalidate()
    }

    /** Speed-camera markers: a small dot, red (orange for average-speed cameras) with a white ring. */
    fun setCameras(pins: List<MapCameraPin>) {
        if (destroyed) return
        for (m in cameraMarkers) map.overlays.remove(m)
        cameraMarkers.clear()
        for (p in pins) {
            val mk = Marker(map).apply {
                position = GeoPoint(p.lat, p.lon)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = if (p.section) cameraDotSection else cameraDot
                // Nothing to open on a tap.
                setOnMarkerClickListener { _, _ -> true }
            }
            cameraMarkers.add(mk)
            map.overlays.add(mk)
        }
        map.overlays.remove(me)
        map.overlays.add(me)
        destMarker?.let {
            map.overlays.remove(it)
            map.overlays.add(it)
        }
        map.invalidate()
    }

    private fun dotDrawable(fill: Int): Drawable {
        val size = dp(18f).toInt().coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = size / 2f
        paint.color = Color.WHITE
        c.drawCircle(r, r, r, paint)
        paint.color = fill
        c.drawCircle(r, r, r - dp(2.5f), paint)
        return BitmapDrawable(context.resources, bmp)
    }

    /** Group ride: a coloured circle with initials and the distance per rider (nearest first, [more] = riders not drawn). */
    fun setGroup(marks: List<GroupMark>, more: Int) {
        if (destroyed) return
        for (m in groupMarkers) map.overlays.remove(m)
        groupMarkers.clear()
        // The farthest first, so that the nearest one is on top.
        for (i in marks.indices.sortedByDescending { marks[it].distanceMeters }) {
            val g = marks[i]
            val label = GroupMarkIcon.dashLabel(context, g, more, isLast = i == marks.lastIndex)
            val mk = Marker(map).apply {
                position = GeoPoint(g.latitude, g.longitude)
                title = g.initials
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                // Drawn at the phone's density they came out as dots on the dash (seen on 15 Dec 2026), like the arrow did.
                val bmp = GroupMarkIcon.bitmap(context, g, label, dash = true)
                icon = BitmapDrawable(context.resources, bmp).apply { setTargetDensity(bmp.density) }
                setInfoWindow(null)
            }
            groupMarkers.add(mk)
            map.overlays.add(mk)
        }
        // Keep rider + dest on top.
        map.overlays.remove(me)
        map.overlays.add(me)
        map.invalidate()
    }

    /**
     * Follow camera. [headingUp]=true rotates the map with travel; false keeps north-up.
     * Arrow always shows travel direction relative to the map.
     */
    fun follow(
        lat: Double,
        lon: Double,
        bearingDeg: Float,
        zoom: Double,
        headingUp: Boolean = true,
        moving: Boolean = true,
    ) {
        sizeMe()
        lastBearing = bearingDeg
        val now = android.os.SystemClock.uptimeMillis()
        val was = target
        val next = Glide.Fix(lat, lon, bearingDeg, now)
        // The speed between two fixes carries the arrow on until the next one comes.
        speedMs = if (moving && was != null) Glide.speed(was, next) else 0.0
        target = next
        glideZoom = zoom
        glideHeadingUp = headingUp
        val at = shown
        if (!moving || at == null || Glide.meters(at.lat, at.lon, lat, lon) > Glide.JUMP_M) {
            stopGlide()
            place(lat, lon, bearingDeg, zoom, headingUp, moving)
            return
        }
        if (!glideOn) {
            glideOn = true
            map.postDelayed(glideTick, Glide.TICK_MS)
        }
    }

    // Between two GPS fixes (one every 0.8 s) the map used to stand still and then jump: the dash showed
    // a slide show (ride of 14 Dec 2026). Ten times a second the arrow is carried on from the last fix at the
    // speed between the last two, and what is drawn moves part of the way there, as the iPhone app does.
    var bottomCover = 0
    private var target: Glide.Fix? = null
    private var shown: Glide.Fix? = null
    private var speedMs = 0.0
    private var glideZoom = 16.0
    private var glideHeadingUp = true
    private var glideOn = false
    private val glideTick = object : Runnable {
        override fun run() {
            val t = target
            val s = shown
            val now = android.os.SystemClock.uptimeMillis()
            if (!glideOn || t == null || s == null || now - t.at > Glide.STALE_MS) { glideOn = false; return }
            val step = Glide.step(s, t, speedMs, now)
            place(step.lat, step.lon, step.bearing, glideZoom, glideHeadingUp, moving = true)
            map.postDelayed(this, Glide.TICK_MS)
        }
    }

    private fun stopGlide() {
        glideOn = false
        map.removeCallbacks(glideTick)
    }

    private fun place(
        lat: Double,
        lon: Double,
        bearingDeg: Float,
        zoom: Double,
        headingUp: Boolean,
        moving: Boolean,
    ) {
        shown = Glide.Fix(lat, lon, bearingDeg, android.os.SystemClock.uptimeMillis())
        me.position = GeoPoint(lat, lon)
        if (headingUp) {
            map.mapOrientation = -bearingDeg
            me.rotation = -bearingDeg // points up on screen while heading-up
        } else {
            map.mapOrientation = 0f
            me.rotation = -bearingDeg // points along true travel on north-up map
        }
        // So much ahead (or behind, over the bar of a route) as puts the rider at [Glide.riderY].
        val perPixel = 1.0 / map.projection.metersToPixels(1f).toDouble().coerceAtLeast(1e-6)
        val lookAheadM = if (!headingUp || map.height <= 0) 0.0 else (Glide.riderY(map.height, bottomCover) - map.height / 2f) * perPixel
        val center = if (kotlin.math.abs(lookAheadM) > 1.0) {
            offsetMeters(lat, lon, bearingDeg, lookAheadM)
        } else {
            GeoPoint(lat, lon)
        }
        map.controller.setCenter(center)
        if (kotlin.math.abs(map.zoomLevelDouble - zoom) >= 0.35) {
            map.controller.setZoom(zoom)
        }
        map.invalidate()
    }

    fun setCenter(lat: Double, lon: Double, zoom: Double = 16.0) {
        stopGlide()
        map.controller.setZoom(zoom)
        map.controller.setCenter(GeoPoint(lat, lon))
        map.invalidate()
    }

    fun zoomToRoute(points: List<Pair<Double, Double>>, padPx: Int = 72) {
        if (destroyed) return
        stopGlide()
        if (points.isEmpty()) return
        if (points.size < 2) {
            map.mapOrientation = 0f
            setCenter(points.first().first, points.first().second, 16.0)
            return
        }
        // Wait until the MapView has a real size — zoomToBoundingBox crashes / no-ops at 0x0
        // (common when swapping GPX into an existing phone preview).
        val apply = Runnable {
            try {
                if (map.width <= 0 || map.height <= 0) {
                    map.postDelayed({ zoomToRoute(points, padPx) }, 50)
                    return@Runnable
                }
                // Overview is ALWAYS north-up (never keep leftover heading-up rotation).
                map.mapOrientation = 0f
                val step = (points.size / 500).coerceAtLeast(1)
                val geo = points.filterIndexed { i, _ -> i % step == 0 || i == points.lastIndex }
                    .map { GeoPoint(it.first, it.second) }
                val box = BoundingBox.fromGeoPoints(geo)
                if (box.latNorth.isNaN() || box.latSouth.isNaN()) return@Runnable
                map.zoomToBoundingBox(box, false, padPx)
                map.invalidate()
            } catch (e: Exception) {
                points.firstOrNull()?.let { setCenter(it.first, it.second, 14.0) }
            }
        }
        if (map.width > 0 && map.height > 0) apply.run() else map.post(apply)
    }

    fun zoomToRoutes(routes: List<List<Pair<Double, Double>>>) {
        stopGlide()
        val flat = routes.flatten()
        if (flat.isEmpty()) return
        map.mapOrientation = 0f
        // Larger pad so the preview card / FABs don't eat the route overview.
        zoomToRoute(flat, padPx = 160)
        map.postDelayed({
            map.mapOrientation = 0f
            zoomToRoute(flat, padPx = 160)
        }, 350)
    }

    fun zoomBy(delta: Double) {
        val z = (map.zoomLevelDouble + delta).coerceIn(5.0, 20.0)
        map.controller.setZoom(z)
    }

    fun resetNorth() {
        stopGlide()
        map.mapOrientation = 0f
        map.invalidate()
    }

    private fun sizedDrawable(resId: Int, wDp: Int, hDp: Int): Drawable {
        val src = ContextCompat.getDrawable(context, resId)!!.mutate()
        val w = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, wDp.toFloat(), context.resources.displayMetrics,
        ).toInt().coerceAtLeast(1)
        val h = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, hDp.toFloat(), context.resources.displayMetrics,
        ).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        src.setBounds(0, 0, w, h)
        src.draw(canvas)
        return BitmapDrawable(context.resources, bmp)
    }

    private companion object {
        const val ROUTE_LINE_DP = 9f
        const val ROUTE_CASING_DP = 14f
        /** Day: blue on a white casing. */
        val ROUTE_DAY = Color.parseColor("#1565E0")
        val ROUTE_DAY_CASING = Color.WHITE
        /** Night (inverted tiles, bluish roads): amber on a black casing. */
        val ROUTE_NIGHT = Color.parseColor("#FFD600")
        val ROUTE_NIGHT_CASING = Color.BLACK
    }

    /**
     * The map by night: light and dark swapped but each colour keeping its hue, and a little dimmer. The plain
     * negative turned parks purple and water orange, hard to read at a glance.
     * It is "2 x luminance - colour" (a half turn of hue) and then the negative: out = 255 - (2L - c) per channel.
     */
    private val NIGHT_TILES: android.graphics.ColorFilter = run {
        val r = 0.213f; val g = 0.715f; val b = 0.072f
        val k = 0.88f   // dimmer, so that the white of the labels does not glare
        android.graphics.ColorMatrixColorFilter(
            floatArrayOf(
                -(2 * r - 1) * k, -2 * g * k, -2 * b * k, 0f, 255f * k,
                -2 * r * k, -(2 * g - 1) * k, -2 * b * k, 0f, 255f * k,
                -2 * r * k, -2 * g * k, -(2 * b - 1) * k, 0f, 255f * k,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.resources.displayMetrics)

    private fun offsetMeters(lat: Double, lon: Double, bearingDeg: Float, meters: Double): GeoPoint {
        val br = Math.toRadians(bearingDeg.toDouble())
        val dLat = (meters * cos(br)) / 111_320.0
        val dLon = (meters * sin(br)) / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        return GeoPoint(lat + dLat, lon + dLon)
    }
}
