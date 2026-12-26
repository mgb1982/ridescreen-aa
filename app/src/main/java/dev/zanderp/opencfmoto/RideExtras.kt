// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/** On/off switches for the v1.2 ride extras (Setup → Ride extras). */
object RideExtras {
    private const val PREFS = "ride_extras"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun parking(ctx: Context) = prefs(ctx).getBoolean("parking", true)
    fun setParking(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("parking", on).apply()
        if (!on) Parking.clear(ctx)
    }

    fun rain(ctx: Context) = prefs(ctx).getBoolean("rain", true)
    fun setRain(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("rain", on).apply()

    /** Called by WearBridge.sync when projection to the dash starts / ends. */
    fun onSession(ctx: Context, active: Boolean) {
        val app = ctx.applicationContext
        LiveShare.onSession(active)
        try { GroupRide.onSession(active) } catch (_: Exception) {}
        try { CrashDetector.onSession(app, active) } catch (_: Exception) {}
        try { PaxLink.onSession(app, active) } catch (_: Exception) {}
        if (active) {
            try { Maintenance.checkDue(app) } catch (_: Exception) {}
            Parking.clear(app)
            BatteryAlertNotifier.onRideStart(app)
            if (rain(app)) RainCheck.runSoon(app)
            try { DashCards.refreshWeather(app) } catch (_: Exception) {}
        } else if (parking(app)) {
            Parking.saveNow(app)
            if (rain(app)) RainCheck.onParked(app)
        }
    }

    internal fun lastLocation(ctx: Context, maxAgeMs: Long): Location? {
        val now = System.currentTimeMillis()
        // Newest first (where the phone is *now*), then the most accurate among fixes ~equally recent.
        return lastFixes(ctx).filter { now - it.time <= maxAgeMs }
            .sortedWith(compareByDescending<Location> { it.time / 15_000 }.thenBy { if (it.hasAccuracy()) it.accuracy else 999f })
            .firstOrNull()
    }

    /** The newest fix that carries a speed, whoever asked for it. */
    internal fun lastSpeedFix(ctx: Context): Location? =
        lastFixes(ctx).filter { it.hasSpeed() }.maxByOrNull { it.elapsedRealtimeNanos }

    /** The last fix of each source; nothing is asked of the GPS for it. */
    private fun lastFixes(ctx: Context): List<Location> {
        val candidates = ArrayList<Location>()
        TripRecorder.lastSeen?.let { candidates += it }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (lm != null) {
                for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused")) {
                    try { lm.getLastKnownLocation(p)?.let { candidates += it } } catch (_: Exception) {}
                }
            }
        }
        return candidates
    }
}

/**
 * "Where did I park?": the bike's position when projection to the dash ended. Shown on the main
 * screen, the home-screen widget and the watch; tapping opens walking directions.
 */
object Parking {
    private const val PREFS = "parking"
    private const val MAX_FIX_AGE_MS = 3 * 60_000L

    data class Spot(val lat: Double, val lon: Double, val accuracyM: Int, val time: Long)

