// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.max

/**
 * After an impact, the longest stretch of stillness seen sample by sample (what the detector asks for) and with the
 * vibration averaged out over about a second. If the second is long and the first short, the engine is what keeps a
 * fallen bike from being recognised. It decides nothing: it is written in the log.
 */
internal class StillStats {
    private var rawSince = 0L
    private var smoothSince = 0L
    private var smooth = 0f
    private var ready = false
    var rawMs = 0L; private set
    var smoothMs = 0L; private set

    fun reset() { rawSince = 0L; smoothSince = 0L; smooth = 0f; ready = false; rawMs = 0L; smoothMs = 0L }

    /** [dev]: the sample's magnitude minus 1 g, in m/s². */
    fun add(now: Long, dev: Float, tolerance: Float) {
        smooth = if (ready) 0.98f * smooth + 0.02f * dev else dev
        ready = true
        if (abs(dev) < tolerance) { if (rawSince == 0L) rawSince = now; rawMs = max(rawMs, now - rawSince) } else rawSince = 0L
        if (abs(smooth) < tolerance) { if (smoothSince == 0L) smoothSince = now; smoothMs = max(smoothMs, now - smoothSince) } else smoothSince = 0L
    }

    fun text(): String = "still ${rawMs / 1000} s, without vibration ${smoothMs / 1000} s"
}
