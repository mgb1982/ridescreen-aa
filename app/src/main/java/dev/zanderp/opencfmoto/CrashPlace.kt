// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale

/** The place as written in the crash SMS (pure). */
internal object CrashPlace {
    /** From this age the message says how old the position is. */
    const val SAY_AGE_MS = 60_000L

    /** A map link plus the bare coordinates, which any rescue service can type in. [china]: the phone is on a mainland China network. */
    fun text(lat: Double, lon: Double, accuracyM: Int?, china: Boolean): String =
        link(lat, lon, china) + " · " + String.format(Locale.US, "%.6f, %.6f", lat, lon) + (accuracyM?.let { " (±$it m)" } ?: "")

    /** Google Maps does not open in mainland China: there, Amap, which takes longitude first and converts raw GPS by itself. */
    fun link(lat: Double, lon: Double, china: Boolean): String =
        if (china) String.format(Locale.US, "https://uri.amap.com/marker?position=%.6f,%.6f&coordinate=wgs84", lon, lat)
        else String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lon)

    /** Minutes to say in the message, or null while the position is as good as now. */
    fun ageMinutes(fixAt: Long, now: Long): Int? =
        (now - fixAt).takeIf { it >= SAY_AGE_MS }?.let { ((it + 30_000L) / 60_000L).toInt() }
}
