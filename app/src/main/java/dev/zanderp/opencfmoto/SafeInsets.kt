// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import android.app.Activity
import android.graphics.Rect
import androidx.core.view.WindowInsetsCompat

/**
 * System bars without `systemOverlays()`. AndroidX's `Type.systemBars()` includes system overlays,
 * which it maps to the platform's `WindowInsets.Type.systemOverlays()` when SDK_INT ≥ 34. Some ROMs
 * report API 34 on an Android 13 framework that lacks that method → NoSuchMethodError on the first
 * layout pass of every screen (20 Oct 2026: one phone, 26 crashes on launch with 2.2.1).
 */
object SafeInsets {
    val BARS: Int = WindowInsetsCompat.Type.statusBars() or
        WindowInsetsCompat.Type.navigationBars() or
        WindowInsetsCompat.Type.captionBar()

    /**
     * For screens with text fields: bars plus the on-screen keyboard. `getInsets` returns the per-side
     * maximum of the types, so the bottom is the keyboard OR the navigation bar, never the two added up.
     */
    val BARS_IME: Int = BARS or WindowInsetsCompat.Type.ime()

    /** The keyboard has just come up: bring the field being typed into view (a no-op outside a ScrollView). */
    fun revealFocused(a: Activity, insets: WindowInsetsCompat) {
        if (!insets.isVisible(WindowInsetsCompat.Type.ime())) return
        a.currentFocus?.let { f ->
            f.post { f.requestRectangleOnScreen(Rect(0, 0, f.width, f.height), false) }
        }
    }
}
