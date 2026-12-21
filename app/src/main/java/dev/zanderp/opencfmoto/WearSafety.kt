// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONObject

/**
 * Speed cameras and the road limit for the watch (3.2, same fields as the Apple Watch): the map's safety pass
 * ([MapSafety]) leaves its latest answer here and the watch snapshot ([WearBridge]) reads it. Only what the map
 * already shows: cameras exist only where the country allows them and the rider has the feature on, so a country
 * without cameras simply never fills [cam].
 */
object WearSafety {
    /** Older than this, nothing is sent (the map stopped, or the rider left the projection). */
    private const val FRESH_MS = 6_000L

    @Volatile private var at = 0L
    @Volatile private var cam: String? = null
    @Volatile private var camM = 0
    @Volatile private var limit: Int? = null
    @Volatile private var over = false

    /** From [MapSafety]: the next camera ahead (kind tag, metres) or null, the road limit, and whether over it. */
    fun update(kindTag: String?, metres: Double?, limitKmh: Int?, overLimit: Boolean, nowMs: Long = System.currentTimeMillis()) {
        cam = kindTag
        camM = WearSafetyRules.roundTen(metres)
        limit = limitKmh?.takeIf { it > 0 }
        over = overLimit
        at = nowMs
    }

    fun clear() { at = 0L }

    /** Adds cam, camM, lim and over to the watch snapshot when fresh. */
    fun put(o: JSONObject, nowMs: Long = System.currentTimeMillis()) {
        if (nowMs - at > FRESH_MS) return
        cam?.let { o.put("cam", it).put("camM", camM) }
        limit?.let { o.put("lim", it) }
        if (over) o.put("over", true)
    }
}

/** Pure rules, shared with the JVM tests. */
object WearSafetyRules {
    /** Metres rounded to 10 (as the Apple Watch gets them); 0 for null or negative. */
    fun roundTen(m: Double?): Int = if (m == null || m.isNaN() || m <= 0.0) 0 else (Math.round(m / 10.0) * 10).toInt()
}
