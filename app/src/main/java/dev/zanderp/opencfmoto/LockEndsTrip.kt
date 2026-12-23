// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * v2.4 (task 20) · locking the bike from the app ends the ride: saves the parking spot and stops the
 * projection, as the Stop button would. Agreed safeguards (Manel, 30 Oct 2026):
 *  - only after a lock the box confirmed and that wasn't read back as unlocked;
 *  - never above 5 km/h or with the engine running (real RPM if the OBD reader is on, else the
 *    battery voltage); unknown speed / engine don't block it;
 *  - option "Locking ends the ride", on by default ([AppSettings.lockEndsTrip]);
 *  - if the lock fails, nothing else happens.
 */
object LockEndsTrip {
    const val MAX_SPEED_KMH = 5.0

    /** Above this the lock command is refused. OBD speed is exact; the phone's GPS speed has noise at a standstill, hence the larger margin. */
    const val LOCK_MAX_OBD_KMH = 1.0
    const val LOCK_MAX_GPS_KMH = 3.0
    private const val LOCK_GPS_MAX_AGE_MS = 10_000L

    /** An OBD reading older than this says nothing about the engine or the speed now. */
    private const val OBD_FRESH_MS = 5_000L

    enum class Decision { END, SKIP_NOT_LOCKED, SKIP_MOVING, SKIP_ENGINE, SKIP_OFF }

    /** Pure: what to do after a PKE command. */
    internal fun decide(
        enabled: Boolean, action: PkeUnlock.Action, ok: Boolean, mismatch: Boolean,
        speedKmh: Double?, engineRunning: Boolean?,
    ): Decision = when {
        action != PkeUnlock.Action.LOCK || !ok || mismatch -> Decision.SKIP_NOT_LOCKED
        !enabled -> Decision.SKIP_OFF
        speedKmh != null && speedKmh > MAX_SPEED_KMH -> Decision.SKIP_MOVING
        engineRunning == true -> Decision.SKIP_ENGINE
        else -> Decision.END
    }

    /** Pure: true when the bike is known to be moving. OBD speed wins over GPS; no data never blocks a lock. */
    internal fun tooFastToLock(obdKmh: Double?, gpsKmh: Double?): Boolean =
        if (obdKmh != null) obdKmh > LOCK_MAX_OBD_KMH else gpsKmh != null && gpsKmh > LOCK_MAX_GPS_KMH

    /** True if the bike is moving: lock, seat and fuel cap are refused (fresh OBD speed, else a GPS fix under 10 s old). */
    fun refusesLock(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val obd = ObdLive.latest?.takeIf { SystemClock.elapsedRealtime() - it.atMs <= OBD_FRESH_MS }?.speed
        val gps = if (obd != null) null else runCatching { RideExtras.lastLocation(app, LOCK_GPS_MAX_AGE_MS) }.getOrNull()
            ?.let { if (it.hasSpeed()) it.speed * 3.6 else null }
        return tooFastToLock(obd, gps)
    }

    /**
     * Pure: why an order must not leave now, or null. Moving stops everything but the unlock; a running engine stops
     * only the lock (seat and fuel cap keep their own rule). Unknown never stops anything.
     */
    internal fun refusal(action: PkeUnlock.Action, moving: Boolean, engineRunning: Boolean): PkeUnlock.Failure? = when {
        action == PkeUnlock.Action.UNLOCK -> null
        moving -> PkeUnlock.Failure.MOVING
        action == PkeUnlock.Action.LOCK && engineRunning -> PkeUnlock.Failure.ENGINE_RUNNING
        else -> null
    }

    /** What the last OBD reading says of the engine: [WAIT] is a running engine read before the rider's tap. */
    internal enum class Engine { RUNNING, NOT_KNOWN_RUNNING, WAIT }

    /**
     * Pure. Only a real RPM counts, never the battery voltage ([PkeBattery.engineState]): that value can be 3 min old,
     * stays "on" between 12.8 and 13.2 V after stopping, and a battery on a charger (or a lithium one) shows a running
     * engine's voltage on a parked bike. With the contact off the ECU goes quiet and the last RPM stays for 5 s, so
     * a running engine is believed only from a reading made after [tapMs].
     */
    internal fun engineAt(rpm: Double?, readMs: Long, tapMs: Long, nowMs: Long): Engine = when {
        rpm == null || nowMs - readMs > OBD_FRESH_MS || !ObdLive.engineFromRpm(rpm) -> Engine.NOT_KNOWN_RUNNING
        readMs > tapMs -> Engine.RUNNING
        else -> Engine.WAIT
    }

