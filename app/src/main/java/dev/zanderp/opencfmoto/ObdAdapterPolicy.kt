// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * 3.1 · pure rules for finding the OBD adapter again after Android drops its pairing (a user's
 * Pixel 7a on Android 17 erased the bond of a Vlink clone and the reader never found it again).
 * Nothing here touches Bluetooth or storage, so it is unit tested; the adapter address only ever
 * goes through these functions as an argument and is never part of a returned text.
 */
internal object ObdAdapterPolicy {
    /** Where the adapter to connect to comes from. */
    enum class Pick { PAIRED_BY_NAME, SAVED_ADDRESS, NONE }

    const val LINK_SECURE = "secure"
    const val LINK_INSECURE = "insecure"
    const val LINK_CHANNEL_1 = "channel 1"

    /** Failed tries in a row on the saved address before the rider is told to pair again. */
    const val WARN_AFTER_FAILURES = 2

    private val MAC = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")

    fun isMac(s: String?): Boolean = s != null && MAC.matches(s.trim().uppercase())

    /** Paired by name first (as always), then the saved address, else nothing to connect to. */
    fun pick(pairedByName: Boolean, savedAddress: String?): Pick = when {
        pairedByName -> Pick.PAIRED_BY_NAME
        isMac(savedAddress) -> Pick.SAVED_ADDRESS
        else -> Pick.NONE
    }

    /**
     * Which RFCOMM links to try, in order. Without a bond only the links that need none make sense
     * (the secure one demands pairing); with a bond the one that worked last goes first.
     */
    fun linkOrder(last: String?, bonded: Boolean): List<String> {
        val all = if (bonded) listOf(LINK_SECURE, LINK_INSECURE, LINK_CHANNEL_1) else listOf(LINK_INSECURE, LINK_CHANNEL_1)
        return if (last != null && last in all) listOf(last) + all.filter { it != last } else all
    }

    /** Tell the rider (once per streak): nothing left to try, or the saved address failed [WARN_AFTER_FAILURES] times. */
    fun shouldWarn(pick: Pick, failuresInARow: Int, alreadyWarned: Boolean): Boolean = when {
        alreadyWarned -> false
        pick == Pick.NONE -> true
        pick == Pick.SAVED_ADDRESS -> failuresInARow >= WARN_AFTER_FAILURES
        else -> false
    }

    /** True when a good link to [address] with [link] differs from what is stored (avoids rewriting it every connection). */
    fun needsSave(savedName: String?, savedAddress: String?, savedLink: String?, name: String, address: String, link: String): Boolean =
        savedName != name || !address.equals(savedAddress, ignoreCase = true) || savedLink != link

    fun bondStateName(state: Int): String = when (state) {
        10 -> "NONE"
        11 -> "BONDING"
        12 -> "BONDED"
        else -> "state $state"
    }

    /** Log text for a bond change of the saved adapter; [reason] is -1 when the broadcast carried none. No address. */
    fun bondLine(previous: Int, now: Int, reason: Int): String =
        "saved adapter bond ${bondStateName(previous)} → ${bondStateName(now)} (reason $reason)"
}
