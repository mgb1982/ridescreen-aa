// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import android.os.Handler
import android.os.Looper

/**
 * What is put off when Android Auto is started: calling it, calling it again and giving up after 18 s. They belong to
 * that attempt. Left running, the ones of an attempt already cancelled ended the next one, or called the map's
 * connection an Android Auto error.
 */
internal object AaStartTimers {
    private val h = Handler(Looper.getMainLooper())
    private val token = Any()

    fun later(ms: Long, what: () -> Unit) { h.postDelayed({ what() }, token, ms) }

    fun clear() = h.removeCallbacksAndMessages(token)
}
