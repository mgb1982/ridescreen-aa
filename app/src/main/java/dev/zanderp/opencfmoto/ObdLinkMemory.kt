// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * Per-adapter memory for the OBD link: the address of the live adapter and the RFCOMM strategy that
 * worked for each adapter. Stays on the phone: obd_link.xml is excluded from backups and transfers,
 * and the address is never written to the log.
 */
object ObdLinkMemory {
    private const val PREFS = "obd_link"
    private const val KEY_LIVE_ADDRESS = "live_adapter_address"
    private const val KEY_LIVE_NAME = "live_adapter_name"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Strategies are keyed by address when known, else by name. */
    private fun strategyKey(address: String?, name: String?): String? = when {
        !address.isNullOrBlank() -> "strategy@" + address.uppercase()
        !name.isNullOrBlank() -> "strategy#" + name
        else -> null
    }

    fun strategy(ctx: Context, address: String?, name: String?): ObdLinkPlan.Strategy? =
        strategyKey(address, name)?.let { ObdLinkPlan.Strategy.fromLabel(prefs(ctx).getString(it, null)) }

    fun rememberStrategy(ctx: Context, address: String?, name: String?, s: ObdLinkPlan.Strategy) {
        val key = strategyKey(address, name) ?: return
        prefs(ctx).edit().putString(key, s.label).apply()
    }

    /** Saved address of the live adapter, only if it was saved for [name] (the adapter chosen in settings). */
    fun liveAddress(ctx: Context, name: String): String? {
        val p = prefs(ctx)
        return p.getString(KEY_LIVE_ADDRESS, null)?.takeIf { p.getString(KEY_LIVE_NAME, null) == name }
    }

    fun rememberLiveAddress(ctx: Context, name: String, address: String?) {
        if (address.isNullOrBlank()) return
        prefs(ctx).edit().putString(KEY_LIVE_NAME, name).putString(KEY_LIVE_ADDRESS, address).apply()
    }
}
