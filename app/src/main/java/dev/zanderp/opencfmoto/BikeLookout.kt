// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.location.LocationManagerCompat

/**
 * Looks for the saved bike while the app is on screen, so that it connects by itself only when the bike is there.
 * Connecting without knowing ended in a picture 8 times out of 71; the others were errors at home, or a paused session
 * started all over again (25 Dec 2026).
 */
class BikeLookout(
    context: Context,
    private val qr: QrData,
    /** What each new scan of the phone says, on the main thread, until [stop]. */
    private val onLook: (Near) -> Unit,
) {
    enum class Near {
        SEEN, NOT_SEEN,
        /** The phone has not looked lately. */
        UNKNOWN,
        /** It never tells: no location permission, or location switched off. */
        CANNOT_LOOK,
    }

    private val ctx = context.applicationContext
    private val h = Handler(Looper.getMainLooper())
    private var rx: BroadcastReceiver? = null
    private var overDirect = false

    fun start() {
        if (rx != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (rx != null) onLook(near(ctx, qr))
            }
        }
        rx = r
        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                ctx.registerReceiver(r, filter)
            }
        } catch (e: Exception) {
            LogBus.log("[LOOK] can't listen to the phone's Wi-Fi scans: $e")
        }
        for (at in SCAN_AT_MS) h.postDelayed({ scan() }, at)
        overDirect = BikeWifiP2p.isWayTo(ctx, qr)
        if (overDirect) {
            P2pWarmUp.start(ctx, qr, LogBus::log, DIRECT_MS, P2pWarmUp.APP) { onLook(Near.SEEN) }
            h.postDelayed({
                if (!P2pWarmUp.sawDashWithin(DIRECT_MS) && P2pWarmUp.lookedWithin(DIRECT_MS)) onLook(Near.NOT_SEEN)
            }, DIRECT_MS)
        }
    }

    @Suppress("DEPRECATION")
    private fun scan() {
        try { (ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.startScan() } catch (_: Exception) {}
    }

    fun stop() {
        h.removeCallbacksAndMessages(null)
        rx?.let { try { ctx.unregisterReceiver(it) } catch (_: Exception) {} }
        rx = null
        if (overDirect) P2pWarmUp.stop("no longer looking", P2pWarmUp.APP)
        overDirect = false
    }

    companion object {
        /** A network seen longer ago than this may be gone: the bike's own stays listed after switching it off. */
        const val FRESH_MS = 30_000L
        /** Android gives an app on screen four scans every two minutes. */
        private val SCAN_AT_MS = longArrayOf(0L, 12_000L, 40_000L, 90_000L)
        /** Searching over Wi‑Fi Direct takes the radio away from everything else: once, and not for long. */
        private const val DIRECT_MS = 60_000L

        /** [all] and [bike]: ms since every network the phone lists, and the bike's among them, were last seen. */
        internal fun judge(all: List<Long>, bike: List<Long>): Near = when {
            bike.any { it < FRESH_MS } -> Near.SEEN
            all.any { it < FRESH_MS } -> Near.NOT_SEEN
            else -> Near.UNKNOWN
        }

        /** Connecting by itself: whether to ask for the location permission before anything else. */
        internal fun askFirst(near: Near, allowed: Boolean, answered: Boolean): Boolean =
            near == Near.CANNOT_LOOK && !allowed && !answered

        @Suppress("DEPRECATION")
        fun near(ctx: Context, qr: QrData): Near {
            if (BikeWifi.currentNetwork != null || BikeWifiP2p.isConnected) return Near.SEEN
            // Not on any scan's list: only its own answer counts.
            if (BikeWifiP2p.isWayTo(ctx, qr)) return if (P2pWarmUp.sawDashWithin(FRESH_MS)) Near.SEEN else Near.UNKNOWN
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return Near.CANNOT_LOOK
            val location = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ||
                location == null || !LocationManagerCompat.isLocationEnabled(location)
            ) return Near.CANNOT_LOOK
            return try {
                if (wm.connectionInfo?.ssid?.trim('"').equals(qr.ssid, ignoreCase = true)) return Near.SEEN
                val now = SystemClock.elapsedRealtime()
                val nets = wm.scanResults.orEmpty().filter { it.timestamp > 0 }
                judge(
                    all = nets.map { now - it.timestamp / 1000 },
                    bike = nets.filter { it.SSID.equals(qr.ssid, ignoreCase = true) }.map { now - it.timestamp / 1000 },
                )
            } catch (_: SecurityException) {
                Near.CANNOT_LOOK
            }
        }
    }
}
