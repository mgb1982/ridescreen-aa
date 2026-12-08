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
 * It posts while the app is in the foreground or while the bike session is alive (the foreground service of the
 * session keeps the process and the GPS going with the screen off). Outside those two cases the loop pauses and
 * picks up where it left off; the others see the rider as "no signal" meanwhile. Nothing is sent before the rider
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
    private const val GPS_EVERY_MS = 5_000L
    private const val PAUSED_CHECK_MS = 15_000L
    private const val AA_CARD_EVERY_MS = 90_000L
    private const val AA_CARD_SHOW_MS = 4_000L

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "group-ride").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile private var appCtx: Context? = null

    /** The group this device is in (null: none). */
    @Volatile var session: GroupSession? = null
        private set
    @Volatile var members: List<GroupMember> = emptyList()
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

    @Volatile private var skewMs = 0L
    @Volatile private var failures = 0
    @Volatile private var extraWaitMs = 0L
    @Volatile private var resynced = false
    @Volatile private var inFlight = false
    @Volatile private var generation = 0
    @Volatile private var lastPostAt = 0L           // elapsedRealtime of the last post sent
    @Volatile private var moving = false
    @Volatile private var bikeSession = false
    @Volatile private var fix: Location? = null
    @Volatile private var lastCardAt = 0L
    private var gpsOn = false
    private var lifecycleHooked = false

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
                override fun onActivityStarted(activity: Activity) { kick() }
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

    /** Whether the loop may post now: app in the foreground, or the bike session (and its service) alive. */
    fun mayPost(): Boolean = AppVisibility.inForeground || sessionAlive()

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
        session = s
        you = s.riderId
        members = emptyList()
        issue = null
        persist(app, s)
        LogBus.log("[GROUP] joined")
        changed()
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
    private fun finishLocal(why: GroupIssue?) {
        generation++
        main.removeCallbacks(tick)
        stopGps()
        val app = appCtx
        session = null
        members = emptyList()
        you = null
        connected = false
        paused = false
        issue = why
        if (app != null) clearStored()
        changed()
    }

    // ---------------------------------------------------------------- the posting loop

    private val tick = Runnable { runTick() }

    private fun resetLoop() {
        generation++
        failures = 0
        extraWaitMs = 0L
        resynced = false
        inFlight = false
        moving = false
        connected = false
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
            // Background without a bike session: nothing is sent and the GPS is released until the app is seen again.
            if (!paused) { paused = true; changed() }
            stopGps()
            schedule(PAUSED_CHECK_MS)
            return
        }
        if (paused) { paused = false; changed() }
        startGps(ctx)
        val loc = freshFix(ctx, now)
        moving = loc != null && GroupRideLogic.isMoving(GroupRideLogic.speedKmh(loc.speed.toDouble()))
        val body = GroupRideLogic.positionBody(
            lat = loc?.latitude, lon = loc?.longitude, speedMps = loc?.takeIf { it.hasSpeed() }?.speed?.toDouble() ?: 0.0,
            courseDegrees = loc?.takeIf { it.hasBearing() }?.bearing?.toDouble(), fixMs = loc?.time ?: now, skewMs = skewMs,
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
                    pos.serverTsMs?.let { skewMs = GroupRideLogic.skewMs(it, midMs) }
                    members = pos.members
                    you = pos.you
                    val creator = pos.creator
                    val expires = pos.expiresAtMs ?: s.expiresAtMs
                    if (creator != s.creator || expires != s.expiresAtMs) {
                        val updated = s.copy(creator = creator ?: s.creator, expiresAtMs = expires)
                        session = updated
                        appCtx?.let { persist(it, updated) }
                    }
                    maybeCard()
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
            else -> { failures++; connected = false; issue = GroupRideLogic.issue(outcome) ?: GroupIssue.NOT_REACHABLE }
        }
        if (res.status !in 200..299) LogBus.log("[GROUP] post answer ${res.status}, failures=$failures")
        extraWaitMs = extra
        changed()
        schedule(GroupRideLogic.nextDelayMs(moving, failures, extra))
    }

    // ---------------------------------------------------------------- location

    private val gps = LocationListener { l -> fix = l }

    @SuppressLint("MissingPermission")
    private fun startGps(ctx: Context) {
        if (gpsOn || !hasLocationPermission(ctx)) return
        gpsOn = LocationHub.subscribe(
            ctx, this, listOf(LocationFanout.Spec(LocationManager.GPS_PROVIDER, GPS_EVERY_MS, 0f)), gps, Looper.getMainLooper(),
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
        val own = fix?.takeIf { GroupRideLogic.fixIsUsable(now - it.time) }
        val other = if (own == null) RideExtras.lastLocation(ctx, GroupRideConfig.MAX_FIX_AGE_MS) else null
        return own ?: other?.takeIf { GroupRideLogic.fixIsUsable(now - it.time) }
    }

    // ---------------------------------------------------------------- what the screens read

    /** Where I am for distances: the last good fix of this phone, else my own entry from the server. */
    fun myPosition(): Triple<Double, Double, Double?>? {
        val f = fix?.takeIf { GroupRideLogic.fixIsUsable(System.currentTimeMillis() - it.time) }
        if (f != null) return Triple(f.latitude, f.longitude, if (f.hasBearing() && f.hasSpeed() && f.speed >= 1f) f.bearing.toDouble() else null)
        val me = members.firstOrNull { it.id == you } ?: return null
        val lat = me.lat ?: return null
        val lon = me.lon ?: return null
        return Triple(lat, lon, me.heading?.toDouble())
    }

    /** The members as the phone lists them (you first, then nearest first). */
    fun infos(): List<GroupMemberInfo> {
        val place = myPosition()
        return GroupRideLogic.infos(
            members.filter { it.state != GroupMemberState.LEFT }, you.orEmpty(), place?.first, place?.second, place?.third,
            System.currentTimeMillis(), skewMs,
        )
    }

    fun dashMarks(): GroupDashMarks = if (session == null) GroupDashMarks(emptyList(), 0) else GroupRideLogic.dashMarks(infos())

    fun isCreator(): Boolean {
        val s = session ?: return false
        return GroupRideLogic.isCreator(s.creator, s.riderId, s.createdHere)
    }

    fun remainingSeconds(): Int {
        val s = session ?: return 0
        return GroupRideLogic.remainingSeconds(s.expiresAtMs, System.currentTimeMillis() + skewMs)
    }

    /** "Group: 4 · last one at 1.2 km" for the dash, or null without a group. */
    fun dashText(ctx: Context): String? {
        if (session == null) return null
        val list = infos()
        val n = GroupRideLogic.activeCount(members)
        val far = GroupRideLogic.farthest(list)?.distanceMeters
        return if (far == null) ctx.getString(R.string.grp_dash_text_n, n)
        else ctx.getString(R.string.grp_dash_text, n, GroupRideLogic.distanceText(far, Fmt.imperial(ctx), Locale.getDefault()))
    }

    /** Part of the dashboard's redraw signature: changes when the card's text would. */
    fun signature(): String {
        if (session == null) return "-"
        val list = infos()
        val far = GroupRideLogic.farthest(list)?.distanceMeters
        return "${GroupRideLogic.activeCount(members)}|${far?.let { (it / 50.0).toInt() }}"
    }

    /**
     * Android Auto on the dash: Google draws that map and no marker can be added, so the group shows as a short text card
     * now and then (the dashboard design has its own banner, see [GroupDashOverlay]).
     */
    private fun maybeCard() {
        val app = appCtx ?: return
        if (ConnectionState.phase != Phase.STREAMING || DashboardMode.wanted) return
        val nowE = SystemClock.elapsedRealtime()
        if (nowE - lastCardAt < AA_CARD_EVERY_MS) return
        if (infos().none { !it.isYou && it.member.hasPosition }) return
        val text = dashText(app) ?: return
        lastCardAt = nowE
        DashCards.groupCard(app, text, AA_CARD_SHOW_MS)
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
    private fun request(url: String, body: String, bearer: String?): HttpResult {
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
                (if (status in 200..299) conn.inputStream else conn.errorStream)?.use { s -> readCapped(s) }
            }.getOrNull()
            HttpResult(status, text)
        } catch (_: Exception) {
            HttpResult(0, null)
        }
    }

    private const val MAX_ANSWER_BYTES = 128 * 1024

    private fun readCapped(s: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (out.size() < MAX_ANSWER_BYTES) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
