// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Group rides: riders create or join a group with a code and see each other on a map. The client of the Worker's
 * /v2/grp protocol (docs/GROUP-RIDES.md); the rules are in [GroupRideLogic], this object does the network, the GPS
 * and the storage.
 *
 * One request both sends my position and brings everybody's back ("pos"), every 10 s while moving and every 30 s when
 * stopped, with a back-off without coverage. Only the latest fix is sent, never an old one.
 *
 * It posts while something keeps the process and the GPS alive: the app on screen, the bike session, or the group's own
 * foreground service ([GroupRideService], started with the app visible when a group begins; see [GroupKeepAlive]). With
 * none of the three (a group resumed after a restart, app not opened yet) the loop pauses and picks up where it left
 * off; the others see the rider as "no signal" meanwhile. Nothing is sent before the rider
 * accepted the consent text of that group (the callers pass [consent]).
 *
 * The token lives in the app's private storage (group_ride.xml, excluded from backups and device transfer), never in
 * a URL or a log line.
 */
object GroupRide {
    private const val PREFS = "group_ride"
    private const val KEY_SESSION = "session"
    private const val UI_PREFS = "group_ride_ui"
    private const val KEY_NAME = "name"
    private const val PAUSED_CHECK_MS = 15_000L
    private const val SPEED_KEPT_MS = 60_000L
    private const val AA_CARD_SHOW_MS = 4_000L
    private const val AA_CARD_NAMED = 2             // events named on one card; the rest are counted

