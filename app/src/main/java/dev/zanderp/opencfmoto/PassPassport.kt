// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.Locale

/**
 * The rider's mountain-pass passport: one stamp per pass crossed by a saved trip (same catalogue and rules as the
 * iPhone app, see [PassLogic]). Stamps are earned from saved trips, never from live position: a trip is matched when
 * it is saved, and the trips saved before this version are matched once in the background (idempotent: a trip counts
 * once per pass, and a new catalogue version re-matches everything). The file lives in filesDir/pass-passport.json,
 * in the iPhone's layout.
 */
object PassPassport {
    private const val FILE = "pass-passport.json"
    private const val CATALOG_ASSET = "passes/passes.json"
    private const val CHANNEL = "passes"
    private const val NOTIF_ID = 4303
    private const val SAVE_EVERY = 20

    private val stateLock = Any()
    private val syncLock = Any()
    @Volatile private var index: PassIndex? = null
    private var stamps = HashMap<Long, PassStamp>()
    private var scanned = HashSet<String>()
    private var scannedVersion = 0
    private var loaded = false

    /** The bundled catalogue (parsed once; null if the asset is broken). */
    fun catalog(ctx: Context): PassIndex? {
        index?.let { return it }
        synchronized(stateLock) {
            index?.let { return it }
            index = try {
                ctx.applicationContext.assets.open(CATALOG_ASSET).use { PassLogic.parseCatalog(it.readBytes().toString(Charsets.UTF_8)) }
            } catch (e: Exception) {
                LogBus.log("[passes] catalogue failed: ${e.message}")
                null
            }
            return index
        }
    }

    /** Stamps earned so far (a snapshot). */
    fun stamps(ctx: Context): List<PassStamp> {
        synchronized(stateLock) { ensureLoaded(ctx) ; return stamps.values.toList() }
    }

    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = File(ctx.applicationContext.filesDir, FILE)
        val file = runCatching { if (f.exists()) PassLogic.decode(f.readText()) else null }.getOrNull() ?: return
        stamps = HashMap(file.stamps.associateBy { it.osmId })
        scanned = HashSet(file.scannedTripIds)
        scannedVersion = file.scannedCatalogVersion
    }

    private fun persist(ctx: Context) {
        val text = synchronized(stateLock) { PassLogic.encode(PassPassportFile(stamps.values.toList(), scanned, scannedVersion)) }
        runCatching {
            val dir = ctx.applicationContext.filesDir
            val tmp = File(dir, "$FILE.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(File(dir, FILE))) { File(dir, FILE).writeText(text); tmp.delete() }
        }.onFailure { LogBus.log("[passes] save failed: ${it.message}") }
    }

    /** Trips not matched yet with the current catalogue (for the progress line). */
    fun pendingCount(ctx: Context): Int = synchronized(stateLock) {
        ensureLoaded(ctx)
        val v = catalog(ctx)?.version ?: return 0
        val visible = TripStore.summaries(ctx).map { it.id to it.mergedFromIds }
        PassLogic.scanPlan(visible, if (scannedVersion != v) emptySet() else scanned).rides.size
    }

    /**
     * Matches the saved trips not yet matched, one at a time (never all the tracks in memory), saving every few.
     * Blocking: call it off the main thread. Returns the stamps created by this call, newest first.
     * [progress] gets (done, total) after each trip.
     */
    fun syncPending(ctx: Context, progress: ((Int, Int) -> Unit)? = null): List<PassStamp> {
        val app = ctx.applicationContext
        val idx = catalog(app) ?: return emptyList()
        synchronized(syncLock) {
            val fresh = ArrayList<Long>()
            val language = Locale.getDefault().language
            var reset = false
            synchronized(stateLock) {
                ensureLoaded(app)
                if (scannedVersion != idx.version) { scanned = HashSet(); scannedVersion = idx.version; reset = true }
            }
            if (reset) persist(app)
            val trips = TripStore.summaries(app)
            // A merged trip is matched through its originals (see [PassLogic.scanPlan]); the merged id is only marked.
            val plan = synchronized(stateLock) { PassLogic.scanPlan(trips.map { it.id to it.mergedFromIds }, scanned) }
            val todo = plan.rides
            var done = 0
            for (rideId in todo) {
                val full = try { TripStore.get(app, rideId) } catch (e: Exception) { null }
                if (full != null) {
                    val found = try { PassLogic.passes(full.points, idx) } catch (e: Exception) { LogBus.log("[passes] match failed: $e"); emptyList() }
                    synchronized(stateLock) {
                        for (p in found) if (PassLogic.stamp(stamps, p, full.id, full.start, language)) fresh += p.osmId
                    }
                }
                synchronized(stateLock) { scanned.add(rideId) }
                done++
                if (done % SAVE_EVERY == 0) persist(app)
                progress?.invoke(done, todo.size)
            }
            // Merged trips: mark them, and undo what the old rule counted twice (merged id + original on one stamp).
            val repaired = synchronized(stateLock) {
                scanned.addAll(plan.markScanned)
                trips.filter { it.mergedFromIds.isNotEmpty() }
                    .sumOf { PassLogic.dropMergedDuplicate(stamps, it.id, it.mergedFromIds) }
            }
            if (todo.isNotEmpty() || plan.markScanned.isNotEmpty() || repaired > 0) persist(app)
            return synchronized(stateLock) { fresh.mapNotNull { stamps[it] } }.sortedByDescending { it.elevation ?: 0 }
        }
    }

    /**
     * After a trip is saved: stamps its passes (and, the first time, the older trips) and announces the passes that
     * THIS trip stamped for the first time, like a new trophy. Trips matched only as old history announce nothing.
     * Blocking: call it from the save thread.
     */
    fun onTripSaved(ctx: Context, tripId: String) {
        val app = ctx.applicationContext
        try {
            val created = syncPending(app)
            // Only passes whose first crossing is this very trip (history matched in the same pass is old news).
            val start = TripStore.summaries(app).firstOrNull { it.id == tripId }?.start ?: return
            val mine = created.filter { it.tripIds.contains(tripId) && it.firstDate >= start }
            if (mine.isEmpty()) return
            LogBus.log("[PASSES] stamped: ${mine.joinToString { it.osmId.toString() }}")
            notify(app, mine)
        } catch (e: Exception) {
            LogBus.log("[PASSES] check failed: ${e.message}")
        }
    }

    private fun notify(ctx: Context, fresh: List<PassStamp>) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.pp_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val lines = fresh.map { s -> "⛰️ " + s.name + (s.elevation?.let { " · " + String.format(Locale.getDefault(), "%,d m", it) } ?: "") }
        val open = PendingIntent.getActivity(
            ctx, 7, Intent(ctx, PassportActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(ctx.getString(R.string.pp_stamped_title))
            .setContentText(lines.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        NoticeGate.post(ctx, nm, CHANNEL, NOTIF_ID, n)
    }
}
