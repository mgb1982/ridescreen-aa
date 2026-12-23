// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import kotlin.math.abs

/**
 * The dash preview of Home going from one design to the next: the old picture follows the finger and leaves, and the
 * new one comes in from the other side as soon as it is drawn. If another swipe comes meanwhile, nothing comes in
 * until the last picture is ready. View animations, so the phone's animation speed (also "off") applies. Main thread.
 */
internal class DashPreviewSlide(private val img: ImageView) {
    private enum class At { REST, LEAVING, AWAY, ARRIVING }

    private var at = At.REST
    private var dir = 1
    private var ready = false
    private var next: Bitmap? = null

    private val width: Float get() = img.width.coerceAtLeast(1).toFloat()

    fun drag(dx: Float) {
        if (at != At.REST) return
        img.animate().cancel()
        img.translationX = dx
        img.alpha = (1f - abs(dx) / width * 0.6f).coerceIn(0.4f, 1f)
    }

    /** The finger went up without changing the design. */
    fun release() {
        if (at != At.REST) return
        img.animate().translationX(0f).alpha(1f).setDuration(150).setInterpolator(DecelerateInterpolator()).start()
    }

    /** [direction] 1 = next (leaves to the left), -1 = previous. The new picture is given later to [show]. */
    fun leave(direction: Int) {
        dir = direction
        ready = false
        next = null
        if (at == At.LEAVING || at == At.AWAY) return
        at = At.LEAVING
        img.animate().cancel()
        img.animate().translationX(-dir * width).alpha(0f).setDuration(140).setInterpolator(AccelerateInterpolator())
            .withEndAction { at = At.AWAY; if (ready) arrive() }.start()
    }

    /** The picture of the design in use; null = it could not be drawn. */
    fun show(bmp: Bitmap?) {
        when (at) {
            At.REST, At.ARRIVING -> if (bmp != null) img.setImageBitmap(bmp)
            At.LEAVING -> { next = bmp; ready = true }
            At.AWAY -> { next = bmp; arrive() }
        }
    }

    private fun arrive() {
        // Not drawn: an empty frame, never the picture of the design that is no longer in use.
        img.setImageBitmap(next)
        next = null
        ready = false
        at = At.ARRIVING
        img.translationX = dir * width
        img.animate().translationX(0f).alpha(1f).setDuration(200).setInterpolator(DecelerateInterpolator())
            .withEndAction { at = At.REST }.start()
    }
}