    private val main = Handler(Looper.getMainLooper())
    private val msgIo = Executors.newSingleThreadExecutor { r -> Thread(r, "group-msg").apply { isDaemon = true } }
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "group-ride").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile private var appCtx: Context? = null

    /** The group this device is in (null: none). */
    @Volatile var session: GroupSession? = null
        private set
    @Volatile var members: List<GroupMember> = emptyList()
    /** 3.2 · The group's live quick messages, as the server last sent them (oldest first). */
    @Volatile var msgs: List<GroupMsg> = emptyList()
        private set
    @Volatile var you: String? = null
        private set
    /** The last problem to tell the rider about (null: all fine). */
    @Volatile var issue: GroupIssue? = null
        private set
    /** True after a post succeeded and until one fails. */
    @Volatile var connected = false
        private set
    /** Counts every change of the members: map views redraw when it moves. */
    @Volatile var revision = 0
        private set
    /** True while the loop is paused because the app is in the background and no bike session is alive. */
    @Volatile var paused = false
        private set

    /** Server clock minus this phone's. */
    @Volatile var skewMs = 0L
        private set
    @Volatile private var failures = 0
    @Volatile private var extraWaitMs = 0L
    @Volatile private var resynced = false
    @Volatile private var inFlight = false
    @Volatile private var generation = 0
    @Volatile private var lastPostAt = 0L           // elapsedRealtime of the last post sent
    @Volatile private var moving = false
    @Volatile private var bikeSession = false
    @Volatile private var fix: Location? = null
    private var events = GroupEventState()          // main thread only
    private var gpsOn = false
    private var gpsEveryMs = 0L
    private var stillSince = 0L                     // elapsedRealtime when the rider was last seen moving (0: not yet)
    private var lifecycleHooked = false

    // Nickname and photo (GroupProfileLogic). Main thread only.
    /** What the server said it can do; empty until an answer says it, so nothing extra is ever sent to an old server. */
    private var caps: Set<String> = emptySet()
    private var profileInFlight = false
    private var profileSent: String? = null          // signature of my profile as the server has it
    private var lastMeAt = 0L
    private var profileStopped = false               // the group has no profile changes left: nothing more is sent
    private val avatarRevs = HashMap<String, String>()
    private val avatars = HashMap<String, android.graphics.Bitmap>()
    private val avatarFailed = HashSet<String>()

    /** True when this server lets a rider change nickname and photo during the ride. */
    val profileSupported: Boolean get() = GroupProfileLogic.CAP_ME in caps
    /** A member's photo, when the server has given one. */
    fun avatarOf(id: String): android.graphics.Bitmap? = if (isHidden(id)) null else avatars[id]

    /** The rider changed nickname or photo: kept on this phone, and sent with the next answer if the server can. */
    fun profileChanged(ctx: Context, newName: String? = null) {
        if (newName != null) {
            val clean = GroupRideLogic.cleanDisplay(newName)
            saveName(ctx, clean)
            session?.let { s -> val u = s.copy(display = clean); session = u; persist(ctx, u) }
        }
        changed()
        syncProfile()
    }

    /** One request at a time: first my own profile if it changed, then one photo of the others that is missing. */
    private fun syncProfile() {
        val s = session ?: return
        val ctx = appCtx ?: return
        if (profileInFlight) return
        val gen = generation
        val nowE = SystemClock.elapsedRealtime()
        if (GroupProfileLogic.CAP_ME in caps && !profileStopped) {
            val source = GroupProfile.source(ctx)
            val sig = GroupProfileLogic.signature(s.display, source, GroupProfile.stamp(ctx))
            if (sig != profileSent && nowE - lastMeAt >= GroupProfileLogic.ME_GAP_MS) {
                val url = GroupRideLogic.url(base(), GroupCall.ME, s.code) ?: return
                profileInFlight = true
                lastMeAt = nowE
                io.execute {
                    val body = GroupProfileLogic.meBody(s.display, GroupProfile.ownBase64(ctx)).toString()
                    val res = request(url, body, s.token)
                    main.post {
                        if (gen != generation) return@post
                        profileInFlight = false
                        // Anything but "done" is tried again later, except a photo the server refuses: not again.
                        when (GroupProfileLogic.afterMe(res.status, GroupRideLogic.parseError(res.body).code)) {
                            GroupProfileLogic.MeNext.DONE -> profileSent = sig
                            GroupProfileLogic.MeNext.STOP -> profileStopped = true
                            GroupProfileLogic.MeNext.RETRY -> Unit
                        }
                        if (res.status !in 200..299) LogBus.log("[GROUP] profile answer ${res.status}")
                    }
                }
                return
            }
        }
        if (GroupProfileLogic.CAP_AV in caps) {
            for (gone in avatarRevs.keys.filter { id -> members.none { it.id == id && it.avatarRev == avatarRevs[id] } }) {
                avatarRevs.remove(gone); avatars.remove(gone)
            }
            val m = GroupProfileLogic.nextToFetch(members.filter { !isHidden(it.id) }, you, avatarRevs, avatarFailed) ?: return
            val rev = m.avatarRev ?: return
            val url = GroupRideLogic.url(base(), GroupCall.AV, s.code) ?: return
            profileInFlight = true
            io.execute {
                val res = request(url, GroupProfileLogic.avBody(m.id).toString(), s.token)
                val got = if (res.status in 200..299) GroupProfileLogic.parseAv(res.body) else null
                val bmp = got?.second?.let { GroupProfile.decode(it) }
                main.post {
                    if (gen != generation) return@post
                    profileInFlight = false
                    if (bmp != null && got != null) { avatarRevs[m.id] = got.first; avatars[m.id] = bmp; changed() }
                    else avatarFailed.add("${m.id}|$rev")
                }
            }
        }
    }

    val available: Boolean get() = BuildConfig.TELEMETRY_URL.isNotBlank()
    val active: Boolean get() = session != null

    fun savedName(ctx: Context): String =
        ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getString(KEY_NAME, "").orEmpty()

    fun saveName(ctx: Context, name: String) {
        ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_NAME, name.take(40)).apply()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        revision++
        appCtx?.let { runCatching { DashboardMode.syncGroup(it) } }
        main.post { for (l in listeners) runCatching { l() } }
    }

    // ---------------------------------------------------------------- start up

    /** Called once from [OpenCfMotoApp]: resumes the group stored by the last run until it expires. */
    fun init(app: Application) {
        appCtx = app.applicationContext
        if (!lifecycleHooked) {
            lifecycleHooked = true
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                override fun onActivityStarted(activity: Activity) { kick(); syncService() }
                override fun onActivityResumed(activity: Activity) {}
                override fun onActivityPaused(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: Activity) {}
            })
        }
        val stored = GroupRideLogic.sessionFromJson(
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SESSION, null),
        )
        if (stored == null) { clearStored(); return }
        if (GroupRideLogic.isExpired(stored.expiresAtMs, System.currentTimeMillis()) || !stored.consented) {
            clearStored()
            return
        }
        session = stored
        LogBus.log("[GROUP] resumed after a restart")
        main.post { schedule(0L) }
    }

    /** Called from [RideExtras.onSession]: the bike session started or ended. */
    fun onSession(active: Boolean) {
        bikeSession = active
        if (active) kick()
    }

    private fun sessionAlive(): Boolean {
        if (bikeSession) return true
        val p = ConnectionState.phase
        return p == Phase.STREAMING || p == Phase.MIRRORING
    }

    /** Whether the loop may post now: the app on screen, the bike session, or the group's own service keeps it alive. */
    fun mayPost(): Boolean = GroupKeepAlive.mayPost(AppVisibility.inForeground, sessionAlive(), GroupRideService.running)

    /**
     * Starts the group's foreground service when a group is active and the app is visible, and stops it when the group
     * is over. Called when a group begins or ends, when a screen opens and when the location permission is answered.
     */
    fun syncService() {
        val ctx = appCtx ?: return
        GroupVoice.sync(ctx)
        main.post {
            val action = GroupKeepAlive.serviceAction(
                session != null, GroupRideService.running, AppVisibility.inForeground, hasLocationPermission(ctx),
            )
            when (action) {
                GroupKeepAlive.ServiceAction.START -> GroupRideService.start(ctx)
                GroupKeepAlive.ServiceAction.STOP -> GroupRideService.stop(ctx)
                GroupKeepAlive.ServiceAction.NONE -> Unit
            }
        }
    }

    /** Riders in the group now (those who left are not counted). */
    fun activeCount(): Int = GroupRideLogic.activeCount(members)

    /** Posts soon (a screen opened or the session started), without breaking the 3 s minimum gap. */
    fun kick() {
        if (session == null) return
        main.post {
            if (session == null || inFlight) return@post
            val since = SystemClock.elapsedRealtime() - lastPostAt
            schedule(maxOf(0L, GroupRideConfig.MIN_GAP_MS - since))
        }
    }

    // ---------------------------------------------------------------- create / join / leave / end

    /** Creates a group and joins it as its first rider. [consent]: the rider accepted the consent text just now. */
    fun create(ctx: Context, display: String, consent: Boolean, done: (GroupIssue?) -> Unit) {
        if (!consent || !available) { done(GroupIssue.NOT_REACHABLE); return }
        val app = ctx.applicationContext
        appCtx = app
        val name = GroupRideLogic.cleanDisplay(display)
        io.execute {
            val url = GroupRideLogic.url(base(), GroupCall.CREATE, null)
            val res = if (url == null) HttpResult(0, null) else request(url, GroupRideLogic.displayBody(name).toString(), null)
            val outcome = GroupRideLogic.outcome(GroupCall.CREATE, res.status, res.body)
            val created = if (outcome == GroupOutcome.Ok) GroupRideLogic.parseCreated(res.body) else null
            main.post {
                if (created == null) {
                    done(GroupRideLogic.issue(outcome) ?: GroupIssue.NOT_REACHABLE)
                    return@post
                }
                begin(
                    app,
                    GroupSession(
                        code = created.code, riderId = created.riderId, token = created.token, expiresAtMs = created.expiresAtMs,
                        display = name, creator = created.creator ?: created.riderId, createdHere = true,
                    ),
                )
                done(null)
            }
        }
    }

    /** Joins the group with [rawCode] (typed, pasted or scanned). */
    fun join(ctx: Context, rawCode: String, display: String, consent: Boolean, done: (GroupIssue?) -> Unit) {
        if (!consent || !available) { done(GroupIssue.NOT_REACHABLE); return }
        val code = GroupRideLogic.normalizeCode(rawCode) ?: GroupRideLogic.codeFromScan(rawCode)
        if (code == null) { done(GroupIssue.WRONG_CODE); return }
        val app = ctx.applicationContext
        appCtx = app
        val name = GroupRideLogic.cleanDisplay(display)
        io.execute {
            val url = GroupRideLogic.url(base(), GroupCall.JOIN, code)
            val res = if (url == null) HttpResult(0, null) else request(url, GroupRideLogic.displayBody(name).toString(), null)
            val outcome = GroupRideLogic.outcome(GroupCall.JOIN, res.status, res.body)
            val joined = if (outcome == GroupOutcome.Ok) GroupRideLogic.parseJoined(res.body) else null
            main.post {
                if (joined == null) {
                    done(GroupRideLogic.issue(outcome) ?: GroupIssue.NOT_REACHABLE)
                    return@post
                }
                begin(
                    app,
                    GroupSession(
                        code = code, riderId = joined.riderId, token = joined.token, expiresAtMs = joined.expiresAtMs,
                        display = name, creator = joined.creator, createdHere = false,
                    ),
                )
                done(null)
            }
        }
    }

    private fun begin(app: Context, s: GroupSession) {
        resetLoop()
        events = GroupEventState()
        session = s
        you = s.riderId
        members = emptyList()
        msgs = emptyList()
        issue = null
        persist(app, s)
        LogBus.log("[GROUP] joined")
        changed()
        syncService()
        schedule(0L)
    }

    /** The rider leaves: stops at once on this phone, tells the server as a best effort. */
    fun leave() {
        val s = session ?: return
        LogBus.log("[GROUP] left")
        finishLocal(null)
        io.execute {
            val url = GroupRideLogic.url(base(), GroupCall.LEAVE, s.code) ?: return@execute
            request(url, "{}", s.token)
        }
    }

    /** The creator ends the group for everybody. [done] gets null when it ended, or why it did not. */
    fun end(done: (GroupIssue?) -> Unit) {
        val s = session ?: return done(null)
        io.execute {
            val url = GroupRideLogic.url(base(), GroupCall.END, s.code)
            val res = if (url == null) HttpResult(0, null) else request(url, "{}", s.token)
            val outcome = GroupRideLogic.outcome(GroupCall.END, res.status, res.body)
            main.post {
                when {
                    outcome == GroupOutcome.Ok || GroupRideLogic.endsMembership(outcome, GroupCall.END) -> {
                        LogBus.log("[GROUP] ended")
                        finishLocal(null)
                        done(null)
                    }
                    else -> done(GroupRideLogic.issue(outcome) ?: GroupIssue.NOT_REACHABLE)
                }
            }
        }
    }

    /** Forgets the group on this phone (left, ended, expired, removed, or the server says it is over). */
    // ---------------------------------------------------------------- the route the group shares

    /** What the creator's "share" ended in. */
    sealed class RouteSent {
        object Done : RouteSent()
        /** One change every 30 s: wait [ms] and press again (nothing is sent by itself). */
        data class Wait(val ms: Long) : RouteSent()
        /** The group has used up its changes of route: the one it has stays. */
        object NoMoreChanges : RouteSent()
        object NotCreator : RouteSent()
        object Failed : RouteSent()
    }

    /** The route of the group as it was received (or sent, on the creator's phone); null when it has none. */
    @Volatile var sharedRoute: SharedRoute? = null
        private set
    /** The revision of [sharedRoute]. */
    @Volatile var sharedRev: String? = null
        private set
    /** True when this server can share a route in the group. */
    val routeSupported: Boolean get() = CAP_ROUTE in caps
    private const val CAP_ROUTE = "rt"
    private var routeInFlight = false
    private var routeBadRev: String? = null      // a revision that could not be read: not asked for again
    private var routeTries = 0
    private var routeRetryAtE = 0L
    private val routeConsent = HashSet<String>() // groups where the creator has read what is sent

    fun routeConsentGiven(): Boolean = session?.code?.let { it in routeConsent } == true
    fun giveRouteConsent() { session?.code?.let { routeConsent.add(it) } }

    /**
     * After every answer: a route the group has and this phone has not is fetched, once per revision. A missing
     * "rt" says nothing (an old server); only an explicit null takes the route away. It is never started by itself.
     */
    private fun syncRoute(pos: GroupPosResponse) {
        if (!routeSupported || !pos.rtPresent) return
        val rev = pos.rt
        if (rev == null) {
            if (sharedRoute != null) { sharedRoute = null; sharedRev = null; LogBus.log("[GROUP] the group has no route any more"); changed() }
            return
        }
        val nowE = SystemClock.elapsedRealtime()
        if (rev == sharedRev || rev == routeBadRev || routeInFlight || nowE < routeRetryAtE) return
        val s = session ?: return
        val url = GroupRideLogic.url(base(), GroupCall.ROUTE_GET, s.code) ?: return
        val gen = generation
        routeInFlight = true
        io.execute {
            val res = request(url, "{}", s.token, maxBytes = GroupRouteLogic.MAX_BODY_BYTES + 4096)
            val route = if (res.status in 200..299) GroupRouteLogic.parse(res.body) else null
            val got = if (res.status in 200..299) GroupRideLogic.parseRt(res.body) else null
            main.post {
                if (gen != generation) return@post
                routeInFlight = false
                when {
                    route != null && got != null -> {
                        sharedRoute = route; sharedRev = got; routeTries = 0
                        LogBus.log("[GROUP] route $got: ${route.line.size} points, ${route.stops.size} stops, ${route.lenM} m")
                        changed()
                    }
                    res.status in 200..299 -> { routeBadRev = rev; LogBus.log("[GROUP] route $rev could not be read: left") }
                    else -> {
                        routeTries++
                        routeRetryAtE = SystemClock.elapsedRealtime() + GroupRouteLogic.retryMs(routeTries)
                    }
                }
            }
        }
    }

    /** The creator shares [route] with the group, replacing the one it had. */
    fun shareRoute(route: SharedRoute, done: (RouteSent) -> Unit) {
        val s = session ?: return done(RouteSent.Failed)
        val url = GroupRideLogic.url(base(), GroupCall.ROUTE, s.code) ?: return done(RouteSent.Failed)
        val body = GroupRouteLogic.toJson(route).toString()
        val gen = generation
        io.execute {
            val res = request(url, body, s.token)
            val rev = if (res.status in 200..299) GroupRideLogic.parseRt(res.body) else null
            val err = GroupRideLogic.parseError(res.body)
            main.post {
                if (gen != generation) return@post
                val out = GroupRouteLogic.sent(res.status, err.code, err.retryMs, rev != null)
                if (out == RouteSent.Done) { sharedRoute = route; sharedRev = rev; changed() }
                LogBus.log("[GROUP] route sent: ${res.status}${if (rev != null) " $rev" else ""} (${body.length} chars)")
                done(out)
            }
        }
    }

    /** 3.2 · A quick message (fuel / wait / stop / help / ok), from the phone or the watch. [done] gets what became of it (GroupRideLogic.quickAnswer). */
    fun sendMsg(k: String, done: (String) -> Unit = {}) {
        val s = session ?: return done("nogroup")
        if (k !in GroupRideLogic.QUICK_KINDS || "mq" !in caps) return done("failed")
        val url = GroupRideLogic.url(base(), GroupCall.MSG, s.code) ?: return done("failed")
        val body = org.json.JSONObject().put("k", k).toString()
        val gen = generation
        // Its own thread: a call for help waited behind a slow position post.
        msgIo.execute {
            val res = request(url, body, s.token)
            val err = GroupRideLogic.parseError(res.body)
            main.post {
                val answer = if (gen != generation) "nogroup" else GroupRideLogic.quickAnswer(res.status, err.code, err.retryMs)
                LogBus.log("[GROUP] quick message $k: ${res.status} → $answer")
                if (answer == "sent") kick()
                done(answer)
            }
        }
    }

    /** The creator stops sharing. The riders who follow the route go on with the copy they have. */
    fun clearRoute(done: (RouteSent) -> Unit) {
        val s = session ?: return done(RouteSent.Failed)
        val url = GroupRideLogic.url(base(), GroupCall.ROUTE_CLEAR, s.code) ?: return done(RouteSent.Failed)
        val gen = generation
        io.execute {
            val res = request(url, "{}", s.token)
            val err = GroupRideLogic.parseError(res.body)
            main.post {
                if (gen != generation) return@post
                val out = GroupRouteLogic.sent(res.status, err.code, err.retryMs, res.status in 200..299)
                if (out == RouteSent.Done) { sharedRoute = null; sharedRev = null; changed() }
                done(out)
            }
        }
    }

    private fun finishLocal(why: GroupIssue?) {
        generation++
        sharedRoute = null; sharedRev = null; routeInFlight = false; routeBadRev = null; routeTries = 0; routeRetryAtE = 0L
        main.removeCallbacks(tick)
        stopGps()
        val app = appCtx
        session = null
        members = emptyList()
        msgs = emptyList()
        you = null
        connected = false
        paused = false
        issue = why
        // The group ended for everybody (its creator ended it, or it expired): one last card over Android Auto.
        if (why == GroupIssue.ENDED) showEvents(GroupEvents.ended(events, SystemClock.elapsedRealtime()).second)
        events = GroupEventState()
        caps = emptySet(); profileInFlight = false; profileSent = null; lastMeAt = 0L; profileStopped = false
        avatarRevs.clear(); avatars.clear(); avatarFailed.clear()
        if (app != null) clearStored()
        syncService()
        changed()
    }

    // ---------------------------------------------------------------- the posting loop

    private val tick = Runnable { runTick() }

    /** elapsedRealtime of the last good answer; 0 without one yet. */
    @Volatile private var lastOkAt = 0L
    private var silentTold = false
    private fun isSilent() = lastOkAt > 0L && SystemClock.elapsedRealtime() - lastOkAt > GroupRideConfig.SILENT_AFTER_MS

    /** The last speed the GPS gave (m/s) and when: a network position carries none. */
    private var gpsSpeed = 0f
    private var gpsSpeedAt = 0L

    /** Speed of a fix in m/s. One without speed is not a rider standing still: the GPS's last one counts for a minute. */
    private fun speedOf(l: Location): Float = when {
        l.hasSpeed() -> l.speed
        gpsSpeedAt > 0L && SystemClock.elapsedRealtime() - gpsSpeedAt < SPEED_KEPT_MS -> gpsSpeed
        else -> 0f
    }

    /**
     * How old a fix is, by the clock that cannot be wrong: with the phone's hour a few seconds off, every GPS fix (which
     * brings the satellites' hour) was thrown away and the rider was invisible to the others without knowing it.
     */
    private fun ageMs(l: Location): Long = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L

    private fun resetLoop() {
        generation++
        failures = 0
        extraWaitMs = 0L
        resynced = false
        inFlight = false
        moving = false
        stillSince = 0L
        connected = false
        lastOkAt = 0L
        silentTold = false
        main.removeCallbacks(tick)
    }

    private fun schedule(delayMs: Long) {
        main.removeCallbacks(tick)
        main.postDelayed(tick, delayMs)
    }

    private fun runTick() {
        val s = session ?: return
        val ctx = appCtx ?: return
        if (inFlight) return
        val now = System.currentTimeMillis()
        if (GroupRideLogic.isExpired(s.expiresAtMs, now + skewMs)) {
            LogBus.log("[GROUP] expired")
            finishLocal(GroupIssue.ENDED)
            return
        }
        if (!mayPost()) {
            // Background with neither a bike session nor the group service: nothing is sent and the GPS is released
            // until the app is seen again.
            if (!paused) { paused = true; changed() }
            stopGps()
            schedule(PAUSED_CHECK_MS)
            return
        }
        if (paused) { paused = false; changed() }
        val loc = freshFix(ctx, now)
        moving = loc != null && GroupRideLogic.isMoving(GroupRideLogic.speedKmh(speedOf(loc).toDouble()))
        // Still for a while: the GPS is asked less often (a stopped rider still posts a fresh position every 30 s).
        val nowE = SystemClock.elapsedRealtime()
        if (moving || stillSince == 0L) stillSince = nowE
        startGps(ctx, GroupKeepAlive.gpsIntervalMs(moving, nowE - stillSince))
        val body = GroupRideLogic.positionBody(
            lat = loc?.latitude, lon = loc?.longitude, speedMps = loc?.let { speedOf(it).toDouble() } ?: 0.0,
            courseDegrees = loc?.takeIf { it.hasBearing() }?.bearing?.toDouble(), fixMs = now - (loc?.let { ageMs(it).coerceAtLeast(0L) } ?: 0L), skewMs = skewMs,
        ).toString()
        val url = GroupRideLogic.url(base(), GroupCall.POS, s.code) ?: return
        val gen = generation
        inFlight = true
        lastPostAt = SystemClock.elapsedRealtime()
        io.execute {
            val sentAt = System.currentTimeMillis()
            val res = request(url, body, s.token)
            val receivedAt = System.currentTimeMillis()
            main.post { onAnswer(gen, res, (sentAt + receivedAt) / 2) }
        }
    }

    private fun onAnswer(gen: Int, res: HttpResult, midMs: Long) {
        if (gen != generation) return
        inFlight = false
        val s = session ?: return
        var extra = 0L
        when (val outcome = GroupRideLogic.outcome(GroupCall.POS, res.status, res.body)) {
            GroupOutcome.Ok -> {
                val pos = GroupRideLogic.parsePos(res.body)
                if (pos == null) {
                    failures++; connected = false; issue = GroupIssue.NOT_REACHABLE
                } else {
                    failures = 0; resynced = false; connected = true; issue = null
                    lastOkAt = SystemClock.elapsedRealtime(); silentTold = false
                    pos.serverTsMs?.let { skewMs = GroupRideLogic.skewMs(it, midMs) }
                    members = pos.members
                    you = pos.you
                    caps = pos.caps
                    msgs = pos.mq
                    syncProfile()
                    syncRoute(pos)
                    val creator = pos.creator
                    val expires = pos.expiresAtMs ?: s.expiresAtMs
                    if (creator != s.creator || expires != s.expiresAtMs) {
                        val updated = s.copy(creator = creator ?: s.creator, expiresAtMs = expires)
                        session = updated
                        appCtx?.let { persist(it, updated) }
                    }
                    val heard = infos().filter { !isHidden(it.id) }   // no notices about a hidden rider
                    val (next, notices) = GroupEvents.step(events, heard, moving, SystemClock.elapsedRealtime(), routeView())
                    events = next
                    showEvents(notices)
                }
            }
            is GroupOutcome.Resync -> {
                skewMs = GroupRideLogic.skewMs(outcome.serverTsMs, midMs)
                if (!resynced) { resynced = true; extra = GroupRideConfig.MIN_GAP_MS } else { resynced = false }
            }
            GroupOutcome.DropFix -> Unit   // a bug on our side: that fix is dropped, the next post is a normal one
            is GroupOutcome.Wait -> { extra = outcome.ms; issue = GroupIssue.WAITING; connected = false }
            GroupOutcome.UpgradeRequired -> { extra = GroupRideConfig.UPGRADE_WAIT_MS; issue = GroupIssue.UPDATE_NEEDED; connected = false }
            GroupOutcome.GroupOver, GroupOutcome.NotMember -> {
                LogBus.log("[GROUP] over for this device (${res.status})")
                finishLocal(GroupRideLogic.issue(outcome))
                return
            }
            else -> {
                failures++
                // One lost post is a blip (the phone changing network, a tunnel mouth): the next one goes in ten
                // seconds. Only a second one in a row is told to the rider (test of 15 Dec 2026: "no connection
                // with the group's server" came up on reopening the app, with everything working).
                if (failures >= 2) { connected = false; issue = GroupRideLogic.issue(outcome) ?: GroupIssue.NOT_REACHABLE }
                if (isSilent() && !silentTold) {
                    silentTold = true
                    LogBus.log("[GROUP] no answer for ${GroupRideConfig.SILENT_AFTER_MS / 1000} s: the others are shown without signal")
                    appCtx?.let { sayOnDash(it, it.getString(R.string.grp_issue_not_reachable)) }
                }
            }
        }
        if (res.status !in 200..299) LogBus.log("[GROUP] post answer ${res.status}, failures=$failures")
        extraWaitMs = extra
        changed()
        schedule(GroupRideLogic.nextDelayMs(moving, failures, extra, offline = res.status <= 0, chance = Math.random()))
    }

    // ---------------------------------------------------------------- location

    private val gps = LocationListener { l ->
        val old = fix
        val takes = old == null || GroupKeepAlive.takesFix(
            newIsGps = l.provider == LocationManager.GPS_PROVIDER,
            oldIsGps = old.provider == LocationManager.GPS_PROVIDER,
            oldAgeMs = (l.elapsedRealtimeNanos - old.elapsedRealtimeNanos) / 1_000_000L,
        )
        if (takes) fix = l
        if (l.hasSpeed()) { gpsSpeed = l.speed; gpsSpeedAt = SystemClock.elapsedRealtime() }
    }

    @SuppressLint("MissingPermission")
    private fun startGps(ctx: Context, everyMs: Long) {
        if (!hasLocationPermission(ctx)) return
        if (gpsOn && gpsEveryMs == everyMs) return
        if (gpsOn) LocationHub.unsubscribe(this)   // another interval: swap the subscription
        gpsEveryMs = everyMs
        gpsOn = LocationHub.subscribe(
            ctx, this,
            // The network position too: indoors, in a garage or with the phone in a bag there is no GPS, and a rider
            // with no fresh position is shown to the others as "no signal" (mixed test with an iPhone, 10 Dec 2026).
            listOf(
                LocationFanout.Spec(LocationManager.GPS_PROVIDER, everyMs, 0f),
                LocationFanout.Spec(LocationManager.NETWORK_PROVIDER, maxOf(everyMs, 10_000L), 0f),
            ),
            gps, Looper.getMainLooper(),
        )
    }

    private fun stopGps() {
        if (!gpsOn) return
        gpsOn = false
        LocationHub.unsubscribe(this)
    }

    fun hasLocationPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The newest fix not older than 45 s (our own subscription, or what the trip recorder / the system last saw). */
    private fun freshFix(ctx: Context, now: Long): Location? {
        val own = fix?.takeIf { GroupRideLogic.fixIsUsable(ageMs(it)) }
        val other = if (own == null) RideExtras.lastLocation(ctx, GroupRideConfig.MAX_FIX_AGE_MS) else null
        return own ?: other?.takeIf { GroupRideLogic.fixIsUsable(ageMs(it)) }
    }

    // ---------------------------------------------------------------- what the screens read

    /** Where I am for distances: the last good fix of this phone, else my own entry from the server. */
    fun myPosition(): Triple<Double, Double, Double?>? {
        val f = fix?.takeIf { GroupRideLogic.fixIsUsable(ageMs(it)) }
        if (f != null) {
            // Stopped, the last course ridden is kept: at a light the riders ahead are still ahead.
            if (f.hasBearing() && f.hasSpeed() && f.speed >= 1f) lastCourse = f.bearing.toDouble()
            return Triple(f.latitude, f.longitude, lastCourse)
        }
        val me = members.firstOrNull { it.id == you } ?: return null
        val lat = me.lat ?: return null
        val lon = me.lon ?: return null
        return Triple(lat, lon, me.heading?.toDouble())
    }

    /** The members as the phone lists them (you first, then nearest first). */
    fun infos(): List<GroupMemberInfo> {
        val place = myPosition()
        val known = shown(if (isSilent()) GroupRideLogic.silent(members, you.orEmpty()) else members)
        return GroupRideLogic.infos(
            known.filter { it.state != GroupMemberState.LEFT }, you.orEmpty(), place?.first, place?.second, place?.third,
            System.currentTimeMillis(), skewMs, coloursNow(),
        )
    }

    // ---------------------------------------------------------------- hide and report a rider

    fun isHidden(id: String): Boolean = session?.hidden?.contains(id) == true

    /** [list] as this rider wants to see it: the hidden ones with a neutral name and no photo. */
    fun shown(list: List<GroupMember>): List<GroupMember> {
        val hidden = session?.hidden.orEmpty()
        val ctx = appCtx
        return if (hidden.isEmpty() || ctx == null) list
        else GroupRideLogic.maskHidden(list, hidden, you.orEmpty(), ctx.getString(R.string.grp_hidden_name))
    }

    /**
     * Hides a rider, or shows him again, for as long as the group lasts: no nickname nor photo on this phone, no notices
     * about him, and he is not on the dash. He is still counted, and he is not told. Nothing is sent. Main thread.
     */
    fun setHidden(id: String, hide: Boolean) {
        val s = session ?: return
        if (id == s.riderId || (id in s.hidden) == hide) return
        events = if (hide) GroupEvents.forgetting(id, events)
        else members.firstOrNull { it.id == id }?.let { GroupEvents.adopting(it, events, SystemClock.elapsedRealtime()) } ?: events
        val kept = s.copy(hidden = if (hide) s.hidden + id else s.hidden - id)
        session = kept
        appCtx?.let { persist(it, kept) }
        changed()
    }

    /** The mail that reports a rider and the same text to copy: his nickname as the group sees it, his member id and the time. */
    fun reportOf(id: String): Pair<String, String>? {
        val m = members.firstOrNull { it.id == id } ?: return null
        val now = System.currentTimeMillis()
        return GroupRideLogic.reportUri(m.name, id, now) to GroupRideLogic.reportText(m.name, id, now)
    }

    /** The last course ridden in this group ride; null until the first one. */
    @Volatile private var lastCourse: Double? = null
    private var colourCode: String? = null
    private var colours: Map<String, Int> = emptyMap()

    /** The colours given so far in this group, with the riders of the latest list added ([GroupRideLogic.stickyColours]). */
    @Synchronized
    private fun coloursNow(): Map<String, Int> {
        val code = session?.code
        if (code != colourCode) { colourCode = code; colours = emptyMap(); lastCourse = null }
        colours = GroupRideLogic.stickyColours(colours, members.filter { it.state != GroupMemberState.LEFT }.map { it.id })
        return colours
    }

    private var dashRouteState = GroupRouteLogic.CommonState()
    private var dashMemo: GroupDashData? = null
    private var dashMemoAt = 0L
    private var dashMemoRev = -1L

    /**
     * What a dashboard design shows of the group ([GroupDashData]), or null without a group. Asked several times in each
     * of the eight looks a second the dashboard takes, so it is worked out twice a second at most, or at once when the
     * server's answer changes: with forty riders on a long shared route each one costs tens of milliseconds.
     */
    @Synchronized
    fun dashData(): GroupDashData? {
        if (session == null) { dashMemo = null; return null }
        val now = android.os.SystemClock.elapsedRealtime()
        val rev = revision.toLong()
        dashMemo?.let { if (rev == dashMemoRev && now - dashMemoAt < 500) return it }
        return buildDashData()?.also { dashMemo = it; dashMemoAt = now; dashMemoRev = rev }
    }

    private fun buildDashData(): GroupDashData? {
        val list = infos().filter { !isHidden(it.id) }
        var mine: Double? = null
        var along: Map<String, Double> = emptyMap()
        var stopAhead: Double? = null
        val route = sharedRoute
        if (route == null) {
            dashRouteState = GroupRouteLogic.CommonState()
        } else {
            val fresh = members.filter {
                it.state != GroupMemberState.LOST && it.state != GroupMemberState.LEFT && it.lat != null && it.lon != null
            }.map { GroupRouteLogic.Rider(it.id, it.lat!!, it.lon!!) }
            val (stop, next) = GroupRouteLogic.commonStop(route, fresh, dashRouteState)
            dashRouteState = next
            val me = you
            mine = me?.takeIf { it in next.counting }?.let { next.along[it] }
            along = next.along.filterKeys { it in next.counting && it != me && !isHidden(it) }
            val at = mine
            stopAhead = if (stop != null && at != null) (stop.alongM - at).takeIf { it > 0 } else null
        }
        return GroupDashLogic.build(GroupRideLogic.activeCount(members), list, mine, along, stopAhead)
    }

    fun dashMarks(): GroupDashMarks = if (session == null) GroupDashMarks(emptyList(), 0) else GroupRideLogic.dashMarks(infos().filter { !isHidden(it.id) })

    fun isCreator(): Boolean {
        val s = session ?: return false
        return GroupRideLogic.isCreator(s.creator, s.riderId, s.createdHere)
    }

    fun remainingSeconds(): Int {
        val s = session ?: return 0
        return GroupRideLogic.remainingSeconds(s.expiresAtMs, System.currentTimeMillis() + skewMs)
    }

    /**
     * "Group: 4 · last one at 1.2 km" for the dash, or null without a group. The last one is whoever rides furthest behind
     * me, as in the group's own dashboard; with nobody behind (I am the last, or it is not known) only the count.
     */
    fun dashText(ctx: Context): String? {
        val d = dashData() ?: return null
        val n = d.count
        val far = d.lastKm?.let { it * 1000.0 }
        return if (far == null) ctx.getString(R.string.grp_dash_text_n, n)
        else ctx.getString(R.string.grp_dash_text, n, GroupRideLogic.distanceText(far, Fmt.imperial(ctx), Locale.getDefault()))
    }

    /** Part of the dashboard's redraw signature: changes when the card's text would. */
    fun signature(): String {
        val d = dashData() ?: return "-"
        return "${d.count}|${d.lastKm?.let { (it * 20).toInt() }}"
    }

    /**
     * The group speaks up on the dash when something happens (see [GroupEvents]: a rider without signal, left behind or
     * stopped, somebody joined or left, the group ended): a short text card over Android Auto, dashboard included, or a
     * banner over the RideScreen map. Until 3.0-rc3 only over Android Auto without a dashboard, so once the group had
     * its own dashboard nobody would have seen them. The card switch of the dash is respected.
     */
    private fun showEvents(notices: List<GroupEvent>) {
        if (notices.isEmpty()) return
        val app = appCtx ?: return
        if (!DashOnMap.live && ConnectionState.phase != Phase.STREAMING) return
        val summary = GroupEvents.summary(notices, AA_CARD_NAMED)
        val parts = summary.shown.map { eventText(app, it) }.toMutableList()
        if (summary.extra > 0) parts.add(app.getString(R.string.grp_evt_more, summary.extra))
        val text = parts.joinToString(" · ")
        LogBus.log("[GROUP] notice on the dash: ${summary.shown.joinToString(",") { it.kind.name }}${if (DashOnMap.live) " (map)" else ""}")
        sayOnDash(app, text)
    }

    private fun sayOnDash(app: Context, text: String) {
        val map = DashOnMap.host
        if (map == null && ConnectionState.phase != Phase.STREAMING) return
        if (map != null) { if (DashCards.enabled(app)) map.notice(text) } else DashCards.groupCard(app, text, AA_CARD_SHOW_MS)
    }

    private var routeState = GroupRouteLogic.CommonState()

    /** Where the riders who count are along the group's route, for the "last of the group" notice; null without a route. */
    private fun routeView(): GroupRouteView? {
        val route = sharedRoute ?: run { routeState = GroupRouteLogic.CommonState(); return null }
        val fresh = members.filter {
            it.state != GroupMemberState.LOST && it.state != GroupMemberState.LEFT && it.lat != null && it.lon != null
        }.map { GroupRouteLogic.Rider(it.id, it.lat!!, it.lon!!) }
        val next = GroupRouteLogic.commonStop(route, fresh, routeState).second
        routeState = next
        val me = you
        return GroupRouteView(
            me?.takeIf { it in next.counting }?.let { next.along[it] },
            next.along.filterKeys { it in next.counting && it != me && !isHidden(it) },
        )
    }

    private fun eventText(ctx: Context, e: GroupEvent): String {
        val name = e.name.orEmpty()
        fun far(d: Double) = GroupRideLogic.distanceText(d, Fmt.imperial(ctx), Locale.getDefault())
        return when (e.kind) {
            GroupEventKind.LAST -> ctx.getString(R.string.grp_evt_last, name, far(e.distanceMeters ?: 0.0))
            GroupEventKind.LOST -> ctx.getString(R.string.grp_evt_lost, name)
            GroupEventKind.BEHIND -> {
                val d = e.distanceMeters
                if (e.count > 1) ctx.getString(R.string.grp_evt_behind_many, e.count, far(d ?: 0.0))
                else if (d == null) ctx.getString(R.string.grp_evt_behind, name)
                else ctx.getString(R.string.grp_evt_behind_at, name, GroupRideLogic.distanceText(d, Fmt.imperial(ctx), Locale.getDefault()))
            }
            GroupEventKind.STOPPED -> ctx.getString(R.string.grp_evt_stopped, name)
            GroupEventKind.JOINED -> ctx.getString(R.string.grp_evt_joined, name)
            GroupEventKind.LEFT -> ctx.getString(R.string.grp_evt_left, name)
            GroupEventKind.ENDED -> ctx.getString(R.string.grp_issue_ended)
        }
    }

    // ---------------------------------------------------------------- storage

    private fun persist(ctx: Context, s: GroupSession) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SESSION, GroupRideLogic.sessionToJson(s)).apply()
    }

    private fun clearStored() {
        appCtx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.clear()?.apply()
    }

    // ---------------------------------------------------------------- network

    private class HttpResult(val status: Int, val body: String?)

    private fun base() = BuildConfig.TELEMETRY_URL.trim().trimEnd('/')

    /** One POST. Status 0 = no answer (no network, timeout). Never throws; never logs the token or the body. */
    private fun request(url: String, body: String, bearer: String?, maxBytes: Int = 0): HttpResult {
        return try {
            val conn = AppHttp.openUrl(url)
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-RS-Proto", GroupRideConfig.PROTO.toString())
            conn.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            // Read to the end so the connection can be reused for the next post instead of a new TLS handshake.
            val text = runCatching {
                (if (status in 200..299) conn.inputStream else conn.errorStream)?.use { s -> if (maxBytes > 0) readCapped(s, maxBytes) else readCapped(s) }
            }.getOrNull()
            HttpResult(status, text)
        } catch (_: Exception) {
            HttpResult(0, null)
        }
    }

    private const val MAX_ANSWER_BYTES = 128 * 1024

    private fun readCapped(s: java.io.InputStream, max: Int = MAX_ANSWER_BYTES): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (out.size() < max) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
