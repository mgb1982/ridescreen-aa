// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * The design gallery: one row per theme that slides sideways, "just arrived" and "most downloaded" on top, a search box
 * and a "with a map" filter. A tap opens the design's sheet: its versions, what it is like, and install / update / use.
 * The rules are in [DashGallery], the downloads in [DashGalleryStore].
 */
class DashGalleryActivity : AppCompatActivity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, DashGalleryActivity::class.java))
        private const val ROW_CARD_DP = 200
        private const val GRID_CARD_DP = 190
    }

    private val main = Handler(Looper.getMainLooper())
    private val pictures = Executors.newFixedThreadPool(3)
    private val lang: String get() = resources.configuration.locales[0].language

    private var catalogue: DashGallery.Catalogue? = null
    private var query = ""
    private var withMap = false
    private var group: String? = null

    private lateinit var search: EditText
    private lateinit var mapChip: TextView
    private lateinit var chips: LinearLayout
    private lateinit var notice: TextView
    private lateinit var body: FrameLayout
    private lateinit var home: ScrollView
    private lateinit var homeRows: LinearLayout
    private lateinit var grid: RecyclerView
    private lateinit var message: LinearLayout
    private lateinit var messageText: TextView
    private lateinit var retry: TextView
    private lateinit var spinner: ProgressBar

    private var sheet: BottomSheetDialog? = null
    /** The download in progress (one at a time) and how far it is. */
    private var installing: String? = null
    private var percent = 0
    private var refreshSheet: (() -> Unit)? = null
    /** The sheet's button while it shows the download. */
    private var progressView: TextView? = null

    // ── screen ──────────────────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        query = savedInstanceState?.getString("query").orEmpty()
        withMap = savedInstanceState?.getBoolean("map") ?: false
        group = savedInstanceState?.getString("group")
        setContentView(build())
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (group == null && query.isBlank() && !withMap) { finish(); return }
                group = null; withMap = false
                search.setText("")   // renders
                render()
            }
        })
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("query", query)
        outState.putBoolean("map", withMap)
        outState.putString("group", group)
    }

    override fun onDestroy() {
        sheet?.setOnDismissListener(null)
        sheet?.dismiss()
        pictures.shutdownNow()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (grid.layoutManager as? GridLayoutManager)?.spanCount = columns()
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(res: Int) = RideColors.of(this, res)
    private fun columns() = (resources.configuration.screenWidthDp / GRID_CARD_DP).coerceAtLeast(2)

    private fun box(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun label(text: CharSequence, sp: Float, colorRes: Int = R.color.text_primary, fontRes: Int = R.font.archivo) = TextView(this).apply {
        this.text = text; textSize = sp; setTextColor(color(colorRes))
        typeface = runCatching { ResourcesCompat.getFont(context, fontRes) }.getOrNull()
    }

    private fun build(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(color(R.color.bg)) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        root.addView(label(getString(R.string.gallery_title), 26f, fontRes = R.font.archivo_black).apply {
            setPadding(dp(16), dp(14), dp(16), dp(8))
            ViewCompat.setAccessibilityHeading(this, true)
        })

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
        search = EditText(this).apply {
            hint = getString(R.string.gallery_search_hint)
            setText(query)
            textSize = 16f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(color(R.color.text_primary)); setHintTextColor(color(R.color.text_secondary))
            background = box(color(R.color.surface), 14, color(R.color.outline))
            setPadding(dp(14), 0, dp(14), 0)
            minHeight = dp(48)
            setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val now = s?.toString().orEmpty()
                    if (now != query) { query = now; render() }
                }
            })
        }
        tools.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        mapChip = chip(getString(R.string.gallery_with_map)) { withMap = !withMap; render() }
        tools.addView(mapChip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        root.addView(tools)

        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(8), dp(8), dp(8)) }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        notice = label(getString(R.string.gallery_offline), 13f, R.color.text_secondary).apply { setPadding(dp(16), 0, dp(16), dp(6)); visibility = View.GONE }
        root.addView(notice)

        body = FrameLayout(this)
        homeRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(32)) }
        home = ScrollView(this).apply { addView(homeRows) }
        body.addView(home, FrameLayout.LayoutParams(-1, -1))
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(context, columns())
            setPadding(dp(11), 0, dp(11), dp(32)); clipToPadding = false
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        message = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(32), dp(32), dp(32), dp(32)) }
        messageText = label("", 16f, R.color.text_secondary).apply { gravity = Gravity.CENTER }
        retry = chip(getString(R.string.gallery_retry)) { load() }
        message.addView(messageText)
        message.addView(retry, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        body.addView(message, FrameLayout.LayoutParams(-1, -1))
        spinner = ProgressBar(this)
        body.addView(spinner, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun chip(text: CharSequence, click: () -> Unit) = label(text, 15f, fontRes = R.font.archivo_semibold).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        isClickable = true; isFocusable = true
        setOnClickListener { click() }
        mark(this, false)
    }

    /** On: the accent colour. Screen readers hear it too. */
    private fun mark(v: TextView, on: Boolean) {
        v.isSelected = on
        v.background = if (on) box(color(R.color.brand_orange), 14) else box(color(R.color.surface), 14, color(R.color.outline))
        v.setTextColor(color(if (on) R.color.on_brand else R.color.text_primary))
    }

    private fun hideKeyboard() {
        search.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(search.windowToken, 0)
    }

    // ── content ─────────────────────────────────────────────────────────────────────────────

    private fun load() {
        show(spinner)
        val app = applicationContext
        Thread({
            val r = DashGalleryStore.load(app)
            DashPackStore.list(app)   // read here once, so the cards don't read it on the main thread
            main.post {
                if (isDestroyed) return@post
                when (r) {
                    is DashGalleryStore.Loaded.Ok -> {
                        catalogue = r.catalogue
                        notice.visibility = if (r.offline) View.VISIBLE else View.GONE
                        render()
                    }
                    DashGalleryStore.Loaded.AppTooOld -> tell(R.string.gallery_app_update, again = false)
                    DashGalleryStore.Loaded.Failed -> tell(R.string.gallery_failed, again = true)
                }
            }
            DashGalleryStore.tidy(app)
        }, "dash-gallery").start()
    }

    private fun show(v: View) {
        for (o in listOf(home, grid, message, spinner)) o.visibility = if (o === v) View.VISIBLE else View.GONE
    }

    private fun tell(text: Int, again: Boolean) {
        messageText.setText(text)
        retry.visibility = if (again) View.VISIBLE else View.GONE
        show(message)
    }

    private fun groupName(g: DashGallery.Group) = DashGallery.text(g.names, lang) ?: g.id

    private fun render() {
        val c = catalogue ?: return
        mark(mapChip, withMap)
        chips.removeAllViews()
        fun add(text: CharSequence, id: String?) = chips.addView(
            chip(text) { group = id; hideKeyboard(); render() }.also { mark(it, group == id) },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) },
        )
        add(getString(R.string.gallery_all), null)
        for (g in c.groups) c.inGroup(g.id).size.takeIf { it > 0 }?.let { add("${groupName(g)}  $it", g.id) }

        if (group != null || withMap || query.isNotBlank()) {
            val found = c.search(query, withMap, group)
            if (found.isEmpty()) { tell(R.string.gallery_none, again = false); return }
            grid.adapter = Cards(found, ranked = false, cardWidth = -1)
            show(grid)
            return
        }
        homeRows.removeAllViews()
        row(getString(R.string.gallery_newest), c.newest, null)
        row(getString(R.string.gallery_popular), c.popular, null, ranked = true)
        for (g in c.groups) row(groupName(g), c.inGroup(g.id), g.id)
        // Designs of a theme this list doesn't name: never left out.
        val named = c.groups.map { it.id }.toSet()
        row(getString(R.string.gallery_others), c.cards.filter { it.main.group !in named }, null)
        show(home)
    }

    private fun row(title: String, cards: List<DashGallery.Card>, groupId: String?, ranked: Boolean = false) {
        if (cards.isEmpty()) return
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(8), dp(4)) }
        head.addView(label(title, 20f, fontRes = R.font.archivo_black).apply { ViewCompat.setAccessibilityHeading(this, true) }, LinearLayout.LayoutParams(0, -2, 1f))
        if (groupId != null) head.addView(label(getString(R.string.gallery_see_all, cards.size), 14f, R.color.brand_orange, R.font.archivo_semibold).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(8), 0, dp(8), 0)
            contentDescription = "$title. $text"
            setOnClickListener { group = groupId; render() }
        })
        homeRows.addView(head)
        homeRows.addView(RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            setPadding(dp(11), 0, dp(11), 0); clipToPadding = false
            setHasFixedSize(true)
            adapter = Cards(cards, ranked, dp(ROW_CARD_DP))
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private inner class CardHolder(val root: LinearLayout, val picture: ImageView, val badge: TextView, val name: TextView, val author: TextView) : RecyclerView.ViewHolder(root)

    /** [cardWidth]: of a card in a row, -1 in the grid (the column's). Not "width": inside a view's apply that is the view's own. */
    private inner class Cards(val cards: List<DashGallery.Card>, val ranked: Boolean, val cardWidth: Int) : RecyclerView.Adapter<CardHolder>() {
        override fun getItemCount() = cards.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardHolder {
            val picture = Picture(this@DashGalleryActivity)
            val badge = label("", 13f, R.color.on_brand, R.font.archivo_semibold).apply {
                background = box(color(R.color.brand_orange), 8); setPadding(dp(8), dp(3), dp(8), dp(3))
            }
            val top = FrameLayout(this@DashGalleryActivity).apply {
                addView(picture, FrameLayout.LayoutParams(-1, -2))
                addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
            }
            val name = label("", 15f, fontRes = R.font.archivo_semibold).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(10), dp(8), dp(10), 0) }
            val author = label("", 12f, R.color.text_secondary).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(10), dp(1), dp(10), dp(10)) }
            val root = LinearLayout(this@DashGalleryActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = box(color(R.color.surface), 14, color(R.color.outline))
                outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
                isClickable = true; isFocusable = true
                addView(top); addView(name); addView(author)
                layoutParams = RecyclerView.LayoutParams(cardWidth, -2).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
            }
            return CardHolder(root, picture, badge, name, author)
        }

        override fun onBindViewHolder(h: CardHolder, position: Int) {
            val card = cards[position]
            val name = DashGallery.text(card.main.names, lang) ?: card.id
            val here = card.versions.any { DashPackStore.get(this@DashGalleryActivity, it.id) != null }
            h.name.text = name
            // A space keeps every card of a row the same height.
            h.author.text = listOfNotNull(
                card.main.author.takeIf { it.isNotEmpty() }?.let { getString(R.string.gallery_by, it) },
                if (here) "✓ " + getString(R.string.gallery_installed) else null,
            ).joinToString("  ·  ").ifEmpty { " " }
            val badge = when {
                ranked -> "${position + 1}"
                DashGallery.isNew(card.main.added, LocalDate.now()) -> getString(R.string.gallery_new)
                else -> null
            }
            h.badge.text = badge
            h.badge.visibility = if (badge != null) View.VISIBLE else View.GONE
            h.root.contentDescription = listOfNotNull(if (ranked) "${position + 1}" else null, name, h.author.text.takeIf { it.isNotBlank() }, badge.takeIf { !ranked }).joinToString(". ")
            h.root.setOnClickListener { hideKeyboard(); openSheet(card) }
            draw(h.picture, labels(card.main).first)
        }
    }

    /** 800×416, the shape of a dash, whatever its width. */
    private class Picture(ctx: Context) : androidx.appcompat.widget.AppCompatImageView(ctx) {
        init { scaleType = ImageView.ScaleType.CENTER_CROP; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            setMeasuredDimension(width, (width * DashPack.H / DashPack.W).toInt())
        }
    }

    private fun draw(v: ImageView, item: DashGallery.Item) {
        v.tag = item
        DashGalleryStore.pictureInMemory(item)?.let { v.setImageBitmap(it); return }
        v.setImageDrawable(null)
        v.setBackgroundColor(color(R.color.surface_high))
        if (pictures.isShutdown) return
        val app = applicationContext
        pictures.execute {
            if (v.tag !== item) return@execute   // scrolled past: don't download it
            val bmp = DashGalleryStore.picture(app, item) ?: return@execute
            main.post { if (v.tag === item) v.setImageBitmap(bmp) }
        }
    }

    // ── the design's sheet ──────────────────────────────────────────────────────────────────

    /** The file with the labels already on the phone, else the one for the rider's language, first; and the one with the other labels (null: labels in one language only). */
    private fun labels(item: DashGallery.Item): Pair<DashGallery.Item, DashGallery.Item?> {
        val en = item.english ?: return item to null
        val english = DashGalleryStore.installedInEnglish(this, item.id) ?: (lang !in SPANISH_LABELS)
        return if (english) en to item else item to en
    }

    private fun openSheet(card: DashGallery.Card) {
        if (sheet?.isShowing == true) return
        var version = card.main
        var chosen = labels(version).first
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(4)) }
        // Outside the part that scrolls: always in sight, also with the phone on its side.
        val button = chip("") {}
        val d = BottomSheetDialog(this)
        fun fill() {
            box.removeAllViews()
            val picture = Picture(this).apply {
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, o: Outline) = o.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
                }
                clipToOutline = true
            }
            // With the phone on its side, a full-width picture would push everything else off the screen.
            val widest = (resources.displayMetrics.heightPixels * 0.45f * DashPack.W / DashPack.H).toInt()
            val onItsSide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            box.addView(picture, LinearLayout.LayoutParams(if (onItsSide) widest else -1, -2))
            draw(picture, chosen)
            box.addView(label(DashGallery.text(version.names, lang) ?: version.id, 24f, fontRes = R.font.archivo_black).apply {
                setPadding(0, dp(14), 0, 0); ViewCompat.setAccessibilityHeading(this, true)
            })
            val facts = listOfNotNull(
                version.author.takeIf { it.isNotEmpty() }?.let { getString(R.string.gallery_by, it) },
                if (version.hasMap) getString(R.string.gallery_with_map) else null,
                Formatter.formatShortFileSize(this, chosen.size),
            )
            box.addView(label(facts.joinToString("  ·  "), 14f, R.color.text_secondary).apply { setPadding(0, dp(2), 0, 0) })

            if (card.versions.size > 1) choices(box, getString(R.string.gallery_versions), card.versions.map { v ->
                Triple(DashGallery.text(v.names, lang) ?: v.id, v === version) { version = v; chosen = labels(v).first; fill() }
            })
            val spanish = version
            val english = version.english
            if (english != null) choices(box, getString(R.string.gallery_labels), listOf(
                Triple("ES", chosen === spanish) { chosen = spanish; fill() },
                Triple("EN", chosen === english) { chosen = english; fill() },
            ))
            DashGallery.text(version.descriptions, lang)?.let { box.addView(label(it, 15f).apply { setPadding(0, dp(12), 0, 0); setLineSpacing(0f, 1.15f) }) }

            val other = if (english == null) null else if (chosen === english) spanish else english
            action(button, chosen, other) { fill() }
        }
        refreshSheet = { if (d.isShowing) fill() }
        fill()
        d.setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.surface))
            addView(ScrollView(context).apply { addView(box) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(button, LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(16), dp(12), dp(16), dp(20)) })
        })
        d.behavior.skipCollapsed = true
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.setOnDismissListener { refreshSheet = null; progressView = null; sheet = null; refreshCards() }
        sheet = d
        d.show()
    }

    private fun choices(box: LinearLayout, title: String, options: List<Triple<String, Boolean, () -> Unit>>) {
        box.addView(label(title, 13f, R.color.text_secondary).apply { setPadding(0, dp(12), 0, dp(4)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((text, on, click) in options) row.addView(
            chip(text, click).also { mark(it, on); it.contentDescription = "$title: $text" }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) },
        )
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
    }

    /** The one button of the sheet: install, update, use, or how the download is going. */
    private fun action(b: TextView, item: DashGallery.Item, other: DashGallery.Item?, again: () -> Unit) {
        fun set(text: String, on: Boolean, click: (() -> Unit)?) {
            b.text = text; mark(b, on); b.isEnabled = click != null; b.alpha = if (click != null || on) 1f else 0.7f
            b.setOnClickListener { click?.invoke() }
        }
        progressView = null
        if (installing == item.sha256) { set(getString(R.string.gallery_downloading, percent), on = true, click = null); progressView = b; return }
        val size = Formatter.formatShortFileSize(this, item.size)
        val busy = installing != null
        when (DashGalleryStore.state(this, item, other)) {
            DashGallery.State.ABSENT -> set(getString(R.string.gallery_install, size), on = true, click = if (busy) null else ({ install(item, replace = false) }))
            DashGallery.State.UPDATE -> set(getString(R.string.gallery_update, size), on = true, click = if (busy) null else ({ install(item, replace = false) }))
            DashGallery.State.INSTALLED -> {
                val inst = DashPackStore.get(this, item.id)
                val window = inst?.pack?.window
                when {
                    inst == null -> set(getString(R.string.gallery_install, size), on = true) { install(item, replace = false) }
                    DashboardMode.activePack(this)?.pack?.id == item.id -> set("✓ " + getString(R.string.gallery_in_use), on = false, click = null)
                    window != null && !DashPackUi.availableToday(inst) -> set(getString(R.string.dash_pack_unavailable, DashPackUi.windowText(window)), on = false, click = null)
                    else -> set(getString(R.string.gallery_use), on = true) { DashboardMode.setPack(this, item.id); again() }
                }
            }
        }
    }

    private fun install(item: DashGallery.Item, replace: Boolean) {
        if (installing != null) return
        // Same id on the phone (an older version, the other labels, or one the rider edited): theirs to decide, before downloading.
        val existing = DashPackStore.get(this, item.id)
        if (existing != null && !replace) {
            MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.gallery_replace, DashPackUi.name(this, existing)))
                .setPositiveButton(R.string.dash_pack_replace) { _, _ -> install(item, replace = true) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        installing = item.sha256
        percent = 0
        refreshSheet?.invoke()
        val app = applicationContext
        Thread({
            val r = DashGalleryStore.install(
                app, item, replace,
                progress = { p -> main.post { if (installing == item.sha256 && !isDestroyed) { percent = p; progressView?.text = getString(R.string.gallery_downloading, p) } } },
                cancelled = { isDestroyed },
            )
            main.post {
                installing = null
                if (isDestroyed) return@post
                val text = when (r) {
                    is DashGalleryStore.Installed.Done -> DashPackUi.resultText(this, r.result)
                    DashGalleryStore.Installed.Network -> getString(R.string.gallery_err_network)
                    DashGalleryStore.Installed.Mismatch -> getString(R.string.gallery_err_verify)
                    DashGalleryStore.Installed.Cancelled -> null
                }
                if (text != null) Toast.makeText(this, text, Toast.LENGTH_LONG).show()
                refreshSheet?.invoke() ?: refreshCards()
            }
        }, "dash-gallery-install").start()
    }

    /** "Installed" on the cards after the sheet closes, without losing where the rider was. */
    private fun refreshCards() {
        grid.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount) }
        for (i in 0 until homeRows.childCount) (homeRows.getChildAt(i) as? RecyclerView)?.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount) }
    }
}

/** Languages of riders who get the Spanish labels first; the rest, the English ones when there are. */
private val SPANISH_LABELS = setOf("es", "ca", "gl", "eu")
