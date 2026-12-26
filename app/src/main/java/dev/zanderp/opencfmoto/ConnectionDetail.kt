// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * The text after the phase in [ConnectionState]. The bike's name stays from phase to phase; a [passing] one (what an
 * ERROR said, or "put the dash on its mirroring screen") goes with the next phase that brings no text of its own, so
 * it doesn't stick to "Connected".
 */
internal data class ConnectionDetail(
    val text: String = "",
    val passing: Boolean = false,
    /** [text] in English when it is in the rider's language. */
    val english: String = text,
) {
    fun next(phase: Phase, newText: String?, newPassing: Boolean, newEnglish: String? = newText): ConnectionDetail = when {
        newText != null -> ConnectionDetail(newText, newPassing || phase == Phase.ERROR, newEnglish ?: newText)
        phase == Phase.ERROR -> copy(passing = true)
        passing -> ConnectionDetail()
        else -> this
    }
}