    /** Blocking, 5 s at most and only while the last RPM is of a running engine: waits for the reading after the tap. */
    private fun engineRunsNow(): Boolean {
        val tap = SystemClock.elapsedRealtime()
        while (true) {
            val s = ObdLive.latest ?: return false
            when (engineAt(s.rpm, s.atMs, tap, SystemClock.elapsedRealtime())) {
                Engine.RUNNING -> return true
                Engine.NOT_KNOWN_RUNNING -> return false
                Engine.WAIT -> Thread.sleep(100)
            }
        }
    }

    /** Why [action] must not be sent when the rider taps (null: go). Off the main thread, like [PkeUnlock.send]. */
    fun refusalAtTap(ctx: Context, action: PkeUnlock.Action): PkeUnlock.Failure? {
        if (action == PkeUnlock.Action.UNLOCK) return null
        val moving = refusesLock(ctx)
        return refusal(action, moving, engineRunning = !moving && action == PkeUnlock.Action.LOCK && engineRunsNow())
    }

    /**
     * The same just before the order leaves, without waiting. The OBD reader gives the radio up while the box is in
     * use, so by now there is often no reading at all: then the order goes, as with an unknown speed.
     */
    fun refusalBeforeSending(ctx: Context, action: PkeUnlock.Action): PkeUnlock.Failure? {
        if (action == PkeUnlock.Action.UNLOCK) return null
        return refusal(action, refusesLock(ctx), engineRunning = ObdLive.engineRunning() == true)
    }

    // Lazy so the pure decide() logic can be unit-tested on the JVM without an Android main looper.
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Called by [PkeUnlock.send] with every result; does nothing unless it was a confirmed lock. */
    fun after(ctx: Context, action: PkeUnlock.Action, res: PkeUnlock.Result) {
        if (action == PkeUnlock.Action.UNLOCK && res.ok && !res.mismatch && !res.pending) LockHold.release(ctx, "unlocked from the app")
        if (action != PkeUnlock.Action.LOCK) return
        if (res.pending) {
            // Case 20261113: a write is not a lock. Wait for the box's state before saving or stopping anything.
            LogBus.log("[PKE] lock sent, waiting for the box to confirm before saving the parking spot")
            return
        }
        val app = ctx.applicationContext
        val speed = speedKmh(app)
        val engine = PkeBattery.engineState(app)
        val d = decide(AppSettings.lockEndsTrip(app), action, res.ok, res.mismatch, speed, engine)
        val why = "speed ${speed?.let { "%.0f km/h".format(it) } ?: "unknown"}, engine ${when (engine) { true -> "on"; false -> "off"; null -> "unknown" }}"
        when (d) {
            Decision.SKIP_NOT_LOCKED -> return
            Decision.SKIP_OFF -> return
            Decision.SKIP_MOVING, Decision.SKIP_ENGINE -> { LogBus.log("[PKE] locked, but the ride goes on ($why)"); return }
            Decision.END -> Unit
        }
        val riding = ConnectionState.phase != Phase.IDLE && ConnectionState.phase != Phase.STOPPED
        LogBus.log("[PKE] locked → saving the parking spot${if (riding) " and ending the ride" else ""} ($why)")
        LockHold.arm(app)
        main.post {
            try { Parking.saveNow(app) } catch (e: Exception) { LogBus.log("[PKE] parking not saved: $e") }
            if (riding) try { RideStop.stopAll(app, "bike locked from the app", notify = false) } catch (e: Exception) { LogBus.log("[PKE] stop failed: $e") }
        }
    }

    /** OBD speed if the live reader has a fresh one, else the phone's GPS speed from the last minute. */
    private fun speedKmh(ctx: Context): Double? {
        ObdLive.latest?.takeIf { SystemClock.elapsedRealtime() - it.atMs <= OBD_FRESH_MS }?.speed?.let { return it }
        val loc = runCatching { RideExtras.lastLocation(ctx, 60_000) }.getOrNull() ?: return null
        return if (loc.hasSpeed()) loc.speed * 3.6 else null
    }
}
