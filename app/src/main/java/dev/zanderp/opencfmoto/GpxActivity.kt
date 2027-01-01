// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import java.io.File
import java.io.FileOutputStream

/**
 * Map hub: free ride, GPX tracks, OSM search/POI, favorites, markers, history —
 * then project to the bike Presentation (no MediaProjection).
 */
class GpxActivity : AppCompatActivity() {

    private lateinit var fileLabel: TextView
    private lateinit var progressLabel: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var projectBtn: MaterialButton
    private lateinit var offlineBtn: MaterialButton
    private lateinit var resultsBox: LinearLayout
    private lateinit var favBox: LinearLayout
    private lateinit var historyBox: LinearLayout
    private lateinit var searchEdit: EditText
    private lateinit var goParkedBtn: MaterialButton
    private lateinit var packStatus: TextView
    private lateinit var corridorBtn: MaterialButton
    private lateinit var offlineHereBtn: MaterialButton
    private lateinit var offlineTrackBtn: MaterialButton
    private lateinit var offlineAreaProgress: ProgressBar
    private lateinit var offlineList: LinearLayout
    private lateinit var offlineClearRasterBtn: MaterialButton
    private var cachedFile: File? = null
    /** The route of "My routes" in use, and whether the rider wants it the other way round. */
    private var currentEntry: GpxLibrary.Entry? = null
    private var reversed = false
    private var routesBox: android.widget.LinearLayout? = null
    private var displayName: String = ""
    private var parsed: GpxTrack? = null
    private var offlineReady = false
    private var corridorPois: List<MapPlace> = emptyList()
    private var offlineHighDetail = false
    private var offlineRadiusKm = 25
    private var offlineBusy = false

