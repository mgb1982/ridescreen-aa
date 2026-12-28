// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * Small on/off app preferences (kept apart from the video-tuning [VideoPrefs]).
 *
 *  - [autoConnect]  — on launch, if a bike is paired and its Wi-Fi is in range, start connecting
 *    automatically instead of waiting for a tap. Default on; the rider can turn it off.
 *  - [autoRecovery] — the watchdog ([AndroidAutoService]) restarts the bike link if projection
 *    stalls or the dash drops, without a manual Stop/Start. Default on.
 *  - [forceNonTouch] — never advertise a touchscreen to Android Auto (focus/knob UI). Use when
 *    handlebar buttons do nothing because a touch profile was selected for a non-touch dash.
 *  - [forceTouch] — always advertise a touchscreen to Android Auto (touch UI). Use on bikes that
 *    default to focus/knob (e.g. 1000 MT‑X) when the rider wants panel touch. Mutually exclusive
 *    with [forceNonTouch].
 */
object AppSettings {
    private const val PREFS = "opencfmoto_bike"
    private const val KEY_AUTO_CONNECT = "auto_connect"
    private const val KEY_AUTO_RECOVERY = "auto_recovery"
    private const val KEY_POCKET_DIM = "pocket_dim"
    private const val KEY_LOG_TRIPS = "log_trips"
    private const val KEY_FORCE_NON_TOUCH = "force_non_touch"
    private const val KEY_FORCE_TOUCH = "force_touch"
    private const val KEY_INCLUDE_SECRETS = "include_secrets_in_logs"
    private const val KEY_TRANSPORT = "wifi_transport"
    private const val KEY_ANON_TELEMETRY = "anonymous_telemetry"
    private const val KEY_EXTERNAL_CONTROL = "external_control"
    private const val KEY_BT_CLOCK = "bluetooth_clock_sync"
    private const val KEY_CLOCK_LAB_QUERY = "clock_lab_query"
    private const val KEY_CLOCK_LAB_TIMESYNC = "clock_lab_timesync"
    private const val KEY_KEEP_WIFI = "keep_wifi_after_disconnect"
    private const val KEY_CLOCK_RESYNC = "clock_resync_once"          // legacy boolean (zontes-1)
    private const val KEY_CLOCK_RESYNC_MODE = "clock_resync_mode"
    private const val KEY_SMART_THRESHOLD = "clock_smart_threshold_ms"
    private const val KEY_SMART_THRESHOLD_V2 = "clock_smart_threshold_v2"
    private const val KEY_BT_TRIGGER_MAC = "bt_trigger_mac"
    private const val KEY_BT_TRIGGER_NAME = "bt_trigger_name"

