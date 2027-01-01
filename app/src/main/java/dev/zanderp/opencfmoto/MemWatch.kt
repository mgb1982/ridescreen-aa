// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.ComponentCallbacks2

/**
 * 2.6.1 · memory in the log, so a "LOW MEMORY" kill can be read against what the app used just before it (telemetry,
 * 6 Dec 2026: 102 kills while projecting on 2.5, Triky's Xiaomi 2312DRA50G). A short reading goes on the encoder's
 * 30 s line while projecting, and every system memory warning ([ComponentCallbacks2.onTrimMemory]) is logged, with the
 * dashboards' picture caches let go from "running low" on.
 */
object MemWatch {
    private const val MB = 1024.0 * 1024.0

    /** "mem java 41/256 MB · native 63 MB" (pure, for the log line). */
    fun format(javaUsed: Long, javaMax: Long, nativeAllocated: Long): String =
        "mem java ${Math.round(javaUsed / MB)}/${Math.round(javaMax / MB)} MB · native ${Math.round(nativeAllocated / MB)} MB"

    fun brief(): String {
        val rt = Runtime.getRuntime()
        val native = try { android.os.Debug.getNativeHeapAllocatedSize() } catch (_: Throwable) { 0L }
        return format(rt.totalMemory() - rt.freeMemory(), rt.maxMemory(), native)
    }

    /** Name of a trim level for the log. */
    @Suppress("DEPRECATION")
    fun levelName(level: Int): String = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
        else -> "level $level"
    }

    /**
     * Let the picture caches go? From "running low" up while running, and on every background level (UI_HIDDEN is
     * only "the screen went away", not a memory warning). Everything let go is rebuilt on the next frame that needs it.
     */
    @Suppress("DEPRECATION")
    fun shouldRelease(level: Int): Boolean =
        level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW

    fun onTrimMemory(level: Int) {
        val release = shouldRelease(level)
        LogBus.log("[MEM] system memory warning ${levelName(level)} · ${brief()}${if (release) " — letting the dashboard picture caches go" else ""}")
        if (!release) return
        try { DashboardRenderer.trimMemory() } catch (_: Exception) {}
        try { DashPackStore.trimMemory() } catch (_: Exception) {}
        try { DashDesignStrip.trimMemory() } catch (_: Exception) {}
    }
}
