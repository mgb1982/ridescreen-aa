// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity

/** Takes the rider to an option found by the search: opens its screen, scrolls down to it and lights it up for a moment. */
internal object FeatureSpot {
    private class Wanted(val f: F, val text: String?, val at: Long)
    private var wanted: Wanted? = null
    private val main = Handler(Looper.getMainLooper())

    fun watch(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { arrived(a) }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    })

    /** Nothing is done for the rider but the entries of Help, which are an action each. */
    fun go(from: Activity, f: F) {
        LogBus.log("[FIND] ${f.id}")
        val text = if (f.row == 0) null else HubEntries.cleanTitle(FeatureMatch.plain(from.getString(f.row)))
        wanted = Wanted(f, text, SystemClock.elapsedRealtime())
        when (f.to) {
            To.HELP -> { wanted = null; HubHooks.helpItem = f.title; HubHooks.openHome(from); from.finish() }
            To.HOME -> { HubHooks.openHome(from); from.finish() }
            To.DASH -> HudViewActivity.start(from, openControls = f.id == "remote_pad")
            To.DASH_MAP -> {
                if (!GpxSession.active && !ConnectionState.phase.inUse) GpxSession.prepareFreeRide()
                HudViewActivity.startGpxPreview(from)
            }
            To.ALL_RIDES -> TripMapActivity.startAll(from)
            else -> f.to.screen?.let { c ->
                from.startActivity(Intent(from, c).apply {
                    if (f.section != null) putExtra(SettingsSection.EXTRA, f.section.key)
                    if (f.part != null) putExtra(MapPart.EXTRA, f.part.key)
                    if (f.to == To.STYLE) { putExtra(SettingsSection.EXTRA, SettingsSection.DASHBOARD.key); putExtra(ControlsActivity.EXTRA_OPEN_STYLE_PICKER, true) }
                    if (f.to == To.ROUTES && R.string.rt_options in f.path) putExtra(RoutesHubActivity.EXTRA_OPTIONS, true)
                    if (f.id == "search_destination") putExtra(RoutesHubActivity.EXTRA_FOCUS_SEARCH, true)
                })
            }
        }
    }

    private fun arrived(a: Activity) {
        val w = wanted ?: return
        if (SystemClock.elapsedRealtime() - w.at > 6_000) { wanted = null; return }
        if (w.f.to.screen?.isInstance(a) != true) return
        wanted = null
        if (w.f.view != 0 || w.text != null) look(a, w, SystemClock.elapsedRealtime() + 3_000)
    }

    /** Lists and sheets come a little after their screen. */
    private fun look(a: Activity, w: Wanted, until: Long) {
        if (a.isFinishing || a.isDestroyed) return
        val v = roots(a).firstNotNullOfOrNull { r ->
            (if (w.f.view != 0) r.findViewById<View>(w.f.view)?.takeIf { it.isShown } else null) ?: w.text?.let { t -> byText(r, t) }
        }
        if (v != null && v.width > 0) main.postDelayed({ if (v.isAttachedToWindow) light(v) }, 250)
        else if (SystemClock.elapsedRealtime() < until) main.postDelayed({ look(a, w, until) }, 120)
        else LogBus.log("[FIND] ${w.f.id}: not to be seen now")
    }

    /** What is on top comes first. */
    private fun roots(a: Activity): List<View> =
        (a as? FragmentActivity)?.supportFragmentManager?.fragments.orEmpty().mapNotNull { (it as? DialogFragment)?.dialog?.window?.decorView } + a.window.decorView

    private fun byText(v: View, t: String): View? {
        if (v.visibility != View.VISIBLE) return null
        if (v is TextView && v.isShown && HubEntries.cleanTitle(v.text.toString()).startsWith(t, ignoreCase = true)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) byText(v.getChildAt(i), t)?.let { return it }
        return null
    }

    private fun light(found: View) {
        val d = found.resources.displayMetrics.density
        // The whole row, not just its words or its switch.
        var v = found
        while (true) {
            val p = v.parent as? ViewGroup ?: break
            if (p is ScrollView || p is NestedScrollView || p is HorizontalScrollView || p.height > 150 * d || p.height == 0) break
            v = p
        }
        val room = v.rootView.height / 3
        v.requestRectangleOnScreen(Rect(0, -room, v.width, v.height + room), false)
        val mark = GradientDrawable().apply {
            cornerRadius = 14 * d
            setColor(0x33FFB21A)
            setStroke((3 * d).toInt(), 0xFFFFB21A.toInt())
            setBounds(0, 0, v.width, v.height)
        }
        v.overlay.add(mark)
        val t0 = SystemClock.uptimeMillis()
        fun step() {
            val t = SystemClock.uptimeMillis() - t0
            if (t >= LIT_MS || !v.isAttachedToWindow) { v.overlay.remove(mark); return }
            mark.setBounds(0, 0, v.width, v.height)
            mark.alpha = (255 * minOf(t / 200.0, (LIT_MS - t) / 500.0, 1.0)).toInt()
            v.postOnAnimation { step() }
        }
        step()
    }

    private const val LIT_MS = 2_400L
}
