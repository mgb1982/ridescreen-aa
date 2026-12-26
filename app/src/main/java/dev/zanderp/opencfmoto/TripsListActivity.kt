// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Saved rides grouped by calendar day. Prev/Next flips the day like a day calendar;
 * each trip card can open the map, export GPX, or long-press delete.
 */
class TripsListActivity : AppCompatActivity() {
    private val clipCounter = java.util.concurrent.Executors.newSingleThreadExecutor()

    // 3.2: reading, deleting and loading rides happen here, never on the main thread; results are posted only while this screen is alive.
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "trips-io").apply { isDaemon = true } }
    private var renderSeq = 0
    /** Rides of the day on screen, as last read from disk (so a tap on merge selection redraws at once, with no disk and no flicker). */
    private val dayCache = HashMap<String, Trip>()
    private var shownDayMs = Long.MIN_VALUE
    private var recordsText: String? = null
    private val deleting = HashSet<String>()
    private var merging = false
    private fun alive() = !isFinishing && !isDestroyed


    private lateinit var container: LinearLayout
    private lateinit var empty: TextView
    private lateinit var dayLabel: TextView
    private lateinit var daySummary: TextView
    private lateinit var todayBtn: MaterialButton

    /** Local midnight of the day currently shown. */
    private var dayStartMs: Long = 0L
    private var allTrips: List<Trip> = emptyList()
    private var didInitialDayPick = false
    private var mergeSelectionMode = false
    private val selectedForMerge = linkedSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_trips)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.trips_root)) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        container = findViewById(R.id.trips_container)
        empty = findViewById(R.id.trips_empty)
        dayLabel = findViewById(R.id.trips_day_label)
        daySummary = findViewById(R.id.trips_day_summary)
        todayBtn = findViewById(R.id.trips_today)

        findViewById<MaterialButton>(R.id.trips_day_prev).setOnClickListener {
            shiftDay(-1)
        }
        findViewById<MaterialButton>(R.id.trips_merge).setOnClickListener {
            if (!mergeSelectionMode) {
                mergeSelectionMode = true
                selectedForMerge.clear()
                renderDay()
            } else if (selectedForMerge.size >= 2) confirmMerge()
            else {
                mergeSelectionMode = false
                selectedForMerge.clear()
                renderDay()
            }
        }
        findViewById<MaterialButton>(R.id.trips_day_next).setOnClickListener {
            shiftDay(1)
        }
        findViewById<MaterialButton>(R.id.trips_all_map).setOnClickListener { TripMapActivity.startAll(this) }
        findViewById<MaterialButton>(R.id.trips_year).setOnClickListener { YearInReviewActivity.start(this) }
        findViewById<MaterialButton>(R.id.trips_traffic_lights).setOnClickListener { TrafficLightsActivity.start(this) }
        findViewById<MaterialButton?>(R.id.trips_import)?.setOnClickListener {
            try { importLauncher.launch(arrayOf("*/*")) } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.trips_import_failed, e.message ?: "?"), Toast.LENGTH_LONG).show()
            }
        }
        // v2.3 · 📊 this week so far (the same text as Sunday's notification).
        findViewById<MaterialButton>(R.id.trips_week).setOnClickListener {
            val w = WeeklySummary.compute(this)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.week_title_sofar)
                .setMessage(if (w.rides == 0) getString(R.string.week_none) else WeeklySummary.text(this, w) + "\n\n" + getString(R.string.week_hint))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        findViewById<MaterialButton>(R.id.trips_logging_enable).setOnClickListener {
            AppSettings.setLogTrips(this, true)
            LogBus.log("[trip] logging turned on from the Trips screen")
            renderLoggingBanner()
            android.widget.Toast.makeText(this, R.string.trips_logging_enabled, android.widget.Toast.LENGTH_SHORT).show()
        }
        todayBtn.setOnClickListener {
            dayStartMs = startOfDay(System.currentTimeMillis())
            renderDay()
        }

        dayStartMs = startOfDay(System.currentTimeMillis())
        // Rotation: restore the merge selection and the day on screen (onResume renders them).
        if (savedInstanceState != null && savedInstanceState.containsKey(KEY_DAY)) {
            dayStartMs = savedInstanceState.getLong(KEY_DAY)
            didInitialDayPick = true
            mergeSelectionMode = savedInstanceState.getBoolean(KEY_MERGE_MODE, false)
            selectedForMerge.clear()
            savedInstanceState.getStringArray(KEY_MERGE_IDS)?.let { selectedForMerge.addAll(it) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_DAY, dayStartMs)
        outState.putBoolean(KEY_MERGE_MODE, mergeSelectionMode)
        outState.putStringArray(KEY_MERGE_IDS, selectedForMerge.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        renderLoggingBanner()
        // Summaries only (cheap index; the first time it may have to be rebuilt, so off the main thread);
        // full tracks are loaded just for the day on screen.
        reload {
            // First open: if today has no rides, land on the most recent ride day.
            if (!didInitialDayPick) {
                didInitialDayPick = true
                val today = startOfDay(System.currentTimeMillis())
                if (allTrips.none { startOfDay(it.start) == today }) {
                    allTrips.firstOrNull()?.let { dayStartMs = startOfDay(it.start) }
                }
            }
            renderDay()
        }
    }

    override fun onDestroy() {
        io.shutdown() // lets a delete or save in flight finish
        super.onDestroy()
    }

    /**
     * Reads the ride index and the records line off the main thread, then runs [then] on it (only if the screen is
     * still there). The list on screen stays as it is meanwhile: no blank flash.
     */
    private fun reload(then: () -> Unit) {
        val app = applicationContext
        try {
            io.execute {
                val sums = try { TripStore.summaries(app) } catch (e: Exception) { emptyList() } catch (_: OutOfMemoryError) { emptyList() }
                val rec = try { recordsLine(sums) } catch (e: Exception) { null } catch (_: OutOfMemoryError) { null }
                runOnUiThread {
                    if (!alive()) return@runOnUiThread
                    allTrips = sums
                    recordsText = rec
                    then()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Screen already closing.
        }
    }

    private fun shiftDay(delta: Int) {
        val cal = Calendar.getInstance().apply { timeInMillis = dayStartMs }
        cal.add(Calendar.DAY_OF_YEAR, delta)
        dayStartMs = startOfDay(cal.timeInMillis)
        renderDay()
    }

    private fun renderDay() {
        val seq = ++renderSeq
        val day = dayStartMs
        val dayEnd = day + 24L * 60L * 60L * 1000L
        val summaries = allTrips.filter { it.start in day until dayEnd }.sortedByDescending { it.start }
        // Cheap parts (labels, buttons) at once; the tracks of the day come from disk off the main thread.
        findViewById<MaterialButton>(R.id.trips_merge).apply {
            visibility = if (allTrips.size >= 2 || mergeSelectionMode) View.VISIBLE else View.GONE
            text = when {
                !mergeSelectionMode -> getString(R.string.trips_merge_select)
                selectedForMerge.size >= 2 -> getString(R.string.trips_merge_action, selectedForMerge.size)
                else -> getString(R.string.trips_merge_cancel)
            }
        }
        dayLabel.text = DAY_FMT.format(Date(day))
        val today = startOfDay(System.currentTimeMillis())
        todayBtn.visibility = if (day == today) View.GONE else View.VISIBLE
        renderRecords()

        val have = summaries.map { dayCache[it.id] }
        if (have.all { it != null }) {
            showDay(have.filterNotNull())
            return
        }
        val app = applicationContext
        val snapshot = HashMap(dayCache)
        try {
            io.execute {
                val unread = HashSet<String>()
                val loaded = summaries.map { s ->
                    snapshot[s.id] ?: (try { TripStore.get(app, s.id) } catch (_: OutOfMemoryError) { null }) ?: s.also { unread += s.id }
                }
                runOnUiThread {
                    // A newer render (another day, a delete) has been asked for meanwhile: this one is stale.
                    if (!alive() || seq != renderSeq) return@runOnUiThread
                    dayCache.clear()
                    loaded.forEach { if (it.id !in unread) dayCache[it.id] = it }
                    showDay(loaded)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Screen already closing.
        }
    }

    /** Puts the cards of the day on screen, keeping the scroll position when it is the same day. */
    private fun showDay(dayTrips: List<Trip>) {
        val scroll = container.parent as? android.widget.ScrollView
        val keepY = if (shownDayMs == dayStartMs) (scroll?.scrollY ?: 0) else 0
        shownDayMs = dayStartMs
        container.removeAllViews()
        if (dayTrips.isEmpty()) {
            empty.visibility = View.VISIBLE
            empty.text = if (allTrips.isEmpty()) {
                getString(R.string.trips_no_trips_yet)
            } else {
                getString(R.string.trips_no_rides_browse_days)
            }
            daySummary.text = getString(R.string.trips_no_rides_summary)
        } else {
            empty.visibility = View.GONE
            val km = dayTrips.sumOf { it.distanceKm }
            val n = dayTrips.size
            val mi = Fmt.imperial(this)
            daySummary.text = FmtCore.relabel(
                resources.getQuantityString(R.plurals.trips_day_summary, n, n, FmtCore.distanceValue(km * 1000.0, mi)), mi,
            )
            for (trip in dayTrips) container.addView(buildCard(trip))
            TripNames.ensure(this, dayTrips) { runOnUiThread { if (alive()) renderDay() } }
        }
        scroll?.post { scroll.scrollTo(0, keepY) }
    }

    private fun renderLoggingBanner() {
        findViewById<View?>(R.id.trips_logging_off)?.visibility =
            if (AppSettings.logTrips(this)) View.GONE else View.VISIBLE
    }

    /** The 🏆 line (records and trophies), built off the main thread (it can read a ride's points); null when there are no rides. */
    private fun recordsLine(trips: List<Trip>): String? {
        if (trips.isEmpty()) return null
        val (got, total) = Trophies.unlockedCount(trips)
        val trophies = getString(R.string.tr_card_line, got, total)
        return if (trips.size < 2) trophies else {
            val r = Records.compute(trips)
            val mi = Fmt.imperial(this)
            FmtCore.relabel(getString(
                R.string.records_line,
                Fmt.distance(this, r.longestKm * 1000.0, 1), FmtCore.speedValue(r.topKmh.toDouble(), mi),
                Fmt.distance(this, r.bestDayKm * 1000.0, 1), r.bestStreak,
            ), mi) + "\n" + trophies
        }
    }

    /** 🏆 card at the top: longest ride, top speed, best day, longest streak. */
    private fun renderRecords() {
        val tv = findViewById<TextView?>(R.id.trips_records) ?: return
        val text = recordsText
        if (allTrips.isEmpty() || text == null) {
            tv.visibility = View.GONE
            return
        }
        tv.text = text
        tv.setOnClickListener { TrophiesActivity.start(this) }
        tv.visibility = View.VISIBLE
    }

    private fun buildCard(trip: Trip): View {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            radius = dp(18).toFloat()
            setCardBackgroundColor(RideColors.of(this@TripsListActivity, R.color.surface))
            if (trip.id in selectedForMerge) {
                strokeWidth = dp(2)
                strokeColor = RideColors.of(this@TripsListActivity, R.color.brand_orange)
            }
            setContentPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            setOnClickListener {
                if (mergeSelectionMode) {
                    if (!trip.archivedByMerge && trip.mergedFromIds.isEmpty()) {
                        if (!selectedForMerge.add(trip.id)) selectedForMerge.remove(trip.id)
                        renderDay()
                    }
                } else TripMapActivity.start(this@TripsListActivity, trip.id)
            }
            setOnLongClickListener { if (!mergeSelectionMode) confirmDelete(trip); true }
        }

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        if (trip.points.size >= 2) {
            val thumbH = dp(112)
            val preview = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, thumbH,
                ).apply { bottomMargin = dp(10) }
                scaleType = ImageView.ScaleType.FIT_XY
                contentDescription = getString(R.string.trips_route_preview)
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
                    }
                }
                setBackgroundColor(RideColors.of(this@TripsListActivity, R.color.surface_high))
            }
            preview.post {
                val w = preview.width.coerceAtLeast(dp(240))
                preview.setImageBitmap(
                    TripRouteThumb.render(
                        trip = trip,
                        widthPx = w,
                        heightPx = thumbH,
                        strokeColor = RideColors.of(this, R.color.brand_orange),
                        bgColor = RideColors.of(this, R.color.surface_high),
                        startColor = ContextCompat.getColor(this, R.color.status_live),
                        endColor = RideColors.of(this, R.color.status_error),
                    ),
                )
            }
            col.addView(preview)
        }

        TripNames.cached(this, trip)?.let { name ->
            col.addView(TextView(this).apply {
                text = name
                setTextColor(RideColors.of(this@TripsListActivity, R.color.brand_orange))
                textSize = 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        col.addView(TextView(this).apply {
            text = trip.timeRangeText()
            setTextColor(ContextCompat.getColor(this@TripsListActivity, R.color.text_primary))
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        stats.addView(stat(getString(R.string.trip_distance), trip.distanceText(Fmt.imperial(this))))
        stats.addView(stat(getString(R.string.trips_stat_time), trip.durationText()))
        stats.addView(stat(getString(R.string.trips_stat_avg), Fmt.speed(this, trip.avgKmh)))
        stats.addView(stat(getString(R.string.trips_stat_max), Fmt.speed(this, trip.maxKmh)))
        col.addView(stats)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        actions.addView(
            MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.share_button)
                textSize = 13f
                isSingleLine = true
                setOnClickListener { RideShare.shareTrip(this@TripsListActivity, trip) }
                // v2.2: two equal halves, lined up with the full-width 🎬 Vídeo row below.
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(8) }
            },
        )
        actions.addView(
            MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.trips_export_gpx)
                textSize = 13f
                isSingleLine = true
                setOnClickListener { exportGpx(trip) }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        // 🎬 Trip video: always here; shows the clip count (gold) when the gallery has videos
        // recorded during this trip. Counted in the background, only if video access is granted.
        val videoBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.tv_button)
            textSize = 13f
            setOnClickListener { TripVideoActivity.start(this@TripsListActivity, trip.id) }
        }
        // Its own full-width row: three buttons didn't fit side by side (the third wrapped onto two
        // lines and got clipped), and "🎬 Vídeo · 3 clip(s)" is longer still.
        videoBtn.isSingleLine = true
        videoBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4) }
        // Videos already made of this trip are our own files: listed even without video access.
        clipCounter.execute {
            val madeList = TripVideo.madeFor(this, trip)
            val made = madeList.size
            // v2.3: a frame of the newest video on the card, tap to watch it.
            val thumb = madeList.firstOrNull()?.let { TripVideo.thumbnail(this, it.uri) }
            if (made > 0) runOnUiThread {
                if (thumb != null && videoBtn.parent is ViewGroup) {
                    val parent = videoBtn.parent as ViewGroup
                    parent.addView(android.widget.ImageView(this).apply {
                        setImageBitmap(thumb)
                        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        contentDescription = getString(R.string.tv_open)
                        clipToOutline = true
                        outlineProvider = object : android.view.ViewOutlineProvider() {
                            override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat()) }
                        }
                        setOnClickListener {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(madeList.first().uri, "video/mp4")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            } catch (_: Exception) {}
                        }
                    }, parent.indexOfChild(videoBtn), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(140)).apply { topMargin = dp(6) })
                }
                videoBtn.text = getString(R.string.tv_button_made, made)
                videoBtn.strokeColor = android.content.res.ColorStateList.valueOf(RideColors.of(this, R.color.brand_gold))
                videoBtn.setTextColor(RideColors.of(this, R.color.brand_gold))
            }
            else if (TripVideo.hasVideoAccess(this)) {
                val n = TripVideo.quickClipCount(this, trip)
                if (n > 0) runOnUiThread {
                    videoBtn.text = resources.getQuantityString(R.plurals.tv_button_clips, n, n)
                    videoBtn.strokeColor = android.content.res.ColorStateList.valueOf(RideColors.of(this, R.color.brand_gold))
                    videoBtn.setTextColor(RideColors.of(this, R.color.brand_gold))
                }
            }
        }
        col.addView(actions)
        col.addView(videoBtn)

        if (trip.mergedFromIds.isNotEmpty()) {
            col.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.trips_merge_restore)
                setOnClickListener { confirmUnmerge(trip) }
            })
        }

        card.addView(col)
        return card
    }

    private fun exportGpx(trip: Trip) {
        try {
            if (trip.points.isEmpty()) {
                Toast.makeText(this, getString(R.string.trips_no_gps_points), Toast.LENGTH_SHORT).show()
                return
            }
            val dir = File(cacheDir, "trip-export").apply { mkdirs() }
            val file = File(dir, TripGpx.suggestedFileName(trip))
            file.writeText(TripGpx.toXml(trip), Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/gpx+xml"
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = android.content.ClipData.newUri(contentResolver, file.name, uri)
            }
            startActivity(Intent.createChooser(send, getString(R.string.trips_export_gpx)))
            LogBus.log("→ Trip GPX exported: ${file.name}")
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.trips_export_failed, e.toString()), Toast.LENGTH_LONG).show()
        }
    }

    private fun stat(label: String, value: String): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        box.addView(TextView(this).apply {
            text = label.uppercase()
            setTextColor(ContextCompat.getColor(this@TripsListActivity, R.color.text_secondary))
            textSize = 10f
            gravity = Gravity.START
        })
        box.addView(TextView(this).apply {
            text = value
            setTextColor(ContextCompat.getColor(this@TripsListActivity, R.color.text_primary))
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        return box
    }

    /** Size of a picked document in bytes, or 0 if the provider does not say. */
    private fun fileSize(uri: android.net.Uri): Long = try {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        } ?: 0L
    } catch (_: Exception) { 0L }

    /** v2.3: 📥 import a ride from a GPX file (any app's export, or a ride rebuilt from Google Timeline). */
    private val importLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val app = applicationContext
        Thread({
            var imported: Trip? = null
            var sums: List<Trip>? = null
            val msg: String = try {
                // A whole Google Timeline export can be hundreds of MB: reading it into one String ran
                // the app out of memory (2.3: 5 crashes on 4 Nov with a 194 MB file). Refuse big files.
                val size = fileSize(uri)
                if (size > MAX_IMPORT_BYTES) {
                    LogBus.log("[trip] GPX import refused: ${size / 1_048_576} MB")
                    throw IllegalArgumentException("> ${MAX_IMPORT_BYTES / 1_048_576} MB")
                }
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                val imp = TripGpx.fromXml(text)
                when {
                    imp == null -> app.getString(R.string.trips_import_empty)
                    TripStore.get(app, imp.trip.id) != null -> app.getString(R.string.trips_import_exists)
                    else -> {
                        val t = imp.trip
                        // 3.2: "imported" only when the file really was written (a full disk used to say it was done).
                        if (!TripStore.save(app, t)) {
                            LogBus.log("[trip] GPX import: the ride could not be saved")
                            app.getString(R.string.trips_import_save_failed)
                        } else {
                            LogBus.log("[trip] imported ride from GPX: ${t.distanceText()} in ${t.durationText()} (${imp.pointCount} points)")
                            try { TripNames.ensure(app, listOf(t)) } catch (_: Exception) {}
                            try { Records.onTripSaved(app, t) } catch (_: Exception) {}
                            try { Trophies.onTripSaved(app) } catch (_: Exception) {}
                            // Maintenance only counts rides that are new riding (not older than the odometer reading or than a few days).
                            try { Maintenance.onTripSaved(app, t) } catch (_: Exception) {}
                            imported = t
                            sums = try { TripStore.summaries(app) } catch (_: Exception) { null }
                            app.getString(R.string.trips_import_done, t.distanceText(Fmt.imperial(app)))
                        }
                    }
                }
            } catch (e: Exception) {
                LogBus.log("[trip] GPX import failed: $e")
                app.getString(R.string.trips_import_failed, e.message ?: e.toString())
            } catch (e: OutOfMemoryError) {
                LogBus.log("[trip] GPX import ran out of memory")
                app.getString(R.string.trips_import_failed, "> ${MAX_IMPORT_BYTES / 1_048_576} MB")
            }
            runOnUiThread {
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                val t = imported
                val s = sums
                if (t != null && s != null && alive()) {
                    allTrips = s
                    dayCache.clear()
                    dayStartMs = startOfDay(t.start)
                    // The records line changes with a new ride.
                    reload { renderDay() }
                }
            }
        }, "trip-import").start()
    }

    private fun confirmDelete(trip: Trip) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.trips_delete_trip_title)
            .setMessage("${trip.dateText()} · ${trip.distanceText(Fmt.imperial(this))}")
            .setPositiveButton(R.string.trips_delete) { _, _ ->
                // A second tap (or a second dialog) for the same ride while the first delete runs does nothing.
                if (!deleting.add(trip.id)) return@setPositiveButton
                val app = applicationContext
                try {
                    io.execute {
                        try { TripStore.delete(app, trip.id) } catch (e: Exception) { LogBus.log("[trip] delete failed: $e") }
                        runOnUiThread {
                            deleting.remove(trip.id)
                            if (!alive()) return@runOnUiThread
                            dayCache.clear()
                            reload { renderDay() }
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    deleting.remove(trip.id)
                }
            }
            .setNegativeButton(R.string.dash_cancel, null)
            .show()
    }

    private fun confirmMerge() {
        val chosen = allTrips.filter { it.id in selectedForMerge }.sortedBy { it.start }
        if (chosen.size < 2) return
        val km = chosen.sumOf { it.distanceKm }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.trips_merge_title)
            .setMessage(getString(R.string.trips_merge_confirm, chosen.size, Fmt.distance(this, km * 1000.0, 2)))
            .setPositiveButton(getString(R.string.trips_merge_action, chosen.size), null)
            .setNegativeButton(R.string.dash_cancel, null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(-1).setOnClickListener {
                        if (merging) return@setOnClickListener   // double tap
                        merging = true
                        val app = applicationContext
                        Thread {
                            val merged = try { TripStore.merge(app, chosen.map { it.id }) } catch (_: OutOfMemoryError) { null }
                            val sums = try { TripStore.summaries(app) } catch (_: Exception) { null }
                            runOnUiThread {
                                merging = false
                                if (!alive()) return@runOnUiThread
                                if (merged == null) Toast.makeText(this, R.string.trips_merge_failed, Toast.LENGTH_LONG).show()
                                else {
                                    mergeSelectionMode = false
                                    selectedForMerge.clear()
                                    if (sums != null) allTrips = sums
                                    dayCache.clear()
                                    dayStartMs = startOfDay(merged.start)
                                    renderDay()
                                    Toast.makeText(this, R.string.trips_merge_done, Toast.LENGTH_LONG).show()
                                }
                                dialog.dismiss()
                            }
                        }.start()
                    }
                }
                dialog.show()
            }
    }

    private fun confirmUnmerge(trip: Trip) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.trips_merge_restore)
            .setMessage(R.string.trips_merge_restore_confirm)
            .setPositiveButton(R.string.trips_merge_restore) { _, _ ->
                if (merging) return@setPositiveButton
                merging = true
                val app = applicationContext
                Thread {
                    try { TripStore.unmerge(app, trip.id) } catch (e: Exception) { LogBus.log("[trip] unmerge failed: $e") }
                    runOnUiThread {
                        merging = false
                        if (!alive()) return@runOnUiThread
                        dayCache.clear()
                        reload { renderDay() }
                    }
                }.start()
            }
            .setNegativeButton(R.string.dash_cancel, null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** Largest GPX we import in one piece (~30 MB ≈ a few hundred thousand points). */
        private const val MAX_IMPORT_BYTES = 30L * 1_048_576
        private const val KEY_DAY = "trips_day_start"
        private const val KEY_MERGE_MODE = "trips_merge_mode"
        private const val KEY_MERGE_IDS = "trips_merge_ids"
        private val DAY_FMT = SimpleDateFormat("EEE d MMM yyyy", Locale.getDefault())

        fun start(ctx: Context) {
            ctx.startActivity(Intent(ctx, TripsListActivity::class.java))
        }

        fun startOfDay(epochMs: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = epochMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }
    }
}
