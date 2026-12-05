// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

/**
 * Diagnostic only (368G green screen when the phone screen turns off, no data yet).
 * Pure helpers for the [GREEN] log lines written by [ScreenDiag]; unit tested in GreenDiagFormatTest.
 */
object GreenDiagFormat {
    /** Follow-up snapshots after a screen change, in ms: the green picture shows up some seconds later. */
    val FOLLOW_UPS_MS = longArrayOf(2_000L, 10_000L, 30_000L)

    /** "never" for a 0 timestamp, else the age like "850ms" or "12.3s". */
    fun age(nowMs: Long, atMs: Long): String {
        if (atMs <= 0L) return "never"
        val d = (nowMs - atMs).coerceAtLeast(0L)
        return if (d < 1_000L) "${d}ms" else "${d / 1000}.${(d % 1000) / 100}s"
    }

    /** held / free / none (lock never created). */
    fun lock(exists: Boolean, held: Boolean): String = when {
        !exists -> "none"
        held -> "held"
        else -> "free"
    }

    /** Keyframe bookkeeping: what was asked, what the encoder produced, what the dash actually got. */
    fun keyframes(
        nowMs: Long,
        requestedAt: Long, requestReason: String?,
        encodedAt: Long, servedAt: Long,
        awaitingKey: Boolean,
    ): String {
        val pending = requestedAt > 0L && encodedAt < requestedAt
        val unserved = encodedAt > 0L && servedAt < encodedAt
        return "key asked=${age(nowMs, requestedAt)}" + (requestReason?.let { "($it)" } ?: "") +
            " encoded=${age(nowMs, encodedAt)} served=${age(nowMs, servedAt)}" +
            (if (pending) " ASKED-NOT-ENCODED" else "") +
            (if (unserved) " ENCODED-NOT-SERVED" else "") +
            (if (awaitingKey) " dropping-P-until-key" else "")
    }
}
