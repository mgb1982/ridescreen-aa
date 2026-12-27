// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.net.Uri

/** Google Play installs the watch app itself: nothing is sent from the phone. The real one is in src/github. */
object WearUpdater {
    @Suppress("UNUSED_PARAMETER")
    fun showDialog(activity: Activity, pickFile: () -> Unit) {}

    @Suppress("UNUSED_PARAMETER")
    fun sendFromUri(activity: Activity, uri: Uri) {}
}
