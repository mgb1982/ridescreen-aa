// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * 3.1 · the last OBD adapter that linked well: name, Bluetooth address and the kind of RFCOMM link
 * that worked. Private to the app and left out of backups (obd_adapter.xml in the backup rules);
 * it is the rider's own adapter on this phone. The address is never logged or shown.
 */
internal object ObdAdapterStore {
    private const val FILE = "obd_adapter"
    private const val K_NAME = "name"
    private const val K_ADDR = "addr"
    private const val K_LINK = "link"
    private const val K_ZERO = "zero_speed"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun name(ctx: Context): String? = prefs(ctx).getString(K_NAME, null)

    /** The saved address, only if it belongs to the adapter [name] the rider has chosen now. */
    fun addressFor(ctx: Context, name: String): String? {
        val p = prefs(ctx)
        if (p.getString(K_NAME, null) != name) return null
        return p.getString(K_ADDR, null)?.takeIf { ObdAdapterPolicy.isMac(it) }
    }

    fun address(ctx: Context): String? = prefs(ctx).getString(K_ADDR, null)

    fun link(ctx: Context): String? = prefs(ctx).getString(K_LINK, null)

    /** Replaces whatever was saved (another adapter chosen) and skips the write when nothing changed. */
    fun save(ctx: Context, name: String, address: String, link: String): Boolean {
        val p = prefs(ctx)
        if (!ObdAdapterPolicy.isMac(address)) return false
        if (!ObdAdapterPolicy.needsSave(p.getString(K_NAME, null), p.getString(K_ADDR, null), p.getString(K_LINK, null), name, address, link)) return false
        p.edit().putString(K_NAME, name).putString(K_ADDR, address).putString(K_LINK, link).apply()
        return true
    }

    /** With this adapter the bike's speed was a 0 that never moved ([ObdZeroSpeed]). Goes with it: another adapter may be on another bike. */
    fun zeroSpeed(ctx: Context, name: String): Boolean =
        addressFor(ctx, name)?.let { it == prefs(ctx).getString(K_ZERO, null) } ?: false

    fun setZeroSpeed(ctx: Context, stuck: Boolean) {
        val p = prefs(ctx)
        p.edit().putString(K_ZERO, if (stuck) p.getString(K_ADDR, null) else null).apply()
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().clear().apply()
    }
}
