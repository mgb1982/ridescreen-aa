// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Routes" tab (3.1), after the iPhone app's: the destination card (search, home / work / recents, or the destination
 * in use with its length, the weather on the way and the route options) and simple entry cards to what the app has.
 * The destination logic is [DestinationFlow] and [QuickDestinations], shared with Home.
 */
class RoutesHubActivity : AppCompatActivity() {
    private lateinit var content: LinearLayout
    private val ui = Handler(Looper.getMainLooper())

    /** Key of what the destination card shows now; the card is only rebuilt when it changes. */
    private var shown = ""
    private var weatherKey = -1
    private var weatherAt = 0L
    private var weatherState: WeatherState = WeatherState.Off
    private var weatherBox: LinearLayout? = null
    private var searchField: EditText? = null
    private var focusSearch = false

    private sealed class WeatherState {
        object Off : WeatherState()
        object Loading : WeatherState()
        object Unavailable : WeatherState()
        class Ready(val points: List<RouteWeatherLogic.Point>) : WeatherState()
    }

    private val ticker = object : Runnable {
        override fun run() {
            renderDestination()
            ui.postDelayed(this, 2_000L)
        }
    }
    private lateinit var destBox: LinearLayout
    private lateinit var entriesBox: LinearLayout
    private lateinit var headBox: LinearLayout

