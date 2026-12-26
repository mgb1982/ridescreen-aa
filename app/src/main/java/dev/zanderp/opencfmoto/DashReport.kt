// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * Which dash the bike has and how far the connection with it got, for the anonymous reports (compatibility list).
 * Only the model id shared by thousands of bikes, the screen size and the outcome: never the Wi-Fi name, password,
 * MAC, serial or bike name. Contract with the server: telemetry/README.md, "Dash model in the ping".
 */
internal object DashReport {
    const val OK = "ok"
    const val FAIL = "fail"
    const val NONE = "none"

    /** What happened with the dash [dash] since the last delivered ping. */
    data class Outcome(val dash: String, val link: String)

    /**
     * How far a connection got, in order; the same list as the iPhone app except [AA]. Android Auto and the Wi-Fi start
     * side by side here, so [WIFI] means that both are ready (with the own map or mirroring, just the Wi-Fi): a session
     * where Android Auto never came up stays at [TRY] and doesn't look like a dash that failed to answer.
     */
    enum class Step(val id: String) {
        /** No pairing code saved. */ NONE("none"),
        /** Code saved, no attempt. */ QR("qr"),
        TRY("try"),
        /** Android Auto's picture is ready, the bike's Wi-Fi isn't. */ AA("aa"),
        WIFI("wifi"),
        /** The dash opened a connection to the phone. */ DASH("dash"),
        /** The first frame went out: the same moment as link = ok. */ PICTURE("picture"),
    }

    /** The furthest step since the last delivered ping, with the dash [dash] (null: its code gives no model). [own]: worth the extra ping. */
    data class Reached(val dash: String?, val step: Step, val own: Boolean)

    /** The fields of a report. */
    data class Fields(val dash: String, val dashRes: String?, val link: String)

    private const val PREFS = "opencfmoto_telemetry"
    private const val KEY_DASH = "dash_model"
    private const val KEY_LINK = "dash_link"
    private const val KEY_STEP = "step"
    private const val KEY_STEP_DASH = "step_dash"
    private const val KEY_STEP_OWN = "step_own"
    /** The step the last delivered ping carried. */
    private const val KEY_PING_STEP = "ping_step"
    private const val KEY_EXTRA_DONE = "attempt_ping_done"

    @Volatile private var app: Context? = null

    /** The attempt about to start is the app's own (auto-connect), not the rider's. */
    @Volatile var automatic = false
    /** An attempt is under way in this process. */
    @Volatile private var attempting = false

    fun init(ctx: Context) { app = ctx.applicationContext }

    // ── pure, unit tested ────────────────────────────────────────────────────────────────────────

    private val CHARS = Regex("""^[A-Za-z0-9 ._\-/+()]{1,40}$""")
    private val LONG_NUMBER = Regex("""\d{9,}""")
    private val MAC = Regex("""(?:[0-9A-Fa-f]{2}[-.]){5}[0-9A-Fa-f]{2}""")
    private val SEPARATORS = Regex("""[ ._\-/+()]+""")
    private val HEX = Regex("""^[0-9A-Fa-f]+$""")

    /** The model, or null if it could be a serial, a MAC or part of a Wi-Fi name. Same rules as the server, so those never leave the phone. */
    fun cleanDash(raw: String?): String? {
        val s = raw?.trim()?.replace(Regex("""\s+"""), " ") ?: return null
        if (!CHARS.matches(s) || LONG_NUMBER.containsMatchIn(s) || MAC.containsMatchIn(s)) return null
        for (t in s.split(SEPARATORS)) {
            if (t.isEmpty()) continue
            val mixed = t.any { it in '0'..'9' } && t.any { it in 'a'..'z' || it in 'A'..'Z' }
            if (mixed && (t.length >= 9 || (t.length >= 6 && HEX.matches(t)))) return null
            if (t.length == 12 && HEX.matches(t)) return null
        }
        return s
    }

    fun cleanRes(size: Pair<Int, Int>?): String? =
        size?.takeIf { it.first in 100..8192 && it.second in 100..8192 }?.let { "${it.first}x${it.second}" }

