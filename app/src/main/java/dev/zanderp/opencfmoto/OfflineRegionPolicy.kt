// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

/** Pure decisions of [MapOfflineManager] (no MapLibre types, so they can be unit tested on the JVM). */
internal object OfflineRegionPolicy {
    /** No progress at all for this long = the download is dead (MapLibre retries transient errors by itself). */
    const val STALL_MS = 120_000L

    fun isStalled(now: Long, lastProgressAt: Long, stallMs: Long = STALL_MS): Boolean =
        now - lastProgressAt >= stallMs

    /** A region is an orphan when it is ours, its area is not registered and no download of that name is running. */
    fun isOrphanName(ours: Boolean, name: String, registry: Set<String>, inFlight: Set<String>): Boolean =
        ours && name !in registry && name !in inFlight
}
