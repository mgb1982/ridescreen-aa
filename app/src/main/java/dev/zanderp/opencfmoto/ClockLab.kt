// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

/**
 * Tester knobs for dash-clock experiments. Defaults match Latest **2.0.13**
 * (empty `0x10451`, echo `0x10600`, BLE off). Process-wide copy is applied from
 * [AppSettings] so [PxcHandshake] can read them without a Context.
 */
enum class ClockQueryMode(val id: String) {
    EMPTY("empty"),
    CARBIT("carbit"),
    ZONTES("zontes"),
    NO_ACK("no_ack"),
    /** v2.5 · time + currentTime + currentTimeZone (+ dateTime only if the dash asks): opt-in, Clock lab. */
    STANDARD("standard"),
    /**
     * Only acts on channels 37504 and 37501 ([PxcHandshake.officialClockLab]): the [STANDARD] answer plus the two
     * session messages the official app sends to every dash (APPSTATUS on CAR_DATA and CHECK_SN_RESULT on CAR_DATA),
     * and no heartbeat of ours. The 37504 has all that anyway. On any other dash it is the same as [EMPTY].
     * 3.2 · The 37501 gets it by default too: on a QJ (27 Dec 2026) 7 connections of 7 had the picture and the hour, and
     * the rider found the hour right after the ignition had been off. There is a Voge with this same dash: not tried on it.
     */
    OFFICIAL("official"),
    /** The [EMPTY] of before 3.2, for a rider who takes the 37501's default away. The same as [EMPTY] on any other dash. */
    PLAIN("plain"),
    ;

    companion object {
        fun byId(id: String?): ClockQueryMode =
            entries.firstOrNull { it.id == id } ?: EMPTY
    }
}

enum class ClockTimeSyncMode(val id: String) {
    ECHO("echo"),
    PHONE("phone"),
    ;

    companion object {
        fun byId(id: String?): ClockTimeSyncMode =
            entries.firstOrNull { it.id == id } ?: ECHO
    }
}

enum class ClockLabPreset {
    LATEST,
    V2012,
    ZONTES,
    PHONE_SYNC,
    BT_LISTEN,
}

object ClockLab {
    @Volatile var query: ClockQueryMode = ClockQueryMode.EMPTY
    @Volatile var timeSync: ClockTimeSyncMode = ClockTimeSyncMode.ECHO
    @Volatile var bluetooth: Boolean = false
    /** Stay associated after Stop — some dashes drop the clock when SoftAP/P2P dies. */
    @Volatile var keepWifi: Boolean = false
    /** Zontes (21340) clock resync policy — see [ClockResyncMode]. */
    @Volatile var resyncMode: ClockResyncMode = ClockResyncMode.SMART

    /**
     * v2.4 test · SMART resync threshold: a QUERY_TIME at least this long after CAR_CTRL drops the link.
     * 2.3 used 1,950 ms (24 October sessions: failures asked ≥ ~2.0 s). Recent logs (n=28, median
     * 1,902 ms, p90 2,180, max 2,340) cut 10 of 28 sessions at 1,950 and 2 at 2,200, ~6 s each, with
     * no record of whether the clock ended right. Default stays 1,950 (2.3) until the by-hand fixes
     * logged below say a later threshold keeps the clock right; the lab lets a rider try the others.
     */
    @Volatile var smartThresholdMs: Long = DEFAULT_SMART_THRESHOLD_MS
    // 2.0 s since build 538: on 16 Nov 2026 (125X) a manual resync whose QUERY_TIME came 1,959 ms after
    // CAR_CTRL set the clock right, so 1,950 ms was dropping good sessions.
    const val DEFAULT_SMART_THRESHOLD_MS = 2_000L
    val SMART_THRESHOLD_OPTIONS = listOf(1_950L, 2_000L, 2_100L, 2_200L, 2_450L)

