// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.SystemClock

/**
 * Records a ride from the phone's GPS: live speed, distance, moving time, max speed, and the full
 * track for the map. One recorder is shared process-wide via [TripLogger] so Android Auto projection,
 * the built-in Map ([TripAutoLog]), and the [TripActivity] HUD never double-count the same ride.
 *
 * Auto-segmenting: if the bike sits still longer than [IDLE_SPLIT_MS], the current leg is finalised
 * and saved and a fresh one begins — so parking mid-journey splits into sensible separate trips.
 * A leg is only saved if it covers at least [MIN_SAVE_DISTANCE_M] over [MIN_SAVE_TIME_MS] of motion,
 * filtering out GPS jitter while stopped.
 */
class TripRecorder(private val appContext: Context) : LocationListener {

    data class Stats(
        val recording: Boolean,
        val speedKmh: Int,
        val distanceMeters: Double,
        val movingTimeMs: Long,
        val maxSpeedMs: Float,
        val hasFix: Boolean,
        val accuracyM: Int,
    )

    @Volatile var onStats: ((Stats) -> Unit)? = null
    @Volatile var onTripSaved: ((Trip) -> Unit)? = null

    @Volatile var recording = false
        private set
    /** The bike's link is down (set by TripAutoLog): only riding speed counts as moving then. */
    @Volatile var linkDown = false

    private val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private val points = ArrayList<TrackPoint>()
    private val obdSamples = ArrayList<ObdTripSample>()
    private val obdLock = Any()
    private val motionSamples = ArrayList<MotionTripSample>()
    private var hrBeat = 0
    private var motionTicker: java.util.concurrent.ScheduledFuture<*>? = null
    private var distanceMeters = 0.0
    private var movingTimeMs = 0L
    private var maxSpeedMs = 0f
    @Volatile private var startTime = 0L
    private var lastFix: Location? = null
    private var lastFixAt = 0L
    private var lastMovingAt = 0L
    private var hasFix = false
    private var lastAccuracy = 0
    private var curSpeedKmh = 0
    /** The speed that counts (points, top speed, readout): one bad GPS reading is not a speed. */
    private var speedRule = TripSpeedRule()
    /** The last few fixes, to compare the receiver's speed with the movement. */
    private val recentFixes = ArrayDeque<Location>()

    private fun hasPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun gpsAvailable(): Boolean = lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true

    /** Begin (or resume) recording. Returns false if we lack permission or GPS is off. */
    fun start(): Boolean {
        if (recording) return true
        if (!hasPermission() || lm == null || !gpsAvailable()) return false
        resetLeg()
        linkDown = false
        recording = true
        val ok = LocationHub.subscribe(
            appContext, this,
            listOf(LocationFanout.Spec(LocationManager.GPS_PROVIDER, 1000L, 0f)), this,
        )
        if (!ok) {
            recording = false
            return false
        }
        RideMotion.acquire(appContext, MOTION_OWNER)
        startMotionTicker()
        WearBridge.sendToWatches(appContext, WearBridge.PATH_HR, "on")   // the watch keeps measuring the pulse while we record
        emit()
        return true
    }

    /** Stop recording and save the current leg if it's meaningful. */
    fun stopAndSave() {
        if (!recording) return
        LocationHub.unsubscribe(this)
        recording = false
        stopMotion()
        finalizeLeg(save = true)
        RideMotion.clearCalibration(appContext)
        curSpeedKmh = 0
        hasFix = false
        emit()
    }

    /** Stop and throw away the current leg (the HUD "Reset"). */
    fun discard() {
        LocationHub.unsubscribe(this)
        recording = false
        stopMotion()
        RideMotion.clearCalibration(appContext)
        checkpointIo.execute { TripStore.clearCheckpoint(appContext) }
        resetLeg()
        curSpeedKmh = 0
        hasFix = false
        emit()
    }

