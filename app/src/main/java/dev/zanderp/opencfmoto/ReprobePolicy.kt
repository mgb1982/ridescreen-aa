// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** When the re-invite loop of [EasyConnProber] goes on, and when it has to say that the link is lost. */
internal object ReprobePolicy {
    /** [yunmo]: the picture already goes out over Yunmo, which has no sockets of the bike's to count in [live]. */
    fun goOn(running: Boolean, live: Int, yunmo: Boolean, attempts: Int, max: Int): Boolean =
        running && live == 0 && !yunmo && attempts < max

    /** The attempts ran out with nothing linked: the screen must not stay on "reconnecting". */
    fun gaveUp(running: Boolean, live: Int, yunmo: Boolean, attempts: Int, max: Int): Boolean =
        running && live == 0 && !yunmo && attempts >= max
}