    /** Minimum time between two automatic resyncs of the same dash boot. */
    // 20 s since Manel found a minute too long (16 Nov 2026); was 60 s in the first draft.
    const val MIN_RESYNC_GAP_MS = 20_000L

    /**
     * Pure: how long to wait before dropping the link for a resync. The first one of a boot goes after
     * [firstDelayMs]; later ones wait until [MIN_RESYNC_GAP_MS] has passed since the previous one. Field logs
     * (15-16 Nov 2026, 125X): three resyncs a few seconds apart all came back late, while a later attempt
     * set the clock.
     */
    fun resyncDelayMs(resyncsDone: Int, msSinceLastResync: Long?, firstDelayMs: Long): Long =
        if (resyncsDone <= 0 || msSinceLastResync == null) firstDelayMs
        else maxOf(firstDelayMs, MIN_RESYNC_GAP_MS - msSinceLastResync)

    /** Last QUERY_TIME delay after CAR_CTRL (ms, -1 unknown) and resyncs this dash boot, for the log. */
    @Volatile var lastQueryTimeAfterMs: Long = -1L
    /** A heartbeat of ours had left before that question (log only). */
    @Volatile var lastBeatFirst: Boolean = false
    @Volatile var resyncsThisBoot: Int = 0

    /** Estimated phone-clock time (epoch ms) when the dash booted (0 unknown) and connections this dash boot (log only). */
    @Volatile var lastDashBootEpochMs: Long = 0L
    @Volatile var connsThisBoot: Int = 0

    /**
     * Dashes that take the phone's time when they connect again: the 125X (21340) and the portrait Voge (37504). On any
     * other, setting the clock by hand only cuts the picture. [model] is the one in the bike's QR, the same as its channel.
     */
    fun canSetClock(model: String?): Boolean =
        model?.trim().let { it == PxcHandshake.ZONTES_CHANNEL || it == PxcHandshake.VOGE_PORTRAIT_CHANNEL }

    /** The line support looks for when the rider fixes the dash clock by hand ([source]: e.g. "button"). */
    fun clockWrongLine(source: String, nowMs: Long = System.currentTimeMillis()): String {
        // Dash uptime *now* (the button is pressed long after the CLIENT_INFO that gave the boot time).
        val up = if (lastDashBootEpochMs > 0L && nowMs >= lastDashBootEpochMs) "~${(nowMs - lastDashBootEpochMs) / 1000L} s" else "?"
        return "[RESYNC] rider fixed clock by hand ($source) — last QUERY_TIME after ${lastQueryTimeAfterMs}ms, " +
            "our heartbeat before it: ${if (lastBeatFirst) "yes" else "no"}, resyncs this boot $resyncsThisBoot, " +
            "dash up $up, connection $connsThisBoot of this boot"
    }

    /** elapsedRealtime deadline while a dash-clock resync is pending or reconnecting (UI hint). */
    @Volatile var resyncBusyUntil: Long = 0L
    fun resyncInProgress(): Boolean = android.os.SystemClock.elapsedRealtime() < resyncBusyUntil

    /** v2.3 · The automatic resyncs ran out this dash boot: the clock may be wrong — offer the button. */
    @Volatile var resyncGaveUp: Boolean = false

    /**
     * v2.5 · Resyncs stopped helping this dash boot (late again after [STUCK_AFTER_SLOW_RESYNCS] in a
     * row): tell the rider to reboot the dash instead of dropping the link again. 17 Nov 2026 (125X):
     * four reconnects in 40 s, automatic and by hand, all late and 00:00; a lock + unlock fixed it at once.
     * 3 since 26 Nov 2026: on cold mornings (25 and 26 Nov, 05:00, 125X) the dash asked late twice after
     * resyncs and the third reconnect (the rider's button) came back in time, so give that third try
     * automatically. [PxcHandshake.MAX_RESYNCS_PER_BOOT] still caps the drops at 3 per dash boot.
     */
    @Volatile var resyncStuck: Boolean = false
    const val STUCK_AFTER_SLOW_RESYNCS = 3

