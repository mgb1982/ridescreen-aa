// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * Group rides: create a group or join one with a code (typed, pasted or scanned), see the riders on a map and in a list,
 * share the code, leave, and end the group when you created it. Everything the screen shows comes from [GroupRide].
 */
class GroupRideActivity : AppCompatActivity() {
    companion object {
        fun start(ctx: Context) = ctx.startActivity(Intent(ctx, GroupRideActivity::class.java))
        private const val ROWS_EVERY_MS = 5_000L

        /** From where the rider is, not from the start; to the bike when one is saved, else on the phone. */
        fun follow(a: android.app.Activity, route: SharedRoute, rev: String?) {
            val name = route.name ?: a.getString(R.string.grp_route_title)
            GpxSession.prepareShared(route, rev, name)
            LogBus.log("[GROUP] following a shared route $rev")
            val live = ConnectionState.phase == Phase.STREAMING || ConnectionState.phase == Phase.MIRRORING
            if (BikeMemory.lastQr(a) == null && !live) {
                HudViewActivity.startGpxPreview(a)
            } else {
                a.startActivity(
                    Intent(a, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra(MainActivity.EXTRA_START_GPX, true)
                        putExtra(MainActivity.EXTRA_GPX_TO_BIKE, true)
                    },
                )
            }
        }
    }

    /** Lets the map take the finger inside the scroll view. */
    private class TouchGuard(ctx: Context) : FrameLayout(ctx) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            // One finger moving up or down scrolls the page, as anywhere else on it; the map is kept for two
            // fingers (and for one finger moving sideways). With the map taking every touch, a rider who put his
            // thumb on it to scroll down to the list moved the map away from the group instead (15 Dec 2026).
            val mine = ev.pointerCount >= 2 && ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
            parent?.requestDisallowInterceptTouchEvent(mine)
            return super.dispatchTouchEvent(ev)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var outBox: View
    private lateinit var inBox: View
    private lateinit var nameInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var busyView: TextView
    private lateinit var createBtn: MaterialButton
    private lateinit var joinBtn: MaterialButton
    private lateinit var scanBtn: MaterialButton
    private lateinit var codeView: TextView
    private lateinit var qrView: ImageView
    private var qrFor: String? = null
    private lateinit var timeView: TextView
    private lateinit var statusView: TextView
    private lateinit var noteView: TextView
    private lateinit var membersHeader: TextView
    private lateinit var membersBox: LinearLayout
    private lateinit var aloneView: TextView
    private lateinit var endBtn: MaterialButton
    private lateinit var mapContainer: FrameLayout

    private var engine: DashMapEngine? = null
    private var resumed = false
    private var busy = false
    private var fittedFor = -1
    private var typing = false
    private var lastRows = 0L

