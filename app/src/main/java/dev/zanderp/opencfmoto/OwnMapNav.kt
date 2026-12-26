// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * A destination on a phone where neither Google Maps nor Waze can take it: our own map does. On the dash when the map
 * is there; otherwise the Map hub opens with the place listed, ready to start.
 */
object OwnMapNav {
    /** This phone has no other navigation app to send a destination to. */
    fun needed(ctx: Context): Boolean = Edition.noGoogle || needed(
        onlyTheMap = SetupHelper.onlyTheMap(ctx),
        navAppInstalled = NavApps.installed(ctx, NavApps.GOOGLE_PKG) || NavApps.installed(ctx, NavApps.WAZE_PKG),
    )

    fun needed(onlyTheMap: Boolean, navAppInstalled: Boolean): Boolean = onlyTheMap && !navAppInstalled

    /** Main thread. */
    fun goPlace(ctx: Context, place: MapPlace, log: (String) -> Unit): Boolean {
        if (GpxSession.active && DashRemote.isAvailable && GpxNavSync.request(place)) {
            log("[NAV] → our own map, on the dash")
            return true
        }
        return open(ctx, GpxActivity.placeIntent(ctx, place), log)
    }

    /**
     * [text] from a button of the handlebar, where nothing can be picked from a list: coordinates go as they are, an
     * address goes to the first place found.
     */
    fun goText(ctx: Context, text: String, log: (String) -> Unit): Boolean {
        val dest = text.trim()
        val main = Handler(Looper.getMainLooper())
        DestinationFlow.coords(dest)?.let { (lat, lon) ->
            val place = MapPlace(DestinationFlow.savedName(ctx, dest) ?: dest, lat, lon)
            main.post { goPlace(ctx, place, log) }
            return true
        }
        val near = DestinationFlow.lastKnownLatLon(ctx)
        NominatimSearch.searchAsync(
            query = dest, nearLat = near?.first, nearLon = near?.second,
            onResult = { places ->
                main.post {
                    val best = places.firstOrNull()
                    if (best != null) goPlace(ctx, best, log) else open(ctx, GpxActivity.searchIntent(ctx, dest), log)
                }
            },
            onError = { err ->
                main.post {
                    log("[NAV] our own map: the search failed ($err)")
                    open(ctx, GpxActivity.searchIntent(ctx, dest), log)
                }
            },
        )
        return true
    }

    private fun open(ctx: Context, intent: Intent, log: (String) -> Unit): Boolean = try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        log("[NAV] → our own map, on the phone")
        true
    } catch (e: Exception) {
        log("[NAV] our own map did not open: ${e.javaClass.simpleName}")
        false
    }
}