    /** Pure: resyncs in a row that came back late again → stop dropping the link this dash boot. */
    fun dashLooksStuck(slowAfterResync: Int): Boolean = slowAfterResync >= STUCK_AFTER_SLOW_RESYNCS

    /**
     * The dash joins the phone's hotspot (Carbit QR action=128, Zontes 125M). Set from the QR on
     * every connect; on channel 21322 it turns on the Zontes clock fix ([PxcHandshake.clockFixDash]).
     */
    @Volatile var phoneHotspotDash: Boolean = false

    fun applyFrom(
        query: ClockQueryMode,
        timeSync: ClockTimeSyncMode,
        bluetooth: Boolean,
        keepWifi: Boolean = this.keepWifi,
    ) {
        this.query = query
        this.timeSync = timeSync
        this.bluetooth = bluetooth
        this.keepWifi = keepWifi
    }

    fun applyPreset(preset: ClockLabPreset) {
        when (preset) {
            ClockLabPreset.LATEST -> applyFrom(ClockQueryMode.EMPTY, ClockTimeSyncMode.ECHO, false)
            ClockLabPreset.V2012 -> applyFrom(ClockQueryMode.CARBIT, ClockTimeSyncMode.ECHO, false)
            ClockLabPreset.ZONTES -> applyFrom(ClockQueryMode.ZONTES, ClockTimeSyncMode.ECHO, false)
            ClockLabPreset.PHONE_SYNC -> applyFrom(ClockQueryMode.EMPTY, ClockTimeSyncMode.PHONE, false)
            ClockLabPreset.BT_LISTEN -> applyFrom(ClockQueryMode.EMPTY, ClockTimeSyncMode.ECHO, true)
        }
    }

    fun matchingPreset(): ClockLabPreset? = when {
        query == ClockQueryMode.EMPTY && timeSync == ClockTimeSyncMode.ECHO && !bluetooth ->
            ClockLabPreset.LATEST
        query == ClockQueryMode.CARBIT && timeSync == ClockTimeSyncMode.ECHO && !bluetooth ->
            ClockLabPreset.V2012
        query == ClockQueryMode.ZONTES && timeSync == ClockTimeSyncMode.ECHO && !bluetooth ->
            ClockLabPreset.ZONTES
        query == ClockQueryMode.EMPTY && timeSync == ClockTimeSyncMode.PHONE && !bluetooth ->
            ClockLabPreset.PHONE_SYNC
        query == ClockQueryMode.EMPTY && timeSync == ClockTimeSyncMode.ECHO && bluetooth ->
            ClockLabPreset.BT_LISTEN
        else -> null
    }

    fun banner(channel: String?): String {
        val ch = channel?.trim().orEmpty().ifEmpty { "-" }
        val bt = if (bluetooth) "on" else "off"
        val kw = if (keepWifi) "on" else "off"
        return "[CLOCK-LAB] query=${query.id} timeSync=${timeSync.id} bt=$bt keepWifi=$kw channel=$ch"
    }
}

/**
 * Zontes (channel 21340) clock resync: drop + re-probe the PXC link so the dash asks QUERY_TIME again.
 *  - [SMART]: only when the dash asked for the time late (≥ [ClockLab.smartThresholdMs] after
 *    picking CAR_CTRL) — in the field every failed sync was a late ask and every early one was fine —
 *    and retry up to [PxcHandshake.MAX_RESYNCS_PER_BOOT] times per dash boot.
 *  - [ONCE]: always once, on the first session of each dash boot.
 *  - [OFF]: never.
 */
enum class ClockResyncMode(val id: String) {
    SMART("smart"),
    ONCE("once"),
    OFF("off"),
    ;

    companion object {
        fun byId(id: String?): ClockResyncMode = entries.firstOrNull { it.id == id } ?: SMART
    }
}
