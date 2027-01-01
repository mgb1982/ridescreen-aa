// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Application
import android.content.Context
import org.maplibre.android.MapLibre

/** Process entry — installs crash capture before any Activity runs. */
class OpenCfMotoApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Before anything reads a setting: a backup being restored goes in here.
        try { FullBackup.applyPending(java.io.File(base.applicationInfo.dataDir)) } catch (_: Throwable) {}
        try { EarlyCrash.install(base) } catch (_: Throwable) {}
    }

    /** 2.6.1 · log memory warnings and let picture caches go ([MemWatch]). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try { MemWatch.onTrimMemory(level) } catch (_: Throwable) {}
    }

    override fun onCreate() {
        super.onCreate()
        try {
            LogBus.includeSecrets = AppSettings.includeSecretsInLogs(this)
        } catch (_: Exception) {
        }
        CrashGuard.install(this)
        SearchKeyGuard.install(this)
        RideThemeStore.install(this)
        AppVisibility.init(this)
        FeatureSpot.watch(this)
        // Throwable: a failure while loading the group classes is an Error, and it must never keep the app from opening.
        try { GroupRide.init(this) } catch (e: Throwable) { LogBus.log("[GROUP] init failed: $e") }
        try { LiveShare.restore(this) } catch (e: Throwable) { LogBus.log("[LIVE] restore failed: $e") }
        CrashGuard.hydrateLogBus(this)
        TriggerTrace.init(this)
        DiskLog.init(this)
        try {
            AppSettings.applyToHolder(this)
            TurnHaptics.load(this)
            NavFeed.load(this)
            RideStop.install()
            // Watch: make sure it has the current bike photo (no-op if already sent).
            WearBikePhoto.push(this)
        } catch (_: Exception) {
        }
        // After hydrate so Share Logs still show prior crash, then stamp this process build.
        LogBus.logSessionBanner()
        LogBus.log(LogStoreLogic.startupLine(DiskLog.entries()))
        TriggerTrace.replay(this)
        try { LastExit.check(this) } catch (_: Exception) {}
        try { TripRecorder.recoverAtStart(this) } catch (_: Exception) {}
        AppHttp.init(this)
        try { WeeklySummary.ensureScheduled(this) } catch (_: Exception) {}
        ConnectSound.init(this)
        ConnectWidget.init(this)
        DashReport.init(this)
        // The designs that come as packs: put in place once, when the app has settled.
        android.os.Handler(mainLooper).postDelayed({ DashOwnPacks.ensureAsync(this) }, 8_000)
        ControlWidget.init(this)
        try {
            AnonymousTelemetry.onAppStart(this)
        } catch (_: Exception) {
        }
        try {
            MapLibre.getInstance(this)
            // After getInstance only — AppHttp network callbacks must not set the client first.
            AppHttp.onMapLibreReady()
        } catch (e: Exception) {
            android.util.Log.w("OpenCfMoto", "MapLibre init failed: $e")
        }
    }
}
