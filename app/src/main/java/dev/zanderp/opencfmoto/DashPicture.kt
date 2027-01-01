// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.graphics.Outline
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat

/**
 * The picture of the design in use, drawn with sample data so it is there with the bike off. A swipe over it changes the
 * design, and the dash with it if it is up. Home and the Dash tab have one each. [resize]: a portrait dash needs another box.
 */
internal class DashPicture(
    private val activity: AppCompatActivity, private val img: ImageView,
    private val resize: (tall: Boolean) -> Unit, private val onStep: () -> Unit,
) {
    private class Job(val design: DashboardMode.Design, val width: Int, val height: Int)

    private val jobs = NewestJob<Job>()
    private val slide = DashPreviewSlide(img)
    private var key = ""

    init {
        // Drawn at the dash's own size and shown at the full width of the card, with round corners.
        img.clipToOutline = true
        img.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 14 * activity.resources.displayMetrics.density)
        }
        swipe()
    }

    /** The name of the design in use. */
    fun name(): String {
        val pack = DashboardMode.activePack(activity)
        return pack?.let { DashPackUi.name(activity, it) } ?: activity.getString(DashStyleSheet.designLabelRes(DashboardMode.design(activity)))
    }

    /** Draws it again if anything it shows has changed. */
    fun refresh() {
        val c = activity
        val design = DashboardMode.design(c)
        val now = "${design.id}|${DashboardMode.isLight(c)}|${DashboardMode.accent(c)}|${DashboardMode.visibleFields(c).sorted()}|${DashboardMode.cardOrder(c)}|${DashPhone.adapterConfigured(c)}|${DashboardMode.background(c).key()}|${DashboardMode.packKey(c)}|${DashboardMode.previewSize(c)}|${MenuLayout.classic(c)}"
        if (now == key) return
        key = now
        val (w, h) = DashboardMode.previewSize(c)
        resize(TallLayout.isTall(w, h))
        draw(Job(design, w, h))
    }

    /** Off the main thread, one at a time: only the last design asked for is shown. */
    private fun draw(request: Job) {
        if (!jobs.offer(request)) return
        val app = activity.applicationContext
        Thread({
            while (true) {
                val job = jobs.take() ?: break
                val bmp = try { DashboardMode.preview(app, job.value.design, job.value.width, job.value.height) } catch (_: Throwable) { null }
                activity.runOnUiThread {
                    if (activity.isDestroyed || !jobs.isLatest(job)) return@runOnUiThread
                    if (bmp == null) key = ""   // not drawn: try again the next time the card is refreshed
                    slide.show(bmp)
                }
            }
        }, "dash-card-preview").start()
    }

    /** The next (1) or previous (-1) design, like the swipe in the Style sheet: saved at once, and on the dash if it is up. */
    private fun step(delta: Int) {
        if (!DashStyleChoices.step(activity, delta)) { slide.release(); return }
        slide.leave(delta)
        key = ""   // always draw: the old picture is on its way out
        refresh()
        onStep()
    }

    /**
     * The view keeps its own touch handling (the tap) and the page its scroll until the finger is clearly going sideways;
     * from then on the gesture is ours alone.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun swipe() {
        val swipe = SwipeGesture(slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat(), min = 40 * activity.resources.displayMetrics.density)
        img.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { swipe.down(e.rawX, e.rawY); false }
                MotionEvent.ACTION_MOVE -> {
                    if (swipe.move(e.rawX, e.rawY)) {
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        // It is no longer a tap: the view drops its pressed state and its click.
                        val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        v.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    if (swipe.horizontal) slide.drag(swipe.dx(e.rawX))
                    swipe.horizontal
                }
                MotionEvent.ACTION_UP -> {
                    val ours = swipe.horizontal
                    if (ours) {
                        v.parent.requestDisallowInterceptTouchEvent(false)
                        val delta = swipe.up(e.rawX, e.rawY)
                        if (delta != 0) step(delta) else slide.release()
                    }
                    ours
                }
                MotionEvent.ACTION_CANCEL -> {
                    val ours = swipe.horizontal
                    if (ours) slide.release()
                    ours
                }
                else -> swipe.horizontal
            }
        }
        ViewCompat.addAccessibilityAction(img, activity.getString(R.string.hn32_style_next)) { _, _ -> step(1); true }
        ViewCompat.addAccessibilityAction(img, activity.getString(R.string.hn32_style_prev)) { _, _ -> step(-1); true }
    }
}
