// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition

/**
 * Primary offline engine: downloads MapLibre vector tiles + style resources for a chosen area so
 * the phone dash renders the vector / 3D map with no connection. Each named area is stored as one
 * or more MapLibre offline regions (day and/or night style). osmdroid raster ([GpxOsmdroid]) is the
 * backup and covers the bike Presentation.
 */
object MapOfflineManager {
    /** Keep strong refs so observers aren't GC'd mid-download. */
    private val activeRegions = mutableListOf<OfflineRegion>()

    /** Names being downloaded (or finished but not yet registered by the caller): the orphan sweep skips them. */
    private val inFlightNames = mutableSetOf<String>()

    /** No progress at all for this long = the download is dead (MapLibre retries transient errors by itself). */
    private const val STALL_MS = OfflineRegionPolicy.STALL_MS
    private const val WATCHDOG_MS = 10_000L

    data class AreaSummary(
        val name: String,
        val regionCount: Int,
        val sizeBytes: Long,
    )

    private fun manager(ctx: Context): OfflineManager {
        MapLibre.getInstance(ctx.applicationContext)
        val m = OfflineManager.getInstance(ctx.applicationContext)
        // OpenFreeMap areas at z<=16 can exceed the default 6k tile cap.
        runCatching { m.setOfflineMapboxTileCountLimit(200_000L) }
        return m
    }

    private fun metadata(name: String, styleUrl: String, night: Boolean): ByteArray =
        JSONObject()
            .put(KEY_NAME, name)
            .put(KEY_STYLE, styleUrl)
            .put(KEY_NIGHT, night)
            .toString()
            .toByteArray(Charsets.UTF_8)

    private fun nameOf(region: OfflineRegion): String =
        runCatching {
            JSONObject(String(region.metadata, Charsets.UTF_8)).optString(KEY_NAME)
        }.getOrDefault("").ifBlank { "Area ${region.id}" }

