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
    }

    /** The map on the dash right now, or null when the map is not what is projected. */
    @Volatile var host: Host? = null
    val live: Boolean get() = host != null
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

    init {
        addView(faceView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(pane, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        faceView.visibility = View.GONE
    }

    override fun refresh() { post { apply() } }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { apply() }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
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

    /** The map back on the whole dash. */
    private fun fill() {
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
    }
}