    private val pickLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: Exception) { }
        importGpx(uri)
    }

    /** A GPX picked here or opened from another app: copied in, read, and kept in "My routes". */
    private fun importGpx(uri: Uri) {
        val name = queryDisplayName(uri) ?: "track.gpx"
        progressBar.isVisible = true
        progressLabel.setText(R.string.gpx_loading)
        // Import (copy + regex parse + nav) is slow for big tracks: run it off the main thread so a
        // large GPX cannot ANR the UI (Play report 6ce5b37e). UI state is posted back to the main thread.
        kotlin.concurrent.thread(name = "gpx-import", isDaemon = true) {
            val dest = File(cacheDir, "gpx-import-${System.currentTimeMillis()}.gpx")
            val read = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                } != null
            } catch (_: Exception) {
                false
            }
            if (!read) {
                dest.delete()
                runOnUiThread {
                    progressBar.isVisible = false
                    Toast.makeText(this, R.string.gpx_read_failed, Toast.LENGTH_SHORT).show()
                }
                return@thread
            }
            val track = runCatching { GpxParser.parse(dest) }.getOrElse {
                dest.delete()
                runOnUiThread {
                    progressBar.isVisible = false
                    LogBus.log("[GPX] not a valid file: ${it.message}")
                    Toast.makeText(this, R.string.gpx_invalid, Toast.LENGTH_LONG).show()
                }
                return@thread
            }
            if (track.points.isEmpty() && track.waypoints.isEmpty()) {
                dest.delete()
                runOnUiThread {
                    progressBar.isVisible = false
                    Toast.makeText(this, R.string.gpx_empty, Toast.LENGTH_LONG).show()
                }
                return@thread
            }
            if (track.points.size < 2) {
                dest.delete()
                runOnUiThread {
                    progressBar.isVisible = false
                    Toast.makeText(this, R.string.gpx_empty, Toast.LENGTH_LONG).show()
                }
                return@thread
            }
            val nav = GpxNav(track)
            // Kept in the app's own files: the copy in the cache could be emptied by the system at any time.
            val entry = runCatching { GpxLibrary.add(this, dest, track, nav) }.getOrNull()
            val kept = entry?.let { GpxLibrary.file(this, it) }?.takeIf { it.exists() }
            if (kept != null) dest.delete()
            runOnUiThread {
                showRoute(kept ?: dest, track, nav, entry, name)
                choose()
            }
        }
    }

    /**
     * The route on this screen is also what the dash will show when the bike connects, with no more buttons to press. A route
     * only picked from the list ([picked]) does not take the place of a destination; nor does any with the bike connected.
     */
    private fun choose(picked: Boolean = false) {
        val file = cachedFile ?: return
        if (ConnectionState.phase.inUse || ConnectMode.load(this) != ConnectMode.MAP) return
        if (picked && GpxSession.hasRoute && GpxSession.mode != GpxSession.Mode.GPX) return
        GpxSession.prepareGpx(file, displayName, overlays(), reversed)
        LogBus.log("[GPX] ready for when the bike connects: ${GpxSession.logName}")
    }

    /** The route chosen (just imported, or picked from "My routes") becomes the one the buttons act on. */
    private fun showRoute(file: File, track: GpxTrack, nav: GpxNav, entry: GpxLibrary.Entry?, fallbackName: String) {
        // The dash will build its screen in the main thread: it takes the parse from here instead of reading the file again.
        runCatching { GpxTrackCache.put(file, track) }
        run {
            run {
                cachedFile = file
                parsed = track
                currentEntry = entry
                reversed = entry?.reversed ?: false
                displayName = track.name.ifBlank { fallbackName }
                offlineReady = false
                fileLabel.text = buildString {
                    append(displayName)
                    append("  ·  ${track.points.size} pts · ")
                    append(getString(R.string.gpx_stops_count, nav.stops.size))
                    if (nav.totalM > 0) {
                        append(" · ").append(GpxNav.formatDistance(nav.totalM, MapPrefs.units(this@GpxActivity)))
                    }
                    val out = entry?.stopsLeftOut ?: 0
                    if (out > 0) append('\n').append(getString(R.string.gpx_stops_left_out, out, GpxStops.MAX_STOPS))
                    if (track.gaps.isNotEmpty()) append('\n').append(getString(R.string.gpx_has_jumps, track.gaps.size))
                }
                renderRoutes()
                projectBtn.isEnabled = true
                findViewById<MaterialButton>(R.id.gpx_open_map).isEnabled = true
                offlineBtn.isEnabled = track.points.isNotEmpty()
                corridorBtn.isEnabled = track.points.isNotEmpty()
                offlineTrackBtn.isEnabled = track.points.isNotEmpty() && !offlineBusy
                corridorPois = emptyList()
                progressLabel.setText(R.string.gpx_ready)
                progressBar.isVisible = false
                MapPlaces.pushHistory(
                    this,
                    MapPlace(displayName, track.points.first().lat, track.points.first().lon, "gpx", "GPX track"),
                )
                refreshLists()
                LogBus.log("→ GPX loaded (name: ${PrivateNames.letters(displayName)}, ${track.points.size} points)")
                Toast.makeText(this, getString(R.string.gpx_loaded_toast, getString(R.string.gpx_open_gpx_on_map)), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val importMapLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
        }.getOrNull()
        if (text.isNullOrBlank()) {
            Toast.makeText(this, R.string.gpx_read_failed, Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val result = MapDataBackup.importJson(this, text)
        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
        if (result.ok) {
            refreshSettingsUi()
            refreshLists()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_gpx)
        showPart(MapPart.fromKey(intent?.getStringExtra(MapPart.EXTRA)))
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.gpx_activity_root)) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            val side = (16 * resources.displayMetrics.density).toInt()
            v.setPadding(b.left + side, b.top, b.right + side, b.bottom + side)
            insets
        }
        GpxOsmdroid.configure(this)
        fileLabel = findViewById(R.id.gpx_file_label)
        progressLabel = findViewById(R.id.gpx_progress_label)
        progressBar = findViewById(R.id.gpx_progress)
        projectBtn = findViewById(R.id.gpx_project)
        offlineBtn = findViewById(R.id.gpx_offline)
        resultsBox = findViewById(R.id.gpx_results)
        favBox = findViewById(R.id.gpx_favorites)
        historyBox = findViewById(R.id.gpx_history)
        searchEdit = findViewById(R.id.gpx_search)
        goParkedBtn = findViewById(R.id.gpx_go_parked)
        packStatus = findViewById(R.id.gpx_pack_status)
        corridorBtn = findViewById(R.id.gpx_corridor_poi)
        offlineHereBtn = findViewById(R.id.gpx_offline_here)
        offlineTrackBtn = findViewById(R.id.gpx_offline_track)
        offlineAreaProgress = findViewById(R.id.gpx_offline_progress)
        offlineList = findViewById(R.id.gpx_offline_list)
        offlineClearRasterBtn = findViewById(R.id.gpx_offline_clear_raster)

        findViewById<MaterialButton>(R.id.gpx_free_ride).setOnClickListener { startFreeRide() }
        findViewById<MaterialButton>(R.id.gpx_see_phone).setOnClickListener { seeMapOnPhone() }
        findViewById<MaterialButton>(R.id.gpx_pick).setOnClickListener {
            pickLauncher.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*"))
        }
        if (intent?.getStringExtra(EXTRA_ACTION) == ACTION_PICK) {
            intent.removeExtra(EXTRA_ACTION)
            findViewById<View>(R.id.gpx_pick).post { findViewById<View>(R.id.gpx_pick).performClick() }
        }
        offlineBtn.setOnClickListener { downloadOffline() }
        // "My routes" and "Reverse", under the file line.
        (fileLabel.parent as? android.widget.LinearLayout)?.let { parent ->
            val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            parent.addView(box, parent.indexOfChild(fileLabel) + 1)
            routesBox = box
        }
        renderRoutes()
        handleOpenIntent(intent)
        findViewById<MaterialButton>(R.id.gpx_open_map).setOnClickListener { openGpxOnPhoneMap() }
        projectBtn.setOnClickListener { startGpxProjection() }
        findViewById<MaterialButton>(R.id.gpx_search_btn).setOnClickListener { runSearch() }
        searchEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(); true
            } else false
        }
        wireSettingsSegments()
        MapSafetySettings.bind(this)
        findViewById<MaterialButton>(R.id.gpx_park_here).setOnClickListener { markParkingHere() }
        goParkedBtn.setOnClickListener {
            // Walking back to the bike → navigate on the phone, not the (parked) bike screen.
            val p = MapPlaces.parked(this) ?: return@setOnClickListener
            navigateTo(p, toBike = false)
        }
        findViewById<MaterialButton>(R.id.gpx_clear_parked).setOnClickListener {
            if (MapPlaces.parked(this) == null) return@setOnClickListener
            MapPlaces.clearParked(this)
            refreshSettingsUi()
            refreshLists()
            Toast.makeText(this, R.string.parked_cleared, Toast.LENGTH_SHORT).show()
        }
        findViewById<MaterialButton>(R.id.gpx_set_home_hub).setOnClickListener {
            ensureLocationPermission()
            val near = lastKnown()
            if (near == null) {
                Toast.makeText(this, R.string.gpx_need_gps_home, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            MapPlaces.setHome(
                this,
                MapPlace("Home", near.first, near.second, "home", "Set from Map hub"),
            )
            refreshSettingsUi()
            refreshLists()
            Toast.makeText(this, R.string.gpx_home_saved, Toast.LENGTH_SHORT).show()
        }
        findViewById<MaterialButton>(R.id.gpx_go_home_hub).setOnClickListener {
            val home = MapPlaces.home(this) ?: return@setOnClickListener
            navigateTo(home, toBike = true)
        }
        corridorBtn.setOnClickListener { downloadCorridorPois() }
        offlineHereBtn.setOnClickListener { downloadAreaAroundMe() }
        offlineTrackBtn.setOnClickListener { downloadAreaAroundTrack() }
        offlineClearRasterBtn.setOnClickListener { clearRasterCache() }

        val chinaKeyEdit = findViewById<EditText>(R.id.gpx_china_key)
        chinaKeyEdit.setText(ChinaMap.key(this))
        findViewById<MaterialButton>(R.id.gpx_china_save).setOnClickListener {
            val key = chinaKeyEdit.text?.toString()?.trim().orEmpty()
            if (key.isNotEmpty() && !ChinaRegion.validKey(key)) {
                Toast.makeText(this, R.string.china_map_bad_key, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            ChinaMap.setKey(this, key)
            Toast.makeText(this, if (key.isEmpty()) R.string.china_map_cleared else R.string.china_map_saved, Toast.LENGTH_LONG).show()
            currentFocus?.let {
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(it.windowToken, 0)
            }
        }

        val orsKeyEdit = findViewById<EditText>(R.id.gpx_ors_key)
        orsKeyEdit.setText(MapPrefs.orsApiKey(this))
        findViewById<MaterialButton>(R.id.gpx_ors_save).setOnClickListener {
            val key = orsKeyEdit.text?.toString()?.trim().orEmpty()
            MapPrefs.setOrsApiKey(this, key)
            val msg = if (key.isEmpty()) R.string.gpx_ors_key_cleared else R.string.gpx_ors_key_saved
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            currentFocus?.let {
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(it.windowToken, 0)
            }
        }
        findViewById<MaterialButton>(R.id.gpx_hub_circuit).setOnClickListener {
            MapPrefs.setRouteMode(this, RouteMode.FUN)
            GpxSession.pendingCircuit = true
            GpxSession.prepareFreeRide(overlays())
            HudViewActivity.startGpxPreview(this)
        }
        findViewById<MaterialButton>(R.id.gpx_export_map).setOnClickListener { exportMapData() }
        findViewById<MaterialButton>(R.id.gpx_import_map).setOnClickListener {
            importMapLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        val chips = findViewById<ChipGroup>(R.id.gpx_poi_chips)
        for (chip in NominatimSearch.POI_CHIPS) {
            chips.addView(
                Chip(this).apply {
                    text = chip.label
                    isClickable = true
                    isCheckable = false
                    setOnClickListener { runPoi(chip) }
                },
            )
        }
        refreshSettingsUi()
        refreshLists()
        intent.getStringExtra(EXTRA_SEARCH)?.takeIf { it.isNotBlank() }?.let { q ->
            searchEdit.setText(q)
            searchEdit.post { runSearch() }
        }
        intent.getStringExtra(EXTRA_PLACE_NAME)?.takeIf { intent.hasExtra(EXTRA_PLACE_LAT) }?.let { name ->
            val place = MapPlace(
                name, intent.getDoubleExtra(EXTRA_PLACE_LAT, 0.0), intent.getDoubleExtra(EXTRA_PLACE_LON, 0.0),
                subtitle = intent.getStringExtra(EXTRA_PLACE_SUB).orEmpty(),
            )
            searchEdit.setText(name)
            searchEdit.post { showResults(listOf(place)) }
        }
    }

    private fun wireSettingsSegments() {
        findViewById<MaterialButton>(R.id.gpx_units_metric).setOnClickListener {
            MapPrefs.setUnits(this, MapUnits.METRIC)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_units_imperial).setOnClickListener {
            MapPrefs.setUnits(this, MapUnits.IMPERIAL)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_theme_auto).setOnClickListener {
            NightPrefs.setTheme(this, MapTheme.AUTO)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_theme_day).setOnClickListener {
            NightPrefs.setTheme(this, MapTheme.DAY)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_theme_night).setOnClickListener {
            NightPrefs.setTheme(this, MapTheme.NIGHT)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_voice_on).setOnClickListener {
            MapPrefs.setVoicePrompts(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_voice_off).setOnClickListener {
            MapPrefs.setVoicePrompts(this, false)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_next_stop_on).setOnClickListener {
            MapPrefs.setShowNextStop(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_next_stop_off).setOnClickListener {
            MapPrefs.setShowNextStop(this, false)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_auto_finish_on).setOnClickListener {
            MapPrefs.setAutoFinishOnArrive(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_auto_finish_off).setOnClickListener {
            MapPrefs.setAutoFinishOnArrive(this, false)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_chrome_dark).setOnClickListener {
            MapPrefs.setChrome(this, MapChrome.DARK)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_chrome_black).setOnClickListener {
            MapPrefs.setChrome(this, MapChrome.BLACK)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_chrome_slate).setOnClickListener {
            MapPrefs.setChrome(this, MapChrome.SLATE)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_chrome_forest).setOnClickListener {
            MapPrefs.setChrome(this, MapChrome.FOREST)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_buildings_on).setOnClickListener {
            MapPrefs.setBuildings3d(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_buildings_off).setOnClickListener {
            MapPrefs.setBuildings3d(this, false)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_route_fast).setOnClickListener {
            MapPrefs.setRouteMode(this, RouteMode.FAST)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_route_fun).setOnClickListener {
            MapPrefs.setRouteMode(this, RouteMode.FUN)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_avoid_tolls_on).setOnClickListener {
            MapPrefs.setAvoidTolls(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_avoid_tolls_off).setOnClickListener {
            MapPrefs.setAvoidTolls(this, false)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_avoid_hwy_on).setOnClickListener {
            MapPrefs.setAvoidHighways(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_avoid_hwy_off).setOnClickListener {
            MapPrefs.setAvoidHighways(this, false)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_curvy_on).setOnClickListener {
            MapPrefs.setCurvyRoute(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_curvy_off).setOnClickListener {
            MapPrefs.setCurvyRoute(this, false)
            refreshSettingsUi()
        }
        findViewById<View>(R.id.gpx_road_box).visibility = if (RoadNotices.available) View.VISIBLE else View.GONE
        findViewById<MaterialButton>(R.id.gpx_road_on).setOnClickListener {
            MapPrefs.setRoadNotices(this, true)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_road_off).setOnClickListener {
            MapPrefs.setRoadNotices(this, false)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_circuit_30).setOnClickListener {
            MapPrefs.setFunCircuitKm(this, 30)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_circuit_60).setOnClickListener {
            MapPrefs.setFunCircuitKm(this, 60)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_circuit_100).setOnClickListener {
            MapPrefs.setFunCircuitKm(this, 100)
            refreshSettingsUi()
        }
        findViewById<MaterialButton>(R.id.gpx_offline_detail_std).setOnClickListener {
            offlineHighDetail = false
            refreshOfflineControls()
        }
        findViewById<MaterialButton>(R.id.gpx_offline_detail_high).setOnClickListener {
            offlineHighDetail = true
            refreshOfflineControls()
        }
        findViewById<MaterialButton>(R.id.gpx_offline_radius_10).setOnClickListener {
            offlineRadiusKm = 10
            refreshOfflineControls()
        }
        findViewById<MaterialButton>(R.id.gpx_offline_radius_25).setOnClickListener {
            offlineRadiusKm = 25
            refreshOfflineControls()
        }
        findViewById<MaterialButton>(R.id.gpx_offline_radius_50).setOnClickListener {
            offlineRadiusKm = 50
            refreshOfflineControls()
        }
    }

    private fun nearestCircuitKm(km: Int): Int = when (km) {
        in 0..45 -> 30
        in 46..80 -> 60
        else -> 100
    }

    /** Paint the segment matching [selected] in brand orange; the rest stay neutral. */
    private fun <T> highlight(selected: T, vararg pairs: Pair<Int, T>) {
        val onColor = RideColors.of(this, R.color.brand_orange)
        val onText = RideColors.of(this, R.color.on_brand)
        val offColor = RideColors.of(this, R.color.surface_high)
        val offText = ContextCompat.getColor(this, R.color.text_primary)
        for ((id, value) in pairs) {
            val btn = findViewById<MaterialButton>(id)
            val on = value == selected
            btn.backgroundTintList = ColorStateList.valueOf(if (on) onColor else offColor)
            btn.setTextColor(if (on) onText else offText)
            btn.fitWords()
            if (id in OFFLINE_SEGMENT_IDS) {
                btn.isEnabled = !offlineBusy
                btn.alpha = if (offlineBusy) 0.45f else 1f
            }
        }
    }

    private fun refreshSettingsUi() {
        highlight(
            MapPrefs.units(this),
            R.id.gpx_units_metric to MapUnits.METRIC,
            R.id.gpx_units_imperial to MapUnits.IMPERIAL,
        )
        highlight(
            NightPrefs.theme(this),
            R.id.gpx_theme_auto to MapTheme.AUTO,
            R.id.gpx_theme_day to MapTheme.DAY,
            R.id.gpx_theme_night to MapTheme.NIGHT,
        )
        highlight(
            MapPrefs.voicePrompts(this),
            R.id.gpx_voice_on to true,
            R.id.gpx_voice_off to false,
        )
        highlight(
            MapPrefs.showNextStop(this),
            R.id.gpx_next_stop_on to true,
            R.id.gpx_next_stop_off to false,
        )
        highlight(
            MapPrefs.autoFinishOnArrive(this),
            R.id.gpx_auto_finish_on to true,
            R.id.gpx_auto_finish_off to false,
        )
        highlight(
            MapPrefs.chrome(this),
            R.id.gpx_chrome_dark to MapChrome.DARK,
            R.id.gpx_chrome_black to MapChrome.BLACK,
            R.id.gpx_chrome_slate to MapChrome.SLATE,
            R.id.gpx_chrome_forest to MapChrome.FOREST,
        )
        highlight(
            MapPrefs.buildings3d(this),
            R.id.gpx_buildings_on to true,
            R.id.gpx_buildings_off to false,
        )
        highlight(
            MapPrefs.routeMode(this),
            R.id.gpx_route_fast to RouteMode.FAST,
            R.id.gpx_route_fun to RouteMode.FUN,
        )
        highlight(
            MapPrefs.avoidTolls(this),
            R.id.gpx_avoid_tolls_on to true,
            R.id.gpx_avoid_tolls_off to false,
        )
        highlight(
            MapPrefs.avoidHighways(this),
            R.id.gpx_avoid_hwy_on to true,
            R.id.gpx_avoid_hwy_off to false,
        )
        highlight(
            MapPrefs.curvyRoute(this),
            R.id.gpx_curvy_on to true,
            R.id.gpx_curvy_off to false,
        )
        highlight(
            MapPrefs.roadNotices(this),
            R.id.gpx_road_on to true,
            R.id.gpx_road_off to false,
        )
        highlight(
            nearestCircuitKm(MapPrefs.funCircuitKm(this)),
            R.id.gpx_circuit_30 to 30,
            R.id.gpx_circuit_60 to 60,
            R.id.gpx_circuit_100 to 100,
        )
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_pocket_dim).apply {
            setOnCheckedChangeListener(null)
            isChecked = AppSettings.pocketDim(this@GpxActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setPocketDim(this@GpxActivity, on) }
        }
        findViewById<TextView>(R.id.pocket_dim_hint).setText(
            if (android.provider.Settings.canDrawOverlays(this)) R.string.pocket_dim_hint
            else R.string.pocket_dim_needs_permission,
        )
        refreshOfflineControls()
        refreshOfflineList()
        corridorBtn.text = if (corridorPois.isEmpty()) {
            getString(R.string.gpx_download_roadside_poi_track)
        } else {
            getString(R.string.gpx_roadside_poi_ready, corridorPois.size)
        }
        val parked = MapPlaces.parked(this)
        goParkedBtn.isEnabled = parked != null
        goParkedBtn.text = if (parked != null) {
            getString(R.string.gpx_navigate_to_parked_name, parked.name)
        } else {
            getString(R.string.gpx_navigate_to_parked_bike)
        }
        findViewById<MaterialButton>(R.id.gpx_clear_parked).apply {
            isEnabled = parked != null
            text = getString(R.string.gpx_clear_parked_spot)
        }
        findViewById<MaterialButton>(R.id.gpx_park_here).text =
            if (parked != null) getString(R.string.gpx_update_parking_here)
            else getString(R.string.gpx_mark_parking_here)
        val home = MapPlaces.home(this)
        findViewById<MaterialButton>(R.id.gpx_go_home_hub).apply {
            isEnabled = home != null
            text = if (home != null) getString(R.string.gpx_navigate_home_name, home.name)
            else getString(R.string.gpx_navigate_home)
        }
    }

    private fun markParkingHere() {
        ensureLocationPermission()
        val near = lastKnown()
        if (near == null) {
            Toast.makeText(this, getString(R.string.gpx_need_gps_mark_parking), Toast.LENGTH_SHORT).show()
            return
        }
        val replacing = MapPlaces.parked(this) != null
        MapPlaces.setParked(
            this,
            MapPlace("Parked", near.first, near.second, "parking", getString(R.string.place_parked_here)),
        )
        refreshSettingsUi()
        refreshLists()
        Toast.makeText(
            this,
            if (replacing) getString(R.string.gpx_parking_spot_updated)
            else getString(R.string.gpx_parking_spot_saved),
            Toast.LENGTH_SHORT,
        ).show()
    }

    /** Session overlays that are not re-read live from [MapPlaces] (corridor POI cache). */
    private fun overlays(): List<MapPlace> = corridorPois

    private fun downloadCorridorPois() {
        val track = parsed ?: return
        corridorBtn.isEnabled = false
        progressLabel.text = getString(R.string.gpx_downloading_roadside_poi)
        OverpassClient.corridorPoisAsync(
            track.points,
            onResult = { list ->
                runOnUiThread {
                    corridorPois = list
                    OfflinePoiIndex.setCorridorCache(list)
                    corridorBtn.isEnabled = true
                    refreshSettingsUi()
                    progressLabel.text = if (list.isEmpty()) {
                        getString(R.string.gpx_no_roadside_poi_in_corridor)
                    } else {
                        getString(R.string.gpx_roadside_poi_count, list.size)
                    }
                    Toast.makeText(this, progressLabel.text, Toast.LENGTH_LONG).show()
                }
            },
            onError = { err ->
                runOnUiThread {
                    corridorBtn.isEnabled = true
                    progressLabel.text = err
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                }
            },
        )
    }

    private fun exportMapData() {
        try {
            val json = MapDataBackup.exportJson(this)
            val dir = File(cacheDir, "map-backup").apply { mkdirs() }
            val file = File(dir, MapDataBackup.suggestedFileName())
            file.writeText(json, Charsets.UTF_8)
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", file,
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_SUBJECT, getString(R.string.gpx_export_map_subject))
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = android.content.ClipData.newUri(contentResolver, file.name, uri)
            }
            startActivity(Intent.createChooser(send, getString(R.string.gpx_export_map_chooser)))
            LogBus.log("→ Map data exported: ${file.name}")
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.gpx_export_failed, e.toString()), Toast.LENGTH_LONG).show()
        }
    }

    /** Primary Start: free ride projected to the bike (own-content, no Android Auto). */
    private fun startFreeRide() {
        if (DependencyPrompt.showForConnect(this, needsAndroidAuto = false)) return
        ensureLocationPermission()
        ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
        ProjectionHolder.projection = null
        GpxSession.prepareFreeRide(overlays())
        MapPlaces.pushHistory(
            this,
            MapPlace(
                getString(R.string.gpx_free_ride_place),
                0.0,
                0.0,
                "mode",
                getString(R.string.gpx_free_ride_started),
            ),
        )
        launchSession(toBike = true)
    }

    /** See the map on the phone (no bike) — free explore. Never auto-starts a route. */
    private fun seeMapOnPhone() {
        ensureLocationPermission()
        ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
        ProjectionHolder.projection = null
        // Walk-back to the bike is explicit: use "Navigate to parked", not this button.
        GpxSession.prepareFreeRide(overlays())
        launchSession(toBike = false)
    }

    private fun openGpxOnPhoneMap() {
        val file = cachedFile ?: return
        ensureLocationPermission()
        ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
        ProjectionHolder.projection = null
        GpxSession.prepareGpx(file, displayName, overlays(), reversed)
        launchSession(toBike = false)
    }

    private fun startGpxProjection() {
        val file = cachedFile ?: return
        if (DependencyPrompt.showForConnect(this, needsAndroidAuto = false)) return
        if (BikeMemory.lastQr(this) == null) {
            Toast.makeText(this, getString(R.string.gpx_no_bike_open_phone_map), Toast.LENGTH_LONG).show()
            openGpxOnPhoneMap()
            return
        }
        if (!offlineReady) {
            Toast.makeText(
                this,
                getString(R.string.gpx_tip_download_offline_first),
                Toast.LENGTH_LONG,
            ).show()
        }
        ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
        ProjectionHolder.projection = null
        GpxSession.prepareGpx(file, displayName, overlays(), reversed)
        launchSession(toBike = true)
    }

    /** Navigate to a searched place. [toBike] projects to the bike; false keeps it on the phone. */
    private fun navigateTo(place: MapPlace, toBike: Boolean = true) {
        if (toBike && DependencyPrompt.showForConnect(this, needsAndroidAuto = false)) return
        ensureLocationPermission()
        ProjectionHolder.projection?.let { try { it.stop() } catch (_: Exception) {} }
        ProjectionHolder.projection = null
        MapPlaces.pushHistory(this, place)
        GpxSession.prepareNavTo(place, overlays())
        launchSession(toBike = toBike)
    }

    /** Phone Dash preview by default; [toBike] joins the bike when a QR is saved. */
    private fun launchSession(toBike: Boolean) {
        val live = ConnectionState.phase == Phase.STREAMING ||
            ConnectionState.phase == Phase.MIRRORING
        if (!toBike && !live) {
            HudViewActivity.startGpxPreview(this)
            finish()
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_START_GPX, true)
                putExtra(MainActivity.EXTRA_GPX_TO_BIKE, toBike)
            },
        )
        finish()
    }

    private fun downloadOffline() {
        // Compliant offline = MapLibre vector region for the track corridor (OpenFreeMap).
        downloadAreaAroundTrack()
    }

    private fun zoomMax(): Int =
        if (offlineHighDetail) GpxOsmdroid.AREA_ZOOM_HIGH_MAX else GpxOsmdroid.AREA_ZOOM_STANDARD_MAX

    private fun refreshOfflineControls() {
        offlineHereBtn.isEnabled = !offlineBusy
        offlineTrackBtn.isEnabled = !offlineBusy && (parsed?.points?.isNotEmpty() == true)
        offlineClearRasterBtn.isEnabled = !offlineBusy
        highlight(
            offlineHighDetail,
            R.id.gpx_offline_detail_std to false,
            R.id.gpx_offline_detail_high to true,
        )
        highlight(
            offlineRadiusKm,
            R.id.gpx_offline_radius_10 to 10,
            R.id.gpx_offline_radius_25 to 25,
            R.id.gpx_offline_radius_50 to 50,
        )
    }

    /** The size of the tiles kept walks the whole folder: in the background, and the button fills in when it is known. */
    private fun refreshRasterSize() {
        kotlin.concurrent.thread(name = "tiles-size", isDaemon = true) {
            val mb = runCatching { GpxOsmdroid.rasterCacheBytes(this) }.getOrDefault(0L) / (1024 * 1024)
            runOnUiThread { if (!isDestroyed) offlineClearRasterBtn.text = getString(R.string.gpx_clear_cached_bike_tiles_mb, mb) }
        }
    }

    private fun refreshOfflineList() {
        val areas = OfflineAreasStore.list(this)
        offlineList.removeAllViews()
        refreshRasterSize()
        if (areas.isEmpty()) {
            offlineList.addView(TextView(this).apply {
                text = getString(R.string.gpx_no_offline_areas_yet)
                setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
                textSize = 13f
            })
        } else {
            for (a in areas) offlineList.addView(offlineRow(a))
        }
        // Fill in real vector sizes asynchronously.
        MapOfflineManager.listAreas(this) { summaries ->
            runOnUiThread {
                val byName = summaries.associateBy { it.name }
                val listed = OfflineAreasStore.list(this)   // the check may have put a complete map back on the list
                offlineList.removeAllViews()
                if (listed.isEmpty()) {
                    offlineList.addView(TextView(this).apply {
                        text = getString(R.string.gpx_no_offline_areas_yet)
                        setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
                        textSize = 13f
                    })
                } else {
                    for (a in listed) offlineList.addView(offlineRow(a, byName[a.name]?.sizeBytes ?: 0L))
                }
            }
        }
    }

    private fun offlineAreaDetailText(
        quality: String,
        area: OfflineAreasStore.Area,
        vectorMb: Long,
    ): String = when {
        area.vector && area.raster ->
            getString(R.string.gpx_offline_area_detail_vector_raster, quality, vectorMb)
        area.vector ->
            getString(R.string.gpx_offline_area_detail_vector, quality, vectorMb)
        area.raster ->
            getString(R.string.gpx_offline_area_detail_raster, quality)
        else ->
            getString(R.string.gpx_offline_area_detail, quality)
    }

    private fun offlineRow(a: OfflineAreasStore.Area, vectorBytes: Long = 0L): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 8)
        }
        row.addView(TextView(this).apply {
            text = a.name
            setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_primary))
            textSize = 15f
        })
        val detail = if (a.zoomMax >= GpxOsmdroid.AREA_ZOOM_HIGH_MAX) {
            getString(R.string.gpx_high)
        } else {
            getString(R.string.gpx_standard)
        }
        val vmb = vectorBytes / (1024 * 1024)
        row.addView(TextView(this).apply {
            text = offlineAreaDetailText(detail, a, vmb)
            setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
            textSize = 12f
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.gpx_delete)
            textSize = 12f
            isEnabled = !offlineBusy
            setOnClickListener {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@GpxActivity)
                    .setTitle(R.string.safe_delete_offline_title)
                    .setMessage(getString(R.string.safe_delete_confirm_msg, a.name))
                    .setPositiveButton(R.string.gpx_delete) { _, _ -> deleteOfflineArea(a) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        })
        row.addView(actions)
        return row
    }

    private fun deleteOfflineArea(a: OfflineAreasStore.Area) {
        MapOfflineManager.deleteArea(this, a.name) { ok ->
            runOnUiThread {
                OfflineAreasStore.remove(this, a.name)
                OfflineRoadGraph.deleteForArea(this, a.name)
                refreshOfflineList()
                Toast.makeText(
                    this,
                    if (ok) getString(R.string.gpx_offline_area_deleted, a.name)
                    else getString(R.string.gpx_offline_area_partial_delete),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun clearRasterCache() {
        if (offlineBusy) return
        offlineClearRasterBtn.isEnabled = false
        kotlin.concurrent.thread(name = "tiles-clear", isDaemon = true) {
            GpxOsmdroid.clearRasterCache(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                offlineClearRasterBtn.isEnabled = !offlineBusy
                refreshOfflineList()
                Toast.makeText(this, getString(R.string.gpx_cached_bike_tiles_cleared), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun downloadAreaAroundMe() {
        ensureLocationPermission()
        val near = lastKnown()
        if (near == null) {
            Toast.makeText(this, getString(R.string.gpx_need_gps_pick_area), Toast.LENGTH_SHORT).show()
            return
        }
        val (lat, lon) = near
        val dLat = offlineRadiusKm / 111.32
        val dLon = offlineRadiusKm / (111.32 * Math.cos(Math.toRadians(lat)).coerceAtLeast(0.01))
        val name = getString(R.string.gpx_near_me_area_name, offlineRadiusKm)
        downloadOfflineArea(name, lat + dLat, lat - dLat, lon + dLon, lon - dLon)
    }

    private fun downloadAreaAroundTrack() {
        val track = parsed ?: return
        if (track.points.isEmpty()) return
        var north = -90.0
        var south = 90.0
        var east = -180.0
        var west = 180.0
        for (p in track.points) {
            if (p.lat > north) north = p.lat
            if (p.lat < south) south = p.lat
            if (p.lon > east) east = p.lon
            if (p.lon < west) west = p.lon
        }
        // Pad ~2 km so junctions just off the line are covered.
        val pad = 2.0 / 111.32
        val name = "GPX · ${displayName.take(24)}"
        downloadOfflineArea(name, north + pad, south - pad, east + pad, west - pad)
    }

    /** Google-style offline: download the MapLibre vector region (OpenFreeMap) for this bbox. */
    private fun downloadOfflineArea(
        wantedName: String,
        north: Double,
        south: Double,
        east: Double,
        west: Double,
    ) {
        if (offlineBusy) return
        // The name is the key of the registry, the map regions and the road graph: a different area with the
        // same name must not overwrite another; the same area again keeps its name (an update).
        val name = OfflineAreaNames.unique(
            wantedName,
            OfflineAreaNames.Box(north, south, east, west),
            OfflineAreasStore.list(this).map { it.name to OfflineAreaNames.Box(it.north, it.south, it.east, it.west) },
        )
        val zMax = zoomMax()
        offlineBusy = true
        refreshOfflineControls()
        offlineAreaProgress.isVisible = true
        offlineAreaProgress.isIndeterminate = true
        progressLabel.text = getString(R.string.gpx_downloading_offline_map, name)

        val bounds = LatLngBounds.Builder()
            .include(LatLng(north, east))
            .include(LatLng(south, west))
            .build()
        val styles = listOf(
            MapLibreDashController.STYLE_DAY to false,
            MapLibreDashController.STYLE_NIGHT to true,
        )
        MapOfflineManager.downloadArea(
            this,
            name,
            bounds,
            GpxOsmdroid.AREA_ZOOM_MIN.toDouble(),
            zMax.toDouble(),
            styles,
            onProgress = { percent, bytes ->
                runOnUiThread {
                    offlineAreaProgress.isIndeterminate = false
                    offlineAreaProgress.max = 100
                    offlineAreaProgress.progress = percent.coerceIn(0, 100)
                    progressLabel.text = getString(
                        R.string.gpx_offline_map_progress,
                        percent.coerceIn(0, 100),
                        bytes / (1024 * 1024),
                    )
                }
            },
            onDone = { ok, message ->
                if (!ok) {
                    runOnUiThread {
                        finishOfflineArea(name, north, south, east, west, zMax, vector = false, raster = false, message = message)
                    }
                } else {
                    // Map tiles done → also build the free on-device routing graph for this area.
                    runOnUiThread {
                        offlineAreaProgress.isIndeterminate = true
                        progressLabel.text = getString(R.string.gpx_offline_map_building_routing)
                    }
                    kotlin.concurrent.thread(name = "offline-route-build") {
                        val routed = runCatching {
                            OfflineRoadGraph.buildForArea(
                                this, name, south, west, north, east,
                                onProgress = { s -> runOnUiThread { progressLabel.text = s } },
                            )
                            true
                        }.getOrElse { e ->
                            LogBus.log("[route] offline routing build failed: ${e.message}")
                            false
                        }
                        runOnUiThread {
                            val msg = if (routed) {
                                getString(R.string.gpx_offline_map_routing_ready, name)
                            } else {
                                getString(R.string.gpx_offline_map_routing_unavailable, name)
                            }
                            finishOfflineArea(name, north, south, east, west, zMax, vector = true, raster = false, message = msg)
                        }
                    }
                }
            },
        )
    }

    private fun finishOfflineArea(
        name: String,
        north: Double,
        south: Double,
        east: Double,
        west: Double,
        zMax: Int,
        vector: Boolean,
        raster: Boolean,
        message: String,
    ) {
        offlineBusy = false
        offlineAreaProgress.isVisible = false
        progressLabel.text = message
        if (vector || raster) {
            OfflineAreasStore.add(
                this,
                OfflineAreasStore.Area(
                    name = name,
                    north = north, south = south, east = east, west = west,
                    zoomMax = zMax, vector = vector, raster = raster,
                    createdAt = System.currentTimeMillis(),
                ),
            )
            offlineReady = true
        }
        // Registered (or failed and already cleaned up): the orphan sweep may look at this name again.
        MapOfflineManager.endAttempt(name)
        refreshOfflineControls()
        refreshOfflineList()
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun runSearch() {
        val q = searchEdit.text?.toString().orEmpty()
        if (q.isBlank()) {
            Toast.makeText(this, getString(R.string.gpx_type_place_name), Toast.LENGTH_SHORT).show()
            return
        }
        resultsBox.removeAllViews()
        resultsBox.addView(TextView(this).apply {
            text = getString(R.string.gpx_searching)
            setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
        })
        val near = lastKnown()
        // Reading the downloaded areas takes seconds on a big one: only if the servers fail, and never on this thread.
        fun offline(orElse: () -> Unit) = Thread({
            val found = try { OfflinePoiIndex.search(this, q, near?.first, near?.second) } catch (_: Exception) { emptyList() }
            runOnUiThread { if (found.isNotEmpty()) showResults(found) else orElse() }
        }, "offline-search").start()
        // Prefer online location-biased results (Photon) so "Plo"/"Cons" surface major cities.
        NominatimSearch.searchAsync(
            q, near?.first, near?.second,
            source = "gpx_phone",
            onResult = { list -> runOnUiThread {
                if (list.isNotEmpty()) showResults(list) else offline { showResults(list) }
            } },
            onError = { err -> runOnUiThread {
                offline { showSearchError(err) { runSearch() } }
            } },
        )
    }

    private fun runPoi(chip: NominatimSearch.PoiChip) {
        val near = lastKnown()
        if (near == null) {
            Toast.makeText(this, getString(R.string.gpx_need_gps_nearby_poi), Toast.LENGTH_SHORT).show()
            ensureLocationPermission()
            return
        }
        resultsBox.removeAllViews()
        resultsBox.addView(TextView(this).apply {
            text = getString(R.string.gpx_finding_poi, chip.label)
            setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
        })
        val units = MapPrefs.units(this)
        fun withDistance(list: List<MapPlace>): List<MapPlace> =
            list.map { p ->
                val dM = OverpassClient.approxMetres(near.first, near.second, p.lat, p.lon)
                val sub = listOf(GpxNav.formatDistance(dM, units), p.subtitle)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                p.copy(category = chip.label, subtitle = sub)
            }.sortedBy { OverpassClient.approxMetres(near.first, near.second, it.lat, it.lon) }
        Thread({
            val offline = try { OfflinePoiIndex.nearbyCategory(this, chip.label, near.first, near.second) } catch (_: Exception) { emptyList() }
            if (offline.isNotEmpty()) { runOnUiThread { showResults(withDistance(offline)) }; return@Thread }
            // Real "around me" tag search (nearest first), not a text search for the word.
            OverpassClient.nearbyByTagAsync(
                chip.query, near.first, near.second,
                onResult = { list -> runOnUiThread { showResults(withDistance(list)) } },
                onError = { err -> runOnUiThread { showSearchError(err) { runPoi(chip) } } },
            )
        }, "offline-poi").start()
    }

    private fun showResults(list: List<MapPlace>) {
        resultsBox.removeAllViews()
        if (list.isEmpty()) {
            resultsBox.addView(TextView(this).apply {
                text = getString(R.string.gpx_no_results)
                setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
            })
            return
        }
        selectedResultRow = null
        for (p in list) {
            resultsBox.addView(placeRow(p, showFav = true, showMarker = true, showGo = true, selectable = true))
        }
    }

    /** This screen has no map view (the map lives in the dash/MapLibre screen), so selecting only highlights the row. */
    private var selectedResultRow: View? = null

    private fun selectResultRow(row: View) {
        selectedResultRow?.background = null
        val d = resources.displayMetrics.density
        row.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 10 * d
            setColor(0x33D1A955)
            setStroke((2 * d).toInt(), RideColors.of(this@GpxActivity, R.color.brand_gold))
        }
        selectedResultRow = row
    }

    /** Persistent, translatable error in the results list with a Retry button. Raw error goes to LogBus only. */
    private fun showSearchError(err: String, retry: () -> Unit) {
        LogBus.log("[search] failed: $err")
        selectedResultRow = null
        resultsBox.removeAllViews()
        resultsBox.addView(TextView(this).apply {
            text = getString(R.string.ux_search_no_results_connection)
            setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
        })
        resultsBox.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.ux_retry)
            setOnClickListener { retry() }
        })
    }

    /** The new menus open this screen by parts; what they have elsewhere is left out of the rest of it too. */
    private fun showPart(part: MapPart?) {
        if (part == null && MenuLayout.classic(this)) return
        val boxes = part?.boxes ?: (MapPart.MAP.boxes + MapPart.ROUTES.boxes)
        fun show(id: Int, on: Boolean) { findViewById<View>(id).visibility = if (on) View.VISIBLE else View.GONE }
        for (id in MapPart.entries.flatMap { it.boxes }) show(id, id in boxes)
        val settings = listOf(R.id.gpx_box_look, R.id.gpx_box_look2, R.id.gpx_box_voice, R.id.gpx_box_safety, R.id.gpx_box_route)
        show(R.id.gpx_card_settings, settings.any { it in boxes })
        show(R.id.gpx_settings_title, false)   // it is the title of the screen, or of a part of it
        show(R.id.gpx_intro, part == null || part == MapPart.MAP)
        show(R.id.gpx_footer, part == null || part == MapPart.MAP || part == MapPart.OFFLINE)
        findViewById<TextView>(R.id.gpx_title).setText(part?.title ?: R.string.gpx_map)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showPart(MapPart.fromKey(intent.getStringExtra(MapPart.EXTRA)))   // it was showing another part, maybe without the tracks
        handleOpenIntent(intent)
    }

    /** A .gpx opened with RideScreen from Files, mail or a chat. */
    private fun handleOpenIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            else -> null
        }
        if (uri == null) return
        intent?.action = null   // once: a rotation must not import it again
        LogBus.log("[GPX] opened from another app")
        importGpx(uri)
    }

    private fun renderRoutes() {
        val box = routesBox ?: return
        box.removeAllViews()
        val d = resources.displayMetrics.density
        if (cachedFile != null) {
            box.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(if (reversed) R.string.gpx_reverse_on else R.string.gpx_reverse)
                setOnClickListener {
                    reversed = !reversed
                    val t = parsed
                    if (reversed && t != null) kotlin.concurrent.thread(name = "gpx-reverse", isDaemon = true) { runCatching { GpxTrackCache.warmReversed(t) } }
                    currentEntry?.let { e -> GpxLibrary.setReversed(this@GpxActivity, e.id, reversed); currentEntry = e.copy(reversed = reversed) }
                    renderRoutes()
                    choose(picked = true)
                }
            })
        }
        val routes = GpxLibrary.list(this)
        if (routes.isEmpty()) return
        box.addView(TextView(this).apply {
            setText(R.string.gpx_my_routes)
            setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_primary))
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        })
        for (e in routes) {
            val chosen = e.id == currentEntry?.id
            box.addView(TextView(this).apply {
                text = buildString {
                    append(e.name).append('\n')
                    append(GpxNav.formatDistance(e.lengthM, MapPrefs.units(this@GpxActivity))).append(" · ")
                    append(getString(R.string.gpx_stops_count, e.stops))
                }
                setTextColor(ContextCompat.getColor(this@GpxActivity, if (chosen) R.color.brand_gold else R.color.text_secondary))
                textSize = 14f
                setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
                isClickable = true
                setOnClickListener { openSaved(e) }
                setOnLongClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@GpxActivity)
                        .setTitle(e.name)
                        .setPositiveButton(R.string.gpx_delete_route) { _, _ ->
                            GpxLibrary.delete(this@GpxActivity, e.id)
                            if (currentEntry?.id == e.id) currentEntry = null
                            renderRoutes()
                        }
                        .setNegativeButton(android.R.string.cancel, null).show()
                    true
                }
            })
        }
    }

    /** A route of "My routes": read again off the main thread, then it is the one in use. */
    private fun openSaved(e: GpxLibrary.Entry) {
        if (e.shared) {
            // A route kept from a group is followed as it came: its own line and stops, from where the rider is.
            val route = GpxLibrary.shared(this, e)
            if (route == null) Toast.makeText(this, R.string.gpx_invalid, Toast.LENGTH_LONG).show()
            else GroupRideActivity.follow(this, route, null)
            return
        }
        val file = GpxLibrary.file(this, e)
        progressBar.isVisible = true
        kotlin.concurrent.thread(name = "gpx-open", isDaemon = true) {
            val track = runCatching { GpxParser.parse(file) }.getOrNull()
            val nav = track?.takeIf { it.points.size >= 2 }?.let { GpxNav(it) }
            if (track != null && nav != null && e.reversed) GpxTrackCache.warmReversed(track)
            runOnUiThread {
                progressBar.isVisible = false
                if (track == null || nav == null) {
                    Toast.makeText(this, R.string.gpx_invalid, Toast.LENGTH_LONG).show()
                } else {
                    showRoute(file, track, nav, e, e.name)
                    choose(picked = true)
                }
            }
        }
    }

    private fun refreshLists() {
        favBox.removeAllViews()
        val favs = MapPlaces.favorites(this)
        val marks = MapPlaces.markers(this)
        if (favs.isEmpty() && marks.isEmpty()) {
            favBox.addView(TextView(this).apply {
                text = getString(R.string.gpx_no_favorites_yet)
                setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
                textSize = 13f
            })
        } else {
            for (p in favs) favBox.addView(placeRow(p, showFav = false, showMarker = true, showGo = true, unfav = true))
            for (p in marks) {
                favBox.addView(placeRow(p.copy(name = "📌 ${p.name}"), showFav = true, showMarker = false, showGo = true, unmark = true, place = p))
            }
        }
        historyBox.removeAllViews()
        // Parked lives under the parking hub controls, not as a sticky history row.
        val hist = MapPlaces.history(this)
            .filter { it.category != "mode" && it.category != "parking" }
        if (hist.isEmpty()) {
            historyBox.addView(TextView(this).apply {
                text = getString(R.string.gpx_no_history_yet)
                setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
                textSize = 13f
            })
        } else {
            for (p in hist.take(12)) {
                historyBox.addView(placeRow(p, showFav = true, showMarker = true, showGo = true))
            }
        }
    }

    private fun placeRow(
        display: MapPlace,
        showFav: Boolean,
        showMarker: Boolean,
        showGo: Boolean,
        unfav: Boolean = false,
        unmark: Boolean = false,
        place: MapPlace = display,
        selectable: Boolean = false,
    ): LinearLayout {
        val d = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (selectable) {
                val pad = (8 * d).toInt()
                setPadding(pad, pad, pad, pad)
                (layoutParams ?: LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                )).also { lp ->
                    (lp as? LinearLayout.LayoutParams)?.bottomMargin = (4 * d).toInt()
                    layoutParams = lp
                }
                setOnClickListener { selectResultRow(this) }
            } else {
                setPadding(0, 8, 0, 8)
            }
        }
        row.addView(TextView(this).apply {
            text = display.name
            setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_primary))
            textSize = 15f
        })
        if (place.subtitle.isNotBlank()) {
            row.addView(TextView(this).apply {
                text = place.subtitle.take(90)
                setTextColor(ContextCompat.getColor(this@GpxActivity, R.color.text_secondary))
                textSize = 12f
            })
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (showGo && !(place.lat == 0.0 && place.lon == 0.0)) {
            actions.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.main_go)
                textSize = 12f
                setOnClickListener { navigateTo(place) }
            })
        }
        if (showFav) {
            actions.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "★"
                textSize = 12f
                setOnClickListener {
                    MapPlaces.addFavorite(this@GpxActivity, place)
                    Toast.makeText(this@GpxActivity, getString(R.string.gpx_favorite_saved), Toast.LENGTH_SHORT).show()
                    refreshLists()
                }
            })
        }
        if (unfav) {
            actions.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.gpx_remove)
                textSize = 12f
                setOnClickListener {
                    MapPlaces.removeFavorite(this@GpxActivity, place)
                    refreshLists()
                }
            })
        }
        if (showMarker) {
            actions.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.gpx_marker_label)
                textSize = 12f
                setOnClickListener {
                    MapPlaces.addMarker(this@GpxActivity, place)
                    Toast.makeText(this@GpxActivity, getString(R.string.gpx_marker_saved), Toast.LENGTH_SHORT).show()
                    refreshLists()
                }
            })
        }
        if (unmark) {
            actions.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.gpx_delete)
                textSize = 12f
                setOnClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@GpxActivity)
                        .setTitle(R.string.safe_delete_place_title)
                        .setMessage(getString(R.string.safe_delete_confirm_msg, place.name))
                        .setPositiveButton(R.string.gpx_delete) { _, _ ->
                            MapPlaces.deletePlace(this@GpxActivity, place)
                            Toast.makeText(this@GpxActivity, getString(R.string.gpx_deleted), Toast.LENGTH_SHORT).show()
                            refreshSettingsUi()
                            refreshLists()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            })
        }
        row.addView(actions)
        return row
    }

    private fun lastKnown(): Pair<Double, Double>? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return null
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        return loc?.let { it.latitude to it.longitude }
    }

    private fun ensureLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            LocationWhy.before(this) { requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 41) }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return uri.lastPathSegment
    }

    companion object {
        const val EXTRA_SEARCH = "search_query"
        /** One place already chosen elsewhere (name, lat, lon, subtitle): listed alone, ready to start. */
        const val EXTRA_PLACE_NAME = "place_name"
        const val EXTRA_PLACE_LAT = "place_lat"
        const val EXTRA_PLACE_LON = "place_lon"
        const val EXTRA_PLACE_SUB = "place_sub"

        fun startPlace(ctx: Context, place: MapPlace) {
            ctx.startActivity(
                Intent(ctx, GpxActivity::class.java)
                    .putExtra(EXTRA_PLACE_NAME, place.name)
                    .putExtra(EXTRA_PLACE_LAT, place.lat)
                    .putExtra(EXTRA_PLACE_LON, place.lon)
                    .putExtra(EXTRA_PLACE_SUB, place.subtitle),
            )
        }

        /** The Routes tab opens the hub straight into one action. */
        const val EXTRA_ACTION = "action"
        const val ACTION_PICK = "pick_gpx"

        /** Same as the hub's "Create circuit" button: fun mode, a circuit asked once the map is up. */
        fun startCircuit(ctx: Context) {
            MapPrefs.setRouteMode(ctx, RouteMode.FUN)
            GpxSession.pendingCircuit = true
            GpxSession.prepareFreeRide(emptyList())
            HudViewActivity.startGpxPreview(ctx)
        }

        private val OFFLINE_SEGMENT_IDS = setOf(
            R.id.gpx_offline_detail_std,
            R.id.gpx_offline_detail_high,
            R.id.gpx_offline_radius_10,
            R.id.gpx_offline_radius_25,
            R.id.gpx_offline_radius_50,
        )

        /** [part]: only that part of the screen ([MapPart]); null: the whole of it. */
        internal fun start(ctx: Context, part: MapPart? = null) {
            ctx.startActivity(Intent(ctx, GpxActivity::class.java).apply { part?.let { putExtra(MapPart.EXTRA, it.key) } })
        }

        fun startSearch(ctx: Context, query: String) {
            ctx.startActivity(
                Intent(ctx, GpxActivity::class.java).putExtra(EXTRA_SEARCH, query),
            )
        }
    }
}