    /**
     * Download [styles] (style URL + night flag) for [bounds] between the zoom range.
     * Progress is the aggregate 0..100 across all styles; [onDone] fires once all finish.
     *
     * On failure (stall, tile limit, create error) every region created by THIS attempt is stopped and deleted
     * before [onDone] fires, so nothing keeps downloading or taking space unlisted; regions of earlier good
     * downloads of the same area are left alone. Single resource errors (MapLibre reports them while it keeps
     * retrying by itself) don't abort: only [STALL_MS] without any progress does.
     * On success the name stays protected from the orphan sweep until the caller calls [endAttempt] (it still has
     * to register the area).
     */
    fun downloadArea(
        ctx: Context,
        name: String,
        bounds: LatLngBounds,
        minZoom: Double,
        maxZoom: Double,
        styles: List<Pair<String, Boolean>>,
        onProgress: (percent: Int, downloadedBytes: Long) -> Unit,
        onDone: (ok: Boolean, message: String) -> Unit,
    ) {
        if (styles.isEmpty()) {
            onDone(false, ctx.getString(R.string.gpx_offline_no_style))
            return
        }
        val mgr = manager(ctx)
        val pixelRatio = ctx.resources.displayMetrics.density
        var index = 0
        var totalBytes = 0L
        synchronized(inFlightNames) { inFlightNames.add(name) }
        val handler = Handler(Looper.getMainLooper())
        val created = mutableListOf<OfflineRegion>() // regions of this attempt only
        var finished = false
        var current: OfflineRegion? = null
        var lastProgressAt = SystemClock.elapsedRealtime()
        var lastCompleted = -1L
        var lastError: String? = null

        lateinit var watchdog: Runnable
        fun stopWatchdog() = handler.removeCallbacks(watchdog)

        fun failAttempt(message: String) {
            if (finished) return
            finished = true
            stopWatchdog()
            current?.let { runCatching { it.setObserver(null) } }
            current = null
            LogBus.log("[MAP] offline attempt failed: $name — $message (${created.size} region(s) to delete)")
            discardRegions(created.toList()) {
                activeRegions.removeAll(created.toSet())
                created.clear()
                synchronized(inFlightNames) { inFlightNames.remove(name) }
                onDone(false, message)
            }
        }

        watchdog = Runnable {
            if (finished) return@Runnable
            if (OfflineRegionPolicy.isStalled(SystemClock.elapsedRealtime(), lastProgressAt, STALL_MS)) {
                failAttempt("Offline download failed: no progress${lastError?.let { " ($it)" } ?: ""}")
            } else {
                handler.postDelayed(watchdog, WATCHDOG_MS)
            }
        }

        fun downloadNext() {
            if (finished) return
            if (index >= styles.size) {
                finished = true
                stopWatchdog()
                created.clear() // kept: the area is good now
                onDone(true, "Offline area \"$name\" ready")
                return
            }
            val (styleUrl, night) = styles[index]
            val def = OfflineTilePyramidRegionDefinition(
                styleUrl, bounds, minZoom, maxZoom, pixelRatio,
            )
            mgr.createOfflineRegion(
                def,
                metadata(name, styleUrl, night),
                object : OfflineManager.CreateOfflineRegionCallback {
                    override fun onCreate(region: OfflineRegion) {
                        if (finished) {
                            // Cancelled/failed while the region was being created.
                            discardRegions(listOf(region)) {}
                            return
                        }
                        created.add(region)
                        current = region
                        lastCompleted = -1L
                        lastProgressAt = SystemClock.elapsedRealtime()
                        activeRegions.add(region)
                        region.setObserver(object : OfflineRegion.OfflineRegionObserver {
                            /**
                             * MapLibre can queue "complete" twice a few ms apart (2.6.1 crash report): each
                             * one moved on to the next style, so the area "finished" several times and as
                             * many road downloads ran at once. A region ends once, whatever comes after.
                             */
                            private var ended = false

                            override fun onStatusChanged(status: OfflineRegionStatus) {
                                if (ended || finished) return
                                if (status.completedResourceCount != lastCompleted) {
                                    lastCompleted = status.completedResourceCount
                                    lastProgressAt = SystemClock.elapsedRealtime()
                                }
                                val req = status.requiredResourceCount.coerceAtLeast(1)
                                val done = status.completedResourceCount
                                // MapLibre often reports more than required mid-download; clamp.
                                val stylePct = (done * 100 / req).toInt().coerceIn(0, 100)
                                val overall =
                                    ((index * 100 + stylePct) / styles.size).coerceIn(0, 100)
                                onProgress(overall, totalBytes + status.completedResourceSize)
                                if (status.isComplete) {
                                    ended = true
                                    totalBytes += status.completedResourceSize
                                    region.setObserver(null)
                                    region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                    activeRegions.remove(region)
                                    LogBus.log(
                                        "[MAP] offline region done: $name " +
                                            "(${if (night) "night" else "day"}) " +
                                            "${status.completedResourceSize / 1024}KB",
                                    )
                                    index++
                                    downloadNext()
                                }
                            }

                            /**
                             * Reported per resource while MapLibre keeps going (CONNECTION / SERVER / RATE_LIMIT are
                             * retried by its file source; NOT_FOUND / OTHER are one missing resource). Not fatal on
                             * its own: only the stall watchdog gives up.
                             */
                            override fun onError(error: OfflineRegionError) {
                                if (ended || finished) return
                                lastError = "${error.reason}: ${error.message}"
                                LogBus.log("[MAP] offline region error (continuing): ${error.reason} ${error.message}")
                            }

                            override fun mapboxTileCountLimitExceeded(limit: Long) {
                                if (ended || finished) return
                                ended = true
                                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                failAttempt("Area too large (tile limit $limit). Pick a smaller area or lower detail.")
                            }
                        })
                        region.setDownloadState(OfflineRegion.STATE_ACTIVE)
                    }

                    override fun onError(error: String) {
                        LogBus.log("[MAP] offline create failed: $error")
                        failAttempt("Offline download failed: $error")
                    }
                },
            )
        }
        handler.postDelayed(watchdog, WATCHDOG_MS)
        downloadNext()
    }

    /** The caller is done with [name] (registered it or gave up): the orphan sweep may look at it again. */
    fun endAttempt(name: String) {
        synchronized(inFlightNames) { inFlightNames.remove(name) }
    }

