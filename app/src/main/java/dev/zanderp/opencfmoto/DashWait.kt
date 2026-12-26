// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * What to do while a dash doesn't do its part, and when that deserves a hint on the Home screen ([EasyConnProber]). Three
 * waits had no end with a QJ 125 (channel 37501, 22-26 Dec 2026): linked without asking for the picture, taking the
 * greeting without ever calling back, and with its link closed for the first two minutes, when we stopped asking. The
 * screen said "waiting" for as long as the rider let it, and only stopping and connecting again helped.
 */
internal object DashWait {
    /** Riders' logs, 229 links up to 25 Dec 2026: 95 % ask for the picture within 2 s; the slowest ordinary one took 5.7 s. */
    const val HINT_AFTER_MS = 8_000L

    /** [linkedForMs]: time linked with the control socket alone. [yunmo]: the picture goes out over Yunmo instead. */
    fun hintDue(linkedForMs: Long, yunmo: Boolean, phase: Phase): Boolean =
        linkedForMs >= HINT_AFTER_MS && !yunmo && waitingFor(phase)

    /** It is the dash we are waiting for, and not the bike, Android Auto or the rider. */
    fun waitingFor(phase: Phase): Boolean = phase == Phase.PXC_CONNECTING || phase == Phase.RECONNECTING

    /** Riders' logs, 236 greetings taken: 95 % of the dashes call back within 0.8 s. */
    private const val CALL_BACK_MS = 5_000L
    private const val CALL_BACK_LATER_MS = 15_000L
    private const val QUICK_GREETINGS = 6

    /** How long a dash that has taken [greetings] of ours has to call back before it gets another one. */
    fun nextGreetingAfter(greetings: Int): Long = if (greetings <= QUICK_GREETINGS) CALL_BACK_MS else CALL_BACK_LATER_MS

    /** Twice greeted in vain: it isn't a lost call, it is the dash that isn't ready for us. */
    const val HINT_AFTER_GREETINGS = 2

    /** The rider has been told "up to a minute" (a 350E took 36 s). Past it, the dash is probably on another screen. */
    const val CLOSED_HINT_AFTER_MS = 60_000L
}
