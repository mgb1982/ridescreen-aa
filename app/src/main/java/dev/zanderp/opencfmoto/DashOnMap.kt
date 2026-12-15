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
    }

    /** The map on the dash right now, or null when the map is not what is projected. */
    @Volatile var host: Host? = null
    val live: Boolean get() = host != null

    /** The map is in the rectangle of a design, not on the whole dash. */
    @Volatile var windowed = false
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
                placePane(app, w, h)   // day and night may put the rectangle elsewhere
                val now = SystemClock.uptimeMillis()
                val sig = DashboardMode.liveSignature(app)
                if (sig != lastSig || now - lastAt >= FORCE_MS) {
                    val t0 = SystemClock.uptimeMillis()
                    face = try { DashboardMode.liveRender(app, w, h) } catch (_: Exception) { face }
                    val ms = SystemClock.uptimeMillis() - t0
                    if (ms > 60 && !slowLogged) { slowLogged = true; LogBus.log("[DASHBOARD] over the map: one picture took $ms ms to draw") }
                    lastSig = sig
                    lastAt = now
                    faceView.invalidate()
                }
            }
            postDelayed(this, TICK_MS)
        }
    }

    private val banner = android.widget.TextView(context).apply {
        setTextColor(android.graphics.Color.WHITE)
        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.archivo_extrabold)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = View.GONE
    }
    private val hideBanner = Runnable { banner.visibility = View.GONE }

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
                setColor(0xF0101418.toInt()); cornerRadius = 14f * k; setStroke((2 * k).toInt().coerceAtLeast(1), 0xFFFFB21A.toInt())
            }
            banner.maxWidth = (620 * k).toInt()
            val lp = banner.layoutParams as LayoutParams
            lp.gravity = Gravity.BOTTOM or Gravity.START
            lp.leftMargin = ((width - DashPack.W * k) / 2f + 24 * k).toInt()
            lp.bottomMargin = ((height - DashPack.H * k) / 2f + (DashPack.H - 316f) * k).toInt()
            banner.layoutParams = lp
            banner.visibility = View.VISIBLE
            removeCallbacks(hideBanner)
            postDelayed(hideBanner, NOTICE_MS)
        }
    }

    init {
        addView(faceView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(pane, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(banner, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        faceView.visibility = View.GONE
    }

    override fun refresh() { post { apply() } }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { apply() }
    }

    override fun onDetachedFromWindow() {
        DashOnMap.windowed = false
        removeCallbacks(tick)
        removeCallbacks(hideBanner)
        super.onDetachedFromWindow()
    }

    private fun apply() {
        removeCallbacks(tick)
        if (!DashboardMode.wanted) {
            faceView.visibility = View.GONE
            face = null
            lastSig = null
            fill()
            return
        }
        faceView.visibility = View.VISIBLE
        lastSig = null
        tick.run()
    }

    /**
     * In the design's rectangle the map keeps what tells the rider something (turns, cameras, the limit) and loses the
     * rest: buttons, search and a second speedometer covered half of it (seen on 15 Dec 2026).
     */
    private fun windowed(on: Boolean) {
        DashOnMap.windowed = on
        val away = if (on) 100_000f else 0f
        for (id in intArrayOf(R.id.gpx_search_pill, R.id.gpx_quick_bar)) pane.findViewById<View>(id)?.translationX = away
        (pane.findViewById<View>(R.id.gpx_chip_speed)?.parent as? View)?.visibility = if (on) View.GONE else View.VISIBLE
    }

    /** The map back on the whole dash. */
    private fun fill() {
        windowed(false)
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

    /** The map in the design's rectangle, or out of sight when the design has none. */
    private fun placePane(app: Context, w: Int, h: Int) {
        if (!DashboardMode.aaWindow(app)) {
            if (pane.visibility != View.INVISIBLE) pane.visibility = View.INVISIBLE
            return
        }
        val box = AaWindowLayout.active(w, h)
        windowed(true)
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
        const val FORCE_MS = 2_000L
        const val NOTICE_MS = 7_000L
    }
}
