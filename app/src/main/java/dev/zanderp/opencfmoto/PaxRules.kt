// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Pure checks for what a peer may tell us in passenger mode ([PaxLink]). */
internal object PaxRules {
    /**
     * A rider's "pair" message (id + shared secret) is taken only while this passenger phone is in the middle of a
     * pairing it started and confirmed (code accepted), from the very rider it confirmed, with a secret shaped
     * like the ones we make (48 hex characters; a range is allowed).
     */
    fun pairAccepted(pairingInProgress: Boolean, expectedId: String?, id: String, secret: String): Boolean =
        pairingInProgress && expectedId != null && id == expectedId &&
            id.length in 1..64 && secret.length in 16..128 && secret.all { it.isLetterOrDigit() }

    /** A saved-place slot a rider offers: only valid slot numbers become buttons. */
    fun placeSlotOk(slot: Int, count: Int): Boolean = slot in 0 until count
}
