// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * The size Android says it is capturing, handed over to the virtual display (JVM-testable).
 *
 * Android 14+ says it on the main thread as soon as the display exists, often before the thread that asked for the display
 * has it in its hands. Said then, the size used to be lost for the rest of the session: the display stayed lying down with
 * an upright phone in it, and the dash showed a corner of the picture, tiny (27 Dec 2026, three takes out of four). Here it
 * is kept until there is a display to give it to.
 *
 * The surface that receives the picture must take the size before the display does, every time: Android lays the phone out
 * for the size the surface has when the display changes. The other way round gave the same corner, one take out of four.
 */
internal class CaptureSize(start: Pair<Int, Int>) {
    private var said = start
    private var given = start
    private var display: ((Int, Int) -> Unit)? = null

    /** Android says the capture is now [size]. False when that is what it already was. */
    @Synchronized
    fun say(size: Pair<Int, Int>): Boolean {
        if (size == said) return false
        said = size
        settle()
        return true
    }

    /** The display is there, with the size this started with: [resize] changes it, now if something was said meanwhile. */
    @Synchronized
    fun ready(resize: (Int, Int) -> Unit) {
        display = resize
        settle()
    }

    private fun settle() {
        val resize = display ?: return
        if (said == given) return
        given = said
        resize(said.first, said.second)
    }
}
