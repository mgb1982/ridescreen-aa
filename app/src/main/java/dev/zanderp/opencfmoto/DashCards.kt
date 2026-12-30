// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import androidx.core.content.res.ResourcesCompat
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * v2.4 · welcome card (3 s when the dash starts showing us) and goodbye card (5 s when the rider taps
 * Stop / "park with photo"), drawn into the dash video instead of Android Auto by [AaCompositor.showCard].
 *
 * Content comes only from what the phone already knows: bike name + photo, time of day, saved trips,
 * the live ride, the parking photo and one Open-Meteo request (temperature, sky, rain odds, tomorrow
 * 08:00), cached. Missing data simply leaves its piece out. Nothing here talks to the bike.
 * Not yet: minutes to work, fuel on the way, sun in the face, range, green-light streak.
 */
object DashCards {
    private const val PREFS = "dash_cards"
    private const val WELCOME_MS = 3_000L
    private const val FAREWELL_MS = 5_000L
    /** The cards speak of the next hours: a forecast from this morning is no use in the evening. */
    private const val WX_MAX_AGE_MS = 3 * 3_600_000L
    /** The temperature on the dash reads as "now". */
    private const val WX_EVERY_MS = 20 * 60_000L
    private const val WX_RETRY_MS = 5 * 60_000L

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "dash-cards").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastWelcomeAt = 0L
    @Volatile private var lastWxAt = 0L
    private var pendingStop: Runnable? = null

    private const val GOLD = 0xFFD1A955.toInt()
    private const val INK = 0xFF1A231D.toInt()
    private const val WHITE = 0xFFF1F4EC.toInt()
    private const val MUTED = 0xFFAEBAAA.toInt()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()

    // ── welcome

    /** Called by [VideoPipeline] right after the bike canvas is configured. */
    fun onDashReady(ctx: Context, vp: VideoPipeline) {
        if (!enabled(ctx)) return
        val now = System.currentTimeMillis()
        if (now - lastWelcomeAt < 120_000L) return   // a reconnect within 2 min is not a new arrival
        lastWelcomeAt = now
        val app = ctx.applicationContext
        vp.showCard(WELCOME_MS) { w, h -> welcomeBitmap(app, w, h) }
    }

    // ── goodbye: show the card, then run the real stop

    /** Runs [then] (the real Stop) now, or after the goodbye card when Android Auto is on the dash. */
    fun farewell(ctx: Context, then: () -> Unit) {
        pendingStop?.let { main.removeCallbacks(it); pendingStop = null; then(); return }   // second tap = stop now
        val vp = AaVideoBridge.pipeline
        if (!enabled(ctx) || vp == null || ConnectionState.phase != Phase.STREAMING) { then(); return }
        val app = ctx.applicationContext
        LogBus.log("[CARD] goodbye card, stopping in ${FAREWELL_MS / 1000} s (tap Stop again to skip)")
        vp.showCard(FAREWELL_MS) { w, h -> farewellBitmap(app, w, h) }
        val r = Runnable { pendingStop = null; then() }
        pendingStop = r
        main.postDelayed(r, FAREWELL_MS)
    }

    // ── group ride: a short text card over Android Auto (Google draws that map; no marker can be added to it)

    /** Shows [text] ("Group: 4 · last one at 1.2 km") for [ms] over Android Auto on the dash. Nothing without a card-capable dash. */
    fun groupCard(ctx: Context, text: String, ms: Long) {
        if (!enabled(ctx)) return
        val vp = AaVideoBridge.pipeline ?: return
        val app = ctx.applicationContext
        vp.showCard(ms) { w, h -> groupBitmap(app, w, h, text) }
    }

    private fun groupBitmap(ctx: Context, w: Int, h: Int, text: String): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = scale(w, h)
        background(ctx, c, w, h, photo = false)
        val x = 44f * s
        c.drawText(ctx.getString(R.string.grp_title).uppercase(), x, 62f * s, paint(GOLD, 24f * s, font(ctx, R.font.archivo_semibold), 0.08f))
        val p = paint(WHITE, 52f * s, font(ctx, R.font.archivo_black))
        if (TallLayout.isTall(w, h)) {
            val lines = wrap(p, text, w - 2 * x)
            var y = h / 2f + p.textSize / 3f - (lines.size - 1) * p.textSize * .6f
            for (l in lines) { c.drawText(l, x, y, p); y += p.textSize * 1.2f }
            return bmp
        }
        fit(p, text, w - 2 * x)
        c.drawText(text, x, h / 2f + p.textSize / 3f, p)
        return bmp
    }

    // ── crash countdown (v3.1): big red alert on the dash while the 60 s run; ignores the cards switch (safety)

    /**
     * Repainted every second by [CrashDetector]; each card lives 1.5 s so it vanishes by itself if updates stop.
     * Up to 3.1 it only came out over Android Auto: with the RideScreen map the dash said nothing (28 Dec 2026).
     */
    fun crashCountdown(ctx: Context, secondsLeft: Int, test: Boolean) {
        val app = ctx.applicationContext
        DashOnMap.host?.alert(1_500L) { w, h -> crashBitmap(app, w, h, secondsLeft, test) }
        val vp = AaVideoBridge.pipeline ?: return
        vp.showCard(1_500L) { w, h -> crashBitmap(app, w, h, secondsLeft, test) }
    }

    /** Alarm cancelled or sent: take the alert off the dash at once. */
    fun crashClear() {
        DashOnMap.host?.alert(0L, null)
        AaVideoBridge.pipeline?.clearCard()
    }

    /** What happens at zero, and only if it does: without SMS and nobody to call, just the question. */
    private fun crashTitle(ctx: Context, secs: Int): String = when {
        CrashDetector.smsSupported -> ctx.getString(R.string.crash_dash_title, secs)
        CrashDetector.callee(ctx) != null -> ctx.getString(R.string.crash_call_dash, secs)
        else -> ctx.getString(R.string.crash_alert_title)
    }

    private fun crashBitmap(ctx: Context, w: Int, h: Int, secs: Int, test: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFFB00000.toInt())
        // How to cancel is the last line and has to be read: everything ends above the strip the bike's dash lays over the
        // bottom of a landscape picture (3.2: on 800×416 the second line of it was cut off).
        val limit = AaWindowLayout.visibleBottom(w, h) - 8f
        val bold = font(ctx, R.font.archivo_black)
        val semi = font(ctx, R.font.archivo_semibold)
        var s = scale(w, h)
        while (true) {
            val x = 36f * s
            val maxW = w - 2 * x
            val title = paint(Color.WHITE, 58f * s, bold)
            val lines = wrap(title, crashTitle(ctx, secs), maxW)
            val how = paint(0xFFFFE08A.toInt(), 30f * s, semi)
            val howLines = wrap(how, ctx.getString(R.string.crash_dash_cancel), maxW)
            val top = maxOf(52f * s + title.textSize, if (TallLayout.isTall(w, h)) h * 0.24f else 0f)
            val numY = top + lines.size * title.textSize * 1.15f + 100f * s
            val howY = numY + 52f * s
            if (howY + (howLines.size - 1) * how.textSize * 1.2f > limit && s > .3f) { s *= .96f; continue }
            if (test) c.drawText(ctx.getString(R.string.crash_dash_test_tag), x, 40f * s, paint(0xFFFFE08A.toInt(), 26f * s, bold, 0.08f))
            lines.forEachIndexed { i, l -> c.drawText(l, x, top + i * title.textSize * 1.15f, title) }
            c.drawText(secs.toString(), x, numY, paint(Color.WHITE, 150f * s, bold))
            howLines.forEachIndexed { i, l -> c.drawText(l, x, howY + i * how.textSize * 1.2f, how) }
            return bmp
        }
    }

    /** Greedy word wrap of [text] to [maxW] with [p]; the font shrinks until it is 3 lines at most and every one fits. */
    private fun wrap(p: Paint, text: String, maxW: Float): List<String> {
        val words = text.split(" ")
        while (true) {
            val out = ArrayList<String>()
            var cur = ""
            for (wd in words) {
                val t = if (cur.isEmpty()) wd else "$cur $wd"
                if (p.measureText(t) <= maxW || cur.isEmpty()) cur = t else { out += cur; cur = wd }
            }
            if (cur.isNotEmpty()) out += cur
            if ((out.size <= 3 && out.all { p.measureText(it) <= maxW }) || p.textSize <= 12f) return out
            p.textSize -= 2f
        }
    }

    // ── weather (one request per session start / park, cached)

    private data class Wx(val temp: Int, val code: Int, val rainSoon: Int, val rainTomorrow: Int, val at: Long)

    private fun wx(ctx: Context): Wx? {
        val s = prefs(ctx).getString("wx", null) ?: return null
        return try {
            val o = JSONObject(s)
            Wx(o.getInt("t"), o.getInt("c"), o.getInt("r"), o.getInt("m"), o.getLong("at"))
                .takeIf { System.currentTimeMillis() - it.at <= WX_MAX_AGE_MS }
        } catch (_: Exception) { null }
    }

    /** Cached outside temperature in °C (at most one hour old), or null: lets the dashboard show it without its own request. */
    fun cachedTempC(ctx: Context): Int? = wx(ctx)?.takeIf { tempIsCurrent(it.at, System.currentTimeMillis()) }?.temp

    /** The weather in words for the welcome over the map ([LiftOff]); null without a forecast of the last hours. */
    internal fun skyInWords(ctx: Context): LiftOffInfo.Sky? = wx(ctx)?.let { f ->
        val (icon, words) = skyEmojiText(ctx, f.code)
        val degrees = if (Fmt.imperial(ctx)) Math.round(f.temp * 9 / 5.0 + 32).toInt() else f.temp
        LiftOffInfo.Sky("$degrees°", icon, words, if (f.rainSoon >= 60) ctx.getString(R.string.dc_rain_soon, f.rainSoon) else null)
    }

    /** "Good morning" and the others, by the clock. */
    internal fun greeting(ctx: Context): String {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return ctx.getString(when { hour < 6 || hour >= 21 -> R.string.dc_good_evening; hour < 14 -> R.string.dc_good_morning; else -> R.string.dc_good_afternoon })
    }

    fun refreshWeather(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastWxAt < WX_EVERY_MS) return
        lastWxAt = now
        val app = ctx.applicationContext
        io.execute {
            try {
                val loc = RideExtras.lastLocation(app, 6 * 3_600_000L) ?: run { lastWxAt = 0L; return@execute }
                val lat = String.format(Locale.ROOT, "%.2f", loc.latitude)
                val lon = String.format(Locale.ROOT, "%.2f", loc.longitude)
                val body = AppHttp.getText(
                    "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                        "&current=temperature_2m,weather_code&hourly=precipitation_probability" +
                        "&forecast_days=2&timezone=auto",
                )
                val root = JSONObject(body)
                val cur = root.getJSONObject("current")
                val hourly = root.getJSONObject("hourly")
                val times = hourly.getJSONArray("time")
                val prob = hourly.getJSONArray("precipitation_probability")
                val curTime = cur.getString("time")
                var idx = 0
                for (i in 0 until times.length()) if (times.getString(i) <= curTime) idx = i
                var soon = 0
                for (i in idx..minOf(idx + 2, prob.length() - 1)) soon = maxOf(soon, prob.optInt(i, 0))
                val tomorrow8 = java.time.LocalDateTime.parse(curTime).toLocalDate().plusDays(1).atTime(8, 0).toString()
                var tom = 0
                for (i in 0 until times.length()) if (times.getString(i).startsWith(tomorrow8.take(16))) tom = prob.optInt(i, 0)
                val o = JSONObject().put("t", Math.round(cur.getDouble("temperature_2m")).toInt())
                    .put("c", cur.optInt("weather_code", 0)).put("r", soon).put("m", tom).put("at", System.currentTimeMillis())
                prefs(app).edit().putString("wx", o.toString()).apply()
                LogBus.log("[CARD] weather cached: ${o.getInt("t")}° code=${o.getInt("c")} rain≤3h=$soon% tomorrow8=$tom%")
            } catch (e: Exception) {
                lastWxAt = now - WX_EVERY_MS + WX_RETRY_MS
                LogBus.log("[CARD] weather failed: ${e.message}")
            }
        }
    }

    private fun skyEmojiText(ctx: Context, code: Int): Pair<String, String> = when (code) {
        0, 1 -> "☀️" to ctx.getString(R.string.dc_wx_clear)
        2, 3 -> "⛅" to ctx.getString(R.string.dc_wx_cloudy)
        45, 48 -> "🌫️" to ctx.getString(R.string.dc_wx_fog)
        in 51..67, in 80..82 -> "🌧️" to ctx.getString(R.string.dc_wx_rain)
        in 71..77, 85, 86 -> "❄️" to ctx.getString(R.string.dc_wx_snow)
        in 95..99 -> "⛈️" to ctx.getString(R.string.dc_wx_storm)
        else -> "⛅" to ctx.getString(R.string.dc_wx_cloudy)
    }

    // ── drawing

    /** The cards are made for 800×480; on a portrait dash they use the width they have, with the texts wrapped ([TallLayout.noticeScale]). */
    private fun scale(w: Int, h: Int) = if (TallLayout.isTall(w, h)) TallLayout.noticeScale(w, h) else minOf(w / 800f, h / 480f)

    private fun font(ctx: Context, id: Int): Typeface = ResourcesCompat.getFont(ctx, id) ?: Typeface.DEFAULT

    private fun paint(color: Int, size: Float, tf: Typeface, spacing: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; textSize = size; typeface = tf; letterSpacing = spacing
    }

    /** Shrinks [p] until [text] fits [maxW]. */
    private fun fit(p: Paint, text: String, maxW: Float) {
        while (p.measureText(text) > maxW && p.textSize > 12f) p.textSize -= 2f
    }

    private fun background(ctx: Context, c: Canvas, w: Int, h: Int, photo: Boolean) {
        c.drawColor(INK)
        if (!photo) return
        val path = BikeMemory.selected(ctx)?.photoPath ?: return
        val bmp = try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, o)
            var sample = 1
            while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) { null } ?: return
        val k = maxOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        val dw = bmp.width * k; val dh = bmp.height * k
        val l = (w - dw) / 2f; val t = (h - dh) / 2f
        c.drawBitmap(bmp, null, android.graphics.RectF(l, t, l + dw, t + dh), Paint(Paint.FILTER_BITMAP_FLAG))
        bmp.recycle()
        val shade = Paint().apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(0xF0141B16.toInt(), 0xB0141B16.toInt(), 0x30141B16), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), shade)
    }

    private fun welcomeBitmap(ctx: Context, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = scale(w, h)
        background(ctx, c, w, h, photo = true)
        val x = 44f * s
        var y = 62f * s
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val greet = ctx.getString(when { hour < 6 || hour >= 21 -> R.string.dc_good_evening; hour < 14 -> R.string.dc_good_morning; else -> R.string.dc_good_afternoon })
        c.drawText(greet.uppercase(), x, y, paint(GOLD, 24f * s, font(ctx, R.font.archivo_semibold), 0.08f))
        val name = BikeMemory.selected(ctx)?.name.orEmpty().ifBlank { "RideScreen" }
        val tall = TallLayout.isTall(w, h)
        val maxW = if (tall) w - 2 * x else w * 0.62f
        val sp = name.indexOf(' ')
        val lines = if (sp > 0) listOf(name.substring(0, sp) to WHITE, name.substring(sp + 1) to GOLD) else listOf(name to WHITE)
        for ((text, col) in lines) {
            val p = paint(col, 70f * s, font(ctx, R.font.archivo_black))
            fit(p, text, maxW)
            y += p.textSize * 1.05f
            c.drawText(text, x, y, p)
        }
        y += 40f * s
        var cx = x
        val big = paint(WHITE, 44f * s, font(ctx, R.font.archivo_black))
        val small = paint(MUTED, 24f * s, font(ctx, R.font.archivo_regular))
        wx(ctx)?.let { f ->
            val (emo, txt) = skyEmojiText(ctx, f.code)
            val t = "${f.temp}°"
            c.drawText(t, cx, y, big)
            c.drawText("$emo $txt", cx, y + 30f * s, small)
            cx += maxOf(big.measureText(t), small.measureText("$emo $txt")) + 36f * s
        }
        val streak = try { Trophies.currentStreak(TripStore.summaries(ctx)) } catch (_: Exception) { 0 }
        if (streak >= 2) {
            val t = "$streak"
            if (tall && cx > x) { cx = x; y += 96f * s }   // no room beside the weather: under it
            c.drawText(t, cx, y, big)
            c.drawText("🔥 ${ctx.getString(R.string.dc_streak_days)}", cx, y + 30f * s, small)
        }
        var lineY = y + 84f * s
        val accent = paint(GOLD, 24f * s, font(ctx, R.font.archivo_semibold))
        wx(ctx)?.takeIf { it.rainSoon >= 60 }?.let {
            val rain = "☔ " + ctx.getString(R.string.dc_rain_soon, it.rainSoon)
            fit(accent, rain, w - x - 24f * s)
            c.drawText(rain, x, lineY, accent)
            lineY += 40f * s
        }
        maintenanceLine(ctx)?.let { t ->
            fit(accent, t, w - x - 24f * s)
            c.drawText("🔧 $t", x, lineY, accent)
        }
        return bmp
    }

    /** The single most urgent logbook task (overdue or under 300 km / 14 days), or null. */
    private fun maintenanceLine(ctx: Context): String? = try {
        val b = Maintenance.load(ctx)
        val odo = b.odometer
        val tasks = b.tasks.filter { it.enabled }.map { t ->
            // Manufacturer-style tasks: the km window gives the previous mark and the next one.
            val w = if (t.firstKm != null) Maintenance.kmWindow(t, odo) else null
            if (w != null) MaintenanceDue.Task(t.name, (w.second - w.first).toInt(), t.everyMonths, w.first, t.lastAt)
            else MaintenanceDue.Task(t.name, t.everyKm.takeIf { t.firstKm == null }, t.everyMonths, t.lastKm, t.lastAt)
        }
        MaintenanceDue.pick(tasks, odo, System.currentTimeMillis())?.let { d ->
            when (d.kind) {
                MaintenanceDue.Kind.OVERDUE -> ctx.getString(R.string.cd_maint_overdue, d.name)
                MaintenanceDue.Kind.KM_LEFT -> ctx.getString(R.string.cd_maint_km_left, d.name, Fmt.distance(ctx, d.amount * 1000.0, 0))
                MaintenanceDue.Kind.DAYS_LEFT -> ctx.resources.getQuantityString(R.plurals.cd_maint_days_left, d.amount, d.name, d.amount)
            }
        }
    } catch (_: Exception) { null }

    /** "New record: top speed 142 km/h" for a record set today (earlier trips exist), or null. */
    private fun recordLine(ctx: Context, all: List<Trip>, since: Long): String? {
        val earlier = all.filter { it.start < since }
        if (earlier.isEmpty()) return null
        val today = all.filter { it.start >= since }
        if (today.isEmpty()) return null
        val before = Records.compute(earlier)
        val after = Records.compute(all)
        val topToday = Records.compute(today)
        return when {
            topToday.topKmh > before.topKmh && after.topKmh == topToday.topKmh ->
                ctx.getString(R.string.cd_record_top_speed, Fmt.speed(ctx, topToday.topKmh))
            topToday.longestKm >= 1.0 && topToday.longestKm > before.longestKm ->
                ctx.getString(R.string.cd_record_longest, Fmt.distance(ctx, topToday.longestKm * 1000.0, 1))
            after.bestDayKm > before.bestDayKm + 0.05 && Records.dayKey(after.bestDay) == Records.dayKey(since) ->
                ctx.getString(R.string.cd_record_best_day, Fmt.distance(ctx, after.bestDayKm * 1000.0, 1))
            else -> null
        }
    }

    private fun farewellBitmap(ctx: Context, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = scale(w, h)
        background(ctx, c, w, h, photo = false)
        val x = 44f * s
        c.drawText(ctx.getString(R.string.dc_bye_title).uppercase(), x, 62f * s, paint(GOLD, 24f * s, font(ctx, R.font.archivo_semibold), 0.08f))
        // Today = saved trips + the ride in progress.
        val since = TripsListActivity.startOfDay(System.currentTimeMillis())
        val today = try { TripStore.summaries(ctx).filter { it.start >= since } } catch (_: Exception) { emptyList() }
        val live = TripLogger.current?.takeIf { it.recording }?.snapshot()
        val km = today.sumOf { it.distanceKm } + (live?.distanceMeters ?: 0.0) / 1000.0
        val ms = today.sumOf { it.movingTimeMs } + (live?.movingTimeMs ?: 0L)
        val max = maxOf(today.maxOfOrNull { it.maxKmh } ?: 0, ((live?.maxSpeedMs ?: 0f) * 3.6f).toInt())
        val avg = if (ms > 0) (km * 3_600_000.0 / ms).toInt() else 0
        val big = paint(WHITE, 64f * s, font(ctx, R.font.archivo_black))
        val bigGold = paint(GOLD, 64f * s, font(ctx, R.font.archivo_black))
        val small = paint(MUTED, 24f * s, font(ctx, R.font.archivo_regular))
        val mi = Fmt.imperial(ctx)
        val items = listOf(
            String.format(Locale.getDefault(), "%.1f", FmtCore.distanceValue(km * 1000.0, mi)) to R.string.dc_km_today,
            "${ms / 60_000}" to R.string.dc_min,
            "${FmtCore.speedValue(avg.toDouble(), mi)}" to R.string.dc_kmh_avg,
            "${FmtCore.speedValue(max.toDouble(), mi)}" to R.string.dc_kmh_max,
        )
        var cx = x
        val y0 = 160f * s
        val tall = TallLayout.isTall(w, h)
        for ((i, it) in items.withIndex()) {
            val p = if (i == 0) bigGold else big
            // Two by two on a portrait dash.
            val yi = if (tall) y0 + (i / 2) * 130f * s else y0
            if (tall) cx = if (i % 2 == 0) x else w / 2f
            c.drawText(it.first, cx, yi, p)
            val label = FmtCore.relabel(ctx.getString(it.second), mi)
            c.drawText(label, cx, yi + 32f * s, small)
            cx += maxOf(p.measureText(it.first), small.measureText(label)) + 40f * s
        }
        var y = y0 + (if (tall) 240f else 110f) * s
        val record = try { recordLine(ctx, TripStore.summaries(ctx), since) } catch (_: Exception) { null }
        if (record != null) {
            val rp = paint(GOLD, 28f * s, font(ctx, R.font.archivo_semibold))
            fit(rp, record, w - x - 24f * s)
            c.drawText("🏆 $record", x, y - 30f * s, rp)
            y += 30f * s
        }
        val chip = paint(WHITE, 26f * s, font(ctx, R.font.archivo_regular))
        if (Parking.get(ctx) != null) {
            val t = "🅿️ " + ctx.getString(if (Parking.hasPhoto(ctx)) R.string.dc_parked_photo else R.string.dc_parked)
            val tw = chip.measureText(t)
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF263029.toInt() }
            c.drawRoundRect(x, y - 34f * s, x + tw + 36f * s, y + 18f * s, 26f * s, 26f * s, bg)
            c.drawText(t, x + 18f * s, y, chip)
            y += 80f * s
        }
        wx(ctx)?.takeIf { it.rainTomorrow >= 50 }?.let {
            c.drawText("🌧️ " + ctx.getString(R.string.dc_rain_tomorrow, it.rainTomorrow), x, y, small)
        }
        return bmp
    }
}

/** An outside temperature is shown for one hour at most; after that it is an old forecast, not the temperature. */
internal fun tempIsCurrent(at: Long, now: Long): Boolean = now - at in 0..60 * 60_000L
