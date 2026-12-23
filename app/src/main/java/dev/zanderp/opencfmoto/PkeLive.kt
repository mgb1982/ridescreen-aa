// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.SystemClock

/**
 * v2.4: live voltage while projecting. One BLE link kept open, 008 every 5 s and 001,7 every 30 s (A6; with a fresh OBD
 * voltage the link isn't kept at all, see [PkeLivePolicy]). Read only, same two queries. If the box won't keep the link
 * (3 sessions without a single answer) it gives up for 5 min and the normal 15 s reads carry on. Every minute it logs
 * reads / average latency / drops so we learn what the box and the Bluetooth–Wi‑Fi coexistence really do.
 *
 * 3.2 · It lived in MainActivity and ran only with the app in front. Now it also runs with the phone in the pocket while
 * the dash shows the voltage and the OBD does not give it ([dashNeedsVolts]). Then it only connects to the box's known
 * address (a scan would get in the way of the picture's Wi-Fi) and does not ask for the lock state.
 */
object PkeLive {
    /** The app is on screen (set by MainActivity). */
    @Volatile var inFront = false
    /** The Home card's own read is in flight: the box takes one client at a time. */
    @Volatile var cardReading = false
    /** The loop is up. */
    @Volatile var on = false
        private set
    /** The voltage comes from the OBD: no box link for it. */
    @Volatile var obdVoltMode = false
        private set
    /** Something changed for the Home card; true when it was a voltage read. Called on the loop's thread. */
    @Volatile var onUpdate: ((Boolean) -> Unit)? = null

    @Volatile private var dashAskedAt = 0L
    private var gaveUpAt = 0L
    private var lastLockReadAt = 0L

    /** The dash is drawing the voltage and has none from the OBD. Cheap: called with every redraw check. */
    fun dashNeedsVolts(ctx: Context) {
        dashAskedAt = SystemClock.elapsedRealtime()
        maybeStart(ctx)
    }

    private fun wanted(): Boolean {
        val projecting = ConnectionState.phase.let { it == Phase.STREAMING || it == Phase.MIRRORING }
        return PkeLivePolicy.wanted(projecting && !DashcamImport.busy(), inFront, dashAskedAt, SystemClock.elapsedRealtime())
    }

    @Synchronized
    fun maybeStart(ctx: Context) {
        if (on || PkeUnlock.holdingBox || !wanted()) return
        if (gaveUpAt != 0L && SystemClock.elapsedRealtime() - gaveUpAt < 5 * 60_000L) return
        val app = ctx.applicationContext
        if (PkeBattery.code(app).length < 8) return
        on = true
        Thread({ loop(app) }, "pke-live").start()
    }

    private fun loop(app: Context) {
        var emptySessions = 0
        try {
            // Let a read in flight (15 s ticker) finish first.
            var w = 0
            while (cardReading && w++ < 40) Thread.sleep(500)
            while (wanted()) {
                // A command (menu, card or widget) holds the box: wait it out, don't fight it for the link.
                while (wanted() && PkeUnlock.holdingBox) Thread.sleep(500)
                if (!wanted()) break
                // A6: the OBD already gives the voltage — don't hold the box's link for it. Only the lock
                // state is read, on a short link, at most every 30 s (and by PkeUnlock after every command).
                if (PkeLivePolicy.useObdVolt(ObdLive.freshVolt())) {
                    if (!obdVoltMode) { obdVoltMode = true; LogBus.log("[PKE] live: voltage from the OBD — box link only for the lock state every ${PkeLivePolicy.LOCK_EVERY_MS / 1000} s") }
                    val now0 = SystemClock.elapsedRealtime()
                    if (inFront && PkeLivePolicy.lockDue(now0 - lastLockReadAt) && !PkeUnlock.holdingBox) {
                        lastLockReadAt = now0
                        PkeBattery.openLive(app)?.let { l -> try { l.locked() } finally { l.close() } }
                    }
                    onUpdate?.invoke(false)
                    PkeBattery.livePause(1_000L) { PkeUnlock.holdingBox }
                    continue
                }
                if (obdVoltMode) { obdVoltMode = false; LogBus.log("[PKE] live: no OBD voltage — reading it from the box every ${PkeLivePolicy.VOLT_EVERY_MS / 1000} s") }
                val live = PkeBattery.openLive(app, mayScan = inFront)
                if (live == null) {
                    if (++emptySessions >= 3) break
                    Thread.sleep(6_000); continue
                }
                var n = 0; var miss = 0
                var sumMs = 0L; var maxMs = 0L
                var statAt = SystemClock.elapsedRealtime()
                val t0 = statAt
                var handedOver = false
                try {
                    while (wanted() && !PkeUnlock.holdingBox && live.alive && miss < 3 && !PkeLivePolicy.useObdVolt(ObdLive.freshVolt())) {
                        val t = SystemClock.elapsedRealtime()
                        val v = live.volts()
                        val took = SystemClock.elapsedRealtime() - t
                        if (v != null) {
                            miss = 0; n++; sumMs += took; if (took > maxMs) maxMs = took
                            onUpdate?.invoke(true)
                        } else miss++
                        if (inFront && PkeLivePolicy.lockDue(SystemClock.elapsedRealtime() - lastLockReadAt) && live.alive && !PkeUnlock.holdingBox) {
                            lastLockReadAt = SystemClock.elapsedRealtime()
                            val before = PkeBattery.last(app)?.locked
                            val l = live.locked()
                            if (l != null && l != before) onUpdate?.invoke(false)
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (now - statAt >= 60_000L) {
                            statAt = now
                            LogBus.log("[PKE] live: $n reads in ${(now - t0) / 1000} s, avg ${if (n > 0) sumMs / n else 0} ms, max $maxMs ms, misses $miss")
                        }
                        val rest = PkeLivePolicy.VOLT_EVERY_MS - (SystemClock.elapsedRealtime() - t)
                        PkeBattery.livePause(rest) { PkeUnlock.holdingBox }
                    }
                    handedOver = PkeUnlock.holdingBox && live.alive
                } finally {
                    live.close()
                }
                LogBus.log("[PKE] live: link closed after $n reads in ${(SystemClock.elapsedRealtime() - t0) / 1000} s" +
                    (if (handedOver) " (handed the box to an action)" else if (!live.alive) " (the box dropped it)" else if (miss >= 3) " (3 unanswered queries)" else ""))
                if (handedOver) continue
                if (n == 0) { if (++emptySessions >= 3) break } else emptySessions = 0
                if (wanted()) Thread.sleep(3_000)
            }
            if (emptySessions >= 3) {
                gaveUpAt = SystemClock.elapsedRealtime()
                LogBus.log("[PKE] live mode not possible with this box/link — back to 15 s reads for 5 min")
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) { LogBus.log("[PKE] live error: $e")
        } finally { on = false }
    }
}
