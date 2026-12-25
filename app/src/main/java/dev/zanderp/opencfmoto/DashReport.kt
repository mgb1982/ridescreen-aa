// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * Which dash the bike has and whether the picture reached it, for the anonymous reports (compatibility list).
 * Only the model id shared by thousands of bikes, the screen size and the outcome: never the Wi-Fi name, password,
 * MAC, serial or bike name. Contract with the server: telemetry/README.md, "Dash model in the ping".
 */
internal object DashReport {
    const val OK = "ok"
    const val FAIL = "fail"
    const val NONE = "none"

    /** What happened with the dash [dash] since the last delivered ping. */
    data class Outcome(val dash: String, val link: String)

    /** The fields of a report. */
    data class Fields(val dash: String, val dashRes: String?, val link: String)

    private const val PREFS = "opencfmoto_telemetry"
    private const val KEY_DASH = "dash_model"
    private const val KEY_LINK = "dash_link"

    @Volatile private var app: Context? = null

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
            Phase.STREAMING, Phase.MIRRORING -> Outcome(dash, OK)
            Phase.JOINING_WIFI, Phase.PXC_CONNECTING -> if (old?.dash == dash) old else Outcome(dash, FAIL)
            else -> old
        }
    }

    /** What is left to report once [sent] was delivered: only something that changed meanwhile. */
    fun afterSent(now: Outcome?, sent: Outcome?): Outcome? = now.takeIf { it != sent }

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

    /** Called from [ConnectionState.set], on any thread. */
    fun onPhase(phase: Phase) {
        if (phase != Phase.STREAMING && phase != Phase.MIRRORING && phase != Phase.JOINING_WIFI && phase != Phase.PXC_CONNECTING) return
        val ctx = app ?: return
        if (!allowed(ctx)) return
        val dash = cleanDash(BikeMemory.lastQr(ctx)?.modelId)
        synchronized(this) {
            val old = outcome(ctx)
            val new = next(old, dash, phase)
            if (new != old) store(ctx, new)
        }
    }

    /** The bike connected since the last ping or, with none, the selected one. Null: nothing may or can be said. */
    fun fields(ctx: Context, o: Outcome?): Fields? {
        if (!allowed(ctx)) return null
        val dash = o?.dash ?: cleanDash(BikeMemory.lastQr(ctx)?.modelId) ?: return null
        val selected = BikeMemory.lastQr(ctx)?.takeIf { cleanDash(it.modelId) == dash }
        val qr = selected ?: BikeMemory.devices(ctx).firstOrNull { cleanDash(it.qr?.modelId) == dash }?.qr
        return Fields(dash, cleanRes(DashMemory.get(ctx, qr?.ssid)), o?.link ?: NONE)
    }

    @Synchronized
    fun delivered(ctx: Context, sent: Outcome?) {
        val now = outcome(ctx)
        val left = afterSent(now, sent)
        if (left != now) store(ctx, left)
    }

    /** Reports turned off: nothing is kept for later. */
    @Synchronized
    fun forget(ctx: Context) = store(ctx, null)
}
