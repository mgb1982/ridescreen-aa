// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

/**
 * Tracks whether an osmdroid MapView can still be touched.
 *
 * osmdroid 6.1.x calls MapView.onDetach() by itself when the view leaves its window
 * (destroy-on-detach is on by default). That clears the view's MapViewRepository, and any
 * later `Marker(map)` / `Polyline(map)` then dies inside osmdroid with
 * "MapView.getRepository() on a null object reference". The view cannot come back from that,
 * so once it is detached or destroyed every later update must be dropped.
 *
 * Pure Kotlin so the state rules can be unit tested.
 */
class MapViewGuard {
    @Volatile private var deadReason: String? = null

    /** True while the map has not been detached from its window nor destroyed. */
    val usable: Boolean get() = deadReason == null

    val reason: String? get() = deadReason

    /**
     * Marks the map as gone. Returns true only the first time, so the caller logs once.
     */
    fun markDead(why: String): Boolean {
        if (deadReason != null) return false
        deadReason = why
        return true
    }
}
