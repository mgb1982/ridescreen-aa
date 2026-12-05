// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Which RFCOMM socket to try first for a classic-Bluetooth ELM327, and which paired device is the
 * adapter. Pure Kotlin, unit tested in ObdLinkPlanTest.
 *
 * Why: a Vlink user lost the pairing after the reader tried the "secure" socket first (hypothesis,
 * not reproduced). So the strategy that worked last time goes first, and adapters that pair without
 * a PIN start with "insecure", which needs no authentication.
 */
object ObdLinkPlan {
    enum class Strategy(val label: String) {
        SECURE("secure"), INSECURE("insecure"), CHANNEL1("channel 1");

        companion object {
            fun fromLabel(s: String?): Strategy? = entries.firstOrNull { it.label == s }
        }
    }

    private val DEFAULT = listOf(Strategy.SECURE, Strategy.INSECURE, Strategy.CHANNEL1)

    /**
     * Adapter families that pair with "just works" (no PIN). Assumption from the adapters' manuals,
     * not verified on every model: Vgate's vLinker / V-Link line.
     */
    private val PIN_FREE_HINTS = listOf("VLINK", "V-LINK", "VLINKER", "VGATE")

    fun looksPinFree(name: String?): Boolean {
        val n = name?.uppercase()?.replace(" ", "") ?: return false
        return PIN_FREE_HINTS.any { n.contains(it) }
    }

    /** Try order: the remembered strategy, then insecure if the adapter needs no PIN, then the rest. */
    fun order(remembered: Strategy?, pinFree: Boolean): List<Strategy> {
        val out = ArrayList<Strategy>(3)
        if (remembered != null) out += remembered
        if (pinFree && Strategy.INSECURE !in out) out += Strategy.INSECURE
        for (s in DEFAULT) if (s !in out) out += s
        return out
    }

    /**
     * The paired device to use: by its saved address first (a renamed adapter or a second one with the
     * same name still resolves), else by exact name. [T] is the device; [address]/[name] read it.
     */
    fun <T> pick(bonded: List<T>, savedAddress: String?, name: String?, address: (T) -> String?, nameOf: (T) -> String?): T? {
        if (!savedAddress.isNullOrBlank()) {
            bonded.firstOrNull { address(it).equals(savedAddress, ignoreCase = true) }?.let { return it }
        }
        if (name.isNullOrBlank()) return null
        return bonded.firstOrNull { nameOf(it) == name }
    }
}