    fun snapshot(): Stats = Stats(
        recording = recording,
        speedKmh = curSpeedKmh,
        distanceMeters = distanceMeters,
        movingTimeMs = movingTimeMs,
        maxSpeedMs = maxSpeedMs,
        hasFix = hasFix,
        accuracyM = lastAccuracy,
    )

    /** Called from the OBD reader thread. Its wall-clock timestamp matches GPS points and video clips. */
    fun recordObdSample(sample: ObdTripSample) {
        if (!recording || sample.timeMs < startTime) return
        sample.speedKmh?.let { RideMotion.onSpeed(it, sample.timeMs, fromObd = true) }
        synchronized(obdLock) {
            if (!recording || sample.timeMs < startTime) return
            val previous = obdSamples.lastOrNull()
            if (previous == null || sample.timeMs - previous.timeMs >= 250L) obdSamples.add(sample)
        }
    }

    private fun obdSnapshot(): List<ObdTripSample> = synchronized(obdLock) { obdSamples.toList() }

    private fun motionSnapshot(): List<MotionTripSample> = synchronized(obdLock) { motionSamples.toList() }

    /** Every 250 ms: lean, G and heart rate from [RideMotion], only when there is something to store (max 4 Hz). */
    private fun startMotionTicker() {
        motionTicker?.cancel(false)
        motionTicker = motionExec.scheduleWithFixedDelay({
            try {
                if (!recording) return@scheduleWithFixedDelay
                if (++hrBeat % HR_KEEPALIVE_TICKS == 0) WearBridge.sendToWatches(appContext, WearBridge.PATH_HR, "on")
                val m = RideMotion.latest()
                LeanLive.onTick(startTime, m)   // the dash's Lean card: trip maxima, reset with each trip
                if (m == null) return@scheduleWithFixedDelay
                val s = MotionTripSample(
                    m.atMs, m.leanDeg?.let { Math.round(it * 10) / 10.0 },
                    m.gLat?.let { Math.round(it * 100) / 100.0 }, m.gLon?.let { Math.round(it * 100) / 100.0 }, m.bpm,
                )
                synchronized(obdLock) {
                    if (m.atMs < startTime) return@scheduleWithFixedDelay
                    val prev = motionSamples.lastOrNull()
                    if (prev == null || s.timeMs - prev.timeMs >= 240L) motionSamples.add(s)
                }
            } catch (_: Throwable) {}
        }, 250L, 250L, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun stopMotion() {
        motionTicker?.cancel(false)
        motionTicker = null
        RideMotion.release(MOTION_OWNER)
        LeanLive.endTrip()
        WearBridge.sendToWatches(appContext, WearBridge.PATH_HR, "off")
    }

    override fun onLocationChanged(location: Location) {
        if (!recording) { if (plausible(location)) lastSeen = location; return }
        val now = SystemClock.elapsedRealtime()
        val prev = lastFix
        val d = prev?.distanceTo(location) ?: 0f
        val dtMs = if (prev != null && lastFixAt > 0) now - lastFixAt else 0L
        // v2.2: phantom trips ("Vuelta por Los Tempranales", 0.1–0.2 km in ~30 s, a place the rider
        // never went) come from bad fixes — GPS cold start / indoors (accuracy of hundreds of metres)
        // or a jump between two fixes — being summed as distance. Drop them before they count.
        val jump = prev != null && dtMs > 0 && d / (dtMs / 1000f) > MAX_PLAUSIBLE_MS
        if (!plausible(location) || jump) {
            if (jump) LogBus.log("[trip] ignored GPS jump of ${d.toInt()} m in ${dtMs} ms")
            // Keep the live speed readout alive (tunnels, poor sky) but don't add distance or points.
            if (!jump && location.hasSpeed()) { curSpeedKmh = (location.speed * 3.6f).toInt(); emit() }
            return
        }
        lastSeen = location

        val speedMs = if (location.hasSpeed()) location.speed
            else if (dtMs in 1..5000) d / (dtMs / 1000f) else 0f
        RideMotion.onSpeed(speedMs * 3.6, System.currentTimeMillis())

        var kept = ruled(location, prev, d, dtMs)

        // Whether we move, the distance and the time go by the raw speed, as always; [kept] is the one shown and stored.
        // With the bike's link down the rider may be walking away from it: only riding speed counts then.
        val floor = if (linkDown) LINK_DOWN_MOVING_MS else MIN_MOVING_MS
        val moving = speedMs >= floor
        var bridged = false
        if (prev != null && moving && dtMs in 1..5000) {
            distanceMeters += d
            movingTimeMs += dtMs
        } else if (prev != null && dtMs in 5001..MAX_GAP_BRIDGE_MS &&
            d >= MIN_BRIDGE_M && d / (dtMs / 1000f) >= maxOf(floor, MIN_BRIDGE_MS)) {
            // Coming out of a tunnel (no fixes, or only poor ones we ignored): we kept moving the whole
            // time, so count the gap as a straight line instead of losing it. Same leg, no split.
            distanceMeters += d
            movingTimeMs += dtMs
            bridged = true
            LogBus.log("[trip] bridged GPS gap: ${d.toInt()} m in ${dtMs / 1000} s (tunnel?)")
        }
        // A tunnel longer than IDLE_SPLIT_MS ending at a red light must not look like "parked".
        if (moving || bridged) lastMovingAt = now
        else if (lastMovingAt > 0 && now - lastMovingAt > IDLE_SPLIT_MS && distanceMeters > 0) {
            // Parked long enough — bank this leg and start a fresh one, staying in recording mode.
            finalizeLeg(save = true)
            resetLeg()
            kept = 0f
        }

        if (kept > maxSpeedMs) maxSpeedMs = kept
        curSpeedKmh = (kept * 3.6f).coerceAtLeast(0f).toInt()
        hasFix = true
        lastAccuracy = if (location.hasAccuracy()) location.accuracy.toInt() else 0

        points.add(TrackPoint(location.latitude, location.longitude, System.currentTimeMillis(), kept))
        lastFix = location
        lastFixAt = now
        recentFixes.addLast(location)
        while (recentFixes.size > RECENT_FIXES) recentFixes.removeFirst()
        maybeCheckpoint(now)
        emit()
    }

    /** [TripSpeedRule] on this fix. Times are the fixes' own: several may arrive together after the phone has slept. */
    private fun ruled(location: Location, prev: Location?, metres: Float, arrivalMs: Long): Float {
        val seconds = if (prev == null) 0.0 else between(prev, location).takeIf { it > 0 } ?: (arrivalMs / 1000.0)
        val implied = if (seconds > 0) metres / seconds else 0.0
        val older = recentFixes.lastOrNull { between(it, location) in LONGER_FROM_S..LONGER_TO_S }   // about 2 s back
        val longer = older?.let { it.distanceTo(location) / between(it, location) }
        val sure = !location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond <= TripSpeedRule.MAX_SPEED_ACCURACY
        val reported = location.speed.toDouble().takeIf { location.hasSpeed() && sure && it.isFinite() && it in 0.0..TripSpeedRule.MAX_PLAUSIBLE }
        return speedRule.next(reported, implied, seconds, longer).toFloat()
    }

    private fun between(a: Location, b: Location): Double = (b.elapsedRealtimeNanos - a.elapsedRealtimeNanos) / 1e9

    private var lastCheckpointAt = 0L

    /** Every ~30 s, copy the ride so far to disk (off the main thread) so a dead process can't lose it. */
    private fun maybeCheckpoint(now: Long) {
        if (!recording || points.size < 2 || now - lastCheckpointAt < CHECKPOINT_EVERY_MS) return
        lastCheckpointAt = now
        val trip = Trip(
            id = startTime.toString(), start = startTime, end = System.currentTimeMillis(),
            distanceMeters = distanceMeters, movingTimeMs = movingTimeMs, maxSpeedMs = maxSpeedMs,
            points = ArrayList(points),
            obdSamples = obdSnapshot(),
            motionSamples = motionSnapshot(),
        )
        checkpointIo.execute { TripStore.writeCheckpoint(appContext, trip) }
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    private fun resetLeg() {
        lastCheckpointAt = 0L
        points.clear()
        synchronized(obdLock) { obdSamples.clear(); motionSamples.clear() }
        distanceMeters = 0.0
        movingTimeMs = 0L
        maxSpeedMs = 0f
        startTime = System.currentTimeMillis()
        lastFix = null
        lastFixAt = 0L
        lastMovingAt = 0L
        speedRule = TripSpeedRule()
        recentFixes.clear()
    }

    private fun finalizeLeg(save: Boolean) {
        val legId = startTime.toString()
        if (!save) { checkpointIo.execute { TripStore.clearCheckpoint(appContext, legId) }; return }
        val why = TripKeep.discardReason(distanceMeters, movingTimeMs, points.size, MIN_SAVE_DISTANCE_M, MIN_SAVE_TIME_MS)
        if (why != null) {
            if (points.isNotEmpty() || distanceMeters > 0) LogBus.log("[trip] leg NOT kept: $why")
            checkpointIo.execute { TripStore.clearCheckpoint(appContext, legId) }
            return
        }
        val trip = Trip(
            id = startTime.toString(),
            start = startTime,
            end = System.currentTimeMillis(),
            distanceMeters = distanceMeters,
            movingTimeMs = movingTimeMs,
            maxSpeedMs = maxSpeedMs,
            points = ArrayList(points),
            obdSamples = obdSnapshot(),
            motionSamples = motionSnapshot(),
        )
        // Writing an hour of track is ~180 KB of JSON: do it off the main thread (points already copied).
        val cb = onTripSaved
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            try {
                if (TripStore.save(appContext, trip)) {
                    LogBus.log("[trip] saved ride ${trip.distanceText()} in ${trip.durationText()}")
                    // Only now is the copy of the ride in progress not needed (if Android kills the app before, it is
                    // what brings the ride back).
                    checkpointIo.execute { TripStore.clearCheckpoint(appContext, legId) }
                } else {
                    LogBus.log("[trip] ride NOT saved")
                }
                // RideScreen AA v2: name it ("Sants → Zona Franca"), check records, add the km to the bike.
                try { TripNames.ensure(appContext, listOf(trip)) } catch (e: Exception) { LogBus.log("[trip] names failed: $e") }
                try { Records.onTripSaved(appContext, trip) } catch (e: Exception) { LogBus.log("[trip] records failed: $e") }
                val trophy = try { Trophies.onTripSaved(appContext) } catch (e: Exception) { LogBus.log("[trip] trophies failed: $e"); null }
                // 3.2: summary card on the watch (a record found later by Records re-sends it with that headline).
                try { WearBridge.sendSummary(appContext, trip, trophy) } catch (e: Exception) { LogBus.log("[trip] watch summary failed: $e") }
                try { PassPassport.onTripSaved(appContext, trip.id) } catch (e: Exception) { LogBus.log("[trip] passes failed: $e") }
                try { Maintenance.onTripSaved(appContext, trip) } catch (e: Exception) { LogBus.log("[trip] maintenance failed: $e") }
                try { ParkingWidget.updateAll(appContext) } catch (e: Exception) { LogBus.log("[trip] parking widget failed: $e") }
            } catch (e: Throwable) {
                LogBus.log("[trip] save thread failed: $e")
            }
            main.post { try { cb?.invoke(trip) } catch (_: Exception) {} }
        }, "trip-save").start()
    }

    private fun emit() {
        try { onStats?.invoke(snapshot()) } catch (_: Exception) {}
    }

    companion object {
        private const val CHECKPOINT_EVERY_MS = 30_000L
        private const val MOTION_OWNER = "trip-recorder"
        /** The motion ticker runs every 250 ms: tell the watch every minute that the trip goes on. */
        private const val HR_KEEPALIVE_TICKS = 240
        private val motionExec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "trip-motion").apply { isDaemon = true }
        }
        private val checkpointIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "trip-checkpoint").apply { isDaemon = true }
        }

        /**
         * At app start: a ride the previous process was recording when it died is saved as a normal
         * trip (named, records, maintenance km). Only meaningful rides; an already-saved id is skipped.
         */
        fun recoverAtStart(ctx: Context) {
            val app = ctx.applicationContext
            checkpointIo.execute {
                try {
                    val t = TripStore.leftCheckpoint(app)
                    if (t == null) { TripStore.clearCheckpoint(app); return@execute }
                    if (t.distanceMeters < MIN_SAVE_DISTANCE_M || t.movingTimeMs < MIN_SAVE_TIME_MS || t.points.size < 2) {
                        LogBus.log("[trip] left-over ride from the last session too short to keep (${t.distanceText()})")
                        TripStore.clearCheckpoint(app)
                        return@execute
                    }
                    if (TripStore.get(app, t.id) != null) { TripStore.clearCheckpoint(app); return@execute }
                    if (!TripStore.save(app, t)) {
                        LogBus.log("[trip] recovered ride NOT saved — its copy stays for the next start")
                        return@execute
                    }
                    TripStore.clearCheckpoint(app)
                    LogBus.log("[trip] RECOVERED ride ${t.distanceText()} in ${t.durationText()} — the app had closed mid-ride")
                    try { TripNames.ensure(app, listOf(t)) } catch (e: Exception) { LogBus.log("[trip] names failed: $e") }
                    try { Records.onTripSaved(app, t) } catch (e: Exception) { LogBus.log("[trip] records failed: $e") }
                    try { Trophies.onTripSaved(app) } catch (e: Exception) { LogBus.log("[trip] trophies failed: $e") }
                    try { PassPassport.onTripSaved(app, t.id) } catch (e: Exception) { LogBus.log("[trip] passes failed: $e") }
                    try { Maintenance.onTripSaved(app, t) } catch (e: Exception) { LogBus.log("[trip] maintenance failed: $e") }
                } catch (e: Exception) {
                    LogBus.log("[trip] recovery failed: ${e.message}")
                }
            }
        }

        /** Latest GPS fix seen, kept across legs/stops (where the bike was parked: [Parking]). */
        @Volatile var lastSeen: Location? = null

        private const val MIN_MOVING_MS = 0.8f          // ~2.9 km/h below which we treat as stopped
        private const val LINK_DOWN_MOVING_MS = 4f      // ~14 km/h: with the link down, walking is not riding
        private const val MIN_BRIDGE_M = 100f           // a "tunnel" shorter than this is GPS noise or a walk
        private const val MIN_BRIDGE_MS = 2.5f          // ...and so is one crossed slower than ~9 km/h
        private const val IDLE_SPLIT_MS = 3 * 60_000L    // parked > 3 min → split into a new leg
        private const val MIN_SAVE_DISTANCE_M = 300.0    // don't save trivial legs (was 100: GPS noise passed it)
        private const val MIN_SAVE_TIME_MS = 30_000L
        private const val MAX_ACCURACY_M = 35f           // worse fixes don't count toward a ride
        private const val MAX_GAP_BRIDGE_MS = 10 * 60_000L // GPS gap still counted as riding (long tunnels)
        private const val MAX_PLAUSIBLE_MS = 75f         // ~270 km/h between two fixes = a jump, not riding
        private const val RECENT_FIXES = 4
        private const val LONGER_FROM_S = 1.5
        private const val LONGER_TO_S = 4.5

        /** A fix good enough to build a track from: real (not mocked) and reasonably accurate. */
        private fun plausible(l: Location): Boolean {
            if (android.os.Build.VERSION.SDK_INT >= 31 && l.isMock) return false
            if (l.hasAccuracy() && l.accuracy > MAX_ACCURACY_M) return false
            return true
        }
    }
}
