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
    /** 3.2 · the bundled design has its own portrait layout ([TallGroup]); one the rider imported with that id, no. */
    fun tall(inst: DashPackStore.Installed?, w: Int, h: Int): Boolean =
        inst != null && inst.pack.id == ID && inst.pack.version == BUNDLED_VERSION && TallLayout.isTall(w, h)

    private const val RETRY_MS = 30_000L
    @Volatile private var triedAt = 0L
    @Volatile private var busy = false

    /** The installed design, or null while it is not there yet (then the rider's own design stays). */
    fun installed(ctx: Context): DashPackStore.Installed? {
        val inst = DashPackStore.get(ctx, ID)
        if (inst == null || inst.pack.version < BUNDLED_VERSION) ensureAsync(ctx)
        return inst
    }

    fun ensureAsync(ctx: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (busy || (triedAt != 0L && now - triedAt < RETRY_MS)) return
        busy = true
        triedAt = now
        val app = ctx.applicationContext
        Thread({
            try { ensure(app) } catch (e: Exception) { LogBus.log("[DASHPACK] group design not installed: $e") }
            busy = false
        }, "group-dashpack").start()
    }

    private fun ensure(app: Context) {
        val have = DashPackStore.get(app, ID)
        if (have != null && have.pack.version >= BUNDLED_VERSION) return
        val tmp = File(app.cacheDir, "grupo.rsdash")
        app.assets.open(ASSET).use { inp -> tmp.outputStream().use { out -> inp.copyTo(out) } }
        when (val r = DashPackStore.importFile(app, tmp)) {
            is DashPackStore.Result.Ok -> {
                LogBus.log("[DASHPACK] group design installed (v${r.installed.pack.version})")
                android.os.Handler(android.os.Looper.getMainLooper()).post { DashboardMode.designChanged(app) }
            }
            is DashPackStore.Result.Failed -> LogBus.log("[DASHPACK] group design refused: ${r.reason}")
        }
        tmp.delete()
    }
}