    /** Stop and delete [regions] (one by one is fine: a handful at most); [done] runs when all answered. */
    private fun discardRegions(regions: List<OfflineRegion>, done: () -> Unit) {
        if (regions.isEmpty()) {
            done()
            return
        }
        var pending = regions.size
        for (r in regions) {
            runCatching {
                r.setObserver(null)
                r.setDownloadState(OfflineRegion.STATE_INACTIVE)
            }
            r.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() {
                    if (--pending == 0) done()
                }

                override fun onError(error: String) {
                    LogBus.log("[MAP] offline discard failed: $error")
                    if (--pending == 0) done()
                }
            })
        }
    }

    /** Our regions carry name + style in their metadata; anything else in the database isn't ours to touch. */
    private fun isOurs(region: OfflineRegion): Boolean = runCatching {
        val o = JSONObject(String(region.metadata, Charsets.UTF_8))
        o.optString(KEY_NAME).isNotBlank() && o.has(KEY_STYLE)
    }.getOrDefault(false)

    /**
     * Regions left by a failed attempt or by the app dying half way: ours, but neither in the registry nor being
     * downloaded now. The ones that never finished are deleted. A complete one is a good map the list lost sight of
     * (settings restored from an older backup, the app killed before writing it down): it goes back on the list.
     * [done] gets the regions that remain.
     */
    private fun sweepOrphans(ctx: Context, all: List<OfflineRegion>, done: (List<OfflineRegion>) -> Unit) {
        val registry = OfflineAreasStore.list(ctx).map { it.name }.toSet()
        val inFlight = synchronized(inFlightNames) { inFlightNames.toSet() }
        val activeIds = activeRegions.map { it.id }.toSet()
        val (orphans, keep) = all.partition {
            it.id !in activeIds && OfflineRegionPolicy.isOrphanName(isOurs(it), nameOf(it), registry, inFlight)
        }
        if (orphans.isEmpty()) {
            done(keep)
            return
        }
        val broken = mutableListOf<OfflineRegion>()
        val good = mutableListOf<OfflineRegion>()
        var pending = orphans.size
        fun answered() {
            if (--pending > 0) return
            good.groupBy { nameOf(it) }.forEach { (name, regions) -> register(ctx, name, regions.first()) }
            LogBus.log("[MAP] unlisted offline regions: ${good.size} complete (listed again), ${broken.size} unfinished (deleted)")
            discardRegions(broken) { done(keep + good) }
        }
        for (r in orphans) r.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
            override fun onStatus(status: OfflineRegionStatus?) {
                // No answer = not known to be broken: kept as it is.
                if (status != null) { if (status.isComplete) good += r else broken += r }
                answered()
            }

            override fun onError(error: String?) = answered()
        })
    }

    private fun register(ctx: Context, name: String, region: OfflineRegion) {
        val def = region.definition
        val b = def.bounds ?: return
        OfflineAreasStore.add(
            ctx,
            OfflineAreasStore.Area(
                name = name, north = b.latitudeNorth, south = b.latitudeSouth, east = b.longitudeEast, west = b.longitudeWest,
                zoomMax = def.maxZoom.toInt(), vector = true, raster = false, createdAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Aggregate downloaded regions by area name for the UI list. Also deletes orphan regions first. */
    fun listAreas(ctx: Context, onResult: (List<AreaSummary>) -> Unit) {
        val mgr = manager(ctx)
        mgr.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                sweepOrphans(ctx, offlineRegions?.toList() ?: emptyList()) { regions -> summarise(regions, onResult) }
            }

            override fun onError(error: String) {
                LogBus.log("[MAP] offline list failed: $error")
                onResult(emptyList())
            }
        })
    }

    private fun summarise(regions: List<OfflineRegion>, onResult: (List<AreaSummary>) -> Unit) {
        if (regions.isEmpty()) {
            onResult(emptyList())
            return
        }
        val byName = LinkedHashMap<String, IntArray>() // name -> [count]
        val sizes = LinkedHashMap<String, Long>()
        var pending = regions.size
        for (r in regions) {
            val n = nameOf(r)
            byName.getOrPut(n) { intArrayOf(0) }[0]++
            r.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                override fun onStatus(status: OfflineRegionStatus?) {
                    if (status != null) {
                        sizes[n] = (sizes[n] ?: 0L) + status.completedResourceSize
                    }
                    if (--pending == 0) emit(byName, sizes, onResult)
                }

                override fun onError(error: String?) {
                    if (--pending == 0) emit(byName, sizes, onResult)
                }
            })
        }
    }

    private fun emit(
        counts: Map<String, IntArray>,
        sizes: Map<String, Long>,
        onResult: (List<AreaSummary>) -> Unit,
    ) {
        onResult(
            counts.map { (name, c) ->
                AreaSummary(name, c[0], sizes[name] ?: 0L)
            },
        )
    }

    /** Delete every region belonging to a named area. */
    fun deleteArea(ctx: Context, name: String, onDone: (ok: Boolean) -> Unit) {
        val mgr = manager(ctx)
        mgr.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val match = offlineRegions?.filter { nameOf(it) == name } ?: emptyList()
                if (match.isEmpty()) {
                    onDone(true)
                    return
                }
                var pending = match.size
                var ok = true
                for (r in match) {
                    r.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                        override fun onDelete() {
                            if (--pending == 0) onDone(ok)
                        }

                        override fun onError(error: String) {
                            ok = false
                            LogBus.log("[MAP] offline delete failed: $error")
                            if (--pending == 0) onDone(ok)
                        }
                    })
                }
            }

            override fun onError(error: String) {
                onDone(false)
            }
        })
    }

    private const val KEY_NAME = "name"
    private const val KEY_STYLE = "style"
    private const val KEY_NIGHT = "night"
}