    private val listener: () -> Unit = { refresh() }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        GroupRide.syncService()   // the location permission was answered: the group's service can start now
        refresh()
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) GroupVoice.toggle() else Toast.makeText(this, R.string.grp_voice_mic, Toast.LENGTH_LONG).show()
    }
    private val voiceListener: () -> Unit = { renderVoice() }
    private lateinit var voiceSwitch: com.google.android.material.materialswitch.MaterialSwitch
    private lateinit var voiceBtn: MaterialButton
    private lateinit var voiceNote: TextView

    private val scanner = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val raw = r.data?.getStringExtra(QrScanActivity.RESULT_QR) ?: return@registerForActivityResult
        val code = GroupRideLogic.codeFromScan(raw)
        if (code == null) Toast.makeText(this, R.string.grp_qr_invalid, Toast.LENGTH_LONG).show()
        else {
            codeInput.setText(GroupRideLogic.displayCode(code))
            askConsent(join = true, code = code)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            refreshTime()
            if (android.os.SystemClock.elapsedRealtime() - lastRows >= ROWS_EVERY_MS) renderMembers()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_group_ride)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.group_root)) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        outBox = findViewById(R.id.group_out)
        inBox = findViewById(R.id.group_in)
        nameInput = findViewById(R.id.group_name)
        codeInput = findViewById(R.id.group_code_input)
        busyView = findViewById(R.id.group_busy)
        createBtn = findViewById(R.id.group_create)
        joinBtn = findViewById(R.id.group_join)
        scanBtn = findViewById(R.id.group_scan)
        codeView = findViewById(R.id.group_code)
        qrView = findViewById(R.id.group_qr)
        timeView = findViewById(R.id.group_time)
        statusView = findViewById(R.id.group_status)
        noteView = findViewById(R.id.group_note)
        membersHeader = findViewById(R.id.group_members_header)
        membersBox = findViewById(R.id.group_members)
        aloneView = findViewById(R.id.group_alone)
        endBtn = findViewById(R.id.group_end)
        mapContainer = findViewById(R.id.group_map_container)

        voiceSwitch = findViewById(R.id.group_voice_switch)
        voiceBtn = findViewById(R.id.group_voice_talk)
        voiceNote = findViewById(R.id.group_voice_note)
        if (!GroupVoice.AVAILABLE) { voiceSwitch.visibility = View.GONE; voiceNote.visibility = View.GONE }
        voiceSwitch.isChecked = GroupVoice.isOn(this)
        voiceSwitch.setOnCheckedChangeListener { _, on -> GroupVoice.setOn(this, on); renderVoice() }
        voiceBtn.setOnClickListener {
            if (GroupVoice.hasMic(this)) GroupVoice.toggle() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        nameInput.setText(GroupRide.savedName(this))
        codeInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (typing) return
                val shown = s?.toString().orEmpty()
                val fixed = GroupRideLogic.formatTyping(shown)
                if (fixed != shown) {
                    typing = true
                    codeInput.setText(fixed)
                    codeInput.setSelection(fixed.length)
                    typing = false
                }
            }
        })
        createBtn.setOnClickListener { askConsent(join = false, code = null) }
        joinBtn.setOnClickListener {
            val code = GroupRideLogic.codeFromScan(codeInput.text.toString())
            if (code == null) showOutIssue(GroupIssue.WRONG_CODE) else askConsent(join = true, code = code)
        }
        scanBtn.setOnClickListener {
            scanner.launch(
                Intent(this, QrScanActivity::class.java)
                    .putExtra(QrScanActivity.EXTRA_HIDE_MANUAL, true)
                    .putExtra(QrScanActivity.EXTRA_HINT_RES, R.string.grp_scan_hint),
            )
        }
        findViewById<MaterialButton>(R.id.group_share).setOnClickListener { share() }
        findViewById<MaterialButton>(R.id.group_fit).setOnClickListener { fitMap(force = true) }
        findViewById<MaterialButton>(R.id.group_leave).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.grp_leave)
                .setMessage(R.string.grp_leave_confirm)
                .setPositiveButton(R.string.grp_leave_action) { _, _ -> GroupRide.leave() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        endBtn.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.grp_end)
                .setMessage(R.string.grp_end_confirm)
                .setPositiveButton(R.string.grp_end_action) { _, _ ->
                    GroupRide.end { issue -> if (issue != null) statusView.apply { setText(askedOnceText(issue)); visibility = View.VISIBLE } }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        GroupRide.addListener(listener)
        GroupVoice.addListener(voiceListener)
        engine?.onResume()
        GroupRide.kick()
        refresh()
        handler.post(tick)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(tick)
        GroupRide.removeListener(listener)
        GroupVoice.removeListener(voiceListener)
        engine?.onPause()
        super.onPause()
    }

    override fun onStop() {
        GroupVoice.stopTalking()   // no microphone with the app out of sight
        engine?.onStop()
        super.onStop()
    }

    override fun onDestroy() {
        engine?.onDestroy()
        engine = null
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
    }

    // ---------------------------------------------------------------- create / join

    /** The consent text and the rules are shown every time before creating or joining; nothing is sent before they are accepted. */
    private fun askConsent(join: Boolean, code: String?) {
        if (busy) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.grp_consent_title)
            .setMessage(getString(R.string.grp_consent_body) + "\n\n" + getString(R.string.grp_consent_profile) + "\n\n" + getString(R.string.grp_rules))
            .setPositiveButton(if (join) R.string.grp_consent_join else R.string.grp_consent_create) { _, _ ->
                val name = GroupRideLogic.cleanDisplay(nameInput.text.toString())
                GroupRide.saveName(this, nameInput.text.toString().trim())
                askPermissions()
                setBusy(if (join) R.string.grp_busy_joining else R.string.grp_busy_creating)
                val done: (GroupIssue?) -> Unit = { issue ->
                    busy = false
                    if (issue != null) showOutIssue(issue) else refresh()
                }
                if (join) GroupRide.join(this, code.orEmpty(), name, consent = true, done = done)
                else GroupRide.create(this, name, consent = true, done = done)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Location "while in use" (the group's foreground service is started with the app visible, so "all the time" is not
     * needed) and, on Android 13+, the notification that service shows.
     */
    private fun askPermissions() {
        val ask = ArrayList<String>()
        if (!GroupRide.hasLocationPermission(this)) {
            ask.add(Manifest.permission.ACCESS_FINE_LOCATION)
            ask.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) ask.add(Manifest.permission.POST_NOTIFICATIONS)
        fun launch(perms: List<String>) { if (perms.isNotEmpty()) permission.launch(perms.toTypedArray()) }
        LocationWhy.before(this, later = { launch(ask - setOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) { launch(ask) }
    }

    /** The group's code as a QR: the bare "XXXX-XXXX", black on white with the 4-module quiet zone, sharp pixels. */
    /** The rider opened or closed the QR by hand; null: it shows while he is alone in the group. */
    private var qrOpen: Boolean? = null

    private fun showQr(code: String) {
        if (qrFor == code) return
        qrFor = code
        val m = QrEncoder.encodeAlphanumeric(code)
        if (m == null) { qrView.visibility = View.GONE; return }
        val quiet = 4
        val side = m.size + 2 * quiet
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        for (y in 0 until m.size) for (x in 0 until m.size) if (m[x, y]) bmp.setPixel(x + quiet, y + quiet, Color.BLACK)
        qrView.setImageDrawable(BitmapDrawable(resources, bmp).apply { isFilterBitmap = false })
        qrView.visibility = View.VISIBLE
    }

    private fun setBusy(messageRes: Int) {
        busy = true
        busyView.setText(messageRes)
        busyView.setTextColor(getColor(R.color.status_busy))
        busyView.visibility = View.VISIBLE
        for (b in listOf(createBtn, joinBtn, scanBtn)) b.isEnabled = false
    }

    private fun showOutIssue(issue: GroupIssue) {
        busyView.setText(askedOnceText(issue))
        busyView.setTextColor(RideColors.of(this, R.color.status_error))
        busyView.visibility = View.VISIBLE
        for (b in listOf(createBtn, joinBtn, scanBtn)) b.isEnabled = true
    }

    /** Creating, joining and ending are asked once: unlike the ride itself, nobody tries them again but the rider. */
    private fun askedOnceText(issue: GroupIssue): Int =
        if (issue == GroupIssue.NOT_REACHABLE) R.string.grp_issue_not_reachable_once else issueText(issue)

    private fun issueText(issue: GroupIssue): Int = when (issue) {
        GroupIssue.NOT_REACHABLE -> R.string.grp_issue_not_reachable
        GroupIssue.FULL -> R.string.grp_issue_full
        GroupIssue.WRONG_CODE -> R.string.grp_issue_wrong_code
        GroupIssue.ENDED -> R.string.grp_issue_ended
        GroupIssue.REMOVED -> R.string.grp_issue_removed
        GroupIssue.UPDATE_NEEDED -> R.string.grp_issue_update_needed
        GroupIssue.BUSY -> R.string.grp_issue_busy
        GroupIssue.WAITING -> R.string.grp_issue_waiting
        GroupIssue.NOT_CREATOR -> R.string.grp_issue_not_creator
    }

    private fun share() {
        val s = GroupRide.session ?: return
        val text = GroupRideLogic.shareText(s.code, getString(R.string.grp_share_text))
        try {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
                    getString(R.string.grp_share),
                ),
            )
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- drawing

    private fun refresh() {
        val s = GroupRide.session
        if (!GroupRide.available) {
            outBox.visibility = View.VISIBLE
            inBox.visibility = View.GONE
            busyView.setText(R.string.grp_unavailable)
            busyView.visibility = View.VISIBLE
            for (b in listOf(createBtn, joinBtn, scanBtn)) b.isEnabled = false
            return
        }
        if (s == null) {
            inBox.visibility = View.GONE
            outBox.visibility = View.VISIBLE
            if (!busy) {
                for (b in listOf(createBtn, joinBtn, scanBtn)) b.isEnabled = true
                val why = GroupRide.issue
                if (why != null) showOutIssue(why) else busyView.visibility = View.GONE
            }
            return
        }
        outBox.visibility = View.GONE
        inBox.visibility = View.VISIBLE
        // The keyboard of the name / code field stayed open over the map after creating or joining (10 Dec 2026).
        currentFocus?.let { f ->
            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(f.windowToken, 0)
            f.clearFocus()
        }
        codeView.text = GroupRideLogic.displayCode(s.code)
        showQr(GroupRideLogic.displayCode(s.code))
        // The QR fills the first screen: it is for letting people in. Once somebody else is in, it folds away
        // so the map and the riders are what the screen opens on (test with simulated riders, 15 Dec 2026:
        // the map and the list were a scroll away, and a finger on the map moved the map, not the page).
        // Tapping the code opens and closes it.
        codeView.setOnClickListener { qrOpen = !(qrView.visibility == View.VISIBLE); refresh() }
        if (qrFor != null) qrView.visibility = if (qrOpen ?: (GroupRide.infos().size <= 1)) View.VISIBLE else View.GONE
        endBtn.visibility = if (GroupRide.isCreator()) View.VISIBLE else View.GONE
        renderRoute()
        renderVoice()
        refreshTime()
        val issue = GroupRide.issue
        statusView.apply {
            when {
                issue != null -> { setText(issueText(issue)); visibility = View.VISIBLE }
                !GroupRide.connected -> { setText(R.string.grp_connecting); visibility = View.VISIBLE }
                else -> visibility = View.GONE
            }
        }
        noteView.text = buildString {
            if (!GroupRide.hasLocationPermission(this@GroupRideActivity)) append(getString(R.string.grp_loc_denied)).append("\n\n")
            append(getString(R.string.grp_paused_note))
        }
        renderMembers()
        updateMap()
    }

    private fun renderVoice() {
        val on = GroupVoice.isOn(this)
        voiceBtn.visibility = if (on) View.VISIBLE else View.GONE
        val st = GroupVoice.state
        voiceBtn.text = when (st) {
            GroupVoice.State.OFF, GroupVoice.State.CONNECTING -> getString(R.string.grp_voice_connecting)
            GroupVoice.State.READY -> getString(R.string.grp_voice_talk)
            GroupVoice.State.OPENING_MIC -> getString(R.string.grp_voice_wait)
            GroupVoice.State.TALKING -> getString(R.string.grp_voice_stop)
            GroupVoice.State.LISTENING -> getString(R.string.grp_voice_speaking, GroupVoice.speaker.orEmpty())
        }
        voiceBtn.isEnabled = st == GroupVoice.State.READY || st == GroupVoice.State.TALKING || st == GroupVoice.State.OPENING_MIC
        voiceNote.text = when {
            on && GroupVoice.problem == GroupVoice.Problem.BUSY -> getString(R.string.grp_voice_busy)
            on && GroupVoice.problem == GroupVoice.Problem.MIC -> getString(R.string.grp_voice_failed)
            on && GroupVoice.riders > 0 -> getString(R.string.grp_voice_on, GroupVoice.riders) + "\n" + getString(R.string.grp_voice_note)
            else -> getString(R.string.grp_voice_note)
        }
    }

    private fun refreshTime() {
        if (GroupRide.session == null) return
        timeView.text = getString(R.string.grp_time_left, GroupRideLogic.remainingText(GroupRide.remainingSeconds()))
    }

    private fun renderMembers() {
        if (GroupRide.session == null) return
        lastRows = android.os.SystemClock.elapsedRealtime()
        val infos = GroupRide.infos()
        membersHeader.text = getString(R.string.grp_members_count, infos.size)
        membersBox.removeAllViews()
        for (i in infos) membersBox.addView(row(i))
        aloneView.visibility = if (infos.size <= 1) View.VISIBLE else View.GONE
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- the route the group shares

    private var routeBox: LinearLayout? = null

    private fun routeButton(text: Int, action: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        setText(text)
        setOnClickListener { action() }
    }

    /**
     * The route card. A route received is offered, never started by itself; one that changes while it is followed is
     * shown as newer, and the rider passes to it only by asking.
     */
    private fun renderRoute() {
        val box = routeBox ?: (membersHeader.parent as? LinearLayout)?.let { parent ->
            LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also {
                parent.addView(it, parent.indexOfChild(membersHeader))
                routeBox = it
            }
        } ?: return
        box.removeAllViews()
        if (GroupRide.session == null || !GroupRide.routeSupported) return
        val route = GroupRide.sharedRoute
        val creator = GroupRide.isCreator()
        if (route == null && !creator) return
        box.addView(TextView(this).apply {
            setText(R.string.grp_route_title)
            setTextColor(getColor(R.color.text_primary))
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(4))
        })
        if (route != null) {
            val following = GpxSession.active && GpxSession.sharedRoute != null
            val newer = following && GpxSession.sharedRev != GroupRide.sharedRev
            box.addView(TextView(this).apply {
                text = buildString {
                    route.name?.let { append(it).append("  ·  ") }
                    append(Fmt.distance(this@GroupRideActivity, route.lenM.toDouble()))
                    append("  ·  ").append(getString(R.string.gpx_stops_count, route.stops.size))
                    if (newer) append('\n').append(getString(R.string.grp_route_newer))
                    commonStopText(route)?.let { append('\n').append(it) }
                }
                setTextColor(getColor(if (newer) R.color.status_busy else R.color.text_secondary))
                textSize = 14f
            })
            if (!following || newer) box.addView(routeButton(R.string.grp_route_follow) { followRoute(route) })
            if (!creator) box.addView(routeButton(R.string.grp_route_keep) {
                val kept = runCatching { GpxLibrary.addShared(this, route, getString(R.string.grp_route_title)) }.getOrNull()
                android.widget.Toast.makeText(this, if (kept != null) R.string.grp_route_kept else R.string.grp_route_failed, android.widget.Toast.LENGTH_LONG).show()
            })
        }
        if (creator) {
            box.addView(routeButton(R.string.grp_route_share) { pickRouteToShare() })
            if (route != null) box.addView(routeButton(R.string.grp_route_stop) { GroupRide.clearRoute { routeResult(it, sentText = null) } })
        }
    }

    private fun followRoute(route: SharedRoute) = follow(this, route, GroupRide.sharedRev)

    private var commonState = GroupRouteLogic.CommonState()

    /** "Next stop of the group: name, distance" for the route card, or null when nobody counts or none is left. */
    private fun commonStopText(route: SharedRoute): String? {
        val fresh = GroupRide.members.filter {
            it.state != GroupMemberState.LOST && it.state != GroupMemberState.LEFT && it.lat != null && it.lon != null
        }.map { GroupRouteLogic.Rider(it.id, it.lat!!, it.lon!!) }
        val (stop, next) = GroupRouteLogic.commonStop(route, fresh, commonState)
        commonState = next
        stop ?: return null
        val name = stop.name.ifEmpty { "—" }
        val mine = GroupRide.you?.let { next.along[it] }?.takeIf { GroupRide.you in next.counting }
        val ahead = mine?.let { stop.alongM - it }?.takeIf { it > 0 }
        return if (ahead == null) getString(R.string.grp_route_common_stop, name)
        else getString(R.string.grp_route_common_stop_at, name, Fmt.distance(this, ahead))
    }

    /** The creator picks one of "My routes"; before the first one of this group, what is sent is said. */
    private fun pickRouteToShare() {
        val routes = GpxLibrary.list(this)
        if (routes.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.grp_route_none_saved, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.grp_route_share)
            .setItems(routes.map { it.name }.toTypedArray()) { _, i ->
                val e = routes[i]
                val send = { buildAndShare(e) }
                if (GroupRide.routeConsentGiven()) send() else MaterialAlertDialogBuilder(this)
                    .setTitle(e.name)
                    .setMessage(getString(R.string.grp_route_consent) + (if (e.shared) "" else "\n\n" + getString(R.string.grp_route_trim_note)))
                    .setPositiveButton(R.string.grp_route_share) { _, _ -> GroupRide.giveRouteConsent(); send() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun buildAndShare(e: GpxLibrary.Entry) {
        val file = GpxLibrary.file(this, e)
        kotlin.concurrent.thread(name = "group-route", isDaemon = true) {
            // A received route goes on as it came; one of the rider's own goes without its two ends.
            val out = if (e.shared) GpxLibrary.shared(this, e)?.let { GroupRouteLogic.ToShare(it, false, emptyList()) } else runCatching {
                val track = GpxParser.parse(file).let { if (e.reversed) it.reversed() else it }
                GroupRouteLogic.toShare(track, GpxNav(track))
            }.getOrNull()
            val route = out?.route
            val sent = when {
                out == null || !out.trimmed -> getString(R.string.grp_route_sent)
                out.stopsLeftOut.isEmpty() -> getString(R.string.grp_route_sent) + " " + getString(R.string.grp_route_trim_note)
                else -> getString(R.string.grp_route_sent) + " " + getString(R.string.grp_route_trim_stops, out.stopsLeftOut.size)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (route == null) routeResult(GroupRide.RouteSent.Failed, null)
                else GroupRide.shareRoute(route) { routeResult(it, sent) }
            }
        }
    }

    private fun routeResult(r: GroupRide.RouteSent, sentText: String?) {
        if (isFinishing || isDestroyed) return
        val text = when (r) {
            GroupRide.RouteSent.Done -> sentText
            is GroupRide.RouteSent.Wait -> getString(R.string.grp_route_wait, ((r.ms + 999) / 1000).toInt())
            else -> getString(R.string.grp_route_failed)
        }
        if (text != null) android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
        renderRoute()
    }

    // ---------------------------------------------------------------- my nickname and photo

    private var ownPhotoKey: String? = null
    private var ownPhotoBmp: android.graphics.Bitmap? = null

    /** My photo as chosen on this phone (decoded once per choice). */
    private fun ownPhoto(): android.graphics.Bitmap? {
        val key = "${GroupProfile.source(this)}|${GroupProfile.stamp(this)}"
        if (key != ownPhotoKey) { ownPhotoKey = key; ownPhotoBmp = GroupProfile.ownBitmap(this) }
        return ownPhotoBmp
    }

    /** One photo import at a time: decoding and writing happen off the main thread, a second pick meanwhile is ignored. */
    private val photoBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    private val photoPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && photoBusy.compareAndSet(false, true)) {
            val app = applicationContext
            Thread({
                val ok = try { GroupProfile.importCustom(app, uri) } catch (_: Throwable) { false }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    photoBusy.set(false)
                    if (!ok) return@post
                    if (isFinishing || isDestroyed) GroupRide.profileChanged(app, null) else profileDone(null)
                }
            }, "group-photo").start()
        }
    }

    private fun profileDone(newName: String?) {
        GroupRide.profileChanged(this, newName)
        if (!GroupRide.profileSupported) android.widget.Toast.makeText(this, R.string.grp_profile_later, android.widget.Toast.LENGTH_LONG).show()
        renderMembers()
    }

    /** Tapping my own row: change the nickname or where my photo comes from. */
    private fun editProfile() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        box.addView(TextView(this).apply {
            setText(R.string.grp_consent_profile); textSize = 13f; setTextColor(getColor(R.color.text_secondary)); setPadding(0, 0, 0, dp(8))
        })
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.grp_profile_title).setView(box)
            .setNegativeButton(android.R.string.cancel, null).create()
        fun option(text: Int, chosen: Boolean, action: () -> Unit) = box.addView(TextView(this).apply {
            setText(text); textSize = 16f; setPadding(0, dp(14), 0, dp(14))
            setTextColor(RideColors.of(this@GroupRideActivity, if (chosen) R.color.brand_gold else R.color.text_primary))
            isClickable = true
            setOnClickListener { dialog.dismiss(); action() }
        })
        val source = GroupProfile.source(this)
        val bike = GroupProfile.bikePhotoPath(this) != null
        option(R.string.grp_profile_nick, false) { editNick() }
        if (bike) option(R.string.grp_profile_photo_bike, source == GroupPhotoSource.BIKE) {
            GroupProfile.setSource(this, GroupPhotoSource.BIKE); profileDone(null)
        }
        option(R.string.grp_profile_photo_pick, source == GroupPhotoSource.CUSTOM) { photoPicker.launch("image/*") }
        option(R.string.grp_profile_photo_none, source == GroupPhotoSource.NONE || (source == GroupPhotoSource.BIKE && !bike) ||
            (source == GroupPhotoSource.CUSTOM && GroupProfile.ownBitmap(this) == null)) {
            GroupProfile.setSource(this, GroupPhotoSource.NONE); profileDone(null)
        }
        dialog.show()
    }

    private fun editNick() {
        val input = android.widget.EditText(this).apply {
            setText(GroupRide.session?.display ?: GroupRide.savedName(this@GroupRideActivity))
            setSingleLine(); setSelection(text.length)
            filters = arrayOf(android.text.InputFilter.LengthFilter(24))
        }
        val wrap = android.widget.FrameLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(input) }
        MaterialAlertDialogBuilder(this).setTitle(R.string.grp_profile_nick).setView(wrap)
            .setPositiveButton(android.R.string.ok) { _, _ -> profileDone(input.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun row(i: GroupMemberInfo): View {
        val lost = i.member.state == GroupMemberState.LOST
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        // The rider's photo inside a ring of their colour; the initials when there is none.
        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (lost) GroupMarkIcon.LOST_GREY else GroupMark.colourOf(i.colourIndex))
        }
        val photo = if (i.isYou) ownPhoto() else GroupRide.avatarOf(i.member.id)
        val face: View = if (photo != null) {
            android.widget.ImageView(this).apply {
                setImageBitmap(GroupProfile.circle(photo, dp(38)))
                setPadding(dp(2), dp(2), dp(2), dp(2))
                background = ring
                if (lost) alpha = 0.55f
            }
        } else {
            TextView(this).apply {
                text = i.initials
                setTextColor(Color.WHITE)
                textSize = 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = ring
            }
        }
        line.addView(face, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) })
        if (i.isYou) {
            line.isClickable = true
            line.setOnClickListener { editProfile() }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(
            TextView(this).apply {
                text = if (i.isYou) "${i.member.name} ${getString(R.string.grp_you)}  ✎" else i.member.name
                setTextColor(getColor(R.color.text_primary))
                textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            },
        )
        col.addView(
            TextView(this).apply {
                text = subtitle(i)
                setTextColor(getColor(if (lost) R.color.status_busy else R.color.text_secondary))
                textSize = 13f
            },
        )
        line.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val speed = i.member.speedKmh
        if (speed != null && i.member.state == GroupMemberState.MOVING) {
            line.addView(
                TextView(this).apply {
                    text = Fmt.speed(this@GroupRideActivity, speed)
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 15f
                },
            )
        }
        if (!i.isYou) {
            line.addView(
                TextView(this).apply {
                    text = "⋮"
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 24f
                    gravity = Gravity.CENTER
                    contentDescription = getString(R.string.grp_member_menu)
                    val touch = android.util.TypedValue()
                    if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, touch, true)) setBackgroundResource(touch.resourceId)
                    setOnClickListener { riderOptions(i.id) }
                },
                LinearLayout.LayoutParams(dp(48), dp(48)),
            )
        }
        return line
    }

    // ---------------------------------------------------------------- hide and report a rider

    private fun riderOptions(id: String) {
        val name = GroupRide.shown(GroupRide.members).firstOrNull { it.id == id }?.name ?: return
        val hidden = GroupRide.isHidden(id)
        val options = arrayOf(
            getString(if (hidden) R.string.grp_member_unhide else R.string.grp_member_hide), getString(R.string.grp_member_report),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(name)
            .setItems(options) { _, which -> if (which == 0) GroupRide.setHidden(id, !hidden) else report(id) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Opens the mail of the report, which the rider sends himself; with no mail app, offers its address and text to copy. */
    private fun report(id: String) {
        val (uri, text) = GroupRide.reportOf(id) ?: return
        try {
            startActivity(Intent(Intent.ACTION_SENDTO, android.net.Uri.parse(uri)))
        } catch (_: Exception) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.grp_report_nomail_title)
                .setMessage(R.string.grp_report_nomail_message)
                .setPositiveButton(android.R.string.copy) { _, _ ->
                    (getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.grp_member_report), text))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun subtitle(i: GroupMemberInfo): String {
        val parts = ArrayList<String>()
        val st = i.member.state
        if (st == GroupMemberState.LOST && i.member.hasPosition && i.ageSeconds != null) {
            parts.add(getString(R.string.grp_lost_since, ageText(i.ageSeconds)))
        } else {
            parts.add(
                getString(
                    when (st) {
                        GroupMemberState.MOVING -> R.string.grp_state_moving
                        GroupMemberState.STOPPED -> R.string.grp_state_stopped
                        GroupMemberState.LOST -> R.string.grp_state_lost
                        GroupMemberState.LEFT -> R.string.grp_state_left
                    },
                ),
            )
        }
        i.distanceMeters?.let { parts.add(GroupRideLogic.distanceText(it, Fmt.imperial(this), Locale.getDefault())) }
        when (i.relation) {
            GroupRelation.NEAR -> parts.add(getString(R.string.grp_rel_near))
            GroupRelation.AHEAD -> parts.add(getString(R.string.grp_rel_ahead))
            GroupRelation.BEHIND -> parts.add(getString(R.string.grp_rel_behind))
            GroupRelation.UNKNOWN -> Unit
        }
        return parts.joinToString(" · ")
    }

    private fun ageText(seconds: Int): String {
        val a = GroupRideLogic.age(seconds)
        return when (a.unit) {
            GroupAgeUnit.NOW -> getString(R.string.grp_unit_sec, 5)
            GroupAgeUnit.SECONDS -> getString(R.string.grp_unit_sec, a.value)
            GroupAgeUnit.MINUTES -> getString(R.string.grp_unit_min, a.value)
            GroupAgeUnit.HOURS -> getString(R.string.grp_unit_hour, a.value)
        }
    }

    // ---------------------------------------------------------------- map

    private fun ensureMap(): DashMapEngine {
        engine?.let { return it }
        val guard = TouchGuard(this)
        mapContainer.addView(guard, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val e = DashMapEngine(this, guard)
        e.onCreate(null)
        if (resumed) e.onResume()
        engine = e
        return e
    }

    private fun updateMap() {
        if (GroupRide.session == null) return
        val e = ensureMap()
        val infos = GroupRide.infos()
        val marks = GroupRideLogic.allMarks(infos)
        e.setGroup(marks, 0)
        GroupRide.myPosition()?.let { e.setMe(it.first, it.second, (it.third ?: 0.0).toFloat()) }
        // Frame everybody when the first positions arrive and whenever riders join or leave; after that the rider's own panning stays.
        if (fittedFor != marks.size) fitMap(force = false)
    }

    private fun fitMap(force: Boolean) {
        val e = engine ?: return
        val marks = GroupRideLogic.allMarks(GroupRide.infos())
        val points = ArrayList<Pair<Double, Double>>()
        marks.forEach { points.add(it.latitude to it.longitude) }
        GroupRide.myPosition()?.let { points.add(it.first to it.second) }
        if (points.isEmpty()) return
        if (!force && points.size < 2 && fittedFor >= 0) return
        fittedFor = marks.size
        // No coordinates in the shared log (privacy): only how many points and how wide the frame is, in km.
        val spanKm = maxOf(points.maxOf { it.first } - points.minOf { it.first }, (points.maxOf { it.second } - points.minOf { it.second }) * 0.7) * 111.0
        LogBus.log("[GROUP] map framed on ${points.size} point(s), about ${"%.0f".format(java.util.Locale.ROOT, spanKm)} km wide")
        e.fitPoints(points)
    }
}
