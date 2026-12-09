// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.os.Looper

/**
 * How long a frame request from the dash is kept open when there is no picture to send.
 *
 * The dash asks for one frame at a time and does not ask again after a request with no answer: it waits for its
 * own media time-out (about 9 s) and closes the link, which the rider sees as the QR screen.
 */
object PullWait {
    /** Each further wait for a picture (ms). */
    const val STEP_MS = 500L
    /** After the first 1.5 s: stay under the dash's ~9 s time-out, with room for the answer to travel. */
    const val MAX_EXTRA_MS = 6_000L

    fun keepWaiting(extraWaitedMs: Long): Boolean = extraWaitedMs < MAX_EXTRA_MS

    /** Where the main thread is right now: a map that stopped drawing is a main thread that is busy. */
    fun mainThreadNow(): String = try {
        Looper.getMainLooper().thread.stackTrace.take(6).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
    } catch (_: Exception) { "?" }
}
