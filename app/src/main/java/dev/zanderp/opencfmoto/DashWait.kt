// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** When a dash that is linked but doesn't ask for the picture deserves a hint on the Home screen ([EasyConnProber]). */
internal object DashWait {
    /** Riders' logs, 229 links up to 25 Dec 2026: 95 % ask for the picture within 2 s; the slowest ordinary one took 5.7 s. */
    const val HINT_AFTER_MS = 8_000L

    /** [linkedForMs]: time linked with the control socket alone. [yunmo]: the picture goes out over Yunmo instead. */
    fun hintDue(linkedForMs: Long, yunmo: Boolean, phase: Phase): Boolean =
        linkedForMs >= HINT_AFTER_MS && !yunmo && (phase == Phase.PXC_CONNECTING || phase == Phase.RECONNECTING)
}
