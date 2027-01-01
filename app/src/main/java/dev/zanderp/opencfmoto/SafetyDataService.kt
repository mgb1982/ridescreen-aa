// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.io.File
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.Executor

/**
 * Owns the safety data the dash shows around the rider (cameras, average-speed sections, roads with limits).
 * Port of `SafetyDataService` of the iOS app, without the HERE incidents.
 *
 * One request at a time; an area of ~4 km is fetched, and again only when the rider nears its edge, the data
 * is old, or a backoff after a failure has passed; nothing is fetched while [active] is false or the rider's
 * switch is off. The speed limit is worked out locally on every fix from the roads of the area.
 *
 * Threads: no android.* here. [update], the setters, [active] and every callback run on the thread of
 * [deliver] (the caller's, normally the main one): the state is never touched from anywhere else. Network and
 * disk work goes to [executor] (one thread) and its results come back through [deliver]. With a direct executor
 * and `deliver = { it.run() }` everything is synchronous, which is how the tests drive it.
 * Build the real one with [SafetyDataAndroid.create].
 */
class SafetyDataService(
    private val prefs: SafetyPrefs,
    /** Where the last tile is kept (null: nothing is stored). */
    private val tileDirectory: File?,
    /** Where the downloaded country catalogues are kept (null: no catalogue). */
    private val catalogDirectory: File?,
    private val executor: Executor,
    /** Runs a block on the thread the callbacks must come on. */
    private val deliver: (Runnable) -> Unit,
    /** An area, for a rider in that country (ISO code, null while it is not known). */
    private val tileFetch: (box: OsmSpeedCameraProvider.BBox, country: String?) -> OsmSafetyTile,
    private val catalogFetch: (url: String, etag: String?) -> CameraCatalogResponse,
    /** ISO country code at a position, or null; blocking, called on [countryExecutor]. */
    private val countryLookup: (latitude: Double, longitude: Double) -> String?,
    private val countryExecutor: Executor = executor,
    /** Our own limits alone for an area, or null where the country has none; on [executor], like [tileFetch]. */
    private val limitFetch: (box: OsmSpeedCameraProvider.BBox, country: String) -> OsmSafetyTile? = { _, _ -> null },
    /** The cameras of an area alone, for a country without a catalogue; on [cameraExecutor]. */
    private val cameraFetch: ((box: OsmSpeedCameraProvider.BBox) -> OsmSafetyTile)? = null,
    private val cameraExecutor: Executor = executor,
    private val clock: () -> Double = SafetyClock::nowSeconds,
) {
    /** Lines for the app log; the "[SAFETY]" prefix is added here. */
    var log: (String) -> Unit = {}
    /** Cameras and sections to show: empty where the country does not allow them or the switch is off. */
    var onCameras: ((List<SpeedCamera>, List<SpeedSection>) -> Unit)? = null

    /**
     * True while the dash is receiving the picture. Off: no requests (a running one is dropped when it ends).
     * Like iOS, it starts false: set it to true when the projection starts.
     */
    var active = false
        set(value) {
            val old = field
            field = value
            if (old == value || value) return
            tileGeneration++
            tileInFlight = false
            // The average-speed section is kept: a dropped dash link is back in seconds and the rider is still in
            // it. Resetting it here restarted the average at the next entry (Ronda del Mig, 4 Dec 2026).
            // No more fixes to check the country with: take the cameras off until the next one.
            if (camerasAllowed) {
                camerasAllowed = false
                publishCameras()
            }
        }

    var tile: OsmSafetyTile? = null
        private set
    private val matcher = SpeedLimitMatcher()
    private val sectionTracker = SpeedSectionTracker()

    /** The line of the section the rider is in, or empty. */
    fun sectionPath(): List<SafetyPoint> = sectionTracker.activePath
    private var loggedSectionID: Long? = null
    private var lastProgress: SectionProgress? = null
    private val tileBackoff = SafetyBackoff()
    private var tileInFlight = false
    private var tileGeneration = 0
    /** The country whose own limits were last looked for (see [LimitCells.folder]). */
    private var limitsAskedFor: String? = null
    private val cameraBackoff = SafetyBackoff()
    private var camerasInFlight = false
    private val country = CameraCountryState(KnownCountryStore.load(prefs))
    private var lastCoordinate: SafetyPoint? = null
    /** Speed cameras and average-speed sections may be shown here (false until the country is known). */
    private var camerasAllowed = false
    /** True while the rider's "safety data off" switch has been applied (nothing shown, nothing downloaded). */
    private var switchedOff = false
    /** The country's catalogue (cameras and sections from ridescreen.app) and the part of it near the rider. */
    private var catalog: CameraCatalog? = null
    private class NearCatalog(val center: SafetyPoint, val cameras: List<SpeedCamera>, val sections: List<SpeedSection>)
    private var nearCatalog: NearCatalog? = null
    private var catalogBusy = false
    /** Country whose file on disk was already looked for this run (so a missing file is not read on every fix). */
    private var catalogDiskTried: String? = null
    private val catalogBackoff = SafetyBackoff()
    /** Sections the tracker follows: catalogue and tile together, as last published. */
    private var shownSections: List<SpeedSection> = emptyList()

    // --- The rider's settings (same keys as iOS), read live ------------------------------------------------

    /** The general switch: off means nothing is downloaded and nothing is used. */
    fun isEnabled(): Boolean = SafetySettings.isOn(prefs.getBoolean(SafetySettings.dataEnabledKey))

    fun tolerance(): SpeedLimitTolerance.Value =
        SpeedLimitTolerance.current(prefs.getDouble(SpeedLimitTolerance.percentKey), prefs.getDouble(SpeedLimitTolerance.minimumKey))

    fun voiceSlowDown(): Boolean = SafetySettings.isOn(prefs.getBoolean(SafetySettings.slowDownVoiceKey))

    fun voiceCameras(): Boolean = SafetySettings.isOn(prefs.getBoolean(SafetySettings.cameraVoiceKey))

    private fun say(text: String) = log("[SAFETY] $text")

    init {
        // Read off the main thread (a big city is a few MB); used right away, stale or not, until a fetch works.
        val dir = tileDirectory
        if (dir != null) {
            executor.execute {
                val started = System.nanoTime()
                val stored = SafetyTileStore.load(dir, clock())
                val ms = (System.nanoTime() - started) / 1_000_000
                deliver(Runnable { adoptStored(stored, ms) })
            }
        }
    }

    /**
     * Simplifying and indexing the roads of a tile is heavy: done on the executor, then swapped in on the caller's
     * thread in one step (the matcher keeps the previous roads meanwhile). A newer tile wins over a late answer.
     */
    private fun installWays(source: OsmSafetyTile) {
        executor.execute {
            val ready = matcher.prepare(source.ways)
            // By its roads: the cameras of the area may have come meanwhile, and that is another tile object.
            deliver(Runnable { if (tile?.ways === source.ways) matcher.install(ready) })
        }
    }

    private fun adoptStored(stored: OsmSafetyTile?, ms: Long) {
        if (tile != null || stored == null) return   // a fetch that already worked is newer
        tile = stored
        installWays(stored)
        say("cache loaded: ${stored.cameras.size} cameras, ${stored.sections.size} sections, ${stored.ways.size} ways (read in $ms ms)")
        if (isEnabled()) publishCameras()
    }

    /** The only way cameras and sections leave this service: empty where the country does not allow them. */
    private fun publishCameras() {
        val near = nearCatalog
        val merged = CameraCatalogPolicy.merge(
            tile?.cameras ?: emptyList(), tile?.sections ?: emptyList(),
            near?.cameras ?: emptyList(), near?.sections ?: emptyList(),
        )
        shownSections = if (camerasAllowed) merged.sections else emptyList()
        if (tile == null && nearCatalog == null) {
            if (!camerasAllowed) onCameras?.invoke(emptyList(), emptyList())
            return
        }
        onCameras?.invoke(if (camerasAllowed) merged.cameras else emptyList(), shownSections)
    }

    private fun applyCountry(at: SafetyPoint, now: Double = clock()) {
        val allowed = country.camerasAllowed(at.latitude, at.longitude, now)
        if (allowed == camerasAllowed) return
        camerasAllowed = allowed
        if (!allowed) sectionTracker.reset()
        publishCameras()
    }

    private fun refreshCountry(at: SafetyPoint, now: Double) {
        if (!country.beginRequest(at.latitude, at.longitude, now)) return
        countryExecutor.execute {
            val code = try { countryLookup(at.latitude, at.longitude) } catch (_: Exception) { null }
            deliver(Runnable { countryFinished(code, at) })
        }
    }

    private fun countryFinished(code: String?, at: SafetyPoint) {
        country.finishRequest(code, at.latitude, at.longitude, clock())
        val known = country.known
        if (code == null || known == null) return
        KnownCountryStore.save(known, prefs)
        val last = lastCoordinate
        if (active && !switchedOff && last != null) applyCountry(last)
    }

    /** The projection was stopped for good (not a dropped link): forget the section being followed. */
    fun endRide() {
        sectionTracker.reset()
        loggedSectionID = null
    }

    /** One line when an average-speed section starts and one when it ends, for the report. */
    private fun logSection(progress: SectionProgress?) {
        if (progress?.sectionID == loggedSectionID) {
            lastProgress = progress
            return
        }
        val last = lastProgress
        if (loggedSectionID != null && last != null) {
            val why = sectionTracker.lastEndReason ?: "stopped or switched off"
            say(String.format(Locale.ROOT, "section ended after %.0f m in %.0f s (%s)", last.distanceMeters, last.elapsedSeconds, why))
        }
        if (progress != null) say("section ${progress.sectionID} started")
        loggedSectionID = progress?.sectionID
        lastProgress = progress
    }

    /**
     * Call on every GPS fix: matches the road for the speed limit, follows an average-speed section, and starts
     * a fetch when the data is missing or old. Nothing happens while [active] is false.
     *
     * [speedKmh]: null when unknown (a negative value counts as unknown). [headingDegrees]: course of travel,
     * null when unknown (negative too). [accuracyMeters]: horizontal accuracy, null or <= 0 when unknown.
     */
    fun update(
        position: SafetyPoint,
        headingDegrees: Double?,
        speedKmh: Double?,
        accuracyMeters: Double? = null,
        now: Double = clock(),
        routeReaches: ((SafetyPoint) -> Boolean)? = null,
        estimated: Boolean = false,
    ): SafetyFixResult {
        if (!active) return SafetyFixResult()
        if (!applySwitch()) return SafetyFixResult()
        val speed = speedKmh?.takeIf { it >= 0 }
        val heading = headingDegrees?.takeIf { it >= 0 }
        val accuracy = accuracyMeters?.takeIf { it > 0 }
        lastCoordinate = position
        applyCountry(position, now)
        refreshCountry(position, now)
        val limit = matcher.match(position, heading, speed, accuracy, now)
        refreshCatalogIfNeeded(now)
        recenterCatalog(position)
        val section = sectionTracker.update(position, heading, speed, if (camerasAllowed) shownSections else emptyList(), now, routeReaches, estimated)
        logSection(section)
        startRefreshIfNeeded(position, heading, speed, now)
        lookAtTheCountrysLimits()
        fetchMissingCameras(now)
        return SafetyFixResult(limit, section)
    }

    /**
     * Reads the rider's "safety data" switch (live). Off: stops any download, clears what the dash shows and
     * returns false. Back on: shows what is already held. Returns true while the data is on.
     */
    private fun applySwitch(): Boolean {
        if (!isEnabled()) {
            if (!switchedOff) {
                switchedOff = true
                tileGeneration++
                tileInFlight = false
                matcher.reset()
                sectionTracker.reset()
                camerasAllowed = false
                onCameras?.invoke(emptyList(), emptyList())
                say("switched off in settings: nothing is downloaded")
            }
            return false
        }
        if (switchedOff) {
            switchedOff = false
            publishCameras()
            say("switched on again")
        }
        return true
    }

    // --- Country catalogue ---------------------------------------------------------------------------------

    /**
     * Loads the country's catalogue from disk and asks ridescreen.app for a newer one (at most once a day, one
     * request at a time, with a backoff). Only where cameras may be shown.
     */
    private fun refreshCatalogIfNeeded(now: Double) {
        if (!camerasAllowed || catalogBusy) return
        val code = country.known?.code?.uppercase(Locale.ROOT) ?: return
        val directory = catalogDirectory ?: return
        val url = CameraCatalogPolicy.url(code) ?: return
        val needsDisk = catalog?.country != code && catalogDiskTried != code
        val needsCheck = catalogBackoff.canAttempt(now) &&
            CameraCatalogPolicy.needsCheck(CameraCatalogStore.lastCheck(code, prefs), now)
        if (!needsDisk && !needsCheck) return
        catalogBusy = true
        if (needsDisk) catalogDiskTried = code
        if (needsDisk) {
            executor.execute {
                val stored = CameraCatalogStore.load(code, directory)
                deliver(
                    Runnable {
                        adoptCatalog(stored, code, "stored")
                        if (needsCheck) checkCatalog(code, url, directory) else catalogBusy = false
                    },
                )
            }
        } else {
            checkCatalog(code, url, directory)
        }
    }

    /** Asks the server for the catalogue (with the ETag, when the file it belongs to is loaded). */
    private fun checkCatalog(code: String, url: String, directory: File) {
        // The ETag only helps when the file it belongs to is on disk.
        val etag = if (catalog?.country == code) CameraCatalogStore.etag(code, prefs) else null
        executor.execute {
            var answer: Result<CameraCatalogResponse>
            var parsed: CameraCatalog? = null
            try {
                val response = catalogFetch(url, etag)
                answer = Result.success(response)
                if (response is CameraCatalogResponse.Fresh) {
                    parsed = try {
                        CameraCatalog.parse(response.data, code).also { CameraCatalogStore.save(response.data, code, directory) }
                    } catch (_: Exception) {
                        null
                    }
                }
            } catch (t: Throwable) {
                answer = Result.failure(t)
            }
            deliver(
                Runnable {
                    catalogAnswered(answer, parsed, code)
                    catalogBusy = false
                },
            )
        }
    }

    private fun catalogAnswered(result: Result<CameraCatalogResponse>, parsed: CameraCatalog?, code: String) {
        val error = result.exceptionOrNull()
        if (error != null) {
            catalogBackoff.failure(error, clock())
            say("catalogue $code: could not check (${describe(error)})")
            return
        }
        when (val response = result.getOrThrow()) {
            is CameraCatalogResponse.NotModified -> {
                catalogBackoff.success()
                CameraCatalogStore.setLastCheck(clock(), code, prefs)
                say("catalogue $code: up to date")
            }
            is CameraCatalogResponse.Missing -> {
                catalogBackoff.success()
                CameraCatalogStore.setLastCheck(clock(), code, prefs)
                say("catalogue $code: none for this country; only live OpenStreetMap data")
            }
            is CameraCatalogResponse.Fresh -> {
                if (parsed == null) {
                    catalogBackoff.failure(OsmError.Invalid(), clock())
                    say("catalogue $code: invalid file; keeping the previous one")
                    return
                }
                catalogBackoff.success()
                CameraCatalogStore.setEtag(response.etag, code, prefs)
                CameraCatalogStore.setLastCheck(clock(), code, prefs)
                catalog = null       // adopt the new one even though the country is the same
                adoptCatalog(parsed, code, "downloaded")
            }
        }
    }

    private fun adoptCatalog(new: CameraCatalog?, code: String, source: String) {
        if (new == null || new.country != code || !(catalog?.country != code || source == "downloaded")) return
        catalog = new
        nearCatalog = null
        val date = new.generatedAt?.let { Instant.ofEpochSecond(it.toLong()).atZone(ZoneOffset.UTC).toLocalDate().toString() } ?: "?"
        say("catalogue $code ($source): ${new.cameras.size} cameras, ${new.sections.size} sections, data of $date")
        lastCoordinate?.let { recenterCatalog(it) }
    }

    /** Hands the dash the catalogue cameras and sections around the rider, again after moving 2 km. */
    private fun recenterCatalog(at: SafetyPoint) {
        val current = catalog
        if (current == null || !camerasAllowed || country.known?.code?.uppercase(Locale.ROOT) != current.country) {
            if (nearCatalog != null) {
                nearCatalog = null
                publishCameras()
            }
            return
        }
        if (!CameraCatalogPolicy.needsRecenter(nearCatalog?.center, at)) return
        val near = current.near(at, CameraCatalogPolicy.nearRadiusMeters)
        nearCatalog = NearCatalog(at, near.cameras, near.sections)
        publishCameras()
    }

    // --- Tile ------------------------------------------------------------------------------------------------

    private fun startRefreshIfNeeded(at: SafetyPoint, heading: Double?, speedKmh: Double?, now: Double) {
        if (tileInFlight) return   // one request at a time
        val moving = (speedKmh ?: 0.0) > 3
        val needTile = tileBackoff.canAttempt(now) &&
            SafetyTilePolicy.needsRefetch(tile?.box, tile?.fetchedAt, at, now, moving)
        if (!needTile) return
        val box = SafetyTilePolicy.box(at, heading, speedKmh)
        tileGeneration++
        val generation = tileGeneration
        tileInFlight = true
        val code = country.known?.code
        limitsAskedFor = LimitCells.folder(code)
        executor.execute {
            val started = System.nanoTime()
            val result: Result<OsmSafetyTile> = try { Result.success(tileFetch(box, code)) } catch (t: Throwable) { Result.failure(t) }
            val ms = (System.nanoTime() - started) / 1_000_000
            deliver(Runnable { tileFinished(result, ms, generation) })
        }
    }

    private fun tileFinished(result: Result<OsmSafetyTile>, ms: Long, generation: Int) {
        // Switched off or stopped meanwhile (or a newer request replaced this one): the answer is of no use.
        if (generation != tileGeneration) return
        tileInFlight = false
        val merged = SafetyMerge.apply(tile, result)
        val error = merged.error
        if (error != null) {
            val now = clock()
            tileBackoff.failure(error, now)
            val wait = (tileBackoff.nextAttempt - now).toLong()
            say("tile failed (${describe(error)}) after $ms ms; next try in $wait s; keeping the previous data")
            return
        }
        tileBackoff.success()
        var fresh = merged.value ?: return
        val held = tile
        // Where there is no catalogue the cameras come later, from Overpass: until then, those of the area before.
        if (fresh.camerasMissing && held != null && !hasCatalogue()) fresh = fresh.copy(cameras = held.cameras, sections = held.sections)
        tile = fresh
        installWays(fresh)
        say("tile ok: ${fresh.cameras.size} cameras, ${fresh.sections.size} sections, ${fresh.ways.size} ways in $ms ms")
        publishCameras()
        val dir = tileDirectory
        if (dir != null) executor.execute { SafetyTileStore.save(fresh, dir) }
    }

    private fun hasCatalogue(): Boolean = catalog != null && catalog?.country == country.known?.code?.uppercase(Locale.ROOT)

    /**
     * The area may have been asked for before the country was known, or on the other side of a border: its own limits
     * are looked for once more when the country turns out to be another. Overpass is not asked again for this.
     */
    private fun lookAtTheCountrysLimits() {
        val held = tile
        val code = country.known?.code ?: return
        val folder = LimitCells.folder(code) ?: return   // Spain's are always looked at
        if (held == null || tileInFlight || folder == limitsAskedFor) return
        limitsAskedFor = folder
        executor.execute {
            val own = try { limitFetch(held.box, code) } catch (_: Exception) { null }
            if (own != null) deliver(Runnable {
                val now = tile
                if (now != null && now.ways === held.ways) {
                    val better = now.copy(ways = own.ways)
                    tile = better
                    installWays(better)
                    say("limits of $folder: ${own.ways.size} ways")
                }
            })
        }
    }

    /**
     * Our own cells bring the roads only. The cameras are the country's catalogue; where it has none, the ones of the
     * area are asked of Overpass, as they come with the roads where we have no cells.
     */
    private fun fetchMissingCameras(now: Double) {
        val fetch = cameraFetch ?: return
        val held = tile ?: return
        if (!held.camerasMissing || !camerasAllowed || camerasInFlight || catalogBusy || hasCatalogue() || !cameraBackoff.canAttempt(now)) return
        val code = country.known?.code ?: return
        if (CameraCatalogStore.lastCheck(code, prefs) == null) return   // it may have one: not answered yet
        camerasInFlight = true
        cameraExecutor.execute {
            val result = try { Result.success(fetch(held.box)) } catch (t: Throwable) { Result.failure(t) }
            deliver(Runnable { camerasFinished(result, held) })
        }
    }

    private fun camerasFinished(result: Result<OsmSafetyTile>, asked: OsmSafetyTile) {
        camerasInFlight = false
        val error = result.exceptionOrNull()
        if (error != null) {
            cameraBackoff.failure(error, clock())
            say("cameras of the area failed (${describe(error)}); keeping the ones before")
            return
        }
        cameraBackoff.success()
        val found = result.getOrThrow()
        val held = tile
        if (held == null || held.box != asked.box) return   // the rider is in another area already
        val whole = held.copy(cameras = found.cameras, sections = found.sections, camerasMissing = false)
        tile = whole
        say("cameras of the area: ${found.cameras.size}, ${found.sections.size} sections")
        if (!switchedOff) publishCameras()
        val dir = tileDirectory
        if (dir != null) executor.execute { SafetyTileStore.save(whole, dir) }
    }

    private fun describe(error: Throwable): String = when (error) {
        is OsmError.Http -> "HTTP ${error.code}"
        is OsmError.Runtime -> "Overpass runtime error"
        is OsmError.Invalid -> "invalid response"
        is SocketTimeoutException -> "timed out"
        else -> error.javaClass.simpleName
    }
}