    /** [old] after the connection to [dash] reaches [phase]. A picture shown is never undone by a later failure; another dash starts afresh. */
    fun next(old: Outcome?, dash: String?, phase: Phase): Outcome? {
        if (dash == null) return old
        return when (phase) {
            Phase.STREAMING -> Outcome(dash, OK)
            // MIRRORING is where the map and mirroring modes started until 3.1, before any connection; their first frame says STREAMING.
            Phase.MIRRORING, Phase.JOINING_WIFI, Phase.PXC_CONNECTING -> if (old?.dash == dash) old else Outcome(dash, FAIL)
            else -> old
        }
    }

    /** What is left to report once [sent] was delivered: only something that changed meanwhile. */
    fun <T> afterSent(now: T?, sent: T?): T? = now.takeIf { it != sent }

    fun stepOf(phase: Phase): Step? = when (phase) {
        Phase.STARTING_AA, Phase.MIRRORING, Phase.JOINING_WIFI -> Step.TRY
        Phase.AA_VIDEO_LIVE -> Step.AA
        Phase.PXC_CONNECTING -> Step.WIFI
        Phase.STREAMING -> Step.PICTURE
        else -> null
    }

    /** [old] after getting to [step]: never goes back with the same dash; another dash starts afresh. */
    fun further(old: Reached?, dash: String?, step: Step, own: Boolean): Reached =
        if (old == null || old.dash != dash) Reached(dash, step, own)
        else Reached(dash, maxOf(old.step, step), old.own || own)

    /** The step to report next to the dash [sentDash]; null when what is known is about another one. */
    fun stepToSend(reached: Reached?, sentDash: String?, hasCode: Boolean): Step? = when {
        reached == null -> if (hasCode) Step.QR else Step.NONE
        reached.dash != sentDash -> null
        else -> reached.step
    }

    /**
     * One extra ping per install, after the first attempt: the daily one leaves before pairing and the next waits for
     * another day's launch, so whoever tries the app once would always count as "never tried". [lastPing]: the step the
     * last delivered ping carried. An auto-connect that never got to the bike's Wi-Fi doesn't spend it.
     */
    fun extraDue(done: Boolean, lastPing: String?, reached: Reached?): Boolean =
        !done && reached?.own == true && (lastPing == null || lastPing == Step.NONE.id || lastPing == Step.QR.id)

    // ── phone side ───────────────────────────────────────────────────────────────────────────────

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun allowed(ctx: Context) = AppSettings.anonymousTelemetry(ctx) && TelemetryNotice.dashSeen(ctx)

    @Synchronized
    fun outcome(ctx: Context): Outcome? {
        val p = prefs(ctx)
        return Outcome(p.getString(KEY_DASH, null) ?: return null, p.getString(KEY_LINK, null) ?: return null)
    }

    private fun store(ctx: Context, o: Outcome?) = prefs(ctx).edit().apply {
        if (o == null) { remove(KEY_DASH); remove(KEY_LINK) } else { putString(KEY_DASH, o.dash); putString(KEY_LINK, o.link) }
    }.apply()

    @Synchronized
    fun reached(ctx: Context): Reached? {
        val p = prefs(ctx)
        val step = Step.entries.firstOrNull { it.id == p.getString(KEY_STEP, null) } ?: return null
        return Reached(p.getString(KEY_STEP_DASH, null), step, p.getBoolean(KEY_STEP_OWN, false))
    }

    private fun storeReached(ctx: Context, r: Reached?) = prefs(ctx).edit().apply {
        if (r == null) { remove(KEY_STEP); remove(KEY_STEP_DASH); remove(KEY_STEP_OWN) }
        else { putString(KEY_STEP, r.step.id); putString(KEY_STEP_DASH, r.dash); putBoolean(KEY_STEP_OWN, r.own) }
    }.apply()

