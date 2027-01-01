package dev.zanderp.opencfmoto

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.doOnNextLayout
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Home ▸ dashboard card ▸ "Style", and Settings ▸ Dashboard: the same screen as in the iPhone app. A large preview of the
 * current design stays on top; under it, the rider's designs, the ones of the app, the scale of the dials and, for a
 * built-in design, its picture and its colour. It writes through the same [DashboardMode] setters as Settings ▸ Dashboard,
 * which already push the change to the dash when it is showing ([DashboardMode.setDesign] re-applies the saver; the live
 * layer reads the rest).
 */
class DashStyleSheet : BottomSheetDialogFragment() {
    private lateinit var previewView: ImageView
    private var previewKey = ""
    private lateinit var pickBackground: androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>
    private lateinit var pickPack: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private var rootView: View? = null

    /** Registered here, not in a click: the picker's result can arrive after the sheet was recreated. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pickBackground = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
            if (uri != null) importBackground(uri)
        }
        // "*/*": chat apps and file managers rarely know a .rsdash type; the import checks the content.
        pickPack = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) importPack(uri)
        }
    }

    private fun importPack(uri: Uri, replace: Boolean = false) {
        val app = requireContext().applicationContext
        Thread({
            val result = DashPackStore.import(app, uri, replace)
            if (result is DashPackStore.Result.Ok) DashPackUi.useIfAvailable(app, result.installed)
            DashboardMode.packsChanged()
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                if (result is DashPackStore.Result.Failed && result.existing != null) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setMessage(DashPackUi.resultText(requireContext(), result))
                        .setPositiveButton(R.string.dash_pack_replace) { _, _ -> importPack(uri, replace = true) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return@runOnUiThread
                }
                Toast.makeText(app, DashPackUi.resultText(app, result), Toast.LENGTH_LONG).show()
                rootView?.let { render(it) }
            }
        }, "dash-pack-import").start()
    }

    private fun importBackground(uri: Uri) {
        if (DashBackgroundStore.isImporting()) return   // one at a time: ignore another choice meanwhile
        val app = requireContext().applicationContext
        val bikeKey = BikeScope.suffix(app)   // captured before the thread: the bike can change meanwhile
        Thread({
            val ok = DashBackgroundStore.import(app, uri, bikeKey)
            if (ok) DashboardMode.setBgImage(app, System.currentTimeMillis(), bikeKey)
            LogBus.log("[DASHBOARD] background image ${if (ok) "saved" else "import failed"}")
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                if (!ok) Toast.makeText(app, R.string.dash_bg_failed, Toast.LENGTH_SHORT).show()
                rootView?.let { render(it) }
            }
        }, "dash-bg-import").start()
    }

    /** Lying down, or on a wide screen: the picture on one side and the lists on the other. */
    private fun sideBySide(): Boolean = resources.configuration.let { it.screenWidthDp >= 600 && it.screenWidthDp > it.screenHeightDp }

    private fun arrange(v: View) {
        val side = sideBySide()
        val full = ViewGroup.LayoutParams.MATCH_PARENT
        (v as LinearLayout).orientation = if (side) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        v.findViewById<View>(R.id.style_sheet_pinned).layoutParams =
            if (side) LinearLayout.LayoutParams(0, full, 1f) else LinearLayout.LayoutParams(full, ViewGroup.LayoutParams.WRAP_CONTENT)
        v.findViewById<View>(R.id.style_sheet_scroll).layoutParams =
            if (side) LinearLayout.LayoutParams(0, full, 1f) else LinearLayout.LayoutParams(full, 0, 1f)
    }

    /** The phone turned with the sheet open: Home isn't made again for that, so neither is the sheet. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val v = rootView ?: return
        arrange(v)
        widen()
        previewKey = ""
        render(v)
    }

    private var usualWidth = 0

    /** Side by side it takes the whole width: the two halves need it. */
    private fun widen() {
        val b = (dialog as? com.google.android.material.bottomsheet.BottomSheetDialog)?.behavior ?: return
        if (usualWidth == 0) usualWidth = b.maxWidth
        b.maxWidth = if (sideBySide()) -1 else usualWidth
        rootView?.requestLayout()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val v = inflater.inflate(R.layout.sheet_dash_style, container, false)
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        previewView = v.findViewById(R.id.style_sheet_preview)
        rootView = v
        arrange(v)
        setupSwipe(v)
        v.findViewById<View>(R.id.style_sheet_done).setOnClickListener { dismissAllowingStateLoss() }
        // Rounded, with a thin edge, and dark discs under the arrows: seen over a light design and over a dark one.
        v.findViewById<View>(R.id.style_sheet_frame).apply {
            background = GradientDrawable().apply { cornerRadius = 14 * density; setColor(Color.BLACK) }
            foreground = GradientDrawable().apply { cornerRadius = 14 * density; setColor(Color.TRANSPARENT); setStroke(density.toInt().coerceAtLeast(1), RideColors.of(ctx, R.color.outline)) }
            clipToOutline = true
        }
        for (id in intArrayOf(R.id.style_sheet_prev, R.id.style_sheet_next)) v.findViewById<View>(id).background = InsetDrawable(
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x73000000) }, (7 * density).toInt())
        v.findViewById<TextView>(R.id.style_sheet_original).apply {
            background = GradientDrawable().apply {
                cornerRadius = 14 * density; setColor(RideColors.of(ctx, R.color.surface_high)); setStroke(density.toInt().coerceAtLeast(1), RideColors.of(ctx, R.color.outline))
            }
            compoundDrawablesRelative[0]?.mutate()?.setTint(RideColors.of(ctx, R.color.text_primary))
            setOnClickListener { DashboardMode.setDesign(ctx, DashboardMode.design(ctx)); render(v) }
        }
        DashOwnPacks.ensureAsync(ctx) { rootView?.let { render(it) } }
        render(v)
        return v
    }

    private fun designName(design: DashboardMode.Design): String = getString(designLabelRes(design))

    // ── swipe through the designs (like the iPhone app): order and choice in [DashStyleChoices], shared with the preview on Home

    /** Like the iPhone app: the next (or previous) design is saved at once and the pinned preview redrawn. */
    private fun step(root: View, delta: Int) {
        if (DashStyleChoices.step(requireContext(), delta)) render(root)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupSwipe(root: View) {
        // A swipe counts past 40 dp and when it is more horizontal than vertical: left = next, right = previous.
        val min = 40 * resources.displayMetrics.density
        var downX = 0f
        var downY = 0f
        previewView.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; v.parent.requestDisallowInterceptTouchEvent(true); true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    // A mostly vertical move goes back to the sheet (it scrolls or closes).
                    if (kotlin.math.abs(e.rawY - downY) > kotlin.math.abs(e.rawX - downX) * 1.2f) v.parent.requestDisallowInterceptTouchEvent(false)
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (DashStyleRows.isSwipe(dx, dy, min)) step(root, if (dx < 0) 1 else -1)
                    v.parent.requestDisallowInterceptTouchEvent(false)
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> { v.parent.requestDisallowInterceptTouchEvent(false); true }
                else -> false
            }
        }
        root.findViewById<View>(R.id.style_sheet_prev).setOnClickListener { step(root, -1) }
        root.findViewById<View>(R.id.style_sheet_next).setOnClickListener { step(root, 1) }
    }

    private fun render(root: View) {
        val ctx = requireContext()
        val active = DashboardMode.activePack(ctx)
        val own = active != null && DashOwnPacks.isOwn(active.pack.id)
        val name = active?.let { DashPackUi.name(ctx, it) } ?: designName(DashboardMode.design(ctx))
        root.findViewById<TextView>(R.id.style_sheet_caption).text = getString(R.string.style_in_use, name)
        // The built-in design used before stays saved underneath: this is the same as choosing it in the list.
        root.findViewById<View>(R.id.style_sheet_original).visibility = if (active != null && !own) View.VISIBLE else View.GONE

        val scroll = root.findViewById<NestedScrollView>(R.id.style_sheet_scroll)
        val host = root.findViewById<LinearLayout>(R.id.style_sheet_list)
        val was = layoutTitle?.takeIf { it.isLaidOut }?.top
        host.removeAllViews()
        val list = RideList(ctx, host)
        val themes = listOf(DashboardMode.Theme.AUTO to R.string.controls_auto, DashboardMode.Theme.LIGHT to R.string.controls_day, DashboardMode.Theme.DARK to R.string.controls_night)
        list.segments(root.findViewById(R.id.style_sheet_theme), themes.map { (t, text) -> getString(text) to (t == DashboardMode.theme(ctx)) }) {
            DashboardMode.setTheme(ctx, themes[it].first)   // the live layer reads it on its next tick
            render(root)
        }
        if (active == null) testValues(list, root)
        imported(list, root, active)
        layouts(list, root, active)
        scales(list, root)
        if (active != null) {
            list.newCard()
            list.add(list.row(getString(R.string.style_own_look), start = list.icon(R.drawable.ic_line_info, list.primary)).also { it.plain() })
            if (!own) list.add(list.row(getString(R.string.dash_pack_edit), color = list.accent) { DashEditorActivity.open(ctx, active.pack.id) })
        } else {
            background(list, root)
            if (DashboardMode.design(ctx) != DashboardMode.Design.MAP) accents(list, root)
        }
        // v2.5 · Fields and card order live in Settings ▸ Dashboard: link there from Home.
        // Opened from that screen already, the link would only loop back: left out.
        if (activity !is ControlsActivity) {
            list.newCard()
            list.add(list.row(getString(R.string.dash_style_more), end = list.icon(R.drawable.ic_line_chevron, list.secondary, 20)) {
                startActivity(android.content.Intent(ctx, ControlsActivity::class.java).putExtra(SettingsSection.EXTRA, SettingsSection.DASHBOARD.key))
                dismissAllowingStateLoss()
            })
        }
        // What the finger has just touched stays where it was: the sections above it come and go with the design.
        val title = layoutTitle
        if (was != null && title != null && scroll.scrollY > 0) title.doOnNextLayout { scroll.post { scroll.scrollBy(0, title.top - was) } }
        drawPreview(ctx)
    }

    /** The caption of the app's own designs: what is kept in its place on the screen when the list changes. */
    private var layoutTitle: TextView? = null

    /** A sentence and not a name: in the ordinary weight. */
    private fun LinearLayout.plain() {
        ((getChildAt(1) as LinearLayout).getChildAt(0) as TextView).apply { textSize = 14f; typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.archivo_regular) }
        (getChildAt(0).layoutParams as LinearLayout.LayoutParams).gravity = Gravity.TOP
    }

    private fun imported(list: RideList, root: View, active: DashPackStore.Installed?) {
        val ctx = requireContext()
        list.caption(R.string.dash_packs_title)
        val packs = DashOwnPacks.imported(ctx)
        for (inst in packs) {
            val today = DashPackUi.availableToday(inst)
            val more = ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_line_more); imageTintList = ColorStateList.valueOf(list.accent)
                contentDescription = getString(R.string.style_options)
                layoutParams = LinearLayout.LayoutParams(list.dp(48), list.dp(48))
                background = null; list.ripple(this)
                setOnClickListener { options(it, root, inst) }
            }
            list.add(list.row(
                DashPackUi.name(ctx, inst), listOf(inst.pack.author, "v" + inst.pack.version).filter { it.isNotEmpty() }.joinToString(" · "),
                warning = inst.pack.window?.takeIf { !today }?.let { getString(R.string.dash_pack_unavailable, DashPackUi.windowText(it)) },
                selected = active?.pack?.id == inst.pack.id, dim = !today, end = more,
                click = if (today) ({ DashboardMode.setPack(ctx, inst.pack.id); render(root) }) else null,
            ))
        }
        list.add(LinearLayout(ctx).apply {
            addView(list.action(R.drawable.ic_line_plus, R.string.dash_pack_create) { DashEditorActivity.open(ctx) })
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(list.action(R.drawable.ic_line_import, R.string.dash_pack_import) { pickPack.launch(arrayOf("*/*")) })
        })
        val tile = list.icon(R.drawable.ic_line_grid, list.accent, 40).apply {
            setPadding(list.dp(8), list.dp(8), list.dp(8), list.dp(8)); background = list.rounded(RideColors.of(ctx, R.color.surface), 10)
        }
        list.add(list.row(getString(R.string.gallery_title), getString(R.string.style_gallery_note), start = tile, end = list.icon(R.drawable.ic_line_chevron, list.secondary, 20)) { DashGalleryActivity.open(ctx) }, indent = 66)
        list.note(if (packs.isEmpty()) R.string.dash_packs_hint else R.string.style_packs_note)
    }

    /** Edit, Share and Delete of one of the rider's designs, in use or not. */
    private fun options(at: View, root: View, inst: DashPackStore.Installed) {
        val ctx = requireContext()
        PopupMenu(ctx, at, Gravity.END).apply {
            menu.add(0, 1, 0, R.string.dash_pack_edit); menu.add(0, 2, 1, R.string.dash_pack_share); menu.add(0, 3, 2, R.string.dash_pack_delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> DashEditorActivity.open(ctx, inst.pack.id)
                    2 -> DashPackUi.share(ctx, inst)
                    else -> MaterialAlertDialogBuilder(ctx)
                        .setMessage(getString(R.string.dash_pack_delete_confirm, DashPackUi.name(ctx, inst)))
                        .setPositiveButton(R.string.dash_pack_delete) { _, _ ->
                            if (DashboardMode.packId(ctx) == inst.pack.id) DashboardMode.setDesign(ctx, DashboardMode.design(ctx))   // back to the built-in design
                            DashPackStore.delete(ctx, inst.pack.id)
                            DashboardMode.packsChanged()
                            render(root)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                true
            }
        }.show()
    }

    /** The designs of the app: ours that come as packs first, then the built-in ones (none is ticked while a pack is in use). */
    private fun layouts(list: RideList, root: View, active: DashPackStore.Installed?) {
        val ctx = requireContext()
        layoutTitle = list.caption(R.string.style_layout)
        for (inst in DashOwnPacks.offered(ctx)) list.add(list.row(DashPackUi.name(ctx, inst), selected = active?.pack?.id == inst.pack.id) {
            DashboardMode.setPack(ctx, inst.pack.id); render(root)
        })
        for (r in DashStyleRows.rows(DashboardMode.Design.entries, DashboardMode.design(ctx))) list.add(list.row(designName(r.item), selected = r.selected && active == null) {
            DashboardMode.setDesign(ctx, r.item); render(root)
        })
    }

    /** Where the speed dial and the rev counter end, for this bike. */
    private fun scales(list: RideList, root: View) {
        val ctx = requireContext()
        val mi = Fmt.imperial(ctx)
        fun choice(title: Int, options: List<Int>, now: Int, text: (Int) -> String, set: (Int) -> Unit) {
            val value = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(list.words(text(now), 16f, list.accent, false)); addView(list.icon(R.drawable.ic_line_updown, list.accent, 20))
            }
            list.add(list.row(getString(title), end = value) {
                PopupMenu(ctx, value, Gravity.END).apply {
                    options.forEachIndexed { i, o -> menu.add(1, i, i, text(o)).isChecked = o == now }
                    menu.setGroupCheckable(1, true, true)
                    setOnMenuItemClickListener { set(options[it.itemId]); render(root); true }
                }.show()
            })
        }
        list.caption(R.string.controls_dash_scale)
        choice(R.string.controls_dash_scale_speed, DashboardMode.SPEED_MAX_OPTIONS, DashboardMode.speedMax(ctx), { "${FmtCore.speedScale(it, mi)} ${FmtCore.speedUnit(mi)}" }) { DashboardMode.setSpeedMax(ctx, it) }
        choice(R.string.controls_dash_scale_rpm, DashboardMode.RPM_MAX_OPTIONS, DashboardMode.rpmMax(ctx), { Fmt.rpm(it) }) { DashboardMode.setRpmMax(ctx, it) }
        list.note(R.string.style_scale_note)
    }

    private fun accents(list: RideList, root: View) {
        val ctx = requireContext()
        list.caption(R.string.controls_dash_accent)
        val row = LinearLayout(ctx).apply { setPadding(list.dp(8), list.dp(6), list.dp(8), list.dp(2)) }
        val current = DashboardMode.accent(ctx)
        // Same presets as the old accent dialog; 0 = the style's own colour.
        for (color in DashLayout.ACCENT_PRESETS) row.addView(android.widget.FrameLayout(ctx).apply {
            if (color == current) background = InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(list.dp(3), list.primary) }, list.dp(2))
            addView(ImageView(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (color == 0) list.accent else color) }
                if (color == 0) { setImageResource(R.drawable.ic_line_dash); imageTintList = ColorStateList.valueOf(RideColors.of(ctx, R.color.on_brand)); scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(list.dp(7), list.dp(7), list.dp(7), list.dp(7)) }
            }, android.widget.FrameLayout.LayoutParams(list.dp(34), list.dp(34), Gravity.CENTER))
            contentDescription = if (color == 0) getString(R.string.controls_dash_accent_style) else "#%06X".format(color and 0xFFFFFF)
            isSelected = color == current; isClickable = true; isFocusable = true
            setOnClickListener { DashboardMode.setAccent(ctx, color); render(root) }
        }, LinearLayout.LayoutParams(list.dp(48), list.dp(48)))
        list.add(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(row) })
            addView(list.words(getString(R.string.style_red_note), 13f, list.secondary, false).apply { setPadding(list.dp(14), 0, list.dp(14), list.dp(12)) })
        })
    }

    /** "Background": Original / Image…, and with a picture: Fill / Fit, the veil and Remove. */
    private fun background(list: RideList, root: View) {
        val ctx = requireContext()
        val image = DashboardMode.bgMode(ctx) == DashBackground.Mode.IMAGE
        list.caption(R.string.dash_bg_title)
        list.add(list.row(getString(R.string.dash_bg_original), selected = !image) { DashboardMode.clearBgImage(ctx); render(root) })
        list.add(list.row(getString(R.string.dash_bg_image), selected = image) {
            pickBackground.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        })
        if (image) {
            val fits = listOf(DashBackground.Fit.FILL to R.string.dash_bg_fill, DashBackground.Fit.FIT to R.string.dash_bg_fit)
            val strip = LinearLayout(ctx)
            list.segments(strip, fits.map { (f, text) -> getString(text) to (f == DashboardMode.bgFit(ctx)) }) { DashboardMode.setBgFit(ctx, fits[it].first); render(root) }
            strip.background = list.rounded(RideColors.of(ctx, R.color.surface), 10)
            list.add(LinearLayout(ctx).apply { setPadding(list.dp(14), list.dp(10), list.dp(14), list.dp(10)); addView(strip, LinearLayout.LayoutParams(-1, -2)) })
            var veil = DashboardMode.bgVeil(ctx)
            list.add(list.slider("", DashBackground.VEIL_MAX, veil, { getString(R.string.dash_bg_veil, DashBackground.clampVeil(it)) }, stop = { DashboardMode.setBgVeil(ctx, veil); drawPreview(ctx) }) { veil = it })
            list.add(list.row(getString(R.string.dash_bg_remove), color = list.danger) { DashboardMode.clearBgImage(ctx); render(root) })
        }
        list.note(R.string.dash_bg_hint)
    }

    // Sample values for the preview (like the iPhone app's sliders); they only change the picture, not the bike.
    private var sampleSpeed = 87.0
    private var sampleRpm = 6400.0
    private var sampleCoolant = 94.0
    private var sampleVolt = 14.1

    private fun testValues(list: RideList, root: View) {
        val ctx = requireContext()
        list.caption(R.string.style_test)
        fun slider(label: Int, min: Double, max: Double, step: Double, now: Double, unit: String, digits: Int, set: (Double) -> Unit) = list.add(
            list.slider(getString(label), ((max - min) / step).toInt(), Math.round((now - min) / step).toInt(), { Fmt.decimal(min + it * step, digits) + " " + unit }) { set(min + it * step); drawPreview(ctx) })
        slider(R.string.style_test_speed, 0.0, 240.0, 1.0, sampleSpeed, "km/h", 0) { sampleSpeed = it }
        slider(R.string.style_test_rpm, 0.0, 14000.0, 100.0, sampleRpm, "rpm", 0) { sampleRpm = it }
        slider(R.string.style_test_coolant, 40.0, 130.0, 1.0, sampleCoolant, "°C", 0) { sampleCoolant = it }
        slider(R.string.style_test_volts, 10.0, 15.0, 0.1, sampleVolt, "V", 1) { sampleVolt = it }
        list.add(list.row(getString(R.string.style_test_reset), color = list.accent) {
            sampleSpeed = 87.0; sampleRpm = 6400.0; sampleCoolant = 94.0; sampleVolt = 14.1
            render(root)
        })
        list.note(R.string.style_test_note)
    }

    /** Full height, so the pinned preview and the list below both fit. */
    override fun onStart() {
        super.onStart()
        (dialog as? com.google.android.material.bottomsheet.BottomSheetDialog)?.let { d ->
            d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { it.layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT }
            widen()
            d.behavior.skipCollapsed = true
            d.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private class PreviewJob(val design: DashboardMode.Design, val w: Int, val h: Int, val sample: DashboardMode.Sample)
    private val previews = NewestJob<PreviewJob>()

    /** Big preview, drawn off the UI thread, one at a time: only the last one asked for is drawn and shown. */
    private fun drawPreview(ctx: Context) {
        val design = DashboardMode.design(ctx)
        val (pw, ph) = DashboardMode.previewSize(ctx)
        // Never more than its share of the height, or the lists under it would not be seen.
        val room = resources.displayMetrics.heightPixels * 45 / 100
        previewView.maxHeight = if (TallLayout.isTall(pw, ph)) minOf((300 * resources.displayMetrics.density).toInt(), room) else room
        val key = DashStyleRows.previewKey(design.id, DashboardMode.isLight(ctx), DashboardMode.accent(ctx), pw, ph,
            DashboardMode.background(ctx).key() + "|" + DashboardMode.packKey(ctx) + "|${DashboardMode.speedMax(ctx)}|${DashboardMode.rpmMax(ctx)}|$sampleSpeed|$sampleRpm|$sampleCoolant|$sampleVolt")
        if (key == previewKey) return
        previewKey = key
        val app = ctx.applicationContext
        if (!previews.offer(PreviewJob(design, pw, ph, DashboardMode.Sample(sampleSpeed, sampleRpm, sampleCoolant, sampleVolt)))) return
        Thread({
            while (true) {
                val job = previews.take() ?: break
                val bmp = try { DashboardMode.preview(app, job.value.design, job.value.w, job.value.h, job.value.sample) } catch (_: Throwable) { null }
                activity?.runOnUiThread {
                    if (!isAdded || !previews.isLatest(job)) return@runOnUiThread
                    if (bmp != null) previewView.setImageBitmap(bmp) else previewKey = ""   // not drawn: the next change tries again
                }
            }
        }, "dash-style-preview").start()
    }

    /** Back from the editor: a design may have been saved (or deleted elsewhere). */
    override fun onResume() {
        super.onResume()
        rootView?.let { render(it) }
    }

    override fun onDestroyView() {
        rootView = null
        layoutTitle = null
        super.onDestroyView()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as? MainActivity)?.refreshDashCard()
        (activity as? DashHubActivity)?.show()
    }

    companion object {
        const val TAG = "dash_style_sheet"

        fun designLabelRes(design: DashboardMode.Design): Int = when (design) {
            DashboardMode.Design.SPORT -> R.string.dash_design_sport
            DashboardMode.Design.RACING -> R.string.dash_design_racing
            DashboardMode.Design.TOURING -> R.string.dash_design_touring
            DashboardMode.Design.CLEAN -> R.string.dash_design_clean
            DashboardMode.Design.PIT -> R.string.dash_design_pit
            DashboardMode.Design.CLASSIC -> R.string.dash_design_classic
            DashboardMode.Design.FOCUS -> R.string.dash_design_focus
            DashboardMode.Design.LED -> R.string.dash_design_led
            DashboardMode.Design.ANALOG -> R.string.dash_design_analog
            DashboardMode.Design.VFD -> R.string.dash_design_vfd
            DashboardMode.Design.MINIMAL -> R.string.dash_design_minimal
            DashboardMode.Design.COCKPIT -> R.string.dash_design_cockpit
            DashboardMode.Design.WINDOW -> R.string.dash_design_window
            DashboardMode.Design.MAP -> R.string.dash_design_map
        }
    }
}