    /**
     * The own map needs the phone's screen on to keep drawing. False until a ride shows it: on the phones seen so
     * far the map goes on with the screen locked, and holding it on under a black cover got in the way of the
     * phone's own lock (rc7 rides, 10 Dec 2026). Set when the picture stops with the screen off.
     */
    fun mapNeedsScreen(ctx: Context): Boolean = prefs(ctx).getBoolean("map_needs_screen", false)
    fun setMapNeedsScreen(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("map_needs_screen", on).apply()

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Per-bike relative-throttle cap for [ThrottleScale]; the un-scoped value is the fallback. */
    fun throttleCap(ctx: Context): Double =
        BikeScope.getString(prefs(ctx), ctx, ThrottleScale.PREF_KEY, null)?.toDoubleOrNull()
            ?.takeIf { it in ThrottleScale.DEFAULT_CAP..100.0 } ?: ThrottleScale.DEFAULT_CAP
    fun setThrottleCap(ctx: Context, cap: Double) =
        BikeScope.putString(prefs(ctx), ctx, ThrottleScale.PREF_KEY, cap.toString())

    fun autoConnect(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_CONNECT, true)
    fun setAutoConnect(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_AUTO_CONNECT, on).apply()

    /** v2.2: after 20 min without the bike, keep waiting for its Wi-Fi in low-power mode. */
    /** v2.4: a confirmed PKE lock saves the parking spot and ends the ride (see [LockEndsTrip]). On by default. */
    fun lockEndsTrip(ctx: Context): Boolean = prefs(ctx).getBoolean("lock_ends_trip", true)

    // v2.5 video tuning (Setup ▸ Video tuning). 1 and 2 on by default, 3 and 4 off.
    fun heatCap(ctx: Context): Boolean = prefs(ctx).getBoolean("tune_heat_cap", true)
    fun setHeatCap(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("tune_heat_cap", on).apply()
    fun repeatFrame100(ctx: Context): Boolean = prefs(ctx).getBoolean("tune_repeat_100ms", true)
    fun setRepeatFrame100(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("tune_repeat_100ms", on).apply()
    fun lossSplit(ctx: Context): Boolean = prefs(ctx).getBoolean("tune_loss_split", false)
    fun setLossSplit(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("tune_loss_split", on).apply()
    fun intraRefresh(ctx: Context): Boolean = prefs(ctx).getBoolean("tune_intra_refresh", false)
    fun setIntraRefresh(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("tune_intra_refresh", on).apply()
    fun setLockEndsTrip(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("lock_ends_trip", on).apply()

    fun waitForBike(ctx: Context): Boolean = prefs(ctx).getBoolean("wait_for_bike", true)
    fun setWaitForBike(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("wait_for_bike", on).apply()

    fun autoRecovery(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_RECOVERY, true)
    fun setAutoRecovery(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_AUTO_RECOVERY, on).apply()

    /** A1: cover the phone screen in black at minimum brightness while the map runs on the dash from a pocket. */
    fun pocketDim(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_POCKET_DIM, true)
    fun setPocketDim(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_POCKET_DIM, on).apply()

    fun logTrips(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_LOG_TRIPS, true)
    fun setLogTrips(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_LOG_TRIPS, on).apply()

    fun forceNonTouch(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_FORCE_NON_TOUCH, false)
    fun setForceNonTouch(ctx: Context, on: Boolean) {
        val e = prefs(ctx).edit().putBoolean(KEY_FORCE_NON_TOUCH, on)
        if (on) e.putBoolean(KEY_FORCE_TOUCH, false)
        e.apply()
        BikeProfileHolder.forceNonTouch = on
        if (on) BikeProfileHolder.forceTouch = false
    }

    fun forceTouch(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_FORCE_TOUCH, false)
    fun setForceTouch(ctx: Context, on: Boolean) {
        val e = prefs(ctx).edit().putBoolean(KEY_FORCE_TOUCH, on)
        if (on) e.putBoolean(KEY_FORCE_NON_TOUCH, false)
        e.apply()
        BikeProfileHolder.forceTouch = on
        if (on) BikeProfileHolder.forceNonTouch = false
    }

    /** When true, Share Logs / LogBus keep Wi‑Fi passwords and serials. Default off. */
    fun includeSecretsInLogs(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_INCLUDE_SECRETS, false)
    fun setIncludeSecretsInLogs(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_INCLUDE_SECRETS, on).apply()
        LogBus.includeSecrets = on
    }

    fun transport(ctx: Context): WifiTransport =
        WifiTransport.byId(prefs(ctx).getString(KEY_TRANSPORT, null))
    fun setTransport(ctx: Context, t: WifiTransport) =
        prefs(ctx).edit().putString(KEY_TRANSPORT, t.id).apply()

    /**
     * Anonymous install ping + crash/error upload (random UUID only). Default **on**;
     * rider can turn off in Setup → Privacy. See PRIVACY.md.
     */
    /** Answer dash clock over BLE (EC-BTP). Off by default — bike must already be paired. */
    fun bluetoothClockSync(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_BT_CLOCK, false)
    fun setBluetoothClockSync(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_BT_CLOCK, on).apply()
        ClockLab.bluetooth = on
    }

    /** Clock lab `0x10450` reply. Default empty ack = Latest 2.0.13. Not in SettingsBackup. */
    fun clockLabQuery(ctx: Context): ClockQueryMode =
        ClockQueryMode.byId(prefs(ctx).getString(KEY_CLOCK_LAB_QUERY, null))
    fun setClockLabQuery(ctx: Context, mode: ClockQueryMode) {
        prefs(ctx).edit().putString(KEY_CLOCK_LAB_QUERY, mode.id).apply()
        ClockLab.query = mode
    }

    /** Clock lab `0x10600` reply. Default echo = Latest 2.0.13. Not in SettingsBackup. */
    fun clockLabTimeSync(ctx: Context): ClockTimeSyncMode =
        ClockTimeSyncMode.byId(prefs(ctx).getString(KEY_CLOCK_LAB_TIMESYNC, null))
    fun setClockLabTimeSync(ctx: Context, mode: ClockTimeSyncMode) {
        prefs(ctx).edit().putString(KEY_CLOCK_LAB_TIMESYNC, mode.id).apply()
        ClockLab.timeSync = mode
    }

    fun applyClockLabPreset(ctx: Context, preset: ClockLabPreset) {
        ClockLab.applyPreset(preset)
        prefs(ctx).edit()
            .putString(KEY_CLOCK_LAB_QUERY, ClockLab.query.id)
            .putString(KEY_CLOCK_LAB_TIMESYNC, ClockLab.timeSync.id)
            .putBoolean(KEY_BT_CLOCK, ClockLab.bluetooth)
            .apply()
    }

    /**
     * Stay associated to the bike SoftAP / Wi-Fi Direct after Stop so some dashes keep the clock.
     * Process is unbound so cellular/maps still work. Off by default.
     */
    fun keepWifiAfterDisconnect(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_KEEP_WIFI, false)
    fun setKeepWifiAfterDisconnect(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_KEEP_WIFI, on).apply()
        ClockLab.keepWifi = on
    }

    /**
     * Zontes clock resync policy ([ClockResyncMode]); only acts on channel 21340. Default SMART:
     * resync only after a late QUERY_TIME, up to 3 times per dash boot. Not in SettingsBackup.
     */
    fun clockResyncMode(ctx: Context): ClockResyncMode {
        val p = prefs(ctx)
        p.getString(KEY_CLOCK_RESYNC_MODE, null)?.let { return ClockResyncMode.byId(it) }
        // Migrate the zontes-1 on/off toggle: off stays off, on becomes the new default (smart).
        return if (p.contains(KEY_CLOCK_RESYNC) && !p.getBoolean(KEY_CLOCK_RESYNC, true)) {
            ClockResyncMode.OFF
        } else {
            ClockResyncMode.SMART
        }
    }
    fun setClockResyncMode(ctx: Context, mode: ClockResyncMode) {
        prefs(ctx).edit().putString(KEY_CLOCK_RESYNC_MODE, mode.id).apply()
        ClockLab.resyncMode = mode
    }

    /** v2.4 test · SMART resync threshold ([ClockLab.smartThresholdMs]); only the lab's options are kept. */
    fun smartThresholdMs(ctx: Context): Long {
        val p = prefs(ctx)
        // Build 538 moved the default from 1,950 to 2,000 ms. "Reset" in the lab stored the old default, so
        // a stored 1,950 is dropped once; picking 1,950 in the lab after that sticks.
        if (!p.getBoolean(KEY_SMART_THRESHOLD_V2, false)) {
            val e = p.edit().putBoolean(KEY_SMART_THRESHOLD_V2, true)
            if (p.getLong(KEY_SMART_THRESHOLD, -1L) == 1_950L) e.remove(KEY_SMART_THRESHOLD)
            e.apply()
        }
        return p.getLong(KEY_SMART_THRESHOLD, ClockLab.DEFAULT_SMART_THRESHOLD_MS)
            .takeIf { it in ClockLab.SMART_THRESHOLD_OPTIONS } ?: ClockLab.DEFAULT_SMART_THRESHOLD_MS
    }
    fun setSmartThresholdMs(ctx: Context, ms: Long) {
        val v = ms.takeIf { it in ClockLab.SMART_THRESHOLD_OPTIONS } ?: ClockLab.DEFAULT_SMART_THRESHOLD_MS
        prefs(ctx).edit().putLong(KEY_SMART_THRESHOLD, v).apply()
        ClockLab.smartThresholdMs = v
    }

    /** v2.3 · Obey app.ridescreen.action.* broadcasts (Key Mapper / Tasker) while projecting. */
    fun externalControl(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_EXTERNAL_CONTROL, false)
    fun setExternalControl(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_EXTERNAL_CONTROL, on).apply()

    fun anonymousTelemetry(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ANON_TELEMETRY, true)
    fun setAnonymousTelemetry(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ANON_TELEMETRY, on).apply()
        if (!on) AnonymousTelemetry.onDisabled(ctx)
    }

    /** Sync holder flags from prefs (call on process start / before connect). */
    /**
     * Bonded Bluetooth device that starts Connect when it ACL-connects. Null / blank = off.
     * Not exported in [SettingsBackup] (device-specific).
     */
    fun btTriggerMac(ctx: Context): String? =
        prefs(ctx).getString(KEY_BT_TRIGGER_MAC, null)?.takeIf { it.isNotBlank() }

    fun btTriggerName(ctx: Context): String? =
        prefs(ctx).getString(KEY_BT_TRIGGER_NAME, null)?.takeIf { it.isNotBlank() }

    /** True once the rider picked the trigger (or "none") themselves. */
    fun btTriggerChosen(ctx: Context): Boolean = prefs(ctx).getBoolean("bt_trigger_chosen", false)
    fun setBtTriggerChosen(ctx: Context) { prefs(ctx).edit().putBoolean("bt_trigger_chosen", true).apply() }

    fun setBtTrigger(ctx: Context, mac: String?, name: String?) {
        prefs(ctx).edit()
            .putString(KEY_BT_TRIGGER_MAC, mac?.ifBlank { null })
            .putString(KEY_BT_TRIGGER_NAME, name?.ifBlank { null })
            .apply()
    }

    /** Name of the paired ELM327 read continuously while projecting (see [ObdLive]); null = off. Device-specific, not backed up. */
    fun obdLiveAdapter(ctx: Context): String? =
        prefs(ctx).getString("obd_live_adapter", null)?.takeIf { it.isNotBlank() }

    fun setObdLiveAdapter(ctx: Context, name: String?) {
        // 3.1: a different adapter (or none) replaces / erases the saved address of the previous one.
        if (name.isNullOrBlank() || ObdAdapterStore.name(ctx) != name) runCatching { ObdAdapterStore.clear(ctx) }
        prefs(ctx).edit().putString("obd_live_adapter", name?.ifBlank { null }).apply()
    }

    /** Revs and speed by listening ([BikeFast]) instead of asking. Off: not proven on enough bikes yet. */
    fun obdListen(ctx: Context): Boolean = prefs(ctx).getBoolean("obd_listen", false)
    fun setObdListen(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("obd_listen", on).apply()

    fun applyToHolder(ctx: Context) {
        BikeProfileHolder.forceNonTouch = forceNonTouch(ctx)
        BikeProfileHolder.forceTouch = forceTouch(ctx)
        BikeProfileHolder.aaDpiOverride = VideoPrefs.dpiOverride(ctx)
        LogBus.includeSecrets = includeSecretsInLogs(ctx)
        ProfilePrefs.applyToHolder(ctx)
        ButtonMap.ensureDefaultsMigrated(ctx)
        ScreenMargins.load(ctx)
        ClockLab.applyFrom(
            clockLabQuery(ctx),
            clockLabTimeSync(ctx),
            bluetoothClockSync(ctx),
            keepWifiAfterDisconnect(ctx),
        )
        ClockLab.resyncMode = clockResyncMode(ctx)
        ClockLab.smartThresholdMs = smartThresholdMs(ctx)
    }
}

/** How to join the bike Wi‑Fi. [AUTO] prefers AP when the QR advertises it, else P2P. */
enum class WifiTransport(val id: String, val label: String) {
    AUTO("auto", "Auto (from QR)"),
    AP("ap", "Force Wi‑Fi AP"),
    P2P("p2p", "Force Wi‑Fi Direct"),
    ;

    companion object {
        fun byId(id: String?): WifiTransport =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}