    /** Called from [ConnectionState.set], on any thread. */
    fun onPhase(phase: Phase) {
        val step = stepOf(phase)
        val ended = phase == Phase.STREAMING || phase == Phase.STOPPED || phase == Phase.ERROR
        if (step == null && !ended) return
        val ctx = app ?: return
        if (step != null) {
            attempting = true
            note(ctx, step, phase)
        }
        if (ended && attempting) {
            attempting = false
            automatic = false
            if (allowed(ctx)) AnonymousTelemetry.onAttemptEnded(ctx)
        }
    }

    /**
     * The bike's Wi-Fi was not joined at the first try. The app goes on by itself, so no phase ends the attempt, but whoever
     * closes it now has to count as somebody who tried.
     */
    fun onNotJoined(away: Boolean) {
        val ctx = app ?: return
        onCause(if (!away) Cause.BIKE_WIFI_NOT_JOINED else if (automatic) Cause.BIKE_AWAY else Cause.BIKE_WIFI_NOT_SEEN)
        if (attempting && allowed(ctx)) AnonymousTelemetry.onAttemptEnded(ctx)
    }

    /** Why a connection ended, or can't start, for the anonymous report. */
    fun onCause(cause: Cause) {
        AnonymousTelemetry.reportCause(app ?: return, cause)
    }

    /** The dash opened a connection to the phone (or took the picture's settings, on Yunmo dashes). */
    fun onDashAnswered() {
        try { note(app ?: return, Step.DASH, null) } catch (_: Exception) {}
    }

    private fun note(ctx: Context, step: Step, phase: Phase?) {
        if (!allowed(ctx)) return
        val dash = cleanDash(BikeMemory.lastQr(ctx)?.modelId)
        synchronized(this) {
            if (phase != null) {
                val old = outcome(ctx)
                val new = next(old, dash, phase)
                if (new != old) store(ctx, new)
            }
            val old = reached(ctx)
            val new = further(old, dash, step, own = !automatic || step >= Step.WIFI)
            if (new != old) storeReached(ctx, new)
        }
    }

    /** What a report that carries the dash [sentDash] says about the step. Null: nothing may or can be said. */
    fun step(ctx: Context, reached: Reached?, sentDash: String?): Step? =
        if (allowed(ctx)) stepToSend(reached, sentDash, BikeMemory.lastQr(ctx) != null) else null

    fun extraDue(ctx: Context): Boolean = allowed(ctx) &&
        extraDue(prefs(ctx).getBoolean(KEY_EXTRA_DONE, false), prefs(ctx).getString(KEY_PING_STEP, null), reached(ctx))

    fun extraQueued(ctx: Context) = prefs(ctx).edit().putBoolean(KEY_EXTRA_DONE, true).apply()

    /** The bike connected since the last ping or, with none, the selected one. Null: nothing may or can be said. */
    fun fields(ctx: Context, o: Outcome?): Fields? {
        if (!allowed(ctx)) return null
        val dash = o?.dash ?: cleanDash(BikeMemory.lastQr(ctx)?.modelId) ?: return null
        val selected = BikeMemory.lastQr(ctx)?.takeIf { cleanDash(it.modelId) == dash }
        val qr = selected ?: BikeMemory.devices(ctx).firstOrNull { cleanDash(it.qr?.modelId) == dash }?.qr
        return Fields(dash, cleanRes(DashMemory.get(ctx, qr?.ssid)), o?.link ?: NONE)
    }

    /** A ping was accepted; it carried [sent], [reached] and [step]. */
    @Synchronized
    fun delivered(ctx: Context, sent: Outcome?, reached: Reached?, step: Step?) {
        val now = outcome(ctx)
        val left = afterSent(now, sent)
        if (left != now) store(ctx, left)
        if (step == null) return
        val nowReached = reached(ctx)
        val leftReached = afterSent(nowReached, reached)
        if (leftReached != nowReached) storeReached(ctx, leftReached)
        prefs(ctx).edit().putString(KEY_PING_STEP, step.id).apply()
    }

    /** Reports turned off: nothing is kept for later. */
    @Synchronized
    fun forget(ctx: Context) {
        store(ctx, null)
        storeReached(ctx, null)
    }
}
