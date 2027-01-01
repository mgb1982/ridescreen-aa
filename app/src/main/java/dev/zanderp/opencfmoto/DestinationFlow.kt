// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * What happens to a destination typed or picked on the phone (moved out of MainActivity so the Routes tab and any
 * other screen share it):
 *  1) our own map is on the bike: the places found are chosen on the phone and the one picked goes to the dash map;
 *  2) Android Auto is live: resolve the place, then hand it to Google Maps / Waze;
 *  3) nothing projected: open the Map hub with the search.
 */
object DestinationFlow {
    /** Our own map is on the bike and listening: destinations go to it, not to Google Maps or Waze. */
    val ownMapOnBike: Boolean get() = GpxSession.active && DashRemote.isAvailable

    /** [onAccepted] runs when the text was taken (so the caller can clear its field). */
    fun go(activity: Activity, dest: String, onAccepted: () -> Unit = {}) {
        val text = dest.trim()
        if (text.isEmpty()) {
            Toast.makeText(activity, R.string.main_type_place, Toast.LENGTH_SHORT).show()
            return
        }
        // A link of Google Maps, Apple Maps or Waze pasted in the box: the Routes tab reads it.
        if (MapLink.token(text) != null) {
            onAccepted()
            RoutesHubActivity.openLink(activity, text)
            return
        }
        // Coordinates (e.g. Home kept from a search result) are a place already: no search.
        coords(text)?.let { (lat, lon) ->
            val name = (0 until SavedPlaces.COUNT).firstOrNull { SavedPlaces.query(activity, it).trim() == text }
                ?.let { SavedPlaces.name(activity, it) }?.takeIf { it.isNotBlank() } ?: text
            onAccepted()
            goPlace(activity, MapPlace(name, lat, lon))
            return
        }
        val aaLive = AaVideoBridge.pipeline != null
        if (ownMapOnBike) {
            onAccepted()
            DashDestination.pick(activity, text) { GpxActivity.startSearch(activity, text) }
            return
        }
        if (aaLive && !GpxSession.active) {
            onAccepted()
            NavApps.ensureChosen(activity) { sendToAndroidAuto(activity, text) }
            return
        }
        // Stale DashRemote with no map session: ignore and fall through.
        if (!aaLive && DashRemote.submit(text)) {
            onAccepted()
            Toast.makeText(activity, activity.getString(R.string.main_searching_dash, text), Toast.LENGTH_SHORT).show()
            return
        }
        GpxActivity.startSearch(activity, text)
    }

    /** Every live map drops the navigation; with none alive the session is simply ended. */
    fun clear() {
        if (!GpxNavSync.finishAll()) GpxSession.finishToFreeRide()
        ActiveRoute.clear()
    }

    /**
     * A place already chosen on the phone (a search result, or coordinates): our map on the bike takes it straight
     * away; with Android Auto live it goes to the chosen navigation app by its coordinates; otherwise the Map hub
     * opens with this one place listed, to start from there.
     */
    fun goPlace(activity: Activity, place: MapPlace) {
        val aaLive = AaVideoBridge.pipeline != null
        if (ownMapOnBike) {
            LogBus.log("[search] phone → dash: a picked place")
            if (!GpxNavSync.request(place)) GpxActivity.startPlace(activity, place)
            return
        }
        if (aaLive && !GpxSession.active) {
            NavApps.ensureChosen(activity) {
                LogBus.log("[search] AA: a place picked on the phone")
                NavLauncher.navigateLatLon(activity, place.lat, place.lon, place.name, RoutePlan.stopsTo(place), LogBus::log)
            }
            return
        }
        GpxActivity.startPlace(activity, place)
    }

    /**
     * A destination that comes without a screen to choose on (a handlebar button, the passenger's phone): our map on the
     * bike takes it. Coordinates go as they are; a text is looked up and the first place found is taken, as with Android
     * Auto. [name] is what the rider called it, if anything. False when our map is not on the bike: then it is for
     * Google Maps or Waze.
     */
    fun toOwnMap(context: Context, query: String, name: String = ""): Boolean {
        val text = query.trim()
        if (text.isEmpty() || !ownMapOnBike) return false
        val main = Handler(Looper.getMainLooper())
        fun send(place: MapPlace) = main.post {
            LogBus.log("[search] no screen → dash: a place")
            if (!GpxNavSync.request(place)) LogBus.log("[search] the dash map is not there any more")
        }
        placeOf(text, name)?.let { send(it); return true }
        LogBus.log("[search] no screen → dash: looking up a place (${text.length} letters)…")   // never the place: logs are shared
        val near = lastKnownLatLon(context)
        fun nothing() = main.post { Toast.makeText(context, R.string.ux_search_no_results_connection, Toast.LENGTH_LONG).show() }
        NominatimSearch.searchAsync(
            query = text, nearLat = near?.first, nearLon = near?.second,
            onResult = { places ->
                val best = places.firstOrNull()
                if (best != null) send(best.copy(name = name.ifBlank { best.name.ifBlank { text } })) else nothing()
            },
            onError = { nothing() },
            source = "no-screen",
        )
        return true
    }

    /** [text] when it is coordinates already (a saved place picked from a search), called [name] if it has one. */
    internal fun placeOf(text: String, name: String): MapPlace? =
        coords(text)?.let { (lat, lon) -> MapPlace(name.ifBlank { text }, lat, lon) }

    private val COORDS = Regex("""^\s*(-?\d{1,2}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)\s*$""")

    /** "lat,lon" with a dot as decimal mark, in range; null for anything else. */
    fun coords(text: String): Pair<Double, Double>? {
        val m = COORDS.matchEntire(text) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
    }

    /** Look up [dest] (location-biased when possible), then fire the navigation app with lat/lng. */
    fun sendToAndroidAuto(activity: Activity, dest: String) {
        Toast.makeText(activity, activity.getString(R.string.main_sent_aa, dest), Toast.LENGTH_SHORT).show()
        LogBus.log("[search] AA: looking up a place (${dest.length} letters)…")   // never the place: logs are shared
        val near = lastKnownLatLon(activity)
        NominatimSearch.searchAsync(
            query = dest, nearLat = near?.first, nearLon = near?.second,
            onResult = { places ->
                activity.runOnUiThread {
                    val best = places.firstOrNull()
                    if (best != null) {
                        val place = best.name.ifBlank { dest }
                        LogBus.log("[search] AA: resolved")
                        // By its coordinates: the name alone ("Calle Mayor 3") took Maps or Waze to another town.
                        if (!NavLauncher.navigateLatLon(activity, best.lat, best.lon, place, log = LogBus::log)) {
                            NavLauncher.navigate(activity, dest, LogBus::log)
                        }
                    } else {
                        LogBus.log("[search] AA: no geocode hit — free-text navigate")
                        NavLauncher.navigate(activity, dest, LogBus::log)
                    }
                }
            },
            onError = { err ->
                activity.runOnUiThread {
                    LogBus.log("[search] AA: geocode failed ($err) — free-text navigate")
                    NavLauncher.navigate(activity, dest, LogBus::log)
                }
            },
        )
    }

    fun lastKnownLatLon(ctx: Context): Pair<Double, Double>? = try {
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) null else {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (loc != null) loc.latitude to loc.longitude else null
        }
    } catch (_: Exception) { null }
}
