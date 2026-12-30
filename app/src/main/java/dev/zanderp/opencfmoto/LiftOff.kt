// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View

/**
 * "Lift-off" from beginning to end: asks for the film, waits until it can be played without a stop, and plays it on the
 * dash (the map's or Android Auto's) and on the phone's screen, all from one clock. Only with the bike stopped: moving
 * off ends it at once, and so do a crash alert, a touch on the dash and Stop. Main thread.
 */
object LiftOff {
    enum class State { IDLE, PREPARING, PLAYING }
    enum class Answer { GOING, MOVING, NO_PLACE, BUSY }

    @Volatile var state = State.IDLE
        private set
    /** Told of every change, on the main thread. */
    var onChange: (() -> Unit)? = null

    private const val PREFS = "liftoff"
    private const val WAIT_MS = 120_000L
    /** An older place may be another town: better none. */
    const val PLACE_AGE_MS = 10 * 60_000L
    /** No new picture in all this time: there is no internet, or as good as none. */
    private const val STUCK_MS = 25_000L
    /** The last film still does this near where it was made, in metres: a stopped phone's place dances. */
    private const val SAME_PLACE_M = 60.0
    private const val AGAIN_MS = 10 * 60_000L
    private val main = Handler(Looper.getMainLooper())
    private var scene: LiftOffScene? = null
    private var film: LiftOffFilm? = null
    private var voice: GpxVoice? = null
    private var sound: LiftOffSound.Playing? = null
    private var pcm: ShortArray? = null
    @Volatile private var startedAt = 0L
    private var job = 0
    private var seenDone = -1
    private var seenAt = 0L
    private var lastAutoAt = 0L
    /** The film of the last place: a second go starts at once. */
    private var kept: Kept? = null
    private class Kept(val at: LiftOffPlan.Spot, val key: String, val film: LiftOffFilm)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun soundOn(ctx: Context) = prefs(ctx).getBoolean("sound", true)
    fun setSound(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("sound", on).apply()
    fun voiceOn(ctx: Context) = prefs(ctx).getBoolean("voice", true)
    fun setVoice(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("voice", on).apply()
    /** By itself once the bike connects. Off at first. */
    fun autoOn(ctx: Context) = prefs(ctx).getBoolean("auto", false)
    fun setAuto(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("auto", on).apply()

    /** 0..100 while [State.PREPARING]. */
    val percent: Int get() = film?.let { it.done * 100 / it.cams.size } ?: 0
    val now: Long get() = SystemClock.uptimeMillis() - startedAt

    /** The size of the dash that is connected, or that of the bike in use. */
    private fun size(ctx: Context): Pair<Int, Int> {
        (DashOnMap.host as? View)?.let { if (it.width > 0 && it.height > 0) return it.width to it.height }
        AaVideoBridge.pipeline?.canvasSize()?.let { return it }
        return DashboardMode.previewSize(ctx)
    }

    private fun speed(ctx: Context): Double? = try { DashboardMode.collect(ctx).speedKmh } catch (_: Exception) { null }

    /** The projection has just started: plays it if the rider wants it so, once each time, never on the way back from a cut. */
    fun onDashReady(ctx: Context) {
        val app = ctx.applicationContext
        main.post {
            val t = SystemClock.elapsedRealtime()
            if (!autoOn(app) || (lastAutoAt != 0L && t - lastAutoAt < AGAIN_MS)) return@post
            lastAutoAt = t
            main.postDelayed({ if (state == State.IDLE && !LiftOffPlan.moving(speed(app))) launch(app) }, 4_000)
        }
    }

    /** The film for where the rider is: the last one if it still does, even half made, or a new one that starts right now. */
    private fun filmFor(app: Context, fix: android.location.Location, w: Int, h: Int): Pair<LiftOffFilm, List<LiftOffPlan.Spot>?> {
        val rider = LiftOffPlan.Spot(fix.latitude, fix.longitude)
        val route = ActiveRoute.current
        val line = route?.points?.map { LiftOffPlan.Spot(it.lat, it.lon) }?.let(::thin)?.takeIf { LiftOffPlan.flyable(rider, it) }
        val key = "$w|$h|${if (line == null) -1 else route.revision}"
        val old = kept
        if (old != null && old.key == key && LiftOffPlan.metres(old.at, rider) < SAME_PLACE_M && !old.film.failed && !old.film.cancelled) return (old.film to line)
        old?.film?.cancel()
        val heading = if (fix.hasBearing()) fix.bearing.toDouble() else 20.0
        val f = LiftOffFilm(app, w, h, LiftOffStyle.json(line), LiftOffPlan.cameras(rider, heading, line))
        f.start()
        kept = Kept(rider, key, f)
        return f to line
    }

    /** Its screen is open: the film gets made while the rider reads, so that "launch" is at once or nearly. */
    fun warm(ctx: Context) {
        val app = ctx.applicationContext
        if (state != State.IDLE || LiftOffPlan.moving(speed(app))) return
        val fix = RideExtras.lastLocation(app, PLACE_AGE_MS) ?: return
        val (w, h) = size(app)
        filmFor(app, fix, w, h)
    }

    /** Its screen closes without a launch: a half-made film stops there; a whole one stays for the next time. */
    fun cool() {
        val k = kept ?: return
        if (state == State.IDLE && k.film.done < k.film.cams.size) { k.film.cancel(); kept = null }
    }

    fun launch(ctx: Context): Answer {
        val app = ctx.applicationContext
        if (state != State.IDLE) return Answer.BUSY
        if (LiftOffPlan.moving(speed(app))) return Answer.MOVING
        val fix = RideExtras.lastLocation(app, PLACE_AGE_MS) ?: return Answer.NO_PLACE
        val rider = LiftOffPlan.Spot(fix.latitude, fix.longitude)
        val (w, h) = size(app)
        val id = ++job
        val route = ActiveRoute.current
        val (f, line) = filmFor(app, fix, w, h)
        film = f
        state = State.PREPARING
        if (voiceOn(app)) voice = GpxVoice(app)
        LogBus.log("[LIFTOFF] getting ready: ${f.cams.size} pictures of ${w}x$h, ${if (line == null) "no route" else "with the route"}, ${if (DashOnMap.live) "map" else if (AaVideoBridge.pipeline != null) "Android Auto" else "phone only"}")
        onChange?.invoke()
        Thread({
            // The photo, the globe and the sound take their time: not on the main thread.
            val info = gather(app, rider, if (fix.hasAltitude()) fix.altitude else null, if (line == null) null else route)
            val globe = LiftOffGlobe.load(app)
            fun build(withFilm: Boolean): LiftOffScene {
                val times = LiftOffPlan.Times(info.riders.isNotEmpty(), if (withFilm) f.cams.size * 1000L / LiftOffPlan.FPS else null)
                return LiftOffScene(app, info, globe, if (withFilm) f else null, times)
            }
            val whole = build(true)
            val bare = build(false)
            val tune = if (soundOn(app)) LiftOffSound.make(whole.times, info.checks.size, info.riders.size) else null
            main.post { if (id == job && state == State.PREPARING) wait(app, id, whole, bare, tune, info, SystemClock.elapsedRealtime()) }
        }, "liftoff").start()
        return Answer.GOING
    }

    private fun wait(app: Context, id: Int, whole: LiftOffScene, bare: LiftOffScene, tune: ShortArray?, info: LiftOffInfo, since: Long) {
        if (id != job || state != State.PREPARING) return
        val f = film ?: return
        val t = SystemClock.elapsedRealtime()
        if (f.done != seenDone) { seenDone = f.done; seenAt = t }
        val late = t - since > WAIT_MS || t - maxOf(seenAt, since) > STUCK_MS
        when {
            f.failed || late -> {
                if (late) { LogBus.log("[LIFTOFF] the film is taking too long: without it"); f.cancel() }
                val quiet = if (tune == null) null else LiftOffSound.make(bare.times, info.checks.size, info.riders.size)
                play(app, id, bare, quiet, info)
            }
            LiftOffPlan.ready(f.done, f.cams.size, f.pace, whole.times.start(LiftOffPlan.Part.FILM)) -> play(app, id, whole, tune, info)
            else -> { onChange?.invoke(); main.postDelayed({ wait(app, id, whole, bare, tune, info, since) }, 150) }
        }
    }

    private fun play(app: Context, id: Int, s: LiftOffScene, tune: ShortArray?, info: LiftOffInfo) {
        if (LiftOffPlan.moving(speed(app))) { stop("moving"); return }
        scene = s
        startedAt = SystemClock.uptimeMillis() + 120
        state = State.PLAYING
        LogBus.log("[LIFTOFF] playing, ${s.times.total / 1000} s")
        DashOnMap.host?.show(true)
        AaVideoBridge.pipeline?.setShow { w, h -> picture(w, h) }
        if (tune != null) sound = LiftOffSound.play(app, tune)
        val say = voice
        if (say != null) {
            main.postDelayed({ if (id == job) say.speak(greeting(app, info), logged = "lift-off: the checks") }, 120 + LiftOffPlan.BOOT_MS + 300)
            main.postDelayed({ if (id == job) say.speak(spokenTexts(app).getString(R.string.lo_say_go), logged = "lift-off: go") }, 120 + s.times.start(LiftOffPlan.Part.OUT) - LiftOffPlan.WORDS_MS + 350)
        }
        onChange?.invoke()
        watch(app, id)
    }

    private fun watch(app: Context, id: Int) {
        if (id != job || state != State.PLAYING) return
        val s = scene ?: return
        when {
            LiftOffPlan.moving(speed(app)) -> stop("moving")
            now >= s.times.total -> stop("end")
            else -> main.postDelayed({ watch(app, id) }, 200)
        }
    }

    fun stop(why: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { stop(why) }; return }
        if (state == State.IDLE) return
        LogBus.log("[LIFTOFF] over: $why")
        job++
        if (state == State.PREPARING) film?.cancel()
        state = State.IDLE
        DashOnMap.host?.show(false)
        AaVideoBridge.pipeline?.setShow(null)
        scene = null
        film = null
        sound?.stop(); sound = null
        // The last words may still be in the air.
        val v = voice
        voice = null
        if (v != null) main.postDelayed({ v.shutdown() }, if (why == "end") 2_500 else 0)
        onChange?.invoke()
    }

    /** Draws the moment it is now; false when there is nothing (more) to show. Any thread. */
    fun draw(c: Canvas, w: Int, h: Int): Boolean {
        val s = scene ?: return false
        if (state != State.PLAYING) return false
        return try { s.draw(c, w, h, now) } catch (e: Exception) { LogBus.log("[LIFTOFF] could not draw: $e"); stop("error"); false }
            catch (_: OutOfMemoryError) { stop("memory"); false }
    }

    // Android Auto's compositor takes pictures, not canvases: one and the same, painted again each time.
    private var canvasBmp: Bitmap? = null
    private fun picture(w: Int, h: Int): Bitmap? {
        val b = canvasBmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { canvasBmp = it }
        val c = Canvas(b)
        c.drawColor(android.graphics.Color.BLACK)
        return if (draw(c, w, h)) b else null
    }

    /** At most some 1,500 points: enough for a road seen from a plane. */
    private fun thin(line: List<LiftOffPlan.Spot>): List<LiftOffPlan.Spot> {
        val step = line.size / 1_500 + 1
        return if (step == 1) line else line.filterIndexed { i, _ -> i % step == 0 || i == line.size - 1 }
    }

    private fun gather(ctx: Context, rider: LiftOffPlan.Spot, ground: Double?, route: ActiveRoute.Snapshot?): LiftOffInfo {
        val bike = try { BikeMemory.selected(ctx) } catch (_: Exception) { null }
        val photo = try {
            bike?.photoPath?.let { path ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, o)
                var s = 1
                while (minOf(o.outWidth, o.outHeight) / (s * 2) >= 260) s *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })?.let { b ->
                    val side = minOf(b.width, b.height)
                    GroupProfile.circle(Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side), 260)
                }
            }
        } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
        val d = try { DashboardMode.collect(ctx) } catch (_: Exception) { null }
        val miles = Fmt.imperial(ctx)
        val v = d?.bike?.let { if (miles) it.inMiles() else it }
        val unit = Fmt.distanceUnit(ctx)
        val checks = buildList {
            fun put(label: Int, value: String?) { if (value != null) add(ctx.getString(label) to value) }
            put(R.string.lo_tyres, v?.frontBar?.let { a -> v.rearBar?.let { b -> "${Fmt.decimal(a, 1)} · ${Fmt.decimal(b, 1)} bar" } })
            put(R.string.lo_range, v?.rangeKm?.let { "${Math.round(it)} $unit" })
            put(R.string.lo_fuel, v?.fuelPct?.let { "${Math.round(it)} %" })
            put(R.string.lo_engine, d?.coolant?.let { "${Math.round(it)} °C" })
            put(R.string.lo_battery, d?.volt?.let { "${Fmt.decimal(it, 1)} V" })
            put(R.string.lo_outside, d?.outsideC?.let { "${Math.round(it)} °C" })
            put(R.string.lo_place, "GPS")
            put(R.string.lo_phone, d?.phoneBatteryPct?.let { "$it %" })
            if (DashOnMap.live || AaVideoBridge.pipeline != null) put(R.string.lo_dash, size(ctx).let { "${it.first}×${it.second}" })
        }.take(LiftOffScene.MAX_CHECKS)
        val all = try { if (GroupRide.active) GroupRide.infos().filter { !GroupRide.isHidden(it.id) } else emptyList() } catch (_: Exception) { emptyList() }
        val riders = if (all.size < 2) emptyList() else all.take(MAX_FACES).map { m ->
            val face = if (m.isYou) photo else GroupRide.avatarOf(m.id)?.let { GroupProfile.circle(it, 160) }
            LiftOffInfo.Rider(m.member.name.ifBlank { m.initials }, m.initials, GroupMark.colourOf(m.colourIndex), face)
        }
        return LiftOffInfo(
            name = bike?.name.orEmpty().ifBlank { "RideScreen" }, photo = photo, checks = checks, riders = riders, more = if (riders.isEmpty()) 0 else all.size - riders.size,
            rider = rider, groundM = ground, route = route?.let { ActiveRoute.summaryText(it.distanceM, it.durationSec, miles) },
            speedMax = DashboardMode.speedMax(ctx), rpmMax = DashboardMode.rpmMax(ctx), speedUnit = FmtCore.speedUnit(miles), nowMs = System.currentTimeMillis(),
        )
    }

    private const val MAX_FACES = 8

    private fun greeting(ctx: Context, info: LiftOffInfo): String {
        val t = spokenTexts(ctx)
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val v = BikeBox.now()?.let { if (Fmt.imperial(ctx)) it.inMiles() else it }
        val out = StringBuilder(t.getString(when { hour < 6 || hour >= 21 -> R.string.dc_good_evening; hour < 14 -> R.string.dc_good_morning; else -> R.string.dc_good_afternoon })).append(". ")
        if (v?.frontBar != null && v.rearBar != null) out.append(t.getString(R.string.lo_say_tyres, Fmt.decimal(v.frontBar, 1), Fmt.decimal(v.rearBar, 1))).append(' ')
        v?.rangeKm?.let { out.append(t.getString(if (Fmt.imperial(ctx)) R.string.lo_say_range_mi else R.string.lo_say_range, Math.round(it).toInt())).append(' ') }
        if (info.riders.isNotEmpty()) out.append(t.getString(R.string.lo_say_team, info.riders.size + info.more)).append(' ')
        return out.append(t.getString(R.string.lo_say_ready)).toString()
    }
}

/** "Lift-off" as a view: over the map on the dash, and in the phone's screen. */
class LiftOffView(context: Context, private val onOver: (() -> Unit)? = null) : View(context) {
    override fun onDraw(canvas: Canvas) {
        if (LiftOff.draw(canvas, width, height)) postInvalidateDelayed(FRAME_MS) else onOver?.invoke()
    }
    private companion object { const val FRAME_MS = 32L }
}
