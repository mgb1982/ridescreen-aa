// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Invisible, in its own task: starting it makes the phone's display the top-focused one again, then
 * it finishes at once and whatever app was in front gets the focus back. Used by
 * [KeyboardAccessibilityService] after Android Auto opens a projection display, which pulls the
 * keyboard focus — and with it every external key — onto that display, out of the accessibility
 * key filter's reach.
 */
class FocusTrampolineActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val done = Runnable { close() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handler.postDelayed(done, 400)   // fallback if focus never arrives
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) close()
    }

    private fun close() {
        handler.removeCallbacks(done)
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
