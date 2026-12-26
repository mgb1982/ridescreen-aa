// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray

/**
 * What to do with a queued telemetry item after the server answered (or did not). An item the server rejects for
 * itself (413 too big, 400 malformed…) can never succeed: keeping it blocked the whole queue for months.
 */
internal object TelemetryQueueRules {
    enum class Outcome { SENT, DROP, KEEP }

    /** Items older than this are dropped without trying (the queue is a courtesy, not an archive). */
    const val MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000

    /** [code] null = no answer at all (network error, timeout). */
    fun classify(code: Int?): Outcome = when {
        code == null -> Outcome.KEEP
        code in 200..299 -> Outcome.SENT
        code == 408 || code == 429 -> Outcome.KEEP
        code in 400..499 -> Outcome.DROP
        else -> Outcome.KEEP   // 5xx and anything odd: try again later
    }

    fun isExpired(ts: Long, now: Long): Boolean = ts > 0L && now - ts > MAX_AGE_MS

    fun withoutPings(queue: JSONArray): JSONArray = keep(queue) { _, type -> type != "ping" }

    /** What is left of the queue from [first] on. */
    fun from(queue: JSONArray, first: Int): JSONArray = keep(queue) { i, _ -> i >= first }

    private fun keep(queue: JSONArray, which: (Int, String) -> Boolean): JSONArray {
        val out = JSONArray()
        for (i in 0 until queue.length()) queue.optJSONObject(i)?.let { if (which(i, it.optString("type"))) out.put(it) }
        return out
    }
}
