// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import java.io.File

/**
 * Our own designs that come with the app as packs, the same ones as in the iPhone app: listed with the built-in ones, not
 * with the rider's, and neither edited nor deleted. Their ids begin with "rs-" so that they never take the place of a
 * design the rider has with the same name.
 */
internal object DashOwnPacks {
    /** [id] is also the name of the file in the app. Raise [version] with the one inside when the design changes. */
    data class Entry(val id: String, val version: Int)

    /** In the order of the list. */
    val ALL = listOf(
        Entry("rs-de-fabrica", 1),
        Entry("rs-sprint", 1), Entry("rs-sprint-plus", 1),
        Entry("rs-correo-aereo", 1), Entry("rs-correo-aereo-plus", 1),
        Entry("rs-cronografo", 2), Entry("rs-carbono-gt", 2), Entry("rs-distrito-neon", 3), Entry("rs-arcade", 2),
    )

    fun isOwn(id: String): Boolean = ALL.any { it.id == id }

    /** The ones to put in place, given the versions that are there. The store is asked, not a saved mark. */
    fun missing(installed: Map<String, Int>): List<Entry> = ALL.filter { (installed[it.id] ?: 0) < it.version }

    /**
     * Ours, in the order of [ALL]. A portrait dash would show a wide design small and in the middle, so there only the ones
     * with a version for it are offered, and the one in use.
     */
    fun <T> offered(packs: List<T>, tallDash: Boolean, inUse: String?, id: (T) -> String, hasTall: (T) -> Boolean): List<T> =
        ALL.mapNotNull { e -> packs.firstOrNull { id(it) == e.id } }.filter { !tallDash || hasTall(it) || id(it) == inUse }

    fun offered(ctx: Context): List<DashPackStore.Installed> {
        val (w, h) = DashboardMode.previewSize(ctx)
        return offered(DashPackStore.list(ctx), TallLayout.isTall(w, h), DashboardMode.packId(ctx), { it.pack.id }, { it.pack.portrait != null })
    }

    /** What the rider imported or made. */
    fun imported(ctx: Context): List<DashPackStore.Installed> = DashPackStore.list(ctx).filterNot { isOwn(it.pack.id) }

    @Volatile private var busy = false

    /** Puts them in place, off the main thread; [then] on it, only if there was anything new. */
    fun ensureAsync(ctx: Context, then: (() -> Unit)? = null) {
        if (busy) return
        busy = true
        val app = ctx.applicationContext
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val n = try { ensure(app) } catch (e: Exception) { LogBus.log("[DASHPACK] own designs not installed: $e"); 0 }
            busy = false
            if (n > 0) {
                DashboardMode.packsChanged()
                if (then != null) android.os.Handler(android.os.Looper.getMainLooper()).post(then)
            }
        }, "own-dashpacks").start()
    }

    private fun ensure(app: Context): Int {
        var n = 0
        for (e in missing(DashPackStore.list(app).associate { it.pack.id to it.pack.version })) {
            val tmp = File(app.cacheDir, "${e.id}.rsdash")
            try {
                app.assets.open("dashpacks/${e.id}.rsdash").use { inp -> tmp.outputStream().use { out -> inp.copyTo(out) } }
                // Not kept as a file to share: it is in the app already.
                val r = DashPackStore.importFile(app, tmp, keepOriginal = false)
                if (r is DashPackStore.Result.Ok) n++
                else if (r is DashPackStore.Result.Failed) LogBus.log("[DASHPACK] own design ${e.id} refused: ${r.reason}")
            } finally { tmp.delete() }
        }
        return n
    }
}
