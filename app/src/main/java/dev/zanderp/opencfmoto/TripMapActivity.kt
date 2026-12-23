// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Point
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import android.widget.Toast
import android.widget.SeekBar
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.max

/**
 * One saved ride's route (coloured by speed), or "everything I've ridden": every trip as routes or
 * as a heat map, for this month / this year / ever. OpenStreetMap tiles via osmdroid (no API key).
 */
class TripMapActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private val density get() = resources.displayMetrics.density

    // "All" mode state.
    private var allTrips: List<Trip> = emptyList()
    private var heatMode = false
    private var period = Period.ALL
    private var framed = false
    private var renderGen = 0
    private var shownTrip: Trip? = null
    private var routeTrips: List<Trip> = emptyList()
    private var routeLines: List<List<GeoPoint>> = emptyList()
    private var selectedRoute = -1
    private var routeCard: View? = null
    private val idRouteText = View.generateViewId()
    private val idRouteOpen = View.generateViewId()
    private var playbackMarker: Marker? = null
    private var playbackPlaying = false
    private var playbackStartTripMs = 0L
    private var playbackStartedElapsedMs = 0L
    private var playbackTimeMs = 0L
    private lateinit var playbackButton: MaterialButton
    private lateinit var playbackSeek: SeekBar
    private lateinit var playbackStatus: TextView
    private val playbackHandler = Handler(Looper.getMainLooper())
    private val playbackTick = object : Runnable {
        override fun run() {
            val trip = shownTrip ?: return
            if (!playbackPlaying) return
            val elapsed = SystemClock.elapsedRealtime() - playbackStartedElapsedMs
            val t = playbackStartTripMs + elapsed * PLAYBACK_RATE
            if (t >= trip.end) {
                updatePlayback(trip, trip.end)
                playbackPlaying = false
                playbackButton.setText(R.string.trip_replay_play)
            } else {
                updatePlayback(trip, t)
                playbackHandler.postDelayed(this, 100L)
            }
        }
    }

    enum class Period { MONTH, YEAR, ALL }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // osmdroid needs a non-default user agent or OSM tile servers reject the requests.
        GpxOsmdroid.configure(this)  // v2.3 · shared persistent tile cache (90 days), so maps load instantly after an update

        enableEdgeToEdge()
        setContentView(R.layout.activity_trip_map)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.trip_map_root)) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        map = findViewById(R.id.map)
        // The first tap on a ride moves the map into another frame, and by default osmdroid destroys a map that leaves
        // the window: the next line drawn crashed (4af33a73, 21 Dec 2026). It is let go in onDestroy instead.
        map.setDestroyMode(false)
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.setUseDataConnection(true)

        if (intent.getBooleanExtra(EXTRA_ALL, false)) {
            showAll()
            return
        }
        val id = intent.getStringExtra(EXTRA_ID)
        // 3.2: the track (and its OBD samples) is read off the main thread; the screen is filled in when it arrives.
        Thread({
            val trip = try { id?.let { TripStore.get(applicationContext, it) } } catch (_: OutOfMemoryError) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (trip == null) {
                    Toast.makeText(this, R.string.fmt_trip_not_found, Toast.LENGTH_SHORT).show()
                    finish()
                } else showTrip(trip)
            }
        }, "trip-open").start()
    }

    private fun showTrip(trip: Trip) {
        shownTrip = trip
        playbackButton = findViewById(R.id.map_playback_button)
        playbackSeek = findViewById(R.id.map_playback_seek)
        playbackStatus = findViewById(R.id.map_playback_status)

        findViewById<TextView>(R.id.map_title).text = TripNames.title(this, trip)
        findViewById<TextView>(R.id.map_stats).text = buildString {
            append("${trip.distanceText(Fmt.imperial(this@TripMapActivity))} · ${trip.durationText()} · ${getString(R.string.fmt_avg_max, Fmt.speed(this@TripMapActivity, trip.avgKmh), Fmt.speed(this@TripMapActivity, trip.maxKmh))}\n")
            append(getString(R.string.map_speed_legend))
            trip.obdSummary()?.let { s ->
                append('\n')
                append(getString(
                    R.string.trip_obd_summary,
                    s.sampleCount,
                    s.maxRpm?.roundToInt()?.toString() ?: "—",
                    s.maxCoolantC?.roundToInt()?.toString() ?: "—",
                    s.avgThrottlePct?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "—",
                    s.avgVoltage?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "—",
                ))
            }
        }

        renderRoute(trip)
        showSpotMarks(trip)
        setupPlayback(trip)
        compareWithUsual(trip)
        findViewById<View>(R.id.map_share).setOnClickListener { RideShare.shareTrip(this, trip) }
        findViewById<View>(R.id.map_video).apply {
            visibility = View.VISIBLE
            setOnClickListener { TripVideoActivity.start(this@TripMapActivity, trip.id) }
        }
        showMadeCount()
    }

    /** 3.2 · Places marked from the watch during this ride (SpotMarks), as pins with their time. */
    private fun showSpotMarks(trip: Trip) {
        val marks = try { SpotMarks.forTrip(this, trip.start, trip.end) } catch (_: Exception) { emptyList() }
        if (marks.isEmpty()) return
        val fmt = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
        for (m in marks) {
            map.overlays.add(Marker(map).apply {
                position = GeoPoint(m.lat, m.lon)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = getString(R.string.spot_mark_title) + " · " + fmt.format(java.util.Date(m.t))
            })
        }
        map.invalidate()
    }

    private fun setupPlayback(trip: Trip) {
        if (trip.points.size < 2 || trip.end <= trip.start) return
        findViewById<View>(R.id.map_playback).visibility = View.VISIBLE
        playbackButton.setOnClickListener { togglePlayback(trip) }
        playbackSeek.max = 1000
        playbackSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    playbackPlaying = false
                    playbackHandler.removeCallbacks(playbackTick)
                    playbackButton.setText(R.string.trip_replay_play)
                    val t = trip.start + (trip.end - trip.start) * progress / 1000L
                    updatePlayback(trip, t)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) { pausePlayback() }
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
        updatePlayback(trip, trip.start)
    }

    private fun togglePlayback(trip: Trip) {
        if (playbackPlaying) {
            pausePlayback()
            return
        }
        if (playbackTimeMs >= trip.end) updatePlayback(trip, trip.start)
        playbackPlaying = true
        playbackStartTripMs = playbackTimeMs
        playbackStartedElapsedMs = SystemClock.elapsedRealtime()
        playbackButton.setText(R.string.trip_replay_pause)
        playbackHandler.post(playbackTick)
    }

    private fun pausePlayback() {
        playbackPlaying = false
        playbackHandler.removeCallbacks(playbackTick)
        if (this::playbackButton.isInitialized) playbackButton.setText(R.string.trip_replay_play)
    }

    private fun updatePlayback(trip: Trip, timeMs: Long) {
        playbackTimeMs = timeMs.coerceIn(trip.start, trip.end)
        val points = trip.points
        var i = points.binarySearchBy(playbackTimeMs) { it.time }
        if (i < 0) i = (-i - 1).coerceIn(1, points.lastIndex)
        val a = points[(i - 1).coerceAtLeast(0)]
        val b = points[i]
        val span = (b.time - a.time).coerceAtLeast(1L)
        val f = ((playbackTimeMs - a.time).toDouble() / span).coerceIn(0.0, 1.0)
        val here = GeoPoint(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
        val marker = playbackMarker ?: Marker(map).also {
            it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            it.title = getString(R.string.trip_replay_marker)
            it.icon?.setTint(RideColors.of(this, R.color.brand_gold))
            playbackMarker = it
            map.overlays.add(it)
        }
        marker.position = here
        marker.title = getString(R.string.trip_replay_marker)
        val speed = (a.speedMs + (b.speedMs - a.speedMs) * f.toFloat()) * 3.6f
        val obd = trip.obdAt(playbackTimeMs)
        playbackStatus.text = getString(
            R.string.trip_replay_status,
            java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(playbackTimeMs)),
            speed.roundToInt(),
            obd?.rpm?.roundToInt()?.toString() ?: "—",
            obd?.coolantC?.roundToInt()?.toString() ?: "—",
            obd?.relativeThrottlePct?.roundToInt()?.toString() ?: "—",
        )
        playbackSeek.progress = (((playbackTimeMs - trip.start).toDouble() / (trip.end - trip.start)) * playbackSeek.max)
            .roundToInt().coerceIn(0, playbackSeek.max)
        map.invalidate()
    }

    /** "🎬 Vídeo · 2 creado(s)" once this trip has videos made (refreshed when coming back). */
    private fun showMadeCount() {
        val trip = shownTrip ?: return
        Thread {
            val n = TripVideo.madeFor(this, trip).size
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                findViewById<TextView>(R.id.map_video)?.text =
                    if (n > 0) getString(R.string.tv_button_made, n) else getString(R.string.tv_button)
            }
        }.start()
    }

    /**
     * v2.3 · 🆚 "Why did today take longer?": one line under the stats when this ride has at least three
     * twins (same start and end); tap it for the breakdown.
     */
    private fun compareWithUsual(trip: Trip) {
        Thread {
            // 3.2: candidates are measured one at a time from disk (same answer as TripCompare.compare, no 'all rides' in memory).
            val app = applicationContext
            val r = try { TripCompare.compareLazy(trip, TripStore.summaries(app)) { TripStore.track(app, it) } } catch (e: Exception) {
                LogBus.log("[COMPARE] failed: $e"); null
            } catch (_: OutOfMemoryError) {
                LogBus.log("[COMPARE] out of memory"); null
            } ?: return@Thread
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val stats = findViewById<TextView>(R.id.map_stats)
                stats.append("\n" + compareLine(r))
                stats.setOnClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.cmp_title)
                        .setMessage(compareDetail(r))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }.start()
    }

    private fun mins(s: Int) = Math.round(kotlin.math.abs(s) / 60.0).toInt()

    private fun factorText(f: TripCompare.Factor, slower: Boolean) = getString(when (f) {
        TripCompare.Factor.STILL -> if (slower) R.string.cmp_why_still else R.string.cmp_why_still_less
        TripCompare.Factor.PACE -> if (slower) R.string.cmp_why_pace else R.string.cmp_why_pace_more
        TripCompare.Factor.ROUTE -> if (slower) R.string.cmp_why_route else R.string.cmp_why_route_less
    })

    private fun compareLine(r: TripCompare.Result): String {
        if (!TripCompare.significant(r.diffS)) return getString(R.string.cmp_line_same, r.others)
        val slower = r.diffS > 0
        val base = getString(if (slower) R.string.cmp_line_slower else R.string.cmp_line_faster, mins(r.diffS))
        return base + (r.main?.let { " · " + factorText(it, slower) } ?: "") + " ›"
    }

    private fun compareDetail(r: TripCompare.Result): String {
        val t = r.today; val u = r.usual
        val sb = StringBuilder()
        sb.append(getString(R.string.cmp_detail_head, r.others, mins(t.totalS), mins(u.totalS)))
        sb.append("\n\n").append(getString(R.string.cmp_detail_still, mins(t.stillS), t.stops, mins(u.stillS), u.stops))
        sb.append("\n").append(getString(R.string.cmp_detail_pace, t.movingKmh.roundToInt(), u.movingKmh.roundToInt()))
        sb.append("\n").append(getString(R.string.cmp_detail_km,
            Fmt.distance(this, t.km * 1000.0, 1), Fmt.decimal(Fmt.distanceValue(this, u.km * 1000.0), 1)))
        if (TripCompare.significant(r.diffS)) {
            val slower = r.diffS > 0
            sb.append("\n\n").append(r.main?.let { getString(R.string.cmp_detail_main, factorText(it, slower)) }
                ?: getString(R.string.cmp_detail_mixed))
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- single trip

    /** The route coloured by speed (blue = slow → red = fast, relative to this trip's top speed). */
    private fun renderRoute(trip: Trip) {
        val pts = trip.points
        if (pts.isEmpty()) {
            map.controller.setZoom(4.0)
            return
        }
        val geo = pts.map { GeoPoint(it.lat, it.lon) }
        map.overlays.add(casing(geo))
        val top = max(trip.maxSpeedMs, 1f)
        // Group consecutive points into runs of the same colour bucket (few overlays, smooth look).
        var run = ArrayList<GeoPoint>()
        var bucket = -1
        fun flush() {
            if (run.size >= 2) map.overlays.add(line(run, HeatGrid.color(bucket / 9f), LINE_DP))
        }
        for (i in pts.indices) {
            val b = ((pts[i].speedMs / top).coerceIn(0f, 1f) * 9).toInt()
            if (b != bucket && run.isNotEmpty()) {
                run.add(geo[i])
                flush()
                run = arrayListOf(geo[i])
            } else {
                run.add(geo[i])
            }
            bucket = b
        }
        flush()

        addMarker(geo.first(), getString(R.string.trip_start), Color.GREEN)
        if (geo.size > 1) addMarker(geo.last(), getString(R.string.dash_end), Color.RED)
        frame(geo, 1.4f)
    }

    // ---------------------------------------------------------------- everything I've ridden

    private fun showAll() {
        findViewById<TextView>(R.id.map_title).setText(R.string.all_rides_title)
        findViewById<TextView>(R.id.map_stats).setText(R.string.trips_loading_all)
        findViewById<View>(R.id.map_controls).visibility = View.VISIBLE
        dimBaseMap()
        mapOf<Int, () -> Unit>(
            R.id.map_mode_routes to { heatMode = false },
            R.id.map_mode_heat to { heatMode = true },
            R.id.map_period_month to { period = Period.MONTH; framed = false },
            R.id.map_period_year to { period = Period.YEAR; framed = false },
            R.id.map_period_all to { period = Period.ALL; framed = false },
        ).forEach { (id, action) ->
            findViewById<MaterialButton>(id).setOnClickListener {
                action()
                renderAll()
            }
        }
        findViewById<View>(R.id.map_share).setOnClickListener {
            RideShare.shareAll(this, filtered(), heatMode)
        }
        Thread({
            // 3.2: one ride at a time from disk, each thinned to a share of a total point budget (never all the tracks at once).
            val app = applicationContext
            val trips = ArrayList<Trip>()
            try {
                val cap = TripDecimate.perTrip(TripStore.summaries(app).size)
                TripStore.forEachTrack(app, minPoints = 2) { t -> trips += t.copy(points = TripDecimate.decimate(t.points, cap)) }
            } catch (_: Exception) {
            } catch (_: OutOfMemoryError) {
                LogBus.log("[trip] all-rides map: out of memory, showing what was read")
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                allTrips = trips
                renderAll()
            }
        }, "all-rides").start()
    }

    private fun filtered(): List<Trip> {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val since = when (period) {
            Period.ALL -> 0L
            Period.YEAR -> cal.apply { set(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
            Period.MONTH -> cal.apply { set(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
        }
        return allTrips.filter { it.start >= since && it.points.size >= 2 }
    }

    private fun renderAll() {
        highlight(R.id.map_mode_routes, !heatMode)
        highlight(R.id.map_mode_heat, heatMode)
        highlight(R.id.map_period_month, period == Period.MONTH)
        highlight(R.id.map_period_year, period == Period.YEAR)
        highlight(R.id.map_period_all, period == Period.ALL)

        val trips = filtered()
        val km = trips.sumOf { it.distanceKm }
        findViewById<TextView>(R.id.map_stats).text =
            getString(R.string.all_rides_stats, trips.size, Fmt.distance(this, km * 1000.0, 0))

        map.overlays.clear()
        val all = ArrayList<GeoPoint>()
        if (heatMode) {
            // Building the grid walks every GPS point: off the UI thread.
            val gen = ++renderGen
            Thread({
                // From disk, one ride at a time and with every point (the in-memory rides are thinned for drawing lines).
                val app = applicationContext
                val grid = try { HeatGrid.build(TripStore.lazyTracks(app, trips.map { it.id })) } catch (_: OutOfMemoryError) {
                    LogBus.log("[trip] heat map: out of memory"); HeatGrid.build(trips)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || gen != renderGen) return@runOnUiThread
                    map.overlays.add(HeatOverlay(grid))
                    map.invalidate()
                    val pts = grid.cells.map { GeoPoint(it.lat, it.lon) }
                    if (pts.isEmpty()) Toast.makeText(this, R.string.all_rides_none, Toast.LENGTH_SHORT).show()
                    else if (!framed) { framed = true; frame(pts, 1.2f) }
                }
            }, "heat-grid").start()
            return
        } else {
            renderGen++
            // The rides were thinned to a point budget when loaded (see TripDecimate).
            val lines = trips.map { t -> t.points.map { GeoPoint(it.lat, it.lon) } }
            lines.forEach { all.addAll(it) }
            routeTrips = trips
            routeLines = lines
            selectedRoute = -1
            hideRouteCard()
            drawRoutes()
        }
        map.invalidate()
        if (all.isEmpty()) {
            Toast.makeText(this, R.string.all_rides_none, Toast.LENGTH_SHORT).show()
        } else if (!framed) {
            framed = true
            frame(all, 1.2f)
        }
    }

    /** Routes of the "all rides" map. With no selection this draws exactly as before. */
    private fun drawRoutes() {
        map.overlays.clear()
        val gold = RideColors.of(this, R.color.brand_orange)
        val sel = selectedRoute
        if (sel < 0) {
            routeLines.forEach { map.overlays.add(casing(it)) } // all casings first so lines sit on top
            routeLines.forEach { map.overlays.add(line(it, gold, LINE_DP)) }
        } else {
            val dim = Color.argb(70, Color.red(gold), Color.green(gold), Color.blue(gold))
            routeLines.forEachIndexed { i, l -> if (i != sel) map.overlays.add(line(l, dim, LINE_DP * 0.75f)) }
            routeLines.getOrNull(sel)?.let {
                map.overlays.add(line(it, Color.WHITE, LINE_DP + 6f))   // halo
                map.overlays.add(line(it, gold, LINE_DP + 2f))
            }
        }
        map.overlays.add(RouteTapOverlay())
        map.invalidate()
    }

    /** Taps on a route select it; taps on a gap clear the selection. */
    private inner class RouteTapOverlay : Overlay() {
        override fun draw(c: Canvas, mapView: MapView, shadow: Boolean) {}

        override fun onSingleTapConfirmed(e: android.view.MotionEvent, mapView: MapView): Boolean {
            if (routeLines.isEmpty()) return false
            val proj = mapView.projection
            val pt = Point()
            val px = routeLines.map { l ->
                val arr = FloatArray(l.size * 2)
                l.forEachIndexed { i, g ->
                    proj.toPixels(g, pt)
                    arr[2 * i] = pt.x.toFloat(); arr[2 * i + 1] = pt.y.toFloat()
                }
                arr
            }
            val hit = RouteHit.nearest(px, e.x, e.y, 24f * density)
            if (hit == selectedRoute) return hit >= 0
            selectedRoute = hit
            if (hit >= 0) showRouteCard(routeTrips[hit]) else hideRouteCard()
            drawRoutes()
            return hit >= 0
        }
    }

    private fun hideRouteCard() {
        routeCard?.visibility = View.GONE
    }

    private fun showRouteCard(trip: Trip) {
        val card = routeCard ?: buildRouteCard().also { routeCard = it }
        val name = TripNames.cached(this, trip)
        val head = if (name.isNullOrBlank()) trip.dateText() else "$name · ${trip.dateText()}"
        card.findViewById<TextView>(idRouteText).text =
            head + "\n" + Fmt.distance(this, trip.distanceKm * 1000.0)
        card.findViewById<View>(idRouteOpen).setOnClickListener { start(this, trip.id) }
        card.visibility = View.VISIBLE
    }

    /** Pill over the bottom of the map: trip name/date, distance and an Open button. */
    private fun buildRouteCard(): View {
        val d = density
        val frame = map.parent as? android.widget.FrameLayout ?: run {
            val parent = map.parent as android.view.ViewGroup
            val idx = parent.indexOfChild(map)
            val lp = map.layoutParams
            parent.removeView(map)
            val f = android.widget.FrameLayout(this)
            f.addView(map, android.widget.FrameLayout.LayoutParams(-1, -1))
            parent.addView(f, idx, lp)
            f
        }
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((16 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 24 * d
                setColor(RideColors.of(this@TripMapActivity, R.color.surface))
            }
            elevation = 6 * d
            visibility = View.GONE
        }
        row.addView(TextView(this).apply {
            id = idRouteText
            setTextColor(ContextCompat.getColor(this@TripMapActivity, R.color.text_primary))
            textSize = 14f
        }, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(MaterialButton(this).apply {
            id = idRouteOpen
            setText(R.string.tr_open)
        })
        frame.addView(row, android.widget.FrameLayout.LayoutParams(-1, -2).apply {
            gravity = android.view.Gravity.BOTTOM
            setMargins((12 * d).toInt(), 0, (12 * d).toInt(), (16 * d).toInt())
        })
        return row
    }

    private fun highlight(id: Int, on: Boolean) {
        findViewById<MaterialButton>(id).alpha = if (on) 1f else 0.5f
    }

    /** Desaturate and darken the OSM tiles a bit so our routes / heat are what stands out. */
    private fun dimBaseMap() {
        val m = ColorMatrix().apply { setSaturation(0.25f) }
        m.postConcat(
            ColorMatrix(
                floatArrayOf(
                    0.82f, 0f, 0f, 0f, 0f,
                    0f, 0.82f, 0f, 0f, 0f,
                    0f, 0f, 0.82f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )
        map.overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(m))
    }

    /** Heat cells: a soft halo plus a solid core, blue → red, hottest on top. */
    private inner class HeatOverlay(private val grid: HeatGrid) : Overlay() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val p = Point()
        private val q = Point()

        override fun draw(c: Canvas, mapView: MapView, shadow: Boolean) {
            if (shadow || grid.cells.isEmpty()) return
            val proj = mapView.projection
            val dLat = grid.sizeDeg.first
            val first = grid.cells.first()
            proj.toPixels(GeoPoint(first.lat, first.lon), p)
            proj.toPixels(GeoPoint(first.lat + dLat, first.lon), q)
            val cellPx = abs(p.y - q.y).toFloat()
            val r = max(cellPx * 0.75f, 4f * density)
            val w = mapView.width
            val h = mapView.height
            for (cell in grid.cells) {
                proj.toPixels(GeoPoint(cell.lat, cell.lon), p)
                if (p.x < -r * 2 || p.y < -r * 2 || p.x > w + r * 2 || p.y > h + r * 2) continue
                paint.color = HeatGrid.color(cell.heat, 70)
                c.drawCircle(p.x.toFloat(), p.y.toFloat(), r * 1.9f, paint)
                paint.color = HeatGrid.color(cell.heat, 210)
                c.drawCircle(p.x.toFloat(), p.y.toFloat(), r, paint)
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun casing(points: List<GeoPoint>) = line(points, Color.parseColor("#14201A"), LINE_DP + 3.5f)

    private fun line(points: List<GeoPoint>, color: Int, widthDp: Float) = Polyline(map).apply {
        setPoints(points)
        outlinePaint.color = color
        outlinePaint.strokeWidth = widthDp * density
        outlinePaint.strokeCap = Paint.Cap.ROUND
        outlinePaint.strokeJoin = Paint.Join.ROUND
        infoWindow = null
    }

    private fun frame(points: List<GeoPoint>, scale: Float) {
        val bbox = BoundingBox.fromGeoPoints(points)
        map.post {
            try {
                map.zoomToBoundingBox(bbox.increaseByScale(scale), false, (24 * density).toInt())
            } catch (_: Exception) {
                map.controller.setZoom(15.0)
                map.controller.setCenter(points.first())
            }
        }
    }

    private fun addMarker(point: GeoPoint, label: String, tint: Int) {
        val marker = Marker(map).apply {
            position = point
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = label
            icon?.setTint(tint)
        }
        map.overlays.add(marker)
    }

    override fun onResume() {
        super.onResume()
        if (this::map.isInitialized) map.onResume()
        showMadeCount()
    }

    override fun onPause() {
        super.onPause()
        pausePlayback()
        if (this::map.isInitialized) map.onPause()
    }

    override fun onDestroy() {
        if (this::map.isInitialized) map.onDetach()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ID = "trip_id"
        private const val EXTRA_ALL = "all_trips"
        private const val LINE_DP = 4f
        private const val PLAYBACK_RATE = 20L

        fun start(ctx: Context, id: String) {
            ctx.startActivity(Intent(ctx, TripMapActivity::class.java).putExtra(EXTRA_ID, id))
        }

        fun startAll(ctx: Context) {
            ctx.startActivity(Intent(ctx, TripMapActivity::class.java).putExtra(EXTRA_ALL, true))
        }
    }
}
