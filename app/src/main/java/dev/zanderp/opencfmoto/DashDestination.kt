// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * A destination typed on the phone while the own map is on the dash: the places found are chosen here, on the phone
 * (on the dash they were a list the rider could not touch), and the one picked goes straight to the dash map.
 */
object DashDestination {
    fun pick(activity: Activity, query: String, noMap: () -> Unit = {}) {
        val dest = query.trim()
        if (dest.isEmpty()) return
        Toast.makeText(activity, activity.getString(R.string.main_searching_dash, dest), Toast.LENGTH_SHORT).show()
        val near = RideExtras.lastLocation(activity, 10 * 60_000L)
        NominatimSearch.searchAsync(
            query = dest, nearLat = near?.latitude, nearLon = near?.longitude,
            onResult = { places ->
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    val list = places.take(8)
                    if (list.isEmpty()) {
                        Toast.makeText(activity, R.string.ux_search_no_results_connection, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val labels = list.map { p -> if (p.subtitle.isBlank()) p.name else p.name + "\n" + p.subtitle }.toTypedArray()
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(dest)
                        .setItems(labels) { _, i ->
                            LogBus.log("[search] phone → dash: a place (${PrivateNames.letters(list[i].name)})")
                            if (!GpxNavSync.request(list[i])) noMap()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            },
            onError = {
                activity.runOnUiThread { Toast.makeText(activity, R.string.ux_search_no_results_connection, Toast.LENGTH_LONG).show() }
            },
        )
    }
}
