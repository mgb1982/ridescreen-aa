// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * The rider's dashboard on the dash while the RideScreen map (not Android Auto) is what is projected.
 * With Android Auto the dashboard is a GL layer of the compositor; the map has no compositor: it is a view
 * tree on a virtual display. So here the dashboard is one more view, under the map: a design with a "screen"
 * rectangle (the one Android Auto would fill) gets the map in it; a design without one covers the map, which
 * keeps running underneath (voice and route go on).
 */
object DashOnMap {
    interface Host {
        /** [DashboardMode.wanted] changed: show or hide the dashboard. Any thread. */
        fun refresh()
        /** Something happened in the group ride: say it over the map for a few seconds. Any thread. */
        fun notice(text: String)
        /** The crash alert over everything for [ms]; null takes it off at once. Any thread. */
        fun alert(ms: Long, build: ((Int, Int) -> Bitmap)?)
        /** "Lift-off" ([LiftOff]) over the map, or the map again. Any thread. */
        fun show(on: Boolean)
        /** Paint the next picture of it. Any thread. */
        fun showNext()
    }

    /** The map on the dash right now, or null when the map is not what is projected. */
    @Volatile var host: Host? = null
    val live: Boolean get() = host != null

    /** The map is in the rectangle of a design, not on the whole dash. */
    @Volatile var windowed = false

    /** How a design places the map: in its rectangle ([windowed]) or on the whole dash; null without a dashboard. */
    class Place(val windowed: Boolean, val cover: AaWindowLayout.Cover)
    @Volatile var place: Place? = null

    /** The map's screen puts its pieces again (main thread). */
    @Volatile var onPlace: (() -> Unit)? = null
}

/** The root of the map's presentation: the dashboard's face and, over it, the map pane. */
class DashOnMapLayer(context: Context, private val pane: View) : FrameLayout(context), DashOnMap.Host {
    private var face: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val whole = Rect()
    private var lastSig: String? = null
    private var lastAt = 0L
    private var slowLogged = false