    fun get(ctx: Context): Spot? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains("lat")) return null
        return Spot(
            java.lang.Double.longBitsToDouble(p.getLong("lat", 0)),
            java.lang.Double.longBitsToDouble(p.getLong("lon", 0)),
            p.getInt("acc", 0),
            p.getLong("t", 0),
        )
    }

    // The last position seen while the bike link was up (see [ParkSpot]).
    @Volatile private var linkedFix: ParkSpot.Fix? = null
    @Volatile private var linkedFixNotedAt = 0L

    /** Called every few seconds while the link to the dash is up: remembers where the bike is. */
    fun noteWhileLinked(ctx: Context) {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - linkedFixNotedAt < 2_000L) return
        linkedFixNotedAt = nowMs
        val loc = RideExtras.lastLocation(ctx, ParkSpot.MAX_NOTE_AGE_MS) ?: return
        linkedFix = ParkSpot.Fix(loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy.toInt() else 0, loc.time)
    }

    fun saveNow(ctx: Context) {
        BatteryAlertNotifier.onParked(ctx)
        val nowMs = System.currentTimeMillis()
        val now = RideExtras.lastLocation(ctx, MAX_FIX_AGE_MS)?.let {
            ParkSpot.Fix(it.latitude, it.longitude, if (it.hasAccuracy()) it.accuracy.toInt() else 0, it.time)
        }
        val linked = linkedFix
        val spot = ParkSpot.pick(linked, now, nowMs)
        if (spot == null) {
            LogBus.log("[PARK] no recent GPS fix — parking spot not saved")
            return
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("lat", java.lang.Double.doubleToRawLongBits(spot.lat))
            .putLong("lon", java.lang.Double.doubleToRawLongBits(spot.lon))
            .putInt("acc", spot.accuracyM)
            .putLong("t", nowMs)
            .apply()
        linkedFix = null
        LogBus.log(
            "[PARK] saved (±${if (spot.accuracyM > 0) spot.accuracyM else -1} m)" +
                if (spot === linked) " at the last position with the bike link up (${(nowMs - spot.timeMs) / 1000} s before)" else "",
        )
        changed(ctx)
    }

    fun clear(ctx: Context) {
        linkedFix = null
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        deletePhoto(ctx)
        if (!p.contains("lat")) return
        p.edit().clear().apply()
        changed(ctx)
    }

    // ── Optional photo of where the bike was left (v2.1). Lives with the spot: a new ride clears both.
    private fun dir(ctx: Context) = java.io.File(ctx.filesDir, "parking").apply { mkdirs() }
    fun photoFile(ctx: Context) = java.io.File(dir(ctx), "photo.jpg")
    /** The camera app writes here first, so a cancelled shot never replaces a good photo. */
    fun pendingPhotoFile(ctx: Context) = java.io.File(dir(ctx), "pending.jpg")
    fun hasPhoto(ctx: Context) = photoFile(ctx).let { it.isFile && it.length() > 0 }

    fun photoUri(ctx: Context, f: java.io.File): Uri =
        androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)

    /** True when the camera actually produced a picture; it then becomes the spot's photo. */
    fun commitPendingPhoto(ctx: Context): Boolean {
        val pending = pendingPhotoFile(ctx)
        if (!pending.isFile || pending.length() == 0L) { pending.delete(); return false }
        val target = photoFile(ctx)
        target.delete()
        val ok = pending.renameTo(target)
        LogBus.log("[PARK] photo ${if (ok) "saved" else "move failed"} (${target.length() / 1024} KB)")
        return ok
    }

    /** Leaves pending.jpg alone: a camera shot may be in flight while a new session starts. */
    fun deletePhoto(ctx: Context) {
        photoFile(ctx).delete()
    }

    fun viewPhotoIntent(ctx: Context): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(photoUri(ctx, photoFile(ctx)), "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    /** Distance in metres from where the phone is now, or null when we don't know where it is. */
    fun distanceFromHere(ctx: Context, spot: Spot): Int? {
        val here = RideExtras.lastLocation(ctx, 10 * 60_000L) ?: return null
        val out = FloatArray(1)
        Location.distanceBetween(here.latitude, here.longitude, spot.lat, spot.lon, out)
        return out[0].toInt()
    }

    fun distanceText(ctx: Context, meters: Int): String = FmtCore.short(meters, Fmt.imperial(ctx), Locale.getDefault())

    /** Google Maps (or any maps app) walking directions to the bike; in mainland China, where Google does not open, the spot in Amap. */
    fun walkIntent(spot: Spot): Intent = Intent(
        Intent.ACTION_VIEW,
        Uri.parse(
            if (ChinaRegion.inMainland(spot.lat, spot.lon)) CrashPlace.link(spot.lat, spot.lon, china = true)
            else "https://www.google.com/maps/dir/?api=1&destination=${spot.lat},${spot.lon}&travelmode=walking",
        ),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun json(spot: Spot?): String =
        if (spot == null) "" else JSONObject().put("lat", spot.lat).put("lon", spot.lon).put("t", spot.time).toString()

    private fun changed(ctx: Context) {
        WearBridge.sendToWatches(ctx, WearBridge.PATH_PARKED, json(get(ctx)))
        ParkingWidget.updateAll(ctx)
    }
}

/**
 * Rain heads-up when a ride starts: one Open-Meteo request (free, no account) for the next 3 hours at
 * the phone's position, rounded to ~1 km. Shown as a phone notification, which Wear OS also puts on
 * the watch.
 */
object RainCheck {
    private const val CHANNEL = "ride_alerts"
    private const val NOTIF_ID = 4201
    private const val MIN_INTERVAL_MS = 45 * 60_000L
    private const val RAIN_MM = 0.2          // per 15 min
    private const val RAIN_PROBABILITY = 60  // %

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rain-check").apply { isDaemon = true } }
    @Volatile private var lastRunAt = 0L

    fun runSoon(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastRunAt < MIN_INTERVAL_MS) return
        lastRunAt = now
        io.execute {
            try {
                check(ctx.applicationContext)
            } catch (e: Exception) {
                LogBus.log("[RAIN] check failed: ${e.message}")
                lastRunAt = 0L
            }
        }
    }

    // ── v2.4: "will it rain where I parked?" — one request when the projection ends and the spot is saved.
    private const val PARKED_NOTIF_ID = 4202
    private const val PARKED_HOURS = 6

    fun onParked(ctx: Context) {
        io.execute {
            try {
                checkParked(ctx.applicationContext)
            } catch (e: Exception) {
                LogBus.log("[RAIN] parked check failed: ${e.message}")
            }
        }
    }

    private fun checkParked(ctx: Context) {
        val spot = Parking.get(ctx) ?: return
        val lat = String.format(Locale.ROOT, "%.2f", spot.lat)
        val lon = String.format(Locale.ROOT, "%.2f", spot.lon)
        val body = AppHttp.getText(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&hourly=precipitation,precipitation_probability&forecast_hours=$PARKED_HOURS&timezone=auto",
        )
        val hourly = JSONObject(body).optJSONObject("hourly") ?: return
        val mm = hourly.optJSONArray("precipitation")
        val prob = hourly.optJSONArray("precipitation_probability")
        var first = -1
        for (h in 0 until PARKED_HOURS) {
            if ((mm?.optDouble(h, 0.0) ?: 0.0) >= 0.3 || (prob?.optInt(h, 0) ?: 0) >= RAIN_PROBABILITY) { first = h; break }
        }
        LogBus.log("[RAIN] parked: next $PARKED_HOURS h first rain hour=$first")
        if (first < 0) return
        val text = if (first == 0) ctx.getString(R.string.rain_parked_soon) else ctx.getString(R.string.rain_parked_in_hours, first)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.rain_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(ctx.getString(R.string.rain_parked_title))
            .setContentText(text)
            .setSubText(ctx.getString(R.string.rain_source))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(3 * 60 * 60_000L)
            .setContentIntent(open)
            .build()
        try { nm.notify(PARKED_NOTIF_ID, n) } catch (_: SecurityException) {}
    }

    private fun check(ctx: Context) {
        // GPS may still be warming up right after connecting: give it a moment.
        var loc = RideExtras.lastLocation(ctx, 30 * 60_000L)
        if (loc == null) {
            Thread.sleep(20_000)
            loc = RideExtras.lastLocation(ctx, 30 * 60_000L) ?: run {
                LogBus.log("[RAIN] no location — skipped")
                lastRunAt = 0L
                return
            }
        }
        val lat = String.format(Locale.ROOT, "%.2f", loc.latitude)
        val lon = String.format(Locale.ROOT, "%.2f", loc.longitude)
        // minutely_15 precipitation (mm per 15 min) + hourly probability: both are documented
        // Open-Meteo variables, so the request can't fail on an unknown one.
        val body = AppHttp.getText(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&minutely_15=precipitation&forecast_minutely_15=12" +
                "&hourly=precipitation_probability&forecast_hours=3&timezone=auto",
        )
        val root = JSONObject(body)
        val mm = root.optJSONObject("minutely_15")?.optJSONArray("precipitation")
        val prob = root.optJSONObject("hourly")?.optJSONArray("precipitation_probability")
        var firstSlot = -1
        var maxMm = 0.0
        for (i in 0 until (mm?.length() ?: 0)) {
            val r = mm!!.optDouble(i, 0.0)
            if (r > maxMm) maxMm = r
            if (firstSlot < 0 && r >= RAIN_MM) firstSlot = i
        }
        if (firstSlot < 0) {
            for (h in 0 until (prob?.length() ?: 0)) {
                if (prob!!.optInt(h, 0) >= RAIN_PROBABILITY) {
                    firstSlot = h * 4
                    break
                }
            }
        }
        LogBus.log("[RAIN] next 3 h: first rain slot=$firstSlot max=${maxMm} mm/15min")
        if (firstSlot < 0) return
        val text = when {
            firstSlot == 0 -> ctx.getString(R.string.rain_now)
            else -> ctx.getString(R.string.rain_in_minutes, firstSlot * 15)
        }
        notify(ctx, text, maxMm >= 1.0)
    }

    private fun notify(ctx: Context, text: String, heavy: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.rain_channel), NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(ctx.getString(if (heavy) R.string.rain_title_heavy else R.string.rain_title))
            .setContentText(text)
            .setSubText(ctx.getString(R.string.rain_source))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(90 * 60_000L)
            .setContentIntent(open)
            .build()
        try {
            nm.notify(NOTIF_ID, n)
        } catch (_: SecurityException) {
        }
    }
}
