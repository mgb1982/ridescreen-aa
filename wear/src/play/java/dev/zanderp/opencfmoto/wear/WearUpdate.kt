// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import android.content.Context
import com.google.android.gms.wearable.ChannelClient

/** Google Play updates the watch app itself: nothing is received nor installed here. The real one is in src/github. */
object WearUpdate {
    const val PATH_APK = "/ocm/wearapk"

    @Suppress("UNUSED_PARAMETER")
    fun receive(ctx: Context, channel: ChannelClient.Channel) {}

    @Suppress("UNUSED_PARAMETER")
    fun onReceived(ctx: Context, complete: Boolean) {}
}
