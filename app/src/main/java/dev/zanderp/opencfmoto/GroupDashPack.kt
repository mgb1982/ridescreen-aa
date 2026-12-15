// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import java.io.File

/**
 * The design the dashboard takes while riding in a group: half map, half riders. It ships inside the app and is
 * installed like any other design the first time it is needed (so it also shows in the rider's list of designs).
 */
internal object GroupDashPack {
    const val ID = "grupo"
    private const val ASSET = "dashpacks/grupo.rsdash"
    /** Raise when the bundled design changes, so the copy already installed is replaced. */
    private const val BUNDLED_VERSION = 1
    @Volatile private var checked = false
    @Volatile private var busy = false

    /** The installed design, or null while it is not there yet (then the rider's own design stays). */
    fun installed(ctx: Context): DashPackStore.Installed? {
        val inst = DashPackStore.get(ctx, ID)
        if (inst == null || inst.pack.version < BUNDLED_VERSION) ensureAsync(ctx)
        return inst
    }

    fun ensureAsync(ctx: Context) {
        if (checked || busy) return
        busy = true
        val app = ctx.applicationContext
        Thread({
            try { ensure(app) } catch (e: Exception) { LogBus.log("[DASHPACK] group design not installed: $e") }
            checked = true; busy = false
        }, "group-dashpack").start()
    }

    private fun ensure(app: Context) {
        val have = DashPackStore.get(app, ID)
        if (have != null && have.pack.version >= BUNDLED_VERSION) return
        val tmp = File(app.cacheDir, "grupo.rsdash")
        app.assets.open(ASSET).use { inp -> tmp.outputStream().use { out -> inp.copyTo(out) } }
        when (val r = DashPackStore.importFile(app, tmp)) {
            is DashPackStore.Result.Ok -> LogBus.log("[DASHPACK] group design installed (v${r.installed.pack.version})")
            is DashPackStore.Result.Failed -> LogBus.log("[DASHPACK] group design refused: ${r.reason}")
        }
        tmp.delete()
    }
}
