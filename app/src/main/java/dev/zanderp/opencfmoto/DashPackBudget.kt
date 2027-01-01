// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Pure rules of [DashPackStore] (no Android types, so unit tests run them): how many pixels the pictures of a
 * design may add up to, when a failed picture is tried again, when old copies in cache/share go.
 */
internal object DashPackBudget {
    /**
     * Total decoded pixels of all the pictures of one design (4 bytes each once decoded: 24 M px = 96 MB).
     * The biggest design published so far adds up to 16.7 M px (sakura, 75 pictures), so every one of them still
     * imports with ~40 % to spare; 128 pictures of 2048 x 2048 (537 M px = 2 GB) no longer do.
     */
    const val MAX_TOTAL_PIXELS = 24_000_000L

    /** A zip that lists more entries than this (even before ignoring the junk the zip tools add) isn't read at all. */
    const val MAX_LISTED = DashPack.MAX_ENTRIES * 2

    fun withinBudget(sizes: List<Pair<Int, Int>>): Boolean {
        var total = 0L
        for ((w, h) in sizes) {
            total += w.toLong() * h.toLong()
            if (total > MAX_TOTAL_PIXELS) return false
        }
        return true
    }

    fun tooManyListed(count: Int) = count > MAX_LISTED

    /** A picture that failed to decode (low memory, a file read hiccup) is tried again after this long, not never. */
    const val RETRY_MS = 15_000L

    fun mayRetry(failedAt: Long?, now: Long): Boolean = failedAt == null || now - failedAt >= RETRY_MS || now < failedAt

    /** Whose pictures stay decoded, two designs at most: the one on the dash and, of [recent] (latest first), the last looked at. */
    fun keep(onDash: String?, recent: List<String>): List<String> =
        if (onDash == null) recent.take(2) else listOf(onDash) + recent.filter { it != onDash }.take(1)

    /** Copies in cache/share older than this go when another one is shared (the one just shared never does). */
    const val SHARE_KEEP_MS = 60L * 60 * 1000

    fun staleShare(lastModified: Long, now: Long, isJustShared: Boolean): Boolean =
        !isJustShared && now - lastModified > SHARE_KEEP_MS
}
