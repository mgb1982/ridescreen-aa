// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build

/**
 * v2.3 · Why did the previous app process end? (Android 11+ keeps the reason.) A native crash inside
 * a codec, an ANR or the system killing us never reaches [CrashGuard]; this tells them apart in the
 * log (and in the anonymous error report, when telemetry is on) at the next start.
 * 22 Oct 2026: the app died silently while restarting a stalled video decoder.
 */
object LastExit {
    private const val PREFS = "last_exit"

    fun check(ctx: Context) {
        val live = ClosedByPhone.atStart(ctx)   // the mark belongs to the process that ended, whatever comes next
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return
            val info = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull() ?: return
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (p.getLong("ts", 0L) == info.timestamp) return   // already reported
            p.edit().putLong("ts", info.timestamp).apply()
            val reason = reasonName(info.reason)
            val ago = (System.currentTimeMillis() - info.timestamp) / 1000
            val line = "[EXIT] previous process ended: $reason (${ago}s ago, status=${info.status}, " +
                "importance=${info.importance}, dash ${if (live) "live" else "not live"}, pss=${info.pss / 1024} MB) ${info.description.orEmpty().take(200)}"
            LogBus.log(line)
            if (closedByPhone(info.reason, live)) ClosedByPhone.note(ctx, info.timestamp)
            // What Android says about it goes on a second line: on the first, every phone's own words made another error.
            if (worthReporting(info.reason, info.importance, live)) {
                val head = "Previous process ended: $reason (${importanceName(info.importance, live)})"
                val description = info.description.orEmpty().take(300)
                if (info.reason == REASON_ANR) {
                    // The dump can be hundreds of KB: never in the start of the app.
                    val app = ctx.applicationContext
                    kotlin.concurrent.thread(name = "anr-trace", isDaemon = true) {
                        val main = try {
                            info.traceInputStream?.bufferedReader()?.use { AnrTrace.mainThread(it.lineSequence()) }
                        } catch (e: Exception) {
                            LogBus.log("[EXIT] could not read the thread dump: ${e.message}"); null
                        }
                        if (main != null) LogBus.log("[EXIT] main thread was at ${main.where}")
                        AnonymousTelemetry.reportError(app, AnrTrace.report(head, description, main))
                    }
                } else {
                    AnonymousTelemetry.reportError(ctx, "$head\n$description")
                }
            }
        } catch (e: Exception) {
            LogBus.log("[EXIT] could not read the last exit reason: ${e.message}")
        }
    }

    /**
     * v2.4 · Cloudflare, 31 Oct 2026: 4,889 "LOW MEMORY" reports from 628 installs, mostly the system
     * reclaiming the app while it sat cached in the background — normal, not a bug. Memory / signal
     * kills only count with the dash live or the app in front; crashes, ANRs and the rest always do.
     * Until 3.1 any app still "perceptible" counted, and on Xiaomi phones that is each swipe out of the
     * recents list: 255 of them in a week.
     */
    internal fun worthReporting(reason: Int, importance: Int, live: Boolean): Boolean = when (reason) {
        REASON_CRASH_NATIVE, REASON_ANR, REASON_EXCESSIVE_RESOURCE_USAGE, REASON_INITIALIZATION_FAILURE -> true
        REASON_LOW_MEMORY, REASON_SIGNALED -> live || importance in 1..IN_FRONT
        else -> false
    }

    /** The phone's own doing, with a ride on the dash: not the rider, a crash, an update or a freeze. */
    internal fun closedByPhone(reason: Int, live: Boolean): Boolean =
        live && (reason == REASON_SIGNALED || reason == REASON_LOW_MEMORY || reason == REASON_EXCESSIVE_RESOURCE_USAGE)

    /** Waiting for the bike also runs a foreground service, all night sometimes: until 3.1 it counted as projecting. */
    internal fun importanceName(i: Int, live: Boolean): String = when {
        i <= IN_FRONT -> "in front"
        i <= 125 -> if (live) "projecting / foreground service" else "foreground service, dash not live"
        i <= PERCEPTIBLE -> "visible"
        else -> "background"
    }

    // ApplicationExitInfo / RunningAppProcessInfo constants, inlined so the pure check is unit-testable.
    private const val REASON_SIGNALED = 2
    private const val REASON_LOW_MEMORY = 3
    private const val REASON_CRASH_NATIVE = 5
    private const val REASON_ANR = 6
    private const val REASON_INITIALIZATION_FAILURE = 7
    private const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
    private const val IN_FRONT = 100
    private const val PERCEPTIBLE = 230

    @androidx.annotation.RequiresApi(30)
    private fun reasonName(r: Int): String = when (r) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited by itself"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW MEMORY (system killed it)"
        ApplicationExitInfo.REASON_CRASH -> "Java crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"
        ApplicationExitInfo.REASON_ANR -> "ANR (not responding)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource use"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user (force stop / recents)"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_OTHER -> "other (system)"
        14 -> "frozen"
        15 -> "package state change"
        16 -> "app updated"
        else -> "unknown ($r)"
    }
}