    private var onContactPicked: ((ArrivalNotice.Contact) -> Unit)? = null
    private val calendarPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { shown = ""; renderDestination() }
    private val smsPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Toast.makeText(this, R.string.arrive_no_sms, Toast.LENGTH_LONG).show()
    }
    private val contactPick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data ?: return@registerForActivityResult
        try {
            contentResolver.query(uri, arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.getString(1).isNullOrBlank()) {
                    onContactPicked?.invoke(ArrivalNotice.Contact(c.getString(0).orEmpty(), c.getString(1)))
                    if (ArrivalNotice.textsByItself && !CrashDetector.canSms(this)) {
                        try { smsPerm.launch(android.Manifest.permission.SEND_SMS) } catch (_: Exception) {}
                    }
                }
            }
        } catch (_: Exception) { Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show() }
        onContactPicked = null
    }

    private val stopsPick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) RouteStopsActivity.take()?.let { DestinationFlow.goPlace(this, it) }
        shown = ""
        renderDestination()
    }

    /** A shared or pasted link being read, or what came of it, under the search box. */
    private var linkNote: String? = null
    private var linkPlaces: List<MapPlace> = emptyList()
    private var linkSeq = 0

    /** Once per link: neither a rotation nor coming back to the tab reads it again. */
    private fun takeLink(intent: Intent?) {
        val text = intent?.getStringExtra(EXTRA_LINK) ?: return
        intent.removeExtra(EXTRA_LINK)
        val seq = ++linkSeq
        fun note(textId: Int, found: List<MapPlace> = emptyList()) {
            linkNote = getString(textId)
            linkPlaces = found
            shown = ""
            renderDestination()
        }
        if (MapLink.token(text) == null) { note(R.string.link_unreadable); return }
        note(R.string.link_searching)
        val here = DestinationFlow.lastKnownLatLon(this)
        Thread({
            val out = try { MapLinkOpener.open(text, here, getString(R.string.link_destination)) }
                catch (e: Exception) { LogBus.log("[LINK] failed: ${e.javaClass.simpleName}"); MapLinkOpener.Outcome.Failed(R.string.link_unreadable) }
            runOnUiThread {
                if (seq != linkSeq || isFinishing || isDestroyed) return@runOnUiThread
                when (out) {
                    is MapLinkOpener.Outcome.Go -> { linkNote = null; shown = ""; renderDestination(); DestinationFlow.goPlace(this, out.place) }
                    is MapLinkOpener.Outcome.Choose -> note(R.string.link_choose, out.places)
                    is MapLinkOpener.Outcome.Stops -> { linkNote = null; shown = ""; renderDestination(); stopsPick.launch(RouteStopsActivity.intent(this, out.places, out.missing)) }
                    is MapLinkOpener.Outcome.Failed -> note(out.textId)
                }
            }
        }, "map-link").start()
    }

    /** What was copied in Google Maps, Apple Maps or Waze: the clipboard is only read on this tap. */
    private fun pasteLink() {
        val clip = try { (getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager)?.primaryClip } catch (_: Exception) { null }
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        openLink(this, text.take(8_000).ifBlank { "-" })
    }

    private fun linkBox(card: LinearLayout) {
        val text = linkNote ?: return
        card.addView(label(text, 13f, R.font.archivo_semibold, R.color.brand_gold), matchWrap(top = 8))
        for (p in linkPlaces) card.addView(resultRow(p) { chosen ->
            linkNote = null; linkPlaces = emptyList(); shown = ""
            renderDestination()
            DestinationFlow.goPlace(this, chosen)
        }, matchWrap(top = 6))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(RideColors.of(this@RoutesHubActivity, R.color.bg))
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(28))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(LayoutInflater.from(this).inflate(R.layout.include_bottom_nav, root, false))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        headBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(headBox)
        destBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        entriesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(destBox, matchWrap(bottom = 10))
        content.addView(entriesBox)
        focusSearch = intent?.getBooleanExtra(EXTRA_FOCUS_SEARCH, false) == true
        optionsOpen = intent?.getBooleanExtra(EXTRA_OPTIONS, false) == true
        takeLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FOCUS_SEARCH, false)) { focusSearch = true; shown = ""; renderDestination() }
        if (intent.getBooleanExtra(EXTRA_OPTIONS, false)) { optionsOpen = true; shown = ""; renderDestination() }
        takeLink(intent)
    }

    override fun onResume() {
        super.onResume()
        shown = ""
        BottomNav.bind(this, NavTab.ROUTES)   // the menus may have been changed in the gear
        headBox.removeAllViews()
        headBox.addView(if (MenuLayout.classic(this)) title() else HubViews.head(this, R.string.tab_routes))
        renderEntries()
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    private fun title() = TextView(this).apply {
        setText(R.string.tab_routes)
        textSize = 30f
        setTextColor(color(R.color.text_primary))
        typeface = ResourcesCompat.getFont(this@RoutesHubActivity, R.font.archivo_black)
        setPadding(0, 0, 0, dp(12))
    }

    override fun onPause() {
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onStop() {
        // "I don't understand that link" is not there for ever.
        if (linkPlaces.isEmpty() && linkNote != getString(R.string.link_searching)) linkNote = null
        super.onStop()
    }

    // ── destination card ─────────────────────────────────────────────────────────────────────────

    private fun activeDestination(): MapPlace? =
        if (GpxSession.active && GpxSession.mode == GpxSession.Mode.NAV_TO) GpxSession.destination else null

    private fun renderDestination() {
        val dest = activeDestination()
        val route = ActiveRoute.current?.takeIf { dest != null && it.name == dest.name }
        val key = if (dest == null) "none" else "${dest.name}|${route?.revision ?: 0}|${RoutePlan.revision}|${RouteWeather.enabled(this)}|" +
            if (RouteWeather.enabled(this)) System.currentTimeMillis() / WEATHER_EVERY_MS else 0L   // drawn again to ask for the weather again
        if (key == shown) return
        shown = key
        destBox.removeAllViews()
        weatherBox = null
        searchField = null
        val card = card()
        // With a destination set, what came of a link goes first: under the weather it would not be seen.
        if (dest == null) { buildSearch(card); linkBox(card) } else { linkBox(card); buildActive(card, dest, route) }
        // The route options are also there before choosing where to go; in the classic menus, only with a destination.
        if (dest != null || !MenuLayout.classic(this)) card.addView(optionsRow(), matchWrap(top = if (dest == null) 4 else 8))
        destBox.addView(card)
        if (focusSearch) {
            focusSearch = false
            searchField?.let { f ->
                f.requestFocus()
                // Waits for the window to have the focus; asked for earlier, the keyboard did not come.
                WindowCompat.getInsetsController(window, f).show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    private var liveSearch = Runnable {}
    /** Bumped on every new search or clear, so an answer to older letters never fills the list. */
    private var searchSeq = 0

    /**
     * Search [q] and list up to 6 places under the field: name, address and a button to keep it as Home or Work.
     * While typing only Photon is asked (it allows search-as-you-type); without a location there is no live list,
     * since the fallback (Nominatim) must not be used that way. "Go" keeps doing the full search.
     */
    private fun searchOnPhone(q: String, results: LinearLayout, goButton: TextView, pick: (MapPlace) -> Unit) {
        val near = DestinationFlow.lastKnownLatLon(this)
        if (q.length < 3 || near == null) { searchSeq++; results.removeAllViews(); return }
        val seq = ++searchSeq
        goButton.text = "…"
        NominatimSearch.searchAsync(
            query = q, nearLat = near.first, nearLon = near.second, liveOnly = true,
            onResult = { places -> runOnUiThread {
                if (seq != searchSeq || isFinishing || isDestroyed) return@runOnUiThread
                goButton.setText(R.string.main_go)
                results.removeAllViews()
                if (places.isEmpty()) {
                    results.addView(label(getString(R.string.gpx_no_results), 12f, R.font.archivo_regular, R.color.text_secondary)
                        .apply { setPadding(dp(4), dp(10), 0, dp(2)) })
                }
                for (p in places.take(6)) results.addView(resultRow(p, pick), matchWrap(top = 6))
            } },
            onError = { runOnUiThread {
                if (seq != searchSeq) return@runOnUiThread
                goButton.setText(R.string.main_go)
                results.removeAllViews()
            } },
        )
    }

    private fun resultRow(p: MapPlace, pick: (MapPlace) -> Unit): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = round(RideColors.of(this@RoutesHubActivity, R.color.bg), 10, 0)
            setPadding(dp(12), dp(10), dp(4), dp(10))
            isClickable = true
            setOnClickListener { pick(p) }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(p.name, 14f, R.font.archivo_semibold, R.color.text_primary).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (p.subtitle.isNotBlank()) {
            texts.addView(label(p.subtitle, 12f, R.font.archivo_regular, R.color.text_secondary).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = "☆"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            contentDescription = getString(R.string.dest_save_place)
            setOnClickListener { v -> saveAs(v, p) }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        return row
    }

    /** Keep a found place as Home or Work (its coordinates, so it is exactly this one). */
    private fun saveAs(anchor: View, p: MapPlace) {
        val menu = android.widget.PopupMenu(this, anchor)
        menu.menu.add(0, QuickDestinations.SLOT_HOME, 0, "🏠 " + getString(R.string.dest_home))
        menu.menu.add(0, QuickDestinations.SLOT_WORK, 1, "💼 " + getString(R.string.dest_work))
        menu.setOnMenuItemClickListener { item ->
            val slot = item.itemId
            val name = getString(if (slot == QuickDestinations.SLOT_HOME) R.string.dest_home else R.string.dest_work)
            SavedPlaces.set(this, slot, name, String.format(Locale.US, "%.6f,%.6f", p.lat, p.lon))
            Toast.makeText(this, getString(R.string.dest_saved_as, name), Toast.LENGTH_SHORT).show()
            val q = searchField?.text?.toString().orEmpty()
            shown = ""
            renderDestination()
            searchField?.setText(q)
            true
        }
        menu.show()
    }

    private fun buildSearch(card: LinearLayout) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val field = EditText(this).apply {
            hint = getString(R.string.main_search_a_place_or_address)
            setHintTextColor(color(R.color.text_secondary))
            setTextColor(color(R.color.text_primary))
            textSize = 14f
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
            background = round(RideColors.of(this@RoutesHubActivity, R.color.bg), 12, 0)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        searchField = field
        val goButton = TextView(this).apply {
            setText(R.string.main_go)
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(color(R.color.text_primary))
            typeface = ResourcesCompat.getFont(this@RoutesHubActivity, R.font.archivo_semibold)
            background = round(RideColors.of(this@RoutesHubActivity, R.color.surface_high), 12, 0)
        }
        // Places found while typing, listed on the phone (as on the iPhone): tap one to go there.
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun hideKeyboard() =
            (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(field.windowToken, 0)
        fun go() {
            hideKeyboard()
            ui.removeCallbacks(liveSearch)
            searchSeq++
            results.removeAllViews()
            goButton.setText(R.string.main_go)
            DestinationFlow.go(this, field.text?.toString().orEmpty()) { field.setText("") }
        }
        goButton.setOnClickListener { go() }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        liveSearch = Runnable {
            val q = field.text?.toString()?.trim().orEmpty()
            // Live suggestions on the dash while typing (only while our own map is on the bike), as Home did.
            if (q.length >= 2 && MapLink.token(q) == null && GpxSession.active && DashRemote.isAvailable) DashRemote.submit(q, typing = true)
            if (MapLink.token(q) != null) return@Runnable   // a pasted link: "Go" reads it
            searchOnPhone(q, results, goButton) { place ->
                hideKeyboard()
                field.setText("")
                results.removeAllViews()
                DestinationFlow.goPlace(this, place)
            }
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                ui.removeCallbacks(liveSearch)
                if (s.isNullOrBlank()) { searchSeq++; results.removeAllViews(); goButton.setText(R.string.main_go); return }
                ui.postDelayed(liveSearch, 350)
            }
        })
        row.addView(field, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(goButton, LinearLayout.LayoutParams(dp(56), dp(44)).apply { marginStart = dp(8) })
        card.addView(row)
        card.addView(results, matchWrap())
        val chips = LinearLayout(this)
        card.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, matchWrap(top = 8))
        if (!MenuLayout.classic(this)) card.addView(label(getString(R.string.menus_paste), 13f, R.font.archivo_semibold, R.color.brand_gold).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_line_import, 0, 0, 0)
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(this, android.content.res.ColorStateList.valueOf(RideColors.of(this@RoutesHubActivity, R.color.brand_gold)))
            compoundDrawablePadding = dp(8)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { pasteLink() }
        }, matchWrap())
        QuickDestinations.render(this, chips, navigate = { d -> DestinationFlow.go(this, d) }, askCalendar = {
            try { calendarPerm.launch(android.Manifest.permission.READ_CALENDAR) } catch (_: Exception) {}
        }, pickContact = { then ->
            onContactPicked = then
            try {
                contactPick.launch(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
            } catch (_: Exception) { Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show() }
        })
    }

    private fun buildActive(card: LinearLayout, dest: MapPlace, route: ActiveRoute.Snapshot?) {
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply {
            text = "📍"
            textSize = 18f
            setPadding(0, 0, dp(10), 0)
        })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(dest.name, 14f, R.font.archivo_semibold, R.color.text_primary).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        route?.let {
            texts.addView(label(
                ActiveRoute.summaryText(it.distanceM, it.durationSec, MapPrefs.units(this) == MapUnits.IMPERIAL),
                12f, R.font.archivo_regular, R.color.text_secondary,
            ))
        }
        top.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply {
            text = "✕"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            contentDescription = getString(R.string.rt_clear_dest)
            setOnClickListener { clearDestination() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        card.addView(top)
        if (!dest.isLoop) stopsRows(card, dest)
        if (RouteWeather.enabled(this)) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = round(RideColors.of(this@RoutesHubActivity, R.color.surface_high), 14, 0)
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            weatherBox = box
            card.addView(box, matchWrap(top = 8))
            if (route == null) weatherState = WeatherState.Loading else loadWeather(route)
            renderWeather()
        }
    }

    /** The next stop, with a way to skip it, and the list of stops to change it. */
    private fun stopsRows(card: LinearLayout, dest: MapPlace) {
        RoutePlan.next?.let { next ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(label("${next.number}. ${next.name.ifBlank { getString(R.string.stop_generic, next.number) }}", 13f, R.font.archivo_semibold, R.color.brand_gold)
                .apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(label(getString(R.string.stops_skip), 13f, R.font.archivo_semibold, R.color.text_primary).apply {
                gravity = Gravity.CENTER
                background = round(RideColors.of(this@RoutesHubActivity, R.color.surface_high), 12, 0)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                isClickable = true
                setOnClickListener { RoutePlan.skipNext(); shown = ""; renderDestination() }
            })
            card.addView(row, matchWrap(top = 6))
        }
        card.addView(label("＋  " + getString(R.string.stops_edit), 13f, R.font.archivo_semibold, R.color.text_primary).apply {
            setPadding(0, dp(12), 0, dp(10))
            isClickable = true
            setOnClickListener { stopsPick.launch(RouteStopsActivity.intent(this@RoutesHubActivity, RoutePlan.stops + RouteStop.of(dest))) }
        }, matchWrap())
    }

    /** The X: every live map drops the navigation; with none alive the session is simply ended. */
    private fun clearDestination() {
        DestinationFlow.clear()
        shown = ""
        renderDestination()
    }

    // ── weather ──────────────────────────────────────────────────────────────────────────────────

    private fun loadWeather(route: ActiveRoute.Snapshot) {
        val now = System.currentTimeMillis()
        val same = weatherKey == route.revision
        // The forecast is for leaving "now": on a long ride it is asked again, for what is left of the route.
        if (same && weatherState !is WeatherState.Loading && now - weatherAt in 0 until WEATHER_EVERY_MS) return
        weatherKey = route.revision
        weatherAt = now
        if (!same || weatherState !is WeatherState.Ready) weatherState = WeatherState.Loading   // else the last one stays until the new one comes
        val app = applicationContext
        Thread({
            val here = RideExtras.lastLocation(app, 5 * 60_000L)?.let { RouteWeatherLogic.LatLon(it.latitude, it.longitude) }
            val pts = RouteWeather.load(route, System.currentTimeMillis(), here)
            runOnUiThread {
                if (isFinishing || isDestroyed || weatherKey != route.revision) return@runOnUiThread
                weatherState = if (pts == null || RouteWeatherLogic.headline(pts) == null) WeatherState.Unavailable else WeatherState.Ready(pts)
                renderWeather()
            }
        }, "route-weather").start()
    }

    private fun renderWeather() {
        val box = weatherBox ?: return
        box.removeAllViews()
        val accent = RideColors.of(this, R.color.brand_gold)
        box.addView(label("⛅  " + getString(R.string.rt_wx_title), 14f, R.font.archivo_semibold, 0).apply { setTextColor(accent) })
        val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
        when (val st = weatherState) {
            is WeatherState.Loading, is WeatherState.Off ->
                box.addView(label(getString(R.string.rt_wx_loading), 12f, R.font.archivo_regular, R.color.text_secondary), matchWrap(top = 8))
            is WeatherState.Unavailable ->
                box.addView(label(getString(R.string.rt_wx_none), 12f, R.font.archivo_regular, R.color.text_secondary), matchWrap(top = 8))
            is WeatherState.Ready -> {
                val hl = RouteWeatherLogic.headline(st.points)
                val rain = hl is RouteWeatherLogic.Headline.Rain
                val text = when (hl) {
                    is RouteWeatherLogic.Headline.Rain ->
                        if (hl.atStart) getString(R.string.rt_wx_rain_start, hl.chancePercent)
                        else getString(R.string.rt_wx_rain, clock.format(Date(hl.timeMs)), hl.km, hl.chancePercent)
                    RouteWeatherLogic.Headline.DryPartial -> getString(R.string.rt_wx_dry_partial)
                    else -> getString(R.string.rt_wx_dry)
                }
                box.addView(label(text, 13f, R.font.archivo_semibold, R.color.text_primary).apply { if (rain) setTextColor(accent) }, matchWrap(top = 8))
                for (p in st.points) box.addView(pointRow(p, clock, accent), matchWrap(top = 6))
            }
        }
        box.addView(label(getString(R.string.rain_source), 11f, R.font.archivo_regular, 0).apply {
            setTextColor(accent)
            setPadding(0, dp(8), 0, 0)
            setOnClickListener { HelpMenu.openUrl(this@RoutesHubActivity, RouteWeather.ATTRIBUTION_URL) }
        })
    }

    private fun pointRow(p: RouteWeatherLogic.Point, clock: SimpleDateFormat, accent: Int): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(label(clock.format(Date(p.sample.timeMs)), 12f, R.font.archivo_semibold, R.color.text_primary))
        val place = when {
            p.sample.isFirst -> getString(R.string.rt_wx_start)
            p.sample.isLast -> getString(R.string.rt_wx_dest)
            else -> getString(R.string.rt_wx_km, RouteWeatherLogic.kilometers(p.sample.alongM))
        }
        left.addView(label(place, 11f, R.font.archivo_regular, R.color.text_secondary))
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val h = p.hour
        if (h == null) {
            row.addView(label(getString(R.string.rt_wx_no_data), 11f, R.font.archivo_regular, R.color.text_secondary))
        } else {
            val rainy = RouteWeatherLogic.isRainy(h)
            val temp = if (h.temperatureC.isNaN()) "--" else "${Math.round(h.temperatureC)} °C"
            row.addView(label(RouteWeatherLogic.emoji(h.code) + " " + temp, 12f, R.font.archivo_semibold, R.color.text_primary))
            val drop = "  💧 ${RouteWeatherLogic.percent(h.chance)} %" + if (h.amountMm.isFinite() && h.amountMm >= 0.1) String.format(Locale.getDefault(), " · %.1f mm", h.amountMm) else ""
            row.addView(label(drop, 11f, R.font.archivo_regular, R.color.text_secondary).apply { if (rainy) setTextColor(accent) })
        }
        return row
    }

    // ── route options (the preferences the map already has) ──────────────────────────────────────

    private var optionsOpen = false

    private fun optionsRow(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val head = label("▸  " + getString(R.string.rt_options), 13f, R.font.archivo_semibold, R.color.text_primary)
        head.setPadding(0, dp(10), 0, dp(10))
        head.setOnClickListener {
            val open = body.visibility != View.VISIBLE
            optionsOpen = open
            body.visibility = if (open) View.VISIBLE else View.GONE
            head.text = (if (open) "▾  " else "▸  ") + getString(R.string.rt_options)
        }
        box.addView(head)
        fun toggle(title: Int, get: () -> Boolean, set: (Boolean) -> Unit, recalc: Boolean) {
            body.addView(com.google.android.material.materialswitch.MaterialSwitch(this).apply {
                setText(title)
                textSize = 14f
                setTextColor(color(R.color.text_primary))
                isChecked = get()
                setOnCheckedChangeListener { _, on ->
                    set(on)
                    if (recalc) Toast.makeText(this@RoutesHubActivity, R.string.rt_options_next, Toast.LENGTH_SHORT).show()
                    else { shown = ""; renderDestination() }
                }
            })
        }
        toggle(R.string.rt_opt_fun, { MapPrefs.routeMode(this) == RouteMode.FUN }, { MapPrefs.setRouteMode(this, if (it) RouteMode.FUN else RouteMode.FAST) }, true)
        toggle(R.string.rt_opt_tolls, { MapPrefs.avoidTolls(this) }, { MapPrefs.setAvoidTolls(this, it) }, true)
        toggle(R.string.rt_opt_highways, { MapPrefs.avoidHighways(this) }, { MapPrefs.setAvoidHighways(this, it) }, true)
        if (RoadNotices.available) toggle(R.string.road_title, { MapPrefs.roadNotices(this) }, { MapPrefs.setRoadNotices(this, it) }, true)
        toggle(R.string.rt_opt_weather, { RouteWeather.enabled(this) }, { RouteWeather.setEnabled(this, it) }, false)
        if (!MenuLayout.classic(this)) {
            fun more(title: Int, part: MapPart) = body.addView(label(getString(title) + "  ›", 14f, R.font.archivo_semibold, R.color.brand_gold).apply {
                setPadding(0, dp(12), 0, dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { GpxActivity.start(this@RoutesHubActivity, part) }
            })
            more(R.string.menus_more_route, MapPart.ROUTE)
            more(R.string.map_safety_settings_title, MapPart.SAFETY)
        }
        box.addView(body)
        if (optionsOpen) head.performClick()
        return box
    }

    // ── entry cards ──────────────────────────────────────────────────────────────────────────────

    private fun renderEntries() {
        entriesBox.removeAllViews()
        if (!MenuLayout.classic(this)) {
            for (g in HubEntries.routesNow(LiveShare.available && GroupRide.available)) {
                if (g.title != 0) entriesBox.addView(HubViews.title(this, g.title))
                entriesBox.addView(HubViews.group(this, g.slots) { renderEntries() })
            }
            return
        }
        for (slot in HubEntries.routes(LiveShare.available && GroupRide.available)) entriesBox.addView(entry(slot.item))
    }

    private class Row(val icon: String, val title: String, val sub: String, val value: String = "", val onClick: () -> Unit)

    private fun describe(item: HubItem): Row? = when (item) {
        HubItem.ROUTES_MY -> {
            val n = try { GpxLibrary.list(this).size } catch (_: Exception) { 0 }
            Row("📁", getString(R.string.rt_my_routes), getString(R.string.rt_my_routes_sub), if (n > 0) n.toString() else "") { GpxActivity.start(this) }
        }
        HubItem.PLANNER -> Row("🧭", getString(R.string.rt_planner), getString(R.string.rt_planner_sub)) { showPlanner() }
        HubItem.IMPORT_GPX -> Row("⬇️", getString(R.string.rt_import), getString(R.string.rt_import_sub)) {
            startActivity(Intent(this, GpxActivity::class.java).putExtra(GpxActivity.EXTRA_ACTION, GpxActivity.ACTION_PICK))
        }
        HubItem.TRAFFIC_LIGHTS -> Row("🚦", getString(R.string.home_tile_tl), getString(R.string.rt_lights_sub)) { TrafficLightsActivity.start(this) }
        HubItem.LIVE -> Row("📡", getString(R.string.home_tile_live),
            getString(if (LiveShare.active) R.string.home_tile_live_on else R.string.live_title)) {
            if (LiveShare.active) {
                val app = applicationContext
                LiveShare.stop { confirmed ->
                    if (confirmed) Toast.makeText(app, R.string.live_stopped, Toast.LENGTH_SHORT).show()
                }
                renderEntries()
            } else LiveShare.begin(this)
        }
        HubItem.GROUP -> Row("👥", getString(R.string.grp_entry),
            getString(if (GroupRide.active) R.string.grp_entry_on else R.string.grp_entry_sub)) { GroupRideActivity.start(this) }
        HubItem.PASSENGER -> Row("🧑‍🤝‍🧑", HubEntries.cleanTitle(getString(R.string.pax_entry)), getString(R.string.rt_pax_sub)) { CompanionActivity.start(this) }
        else -> null
    }

    private fun entry(item: HubItem): View {
        val d = describe(item) ?: return View(this)
        val card = card().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener { d.onClick() }
            if (item == HubItem.LIVE) setOnLongClickListener { if (LiveShare.active) { LiveShare.shareLink(this@RoutesHubActivity); true } else false }
        }
        card.addView(TextView(this).apply {
            text = d.icon
            textSize = 17f
            gravity = Gravity.CENTER
            background = round(RideColors.of(this@RoutesHubActivity, R.color.surface_high), 10, 0)
        }, LinearLayout.LayoutParams(dp(34), dp(34)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(d.title, 16f, R.font.archivo_semibold, R.color.text_primary))
        texts.addView(label(d.sub, 13f, R.font.archivo_regular, R.color.text_secondary))
        card.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        if (d.value.isNotEmpty()) card.addView(label(d.value, 13f, R.font.archivo_regular, R.color.text_secondary).apply { setPadding(dp(8), 0, dp(6), 0) })
        card.addView(label("›", 18f, R.font.archivo_semibold, R.color.text_secondary))
        card.layoutParams = matchWrap(bottom = 10)
        return card
    }

    /** Fast / Fun set the route mode the map uses; Round trip opens the map hub's circuit, as its own button does. */
    private fun showPlanner() = HubRows.planner(this)

    // ── small view helpers ───────────────────────────────────────────────────────────────────────

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = round(RideColors.of(this@RoutesHubActivity, R.color.surface), 20, RideColors.of(this@RoutesHubActivity, R.color.outline))
    }

    private fun round(fill: Int, radiusDp: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun label(t: String, size: Float, font: Int, colorRes: Int) = TextView(this).apply {
        text = t
        textSize = size
        if (colorRes != 0) setTextColor(color(colorRes))
        typeface = ResourcesCompat.getFont(this@RoutesHubActivity, font)
    }

    private fun matchWrap(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top); bottomMargin = dp(bottom)
        }

    private fun color(id: Int) = if (id == 0) Color.WHITE else RideColors.of(this, id)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_FOCUS_SEARCH = "focus_search"
        /** With the route options unfolded: the search takes to one of them. */
        const val EXTRA_OPTIONS = "route_options"
        private const val EXTRA_LINK = "map_link"

        /** Reads a link of a map and goes there, or lists what it found. [newTask]: from another app. */
        fun openLink(ctx: android.content.Context, text: String, newTask: Boolean = false) {
            ctx.startActivity(Intent(ctx, RoutesHubActivity::class.java).putExtra(EXTRA_LINK, text).addFlags(
                if (newTask) Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                else Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ))
        }
        private const val WEATHER_EVERY_MS = 15 * 60_000L
    }
}
