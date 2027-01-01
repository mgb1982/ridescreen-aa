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
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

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
    /** Painted at least this often on a dash that does not ask. */
    const val SLOWEST_MS = 250L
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
    /** The welcome when the bike connects with the RideScreen map: the short one, with the weather. On at first. */
    fun helloOn(ctx: Context) = prefs(ctx).getBoolean("hello", true)
    fun setHello(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("hello", on).apply()

    /** 0..100 while [State.PREPARING]. */
    val percent: Int get() = film?.let { it.done * 100 / it.cams.size } ?: 0
    val now: Long get() = reel?.feed?.now() ?: (SystemClock.uptimeMillis() - startedAt)
    /** What the dash is getting: the film made into video beforehand. Null: it is painted as it goes. */
    @Volatile internal var reel: LiftOffReel? = null
        private set
    /**
     * It covers the whole dash, and not about to end: what is under it rests. Each step of the map would be one more picture
     * for the dash to take, the same as the one before.
     */
    val covers: Boolean get() = state == State.PLAYING && reel == null && (scene?.times?.at(now + 1_200)?.part ?: LiftOffPlan.Part.DONE) < LiftOffPlan.Part.OUT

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

    // ---- the welcome over the map

    private var lastHelloAt = 0L
    /** The one that is on is the welcome. */
    private var greeting = false
    private fun ridden(): Double? = try { TripLogger.current?.takeIf { it.recording }?.snapshot()?.distanceMeters } catch (_: Exception) { null }
    private fun greets(app: Context): Boolean =
        LiftOffPlan.greets(speed(app), ridden(), if (lastHelloAt == 0L) null else SystemClock.elapsedRealtime() - lastHelloAt)

    /** The map is on its way to the bike: what the welcome needs gets ready while they connect. */
    fun expect(ctx: Context, connecting: Boolean = true) {
        val app = ctx.applicationContext
        if (!helloOn(app) || autoOn(app) || state != State.IDLE || !greets(app)) return
        try { DashCards.refreshWeather(app) } catch (_: Exception) {}
        locate(app) { if (state == State.IDLE && greets(app)) RideExtras.lastLocation(app, PLACE_AGE_MS)?.let {
            val (w, h) = size(app)
            val before = kept?.film
            val f = filmFor(app, it, w, h, hello = true).first
            if (f !== before) LogBus.log("[LIFTOFF] the welcome's film gets made meanwhile, ${w}x$h")
            // With the bike on its way, into video too: then it is there the moment the dash asks.
            if (connecting && made?.film !== f) { made?.reel?.cancel(); made = Made(f).also { m -> make(app, it, m); main.postDelayed({ if (made === m) { made = null; m.reel?.cancel() } }, FRESH_MS) } }
        } }
    }

    /** The app is open and the bike will show the map: a good moment to have the welcome ready, if nothing else is going on. */
    fun expectSoon(ctx: Context) {
        val app = ctx.applicationContext
        if (ConnectMode.load(app) != ConnectMode.MAP || BikeMemory.lastQr(app) == null) return
        main.postDelayed({ if (!ConnectionState.phase.inUse && state == State.IDLE) expect(app, connecting = false) }, 2_500)
    }

    /** The dash has begun to ask for the map's picture: again and again in one ride, so it is only the first that counts. */
    fun onMapSeen(ctx: Context) {
        val app = ctx.applicationContext
        main.post {
            if (autoOn(app)) { onDashReady(app); return@post }
            if (!helloOn(app) || state != State.IDLE || !greets(app)) return@post
            lastHelloAt = SystemClock.elapsedRealtime()
            greet(app, lastHelloAt)
        }
    }

    /** As soon as the map is there and the place known; if that takes long, the map is worth more than a greeting. */
    private fun greet(app: Context, since: Long) {
        if (state != State.IDLE || LiftOffPlan.moving(speed(app))) return
        val fix = RideExtras.lastLocation(app, PLACE_AGE_MS)
        // Made into video already, it needs no map: it is the first thing on the dash, instead of a map still empty.
        if (fix != null && (made?.reel?.ready == true || (DashOnMap.live && SystemClock.elapsedRealtime() - since > 500))) { hello(app, fix); return }
        if (SystemClock.elapsedRealtime() - since < 8_000) main.postDelayed({ greet(app, since) }, 250)
        else LogBus.log("[LIFTOFF] no welcome: ${if (fix == null) "the place is not known" else "no map on the dash"}")
    }

    private fun hello(app: Context, fix: android.location.Location) {
        val id = ++job
        val (w, h) = size(app)
        val f = filmFor(app, fix, w, h, hello = true).first
        film = f
        greeting = true
        state = State.PREPARING
        onChange?.invoke()
        val old = made
        val m = old?.takeIf { it.film === f && it.reel?.failed != true && SystemClock.elapsedRealtime() - it.at < FRESH_MS } ?: Made(f).also { make(app, fix, it) }
        if (m !== old) old?.reel?.cancel()
        made = null
        begin(app, id, m, null, SystemClock.elapsedRealtime())
    }

    /** What is ready of a welcome or of a whole film: its scenes and, as it gets made, its video. */
    private class Made(val film: LiftOffFilm) {
        val at = SystemClock.elapsedRealtime()
        @Volatile var info: LiftOffInfo? = null
        @Volatile var bare: LiftOffScene? = null
        @Volatile var whole: LiftOffScene? = null
        @Volatile var reel: LiftOffReel? = null
    }
    private var made: Made? = null
    /** The hour and the weather of the greeting do for this long. */
    private const val FRESH_MS = 4 * 60_000L
    /** The dash waits this long for a video: then it is painted as it goes. */
    private const val REEL_WAIT_MS = 6_000L
    /** Asked for by the rider, who sees on the phone how it goes: worth a longer wait. */
    private const val LAUNCH_WAIT_MS = 25_000L

    private fun make(app: Context, fix: android.location.Location, m: Made) {
        val f = m.film
        Thread({
            val rider = LiftOffPlan.Spot(fix.latitude, fix.longitude)
            val info = LiftOffInfo(name = bikeName(app), photo = photo(app), checks = emptyList(), riders = emptyList(), more = 0, rider = rider,
                groundM = if (fix.hasAltitude()) fix.altitude else null, route = null, speedMax = 0, rpmMax = 0, speedUnit = "", nowMs = System.currentTimeMillis(),
                hello = DashCards.greeting(app).uppercase(), sky = { DashCards.skyInWords(app) })
            val globe = LiftOffGlobe.load(app)
            val whole = LiftOffScene(app, info, globe, f, LiftOffPlan.Times(false, f.cams.size * 1000L / f.fps, hello = true))
            val bare = LiftOffScene(app, info, globe, null, LiftOffPlan.Times(false, null, hello = true))
            m.info = info; m.bare = bare; m.reel = reel(app, f, whole, bare); m.whole = whole
        }, "liftoff").start()
    }

    /** [whole] into video, or [bare] from the end of its greeting on if there is no film by then. */
    private fun reel(app: Context, f: LiftOffFilm, whole: LiftOffScene, bare: LiftOffScene?): LiftOffReel {
        val fps = prefs(app).getInt("fps_${f.w}x${f.h}", LiftOffPlan.FPS).coerceIn(8, LiftOffPlan.FPS)
        val frame = 1000.0 / fps
        var on = whole.twin()
        // The first picture of the map falls on a picture of the reel, and so do all the others.
        val first = whole.times.start(LiftOffPlan.Part.FILM) % frame
        return LiftOffReel(f.w, f.h, fps, LiftOffReel.format(app, f.w, f.h), first, { on.times.start(LiftOffPlan.Part.OUT) }, gate@{ ms, ahead ->
            val at = on.times.at(ms)
            if (bare != null && at.part == LiftOffPlan.Part.HELLO && at.length - at.ms < 500 && on !== bare && !LiftOffPlan.ready(f.done, f.enough, f.pace, LiftOffPlan.GLOBE_MS, f.fps / 2)) {
                if (f.failed || f.cancelled || (ahead < AHEAD_MS && ms > LiftOffPlan.HELLO_MAX_MS)) {
                    LogBus.log("[LIFTOFF] the welcome goes without the film: ${f.done} of ${f.cams.size}")
                    f.cancel()
                    bare.times.helloMs = whole.times.helloMs
                    on = bare
                    main.post { if (scene === whole) scene = bare }
                } else if (ahead > AHEAD_MS) return@gate false
                // The dash is about to run out of greeting: some more of it.
                else whole.times.helloMs += Math.round(10 * frame)
            }
            // A picture that comes in time is better than one bent to look like it.
            !(at.part == LiftOffPlan.Part.FILM && on !== bare && ahead > AHEAD_MS && f.done < f.cams.size && !f.failed && !f.cancelled)
        }) { c, ms -> on.draw(c, f.w, f.h, ms) }.also { it.shown = { on }; it.start() }
    }
    private const val AHEAD_MS = 900L

    /** Plays [m] as soon as its video can go without a stop; painted as it goes if that is not to be. */
    private fun begin(app: Context, id: Int, m: Made, tune: ShortArray?, since: Long) {
        if (id != job || state != State.PREPARING) { m.reel?.cancel(); return }
        val whole = m.whole; val info = m.info; val r = m.reel
        val waited = SystemClock.elapsedRealtime() - since
        if (whole != null && info != null) {
            if (r != null && r.ready) { play(app, id, whole, tune, info, r); return }
            if (r == null || r.failed || waited > (if (greeting) REEL_WAIT_MS else LAUNCH_WAIT_MS)) {
                if (r != null && !r.failed) { LogBus.log("[LIFTOFF] the reel is late: painted as it goes"); r.cancel() }
                play(app, id, whole, tune, info, null)
                m.bare?.let { if (greeting) hold(id, whole, it) }
                return
            }
        }
        main.postDelayed({ begin(app, id, m, tune, since) }, 40)
    }

    /** The greeting stays until the fall can be seen without a stop, and without a film it goes on to its end. */
    private fun hold(id: Int, whole: LiftOffScene, bare: LiftOffScene) {
        if (id != job || state != State.PLAYING || reel != null) return
        val f = film ?: return
        val left = whole.times.helloMs - now
        if (left <= 0) return
        if (left < 500 && !LiftOffPlan.ready(f.done, f.enough, f.pace, LiftOffPlan.GLOBE_MS, f.fps / 2)) {
            if (f.failed || now > LiftOffPlan.HELLO_MAX_MS) {
                LogBus.log("[LIFTOFF] the welcome goes without the film: ${f.done} of ${f.cams.size}")
                f.cancel()
                bare.times.helloMs = whole.times.helloMs
                scene = bare
                return
            }
            whole.times.helloMs = now + 700
        }
        main.postDelayed({ hold(id, whole, bare) }, 100)
    }

    /** Asks the phone where it is unless it has known lately; [then] on the main thread, once or more. */
    fun locate(ctx: Context, then: () -> Unit) {
        val app = ctx.applicationContext
        then()
        if (RideExtras.lastLocation(app, 60_000L) != null) return
        if (ContextCompat.checkSelfPermission(app, android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager ?: return
        for (p in listOf(android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.GPS_PROVIDER)) try {
            if (lm.isProviderEnabled(p)) LocationManagerCompat.getCurrentLocation(lm, p, null as android.os.CancellationSignal?, ContextCompat.getMainExecutor(app)) { l -> if (l != null) then() }
        } catch (_: Exception) {}
    }

    /** The film for where the rider is: the last one if it still does, even half made, or a new one that starts right now. */
    private fun filmFor(app: Context, fix: android.location.Location, w: Int, h: Int, hello: Boolean = false): Pair<LiftOffFilm, List<LiftOffPlan.Spot>?> {
        val rider = LiftOffPlan.Spot(fix.latitude, fix.longitude)
        val route = ActiveRoute.current
        val line = if (hello) null else route?.points?.map { LiftOffPlan.Spot(it.lat, it.lon) }?.let(::thin)?.takeIf { LiftOffPlan.flyable(rider, it) }
        val key = "$w|$h|${if (hello) "hello" else if (line == null || route == null) "-1" else route.revision.toString()}"
        val old = kept
        if (old != null && old.key == key && LiftOffPlan.metres(old.at, rider) < SAME_PLACE_M && !old.film.failed && !old.film.cancelled) return (old.film to line)
        old?.film?.cancel()
        val heading = if (fix.hasBearing()) fix.bearing.toDouble() else 20.0
        val f = LiftOffFilm(app, w, h, LiftOffStyle.json(line), LiftOffPlan.cameras(rider, heading, line, hello), if (hello) LiftOffPlan.HELLO_FPS else LiftOffPlan.FPS, if (hello) LiftOffStore(app, rider) else null)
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
        if (greeting) stop("the whole film is wanted")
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
            val m = Made(f)
            m.info = info; m.whole = whole
            if (DashOnMap.live || AaVideoBridge.pipeline != null) m.reel = reel(app, f, whole, null)
            val tune = if (soundOn(app)) LiftOffSound.make(whole.times, info.checks.size, info.riders.size) else null
            main.post { if (id == job && state == State.PREPARING) wait(app, id, m, bare, tune, info, SystemClock.elapsedRealtime()) else m.reel?.cancel() }
        }, "liftoff").start()
        return Answer.GOING
    }

    private fun wait(app: Context, id: Int, m: Made, bare: LiftOffScene, tune: ShortArray?, info: LiftOffInfo, since: Long) {
        if (id != job || state != State.PREPARING) { m.reel?.cancel(); return }
        val f = film ?: return
        val whole = m.whole ?: return
        val t = SystemClock.elapsedRealtime()
        if (f.done != seenDone) { seenDone = f.done; seenAt = t }
        val late = t - since > WAIT_MS || t - maxOf(seenAt, since) > STUCK_MS
        when {
            f.failed || late -> {
                if (late) { LogBus.log("[LIFTOFF] the film is taking too long: without it"); f.cancel() }
                val quiet = if (tune == null) null else LiftOffSound.make(bare.times, info.checks.size, info.riders.size)
                m.reel?.let { m.reel = null; it.cancel(); m.reel = reel(app, f, bare, null) }
                m.whole = bare
                begin(app, id, m, quiet, t)
            }
            LiftOffPlan.ready(f.done, f.cams.size, f.pace, whole.times.start(LiftOffPlan.Part.FILM)) -> begin(app, id, m, tune, t)
            else -> { onChange?.invoke(); main.postDelayed({ wait(app, id, m, bare, tune, info, since) }, 150) }
        }
    }

    private fun play(app: Context, id: Int, s: LiftOffScene, tune: ShortArray?, info: LiftOffInfo, r: LiftOffReel?) {
        if (LiftOffPlan.moving(speed(app))) { r?.cancel(); stop("moving"); return }
        scene = s
        startedAt = SystemClock.uptimeMillis() + 120
        reel = r
        state = State.PLAYING
        LogBus.log("[LIFTOFF] playing${if (greeting) " the welcome" else ""}, ${s.times.total / 1000} s, ${film?.let { "${it.done} of ${it.cams.size} pictures, ${it.pace.toInt()} ms each" }}, ${if (r == null) "painted as it goes" else "reel at ${r.feed.fps}/s, ${r.feed.size} made"}")
        DashOnMap.host?.show(true)
        if (r == null) AaVideoBridge.pipeline?.setShow { w, h -> picture(w, h) }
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
            (reel?.feed?.idleMs ?: 0L) > 3_000 -> stop("the dash does not ask any more")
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
        greeting = false
        reel?.let { r -> reel = null; r.cancel(); r.server?.afterReel() }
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

    /** The last pictures of the reel are on their way: from here on the end is painted, over the map. Any thread. */
    fun onReelEnding() {
        main.post {
            val r = reel
            if (state != State.PLAYING || r == null) return@post
            r.shown()?.let { scene?.sameSky(it) }
            DashOnMap.host?.show(true)
            AaVideoBridge.pipeline?.setShow { w, h -> picture(w, h) }
        }
    }

    /** The dash has the whole reel. Any thread. */
    internal fun onReelOver(ctx: Context, r: LiftOffReel) {
        if (reel !== r) return
        startedAt = SystemClock.uptimeMillis() - (scene?.times?.start(LiftOffPlan.Part.OUT) ?: 0L)
        reel = null
        val f = r.feed
        LogBus.log("[LIFTOFF] reel over: ${f.served} pictures at ${Fmt.decimal(f.rate, 1)}/s, longest gap ${f.longestGap} ms, not made in time ${f.starved}")
        if (f.starved == 0) prefs(ctx).edit().putInt("fps_${r.w}x${r.h}", ReelFeed.fpsAfter(f.fps, f.rate)).apply()
    }

    /** The dash has asked for a picture: the next one is painted now, for when it asks again. Any thread. */
    fun onAsked() {
        if (state != State.PLAYING) return
        DashOnMap.host?.showNext()
        AaVideoBridge.pipeline?.showNext()
    }

    /** Draws the moment it is now; false when there is nothing (more) to show. [dash]: it may be getting the reel. Any thread. */
    fun draw(c: Canvas, w: Int, h: Int, dash: Boolean = false): Boolean {
        val s = scene ?: return false
        if (state != State.PLAYING) return false
        val r = reel
        if (dash && r != null && !r.feed.ending) return true
        // While the reel ends, what will come after it waits at its first picture.
        val t = if (dash && r != null) s.times.start(LiftOffPlan.Part.OUT) else now
        return try { s.draw(c, w, h, t) } catch (e: Exception) { LogBus.log("[LIFTOFF] could not draw: $e"); stop("error"); false }
            catch (_: OutOfMemoryError) { stop("memory"); false }
    }

    // Android Auto's compositor takes pictures, not canvases: one and the same, painted again each time.
    private var canvasBmp: Bitmap? = null
    private fun picture(w: Int, h: Int): Bitmap? {
        val b = canvasBmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { canvasBmp = it }
        val c = Canvas(b)
        c.drawColor(android.graphics.Color.BLACK)
        return if (draw(c, w, h, dash = true)) b else null
    }

    /** At most some 1,500 points: enough for a road seen from a plane. */
    private fun thin(line: List<LiftOffPlan.Spot>): List<LiftOffPlan.Spot> {
        val step = line.size / 1_500 + 1
        return if (step == 1) line else line.filterIndexed { i, _ -> i % step == 0 || i == line.size - 1 }
    }

    private fun bikeName(ctx: Context): String = (try { BikeMemory.selected(ctx)?.name } catch (_: Exception) { null }).orEmpty().ifBlank { "RideScreen" }

    private fun photo(ctx: Context): Bitmap? =
        try {
            BikeMemory.selected(ctx)?.photoPath?.let { path ->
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

    private fun gather(ctx: Context, rider: LiftOffPlan.Spot, ground: Double?, route: ActiveRoute.Snapshot?): LiftOffInfo {
        val photo = photo(ctx)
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
            name = bikeName(ctx), photo = photo, checks = checks, riders = riders, more = if (riders.isEmpty()) 0 else all.size - riders.size,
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

/**
 * "Lift-off" as a view: over the map on the dash, and in the phone's screen. On the dash ([asked]) it is painted each time
 * the dash asks for a picture: painted oftener, the ones it has no time for pile up and are thrown away, and it goes by leaps.
 */
class LiftOffView(context: Context, private val asked: Boolean = false) : View(context) {
    private val again = Runnable { invalidate() }
    override fun onDraw(canvas: Canvas) {
        // One at a time: each picture asked for would leave one more on its way, and they add up.
        removeCallbacks(again)
        if (LiftOff.draw(canvas, width, height, dash = asked)) postDelayed(again, if (asked) LiftOff.SLOWEST_MS else FRAME_MS)
    }
    private companion object { const val FRAME_MS = 32L }
}
