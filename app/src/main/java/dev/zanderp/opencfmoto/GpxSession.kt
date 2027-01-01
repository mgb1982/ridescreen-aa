// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.io.File

/**
 * Process-global state for the built-in map → bike path (Presentation / own-content
 * [VideoPipeline], not MediaProjection). Supports free ride, GPX track, and navigate-to place.
 */
object GpxSession {
    enum class Mode { FREE_RIDE, GPX, NAV_TO }

    @Volatile var active: Boolean = false
        private set

    @Volatile var mode: Mode = Mode.FREE_RIDE
        private set

    @Volatile var trackFile: File? = null
        private set

    /** The rider asked to ride the GPX the other way round. */
    @Volatile var gpxReversed: Boolean = false
        private set

    /**
     * A route received from the group, followed as it came (its line, its stops, its distances): there is no file
     * behind it. Null for a GPX of the rider's own.
     */
    @Volatile var sharedRoute: SharedRoute? = null
        private set
    /** Revision of [sharedRoute] in its group, to tell when the group has a newer one. */
    @Volatile var sharedRev: String? = null
        private set

    fun prepareShared(route: SharedRoute, rev: String?, displayName: String, overlays: List<MapPlace> = emptyList()) {
        ActiveRoute.clear()
        RoutePlan.clear()
        gpxReversed = false
        mode = Mode.GPX
        trackFile = null
        sharedRoute = route
        sharedRev = rev
        chosenAtMs = System.currentTimeMillis()
        trackName = displayName
        destination = null
        overlayPlaces = overlays
        navStartedAtMs = 0L
        active = true
    }

    @Volatile var trackName: String = ""
        private set
    /** What the map is doing, for the log: never where to. */
    val logName: String get() = "$mode (${PrivateNames.letters(trackName)})"

    /** Destination for NAV_TO (and optional marker while on a GPX). */
    @Volatile var destination: MapPlace? = null
        private set

    /** Favorites/markers snapshot to draw on the dash (copied at prepare time). */
    @Volatile var overlayPlaces: List<MapPlace> = emptyList()
        private set

    @Volatile private var touchTarget: View? = null

    /** Hub asked the map to build a there-and-back circuit once a destination is set. */
    @Volatile var pendingCircuit: Boolean = false

    /** Wall-clock when [prepareNavTo] / in-dash Go was last committed (0 = not navigating). */
    @Volatile var navStartedAtMs: Long = 0L
        private set

    /** When the route in use was chosen (0: none). */
    @Volatile private var chosenAtMs: Long = 0L

    /**
     * The rider has a GPX or a destination ready: connecting to the bike shows it. "Connect" began a free ride whatever there
     * was, and the route opened at home was gone at the first kilometre (ride of 31 Dec 2026). One of another day does not count.
     */
    val hasRoute: Boolean get() = active && mode != Mode.FREE_RIDE && System.currentTimeMillis() - chosenAtMs in 0..ROUTE_KEEP_MS

    /** Ridden to its end: the next time the bike is connected it starts without it. */
    fun routeRidden() { chosenAtMs = 0L }

    private const val ROUTE_KEEP_MS = 12 * 3_600_000L

    fun prepareFreeRide(overlays: List<MapPlace> = emptyList()) {
        ActiveRoute.clear()
        RoutePlan.clear()
        sharedRoute = null; sharedRev = null
        mode = Mode.FREE_RIDE
        trackFile = null
        trackName = "Free ride"
        destination = null
        overlayPlaces = overlays
        navStartedAtMs = 0L
        active = true
    }

    fun prepareGpx(file: File, displayName: String, overlays: List<MapPlace> = emptyList(), reversed: Boolean = false) {
        ActiveRoute.clear()
        RoutePlan.clear()
        gpxReversed = reversed
        sharedRoute = null; sharedRev = null
        mode = Mode.GPX
        chosenAtMs = System.currentTimeMillis()
        trackFile = file
        trackName = displayName
        destination = null
        overlayPlaces = overlays
        navStartedAtMs = 0L
        active = true
    }

    fun prepareNavTo(place: MapPlace, overlays: List<MapPlace> = emptyList()) {
        ActiveRoute.clear()
        RoutePlan.begin(place)
        sharedRoute = null; sharedRev = null
        mode = Mode.NAV_TO
        chosenAtMs = System.currentTimeMillis()
        trackFile = null
        trackName = place.name
        destination = place
        overlayPlaces = overlays
        navStartedAtMs = System.currentTimeMillis()
        active = true
    }

    fun clear() {
        ActiveRoute.clear()
        RoutePlan.clear()
        sharedRoute = null; sharedRev = null
        active = false
        mode = Mode.FREE_RIDE
        trackFile = null
        trackName = ""
        destination = null
        overlayPlaces = emptyList()
        navStartedAtMs = 0L
        touchTarget = null
        pendingCircuit = false
    }

    /** Finish navigation — drop route, keep map as free ride. */
    fun finishToFreeRide() {
        if (!active) return
        val overlays = overlayPlaces
        prepareFreeRide(overlays)
    }

    /**
     * Drop a leftover NAV_TO that isn't being projected anymore (app reopen / killed journey).
     * Keeps a live free-ride / GPX session intact.
     */
    fun abandonStaleNavigation(reason: String = "stale") {
        if (!active || mode != Mode.NAV_TO) return
        LogBus.log("[GPX] abandon NAV_TO (${PrivateNames.letters(destination?.name)}, $reason) → free ride")
        finishToFreeRide()
    }

    fun setTouchTarget(view: View?) {
        touchTarget = view
    }

    fun clearTouchTarget() {
        touchTarget = null
    }

    fun dispatchTouch(action: Int, canvasX: Int, canvasY: Int): Boolean {
        val target = touchTarget ?: return false
        val motion = when (action) {
            0 -> MotionEvent.ACTION_DOWN
            1 -> MotionEvent.ACTION_UP
            2 -> MotionEvent.ACTION_MOVE
            else -> return false
        }
        val x = canvasX.toFloat()
        val y = canvasY.toFloat()
        target.post {
            val t = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(t, t, motion, x, y, 0)
            try {
                target.dispatchTouchEvent(ev)
            } finally {
                ev.recycle()
            }
        }
        return true
    }
}