    private val faceView = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val b = face ?: return
            whole.set(0, 0, width, height)
            canvas.drawBitmap(b, null, whole, paint)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!DashboardMode.wanted || !isAttachedToWindow) return
            val w = width
            val h = height
            if (w > 0 && h > 0) {
                val app = context.applicationContext
                // The whole dash is the map: there is no face to draw behind it.
                val whole = DashboardMode.fullMap(app)
                // With a face, the map goes where that face has its hole, and only when it is the one on show ([request]):
                // moved before, it was seen over the picture of the design just left (27 Dec 2026).
                if (whole) spot = spotNow(app, w, h)
                spot?.let { placePane(it) }
                val seen = if (whole) View.GONE else View.VISIBLE
                if (faceView.visibility != seen) faceView.visibility = seen
                showGroup(if (whole) GroupRide.dashText(context) else null, w, h)
                if (whole) { lastSig = null; postDelayed(this, WHOLE_TICK_MS); return }
                // 3.2 · the signature and the picture are made off the main thread (they read the phone's location,
                // the trip, the group and decode pictures); here only the next job is asked for, never two at once.
                if (!busy && !LiftOff.covers) {
                    busy = true
                    request(app, w, h, gen, lastSig, SystemClock.uptimeMillis() - lastAt >= FORCE_MS)
                }
            }
            postDelayed(this, TICK_MS)
        }
    }

    // ── off-main rendering with three buffers: the one on show, the one shown just before (the render thread of the
    // view may still read it) and the one being drawn. Only the latest frame counts: a result of an older
    // generation (stop, size change, dashboard off) is dropped.
    private val bufs = arrayOfNulls<Bitmap>(3)
    private var shownIdx = -1
    private var prevIdx = -1
    private var gen = 0
    private var busy = false
    private var exec: java.util.concurrent.ExecutorService? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun request(app: Context, w: Int, h: Int, g: Int, known: String?, force: Boolean) {
        val ex = exec ?: java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "dash-on-map") }.also { exec = it }
        val shown = shownIdx
        val prev = prevIdx
        try {
            ex.execute {
                var idx = -1
                var sig: String? = null
                var ms = 0L
                var at: Spot? = null
                try {
                    val s = DashboardMode.liveSignature(app)
                    if (force || known == null || s != known) {
                        val t0 = SystemClock.uptimeMillis()
                        at = spotNow(app, w, h)   // day and night may put the rectangle elsewhere
                        val src = DashboardMode.liveRender(app, w, h)
                        idx = (0..2).first { it != shown && it != prev }
                        var b = bufs[idx]
                        if (b == null || b.width != w || b.height != h) { b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); bufs[idx] = b }
                        b.eraseColor(0)
                        Canvas(b).drawBitmap(src, 0f, 0f, null)
                        sig = s
                        ms = SystemClock.uptimeMillis() - t0
                    }
                } catch (_: Exception) { idx = -1 } catch (_: OutOfMemoryError) { idx = -1 }
                val i = idx
                val s = sig
                val here = at
                main.post {
                    if (g != gen) return@post   // stopped or changed meanwhile: this frame is old
                    busy = false
                    if (i >= 0 && s != null) {
                        prevIdx = shownIdx
                        shownIdx = i
                        face = bufs[i]
                        if (ms > 60 && !slowLogged) { slowLogged = true; LogBus.log("[DASHBOARD] over the map: one picture took $ms ms to draw") }
                        lastSig = s
                        lastAt = SystemClock.uptimeMillis()
                        faceView.invalidate()
                        if (here != null) { spot = here; placePane(here) }
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { busy = false }
    }

    /** Nothing in flight counts any more; the thread ends. */
    private fun stopRendering() {
        gen++
        busy = false
        exec?.shutdownNow()
        exec = null
    }

    private val banner = android.widget.TextView(context).apply {
        setTextColor(android.graphics.Color.WHITE)
        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.archivo_extrabold)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = View.GONE
    }
    /** With the map on the whole dash: how many ride in the group and how far the last one is. */
    private val groupLine = android.widget.TextView(context).apply {
        setTextColor(android.graphics.Color.WHITE)
        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.archivo_extrabold)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    private fun showGroup(line: String?, w: Int, h: Int) {
        val card = pane.findViewById<View>(R.id.gpx_chip_safety)
        if (line == null) {
            if (groupLine.visibility != View.GONE) groupLine.visibility = View.GONE
            card?.translationY = 0f
            return
        }
        val k = minOf(w / DashPack.W, h / DashPack.H)
        if (groupLine.text.toString() != line) groupLine.text = line
        if (groupLine.visibility != View.VISIBLE) {
            groupLine.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 20f * k)
            groupLine.setPadding((14 * k).toInt(), (8 * k).toInt(), (14 * k).toInt(), (9 * k).toInt())
            groupLine.background = android.graphics.drawable.GradientDrawable().apply { setColor(0xE61B2430.toInt()); cornerRadius = 14f * k }
            val lp = groupLine.layoutParams as LayoutParams
            lp.gravity = Gravity.TOP or Gravity.END
            lp.topMargin = (8 * k).toInt()
            lp.rightMargin = (8 * k).toInt()
            groupLine.layoutParams = lp
            groupLine.visibility = View.VISIBLE
        }
        // The turn card grows from the left: next to it the line takes two rows.
        val turn = pane.findViewById<View>(R.id.gpx_hud)?.takeIf { it.visibility == View.VISIBLE }
        val room = (w - (turn?.right ?: 0) - 24 * k).toInt().coerceAtLeast((170 * k).toInt())
        if (groupLine.maxWidth != room) groupLine.maxWidth = room
        card?.translationY = groupLine.height + 8 * k   // a camera's warning goes under it
    }
    private val hideBanner = Runnable { banner.visibility = View.GONE }

    /** The whole dash, and no touch goes through it to the map. */
    private val alertView = android.widget.ImageView(context).apply {
        scaleType = android.widget.ImageView.ScaleType.FIT_XY
        isClickable = true
        visibility = View.GONE
    }
    /** Under the alert, over everything else; a touch ends it. */
    private val showView = LiftOffView(context, asked = true).apply { visibility = View.GONE; setOnClickListener { LiftOff.stop("touched") } }
    override fun showNext() { showView.postInvalidate(); post { rest() } }
    override fun show(on: Boolean) {
        post { showView.visibility = if (on) View.VISIBLE else View.GONE; if (on) showView.invalidate(); rest() }
    }
    /** Everything that "Lift-off" covers. While it does, none of it is painted (see [LiftOff.covers]). */
    private val under = FrameLayout(context)
    private fun rest() {
        val v = if (LiftOff.covers && showView.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
        if (under.visibility != v) under.visibility = v
    }

    private val hideAlert = Runnable { alertView.visibility = View.GONE; alertView.setImageDrawable(null) }

    override fun alert(ms: Long, build: ((Int, Int) -> Bitmap)?) {
        post {
            removeCallbacks(hideAlert)
            if (build == null) { hideAlert.run(); return@post }
            LiftOff.stop("crash alert")
            if (width <= 0 || height <= 0) return@post
            try {
                alertView.setImageBitmap(build(width, height))
                alertView.visibility = View.VISIBLE
            } catch (e: Exception) { LogBus.log("[CRASH] no alert over the map: $e") } catch (_: OutOfMemoryError) {}
            postDelayed(hideAlert, ms)
        }
    }

    /** Low on the left two thirds: clear of the corner the dash covers and of the turn card at the top. */
    override fun notice(text: String) {
        post {
            if (width <= 0 || height <= 0) return@post
            val k = minOf(width / DashPack.W, height / DashPack.H)
            banner.text = text
            banner.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30f * k)
            val side = (20 * k).toInt()
            banner.setPadding(side, (10 * k).toInt(), side, (12 * k).toInt())
            banner.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF101418.toInt()); cornerRadius = 14f * k; setStroke((2 * k).toInt().coerceAtLeast(1), 0xFFFFB21A.toInt())
            }
            val lp = banner.layoutParams as LayoutParams
            lp.gravity = Gravity.BOTTOM or Gravity.START
            lp.leftMargin = ((width - DashPack.W * k) / 2f + 24 * k).toInt()
            // Never over the limit, in the bottom right corner of the map (the speed is next to it when the map is the whole dash).
            val place = DashOnMap.place
            banner.maxWidth = when {
                place == null -> (620 * k).toInt()
                place.windowed -> (pane.right - lp.leftMargin - 72 * k).toInt().coerceAtLeast((220 * k).toInt())
                else -> (600 * k).toInt()
            }
            banner.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (if (place?.windowed == true) 24f else 30f) * k)
            lp.bottomMargin = ((height - DashPack.H * k) / 2f + (DashPack.H - 316f) * k).toInt()
            banner.layoutParams = lp
            banner.visibility = View.VISIBLE
            removeCallbacks(hideBanner)
            postDelayed(hideBanner, NOTICE_MS)
        }
    }

    init {
        under.addView(faceView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        under.addView(pane, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        under.addView(groupLine, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        under.addView(banner, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(under, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(showView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(alertView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        faceView.visibility = View.GONE
    }

    override fun refresh() { post { apply() } }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { apply() }
    }

    override fun onDetachedFromWindow() {
        DashOnMap.windowed = false
        DashOnMap.place = null
        removeCallbacks(tick)
        removeCallbacks(hideBanner)
        removeCallbacks(hideAlert)
        stopRendering()
        face = null
        bufs.fill(null)
        shownIdx = -1
        prevIdx = -1
        lastSig = null
        spot = null
        super.onDetachedFromWindow()
    }

    private fun apply() {
        removeCallbacks(tick)
        gen++   // a picture still being drawn is of the old state
        busy = false
        if (!DashboardMode.wanted) {
            faceView.visibility = View.GONE
            face = null
            lastSig = null
            spot = null
            showGroup(null, width, height)
            fill()
            return
        }
        lastSig = null
        tick.run()
    }

    /**
     * In a dashboard the map keeps what tells the rider something (turns, cameras, the limit) and loses the buttons and
     * the search, which covered half of it (seen on 15 Dec 2026). In a design's rectangle it also loses its speed: the
     * design has its own. [place] null: no dashboard, everything back.
     */
    private fun dress(place: DashOnMap.Place?) {
        val was = DashOnMap.place
        DashOnMap.place = place
        DashOnMap.windowed = place?.windowed == true
        val away = if (place != null) 100_000f else 0f
        for (id in intArrayOf(R.id.gpx_search_pill, R.id.gpx_quick_bar)) pane.findViewById<View>(id)?.translationX = away
        (pane.findViewById<View>(R.id.gpx_chip_speed)?.parent as? View)?.visibility = if (place?.windowed == true) View.GONE else View.VISIBLE
        if (was?.windowed != place?.windowed || was?.cover?.left != place?.cover?.left || was?.cover?.right != place?.cover?.right) {
            DashOnMap.onPlace?.invoke()
        }
    }

    /** The map back on the whole dash. */
    private fun fill() {
        dress(null)
        pane.visibility = View.VISIBLE
        val lp = pane.layoutParams as LayoutParams
        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT || lp.height != ViewGroup.LayoutParams.MATCH_PARENT ||
            lp.leftMargin != 0 || lp.topMargin != 0
        ) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            lp.leftMargin = 0
            lp.topMargin = 0
            pane.layoutParams = lp
        }
    }

    /** Where a design has the map: its rectangle, or null when it has none. */
    private class Spot(val box: AaWindowLayout.Box?, val place: DashOnMap.Place?)
    /** The one of the face on show; null until the first face is ready (the map stays as it was). Main thread. */
    private var spot: Spot? = null

    /** The one of the design in use now. Any thread. */
    private fun spotNow(app: Context, w: Int, h: Int): Spot {
        if (!DashboardMode.aaWindow(app)) return Spot(null, null)
        val box = AaWindowLayout.active(w, h)
        return Spot(box, DashOnMap.Place(windowed = !DashboardMode.fullMap(app), cover = AaWindowLayout.cover(box, w, h)))
    }

    /** The map in the design's rectangle, or out of sight when the design has none. */
    private fun placePane(at: Spot) {
        val box = at.box
        if (box == null) {
            if (pane.visibility != View.INVISIBLE) pane.visibility = View.INVISIBLE
            return
        }
        dress(at.place)
        if (pane.visibility != View.VISIBLE) pane.visibility = View.VISIBLE
        val lp = pane.layoutParams as LayoutParams
        if (lp.width != box.w || lp.height != box.h || lp.leftMargin != box.x || lp.topMargin != box.y) {
            lp.gravity = Gravity.TOP or Gravity.START
            lp.width = box.w
            lp.height = box.h
            lp.leftMargin = box.x
            lp.topMargin = box.y
            pane.layoutParams = lp
        }
    }

    private companion object {
        /** As often as the compositor redraws the dashboard with Android Auto. */
        const val TICK_MS = 125L
        /** With the map on the whole dash only the line of the group changes. */
        const val WHOLE_TICK_MS = 1_000L
        const val FORCE_MS = 2_000L
        const val NOTICE_MS = 7_000L
    }
}
