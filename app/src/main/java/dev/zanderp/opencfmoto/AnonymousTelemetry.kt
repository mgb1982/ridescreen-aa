// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Anonymous install heartbeat + crash/error upload to the OpenCfMoto Cloudflare Worker.
 *
 * - Random UUID only (not Google account, phone number, bike SSID, or GPS).
 * - Opt-out in Setup → Privacy ([AppSettings.anonymousTelemetry]).
 * - Offline: events sit in a small queue file and flush when [AppHttp] has an internet pin
 *   (cellular while on bike Wi‑Fi, or normal Wi‑Fi at home).
 * - Payloads are truncated and password/serial patterns are stripped.
 */
object AnonymousTelemetry {
    private const val PREFS = "opencfmoto_telemetry"
    private const val KEY_UUID = "anon_uuid"
    private const val KEY_LAST_PING_MS = "last_ping_ms"
    private const val KEY_PING_ENDPOINT = "last_ping_endpoint"
    private const val KEY_CRASH_SENT = "crash_fingerprint_sent"
    private const val QUEUE_FILE = "telemetry_queue.json"
    private const val MAX_QUEUE = 24
    private const val MAX_PAYLOAD = 40_000
    private const val PING_INTERVAL_MS = 20L * 60L * 60L * 1000L // ~daily-ish, 20h
    private const val ATTEMPT_FLUSH_DELAY_MS = 20_000L

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "opencfmoto-telemetry").apply { isDaemon = true }
    }
    private val flushRunning = AtomicBoolean(false)

    /** On in Settings, and the rider has already been told: nothing leaves the phone before the notice. */
    private fun allowed(ctx: Context) = AppSettings.anonymousTelemetry(ctx) && TelemetryNotice.seen(ctx)

    fun onAppStart(ctx: Context) {
        if (!allowed(ctx)) return
        io.execute {
            try {
                ensureUuid(ctx)
                enqueuePendingCrash(ctx)
                maybeEnqueuePing(ctx)
                maybeEnqueueAttempt(ctx)
                flush(ctx)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Queue why a connection ended or can't start, by its fixed name: one per cause and day, so a hint shown first (Wi-Fi
     * off) doesn't keep the failure that comes a minute later from being told.
     */
    fun reportCause(ctx: Context, cause: Cause) {
        if (!allowed(ctx) || !firstToday(ctx, cause.title, System.currentTimeMillis())) return
        io.execute {
            try {
                enqueue(ctx, "error", cause.title)
                flush(ctx)
            } catch (_: Exception) {
            }
        }
    }

    /** Queue how the previous process ended ([LastExit]). No-op when telemetry is off. */
    fun reportError(ctx: Context, detail: String) {
        if (!allowed(ctx)) return
        io.execute {
            try {
                enqueue(ctx, "error", redact(ctx, detail).take(2_000))
                flush(ctx)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * v2.4 · Status hints shown to the rider ("phone Wi‑Fi is off", "allow Nearby devices") were ~half
     * of all error reports (Cloudflare, 31 Oct 2026). One per cause per install per day is enough to see
     * how often riders hit them.
     */
    private fun firstToday(ctx: Context, detail: String, now: Long): Boolean {
        val p = ctx.getSharedPreferences("telemetry_hints", Context.MODE_PRIVATE)
        val day = now / 86_400_000L
        val key = "h" + detail.take(120).hashCode()
        if (p.getLong(key, -1L) == day) return false
        val e = p.edit()
        if (p.all.size > 200) e.clear()
        e.putLong(key, day).apply()
        return true
    }

    /**
     * One more for a gallery design just installed in the app: its name and nothing else, not even the install's id. It
     * doesn't go through the queue: a count that can't leave now is lost, instead of staying on the phone.
     */
    fun countDesign(ctx: Context, fileUrl: String) {
        val id = DashGallery.countId(fileUrl) ?: return
        val base = BuildConfig.TELEMETRY_URL.trim().trimEnd('/')
        if (base.isEmpty() || !allowed(ctx) || !TelemetryNotice.designsSeen(ctx)) return
        io.execute {
            try {
                AppHttp.postJson("$base/v1/web", JSONObject().put("k", "dl-android").put("id", id).toString())
            } catch (_: Exception) {
            }
        }
    }

    fun flushSoon(ctx: Context) {
        if (!allowed(ctx)) return
        io.execute {
            try {
                flush(ctx)
            } catch (_: Exception) {
            }
        }
    }

    /** When the rider turns telemetry off, drop the outbound queue (UUID kept so re-enable is stable). */
    fun onDisabled(ctx: Context) {
        io.execute {
            try {
                queueFile(ctx).delete()
                DashReport.forget(ctx)
            } catch (_: Exception) {
            }
        }
    }

    fun anonUuidForDisplay(ctx: Context): String {
        return try {
            ensureUuid(ctx)
        } catch (_: Exception) {
            "—"
        }
    }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun ensureUuid(ctx: Context): String {
        val p = prefs(ctx)
        val existing = p.getString(KEY_UUID, null)
        if (!existing.isNullOrBlank()) return existing
        val id = UUID.randomUUID().toString()
        p.edit().putString(KEY_UUID, id).apply()
        return id
    }

    private fun endpoint(): String {
        val base = BuildConfig.TELEMETRY_URL.trim().trimEnd('/')
        if (base.isEmpty()) return ""
        return "$base/v1/ping"
    }

    private fun maybeEnqueuePing(ctx: Context) {
        val p = prefs(ctx)
        // A new receiver (e.g. v1 → v1.1 moved from the upstream Worker to RideScreen AA's own)
        // hasn't seen this install yet: ping now instead of waiting out the 20 h interval.
        val sameEndpoint = p.getString(KEY_PING_ENDPOINT, null) == endpoint()
        val last = if (sameEndpoint) p.getLong(KEY_LAST_PING_MS, 0L) else 0L
        if (System.currentTimeMillis() - last < PING_INTERVAL_MS) return
        enqueue(ctx, "ping", null)
    }

    /** The one extra ping after the first attempt to connect ([DashReport.extraDue]). */
    private fun maybeEnqueueAttempt(ctx: Context) {
        if (!DashReport.extraDue(ctx)) return
        enqueue(ctx, "ping", null)
        DashReport.extraQueued(ctx)
    }

    /**
     * An attempt to connect ended (picture, stop or error). Sent a little later: the bike's Wi-Fi has no internet, and
     * the mobile data uplink, or the way back to the home Wi-Fi, takes some seconds. If it fails it stays queued.
     */
    fun onAttemptEnded(ctx: Context) {
        io.execute { try { maybeEnqueueAttempt(ctx) } catch (_: Exception) {} }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ flushSoon(ctx) }, ATTEMPT_FLUSH_DELAY_MS)
    }

    private fun enqueuePendingCrash(ctx: Context) {
        val text = CrashGuard.pendingCrashText(ctx) ?: return
        val fp = fingerprint(text)
        if (prefs(ctx).getString(KEY_CRASH_SENT, null) == fp) return
        enqueue(ctx, "crash", redact(ctx, text))
        prefs(ctx).edit().putString(KEY_CRASH_SENT, fp).apply()
    }

    private fun fingerprint(text: String): String {
        // Stable-enough without crypto deps — first stack line + length.
        val line = text.lineSequence().firstOrNull { it.contains("Exception") || it.contains("Error") }
            ?: text.take(120)
        return "${line.hashCode()}:${text.length}"
    }

    private fun queueFile(ctx: Context) = File(ctx.applicationContext.filesDir, QUEUE_FILE)

    @Synchronized
    private fun enqueue(ctx: Context, type: String, payload: String?) {
        // One ping at most, the newest: it tells whatever is known when it leaves. One more on every start without internet
        // filled the queue, and the failures were the ones pushed out of it (26 Dec 2026: batches of exactly 24).
        val arr = if (type == "ping") TelemetryQueueRules.withoutPings(readQueue(ctx)) else readQueue(ctx)
        while (arr.length() >= MAX_QUEUE) arr.remove(0)
        val o = JSONObject()
        o.put("type", type)
        o.put("ts", System.currentTimeMillis())
        if (!payload.isNullOrBlank()) {
            o.put("payload", payload.take(MAX_PAYLOAD))
        }
        arr.put(o)
        writeQueue(ctx, arr)
    }

    private fun readQueue(ctx: Context): JSONArray {
        val f = queueFile(ctx)
        if (!f.exists() || f.length() == 0L) return JSONArray()
        return try {
            JSONArray(f.readText())
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun writeQueue(ctx: Context, arr: JSONArray) {
        try {
            // Whole or not at all: it is rewritten after each answer, and a half-written one would lose the rest.
            val f = queueFile(ctx)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) { f.writeText(arr.toString()); tmp.delete() }
        } catch (_: Exception) {
        }
    }

    private fun flush(ctx: Context) {
        if (!flushRunning.compareAndSet(false, true)) return
        try {
            if (!allowed(ctx)) return
            val url = endpoint()
            if (url.isEmpty()) return
            val uuid = ensureUuid(ctx)
            val arr = readQueue(ctx)
            if (arr.length() == 0) return
            // Prefer a validated uplink (cellular while on bike SoftAP). If none, still try the
            // default route (home Wi‑Fi); failures stay queued for the next launch / flush.
            for (i in 0 until arr.length()) {
                if (!allowed(ctx)) return   // turned off halfway: nothing else leaves, and [onDisabled] empties the queue
                val item = arr.optJSONObject(i)
                // Too old: not worth sending any more.
                if (item != null && !TelemetryQueueRules.isExpired(item.optLong("ts", 0L), System.currentTimeMillis())) {
                    val dash = DashReport.outcome(ctx)
                    val reached = DashReport.reached(ctx)
                    val fields = DashReport.fields(ctx, dash)
                    val step = DashReport.step(ctx, reached, fields?.dash)
                    val outcome = postOne(ctx, url, uuid, item, fields, step)
                    if (outcome == TelemetryQueueRules.Outcome.KEEP) break   // this one and the rest wait for a better moment
                    // DROP: the server rejected this very item (413/400…). It can never succeed, and kept it would block the rest.
                    if (outcome == TelemetryQueueRules.Outcome.SENT && item.optString("type") == "ping") {
                        DashReport.delivered(ctx, dash, reached, step)
                        prefs(ctx).edit().putLong(KEY_LAST_PING_MS, System.currentTimeMillis())
                            .putString(KEY_PING_ENDPOINT, url).apply()
                    }
                }
                // Out of the queue as soon as it is answered: Android may end the app halfway, and all of it would go again.
                writeQueue(ctx, TelemetryQueueRules.from(arr, i + 1))
            }
        } finally {
            flushRunning.set(false)
        }
    }

    private fun postOne(ctx: Context, url: String, uuid: String, item: JSONObject, dash: DashReport.Fields?, step: DashReport.Step?): TelemetryQueueRules.Outcome {
        return try {
            val body = JSONObject()
            body.put("uuid", uuid)
            body.put("type", item.optString("type", "ping"))
            body.put("version", BuildConfig.VERSION_NAME)
            body.put("versionCode", BuildConfig.VERSION_CODE)
            body.put("store", BuildConfig.STORE)
            body.put("platform", "android")
            // Dash model, its screen size, whether the picture got there and, if not, how far it got: the compatibility list.
            step?.let { body.put("step", it.id) }
            dash?.let { f ->
                body.put("dash", f.dash)
                f.dashRes?.let { body.put("dashRes", it) }
                body.put("link", f.link)
            }
            body.put("androidSdk", Build.VERSION.SDK_INT)
            body.put("locale", Locale.getDefault().toLanguageTag())
            // Phone model and RAM (public build info), to see which phones the low-memory kills concentrate on.
            TelemetryDevice.label(Build.MANUFACTURER, Build.MODEL).takeIf { it.isNotEmpty() }?.let { body.put("device", it) }
            try {
                val mi = android.app.ActivityManager.MemoryInfo()
                (ctx.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(mi)
                TelemetryDevice.ramMb(mi.totalMem).takeIf { it > 0 }?.let { body.put("ramMb", it) }
            } catch (_: Exception) {}
            val payload = item.optString("payload", "")
            if (payload.isNotBlank()) body.put("payload", payload)
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            val conn = AppHttp.openUrl(url)
            conn.connectTimeout = 12_000
            conn.readTimeout = 20_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
            conn.setRequestProperty("Content-Length", bytes.size.toString())
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            conn.disconnect()
            TelemetryQueueRules.classify(code)
        } catch (_: Exception) {
            TelemetryQueueRules.Outcome.KEEP
        }
    }

    /** Strip secrets even if Share Logs has "include secrets" on. */
    private fun redact(ctx: Context, text: String): String {
        var s = PrivateNames.mask(text, PrivateNames.known(ctx))
        // Wi‑Fi / QR style secrets
        s = s.replace(Regex("""(?i)(pwd|password|passphrase)\s*[=:]\s*\S+"""), "$1=***")
        s = s.replace(Regex("""(?i)"pwd"\s*:\s*"[^"]*""""), "\"pwd\":\"***\"")
        s = s.replace(Regex("""(?i)ssid\s*[=:]\s*\S+"""), "ssid=***")
        // Where the rider is: a coordinate keeps one decimal (some ten kilometres), hardware addresses go.
        s = s.replace(Regex("""(-?\b\d{1,3}\.\d)\d{2,}\b"""), "$1…")
        s = s.replace(Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b"""), "**:**")
        // Likely serials / long tokens: 12+ letters-and-digits that mix BOTH. Plain words
        // ("dispositivos", "WindowInsets", "Choreographer") stay readable — masking them made
        // crash reports and error titles unreadable (v2).
        s = s.replace(Regex("""\b(?=[A-Za-z0-9]*\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{12,}\b""")) { "***" }
        s = s.replace(Regex("""\b[0-9A-Fa-f]{16,}\b""")) { "***" }
        // A crash keeps its stack and the END of the log (what happened just before), not the beginning.
        return CrashGuard.fitReport(s, MAX_PAYLOAD)
    }
}
