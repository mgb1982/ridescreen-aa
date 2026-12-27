// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/** Google Play updates its own build: nothing here looks for, downloads or offers an APK. The real one is in src/github. */
object UpdateChecker {
    data class Release(val version: String, val notes: String, val apkUrl: String?, val pageUrl: String) {
        val downloadUrl: String get() = apkUrl ?: pageUrl
    }

    @Suppress("UNUSED_PARAMETER")
    fun check(context: Context, manual: Boolean): Release? = null

    @Suppress("UNUSED_PARAMETER")
    fun skip(context: Context, version: String) {}
}
