// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * "My routes": the GPX files the rider has opened, kept in the app's own files (not in the cache, which the system
 * may empty) with a line each to list them without reading every file again.
 */
object GpxLibrary {
    /** One saved route as the list shows it. */
    data class Entry(
        val id: String,
        val name: String,
        val points: Int,
        val stops: Int,
        /** Points of the file within reach of the track that the cap of 200 stops left out. */
        val stopsLeftOut: Int,
        val lengthM: Double,
        val addedAtMs: Long,
        /** The rider chose to ride it the other way round. */
        val reversed: Boolean = false,
    )

    /** At most this many routes; adding one more drops the oldest. */
    const val MAX_ROUTES = 50

    private fun dir(ctx: Context) = File(ctx.filesDir, "routes").apply { mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "routes.json")
    fun file(ctx: Context, e: Entry) = File(dir(ctx), "${e.id}.gpx")

    fun list(ctx: Context): List<Entry> = synchronized(this) {
        parse(runCatching { index(ctx).readText() }.getOrNull()).filter { file(ctx, it).exists() }
    }

    /** Copies [source] in and puts it first; a file already there (same content) is only moved to the top. */
    fun add(ctx: Context, source: File, track: GpxTrack, nav: GpxNav, nowMs: Long = System.currentTimeMillis()): Entry =
        synchronized(this) {
            val id = contentId(source)
            val entry = Entry(
                id, track.name, track.points.size, nav.stops.size,
                GpxStops.leftOut(track.points, nav.cumDistM, track.waypoints), nav.totalM, nowMs,
            )
            val target = File(dir(ctx), "$id.gpx")
            if (!target.exists()) source.copyTo(target, overwrite = true)
            val old = list(ctx)
            val kept = old.firstOrNull { it.id == id }
            val merged = merge(old, entry.copy(reversed = kept?.reversed ?: false))
            for (gone in old.filter { o -> merged.none { it.id == o.id } }) runCatching { file(ctx, gone).delete() }
            index(ctx).writeText(toJson(merged))
            merged.first()
        }

    fun setReversed(ctx: Context, id: String, reversed: Boolean) = synchronized(this) {
        index(ctx).writeText(toJson(list(ctx).map { if (it.id == id) it.copy(reversed = reversed) else it }))
    }

    fun delete(ctx: Context, id: String) = synchronized(this) {
        val all = list(ctx)
        all.firstOrNull { it.id == id }?.let { runCatching { file(ctx, it).delete() } }
        index(ctx).writeText(toJson(all.filter { it.id != id }))
    }

    /** [entry] first, without its older self, and no more than [MAX_ROUTES]. */
    fun merge(old: List<Entry>, entry: Entry): List<Entry> =
        (listOf(entry) + old.filter { it.id != entry.id }).take(MAX_ROUTES)

    fun toJson(list: List<Entry>): String = JSONArray().apply {
        for (e in list) put(
            JSONObject().put("id", e.id).put("name", e.name).put("points", e.points).put("stops", e.stops)
                .put("leftOut", e.stopsLeftOut).put("lengthM", e.lengthM).put("addedAt", e.addedAtMs).put("reversed", e.reversed),
        )
    }.toString()

    fun parse(text: String?): List<Entry> {
        val a = try { JSONArray(text ?: return emptyList()) } catch (_: Exception) { return emptyList() }
        val out = ArrayList<Entry>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.matches(ID) } ?: continue
            out.add(
                Entry(
                    id, o.optString("name").take(120), o.optInt("points"), o.optInt("stops"), o.optInt("leftOut"),
                    o.optDouble("lengthM", 0.0), o.optLong("addedAt"), o.optBoolean("reversed"),
                ),
            )
        }
        return out
    }

    /** The id is used as a file name: only what [contentId] produces is accepted from the index. */
    private val ID = Regex("[0-9a-f]{16}")

    /** Sixteen hex digits of the SHA-256 of the file: the same file opened twice is one route. */
    private fun contentId(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
        }
        return md.digest().take(8).joinToString("") { String.format(java.util.Locale.ROOT, "%02x", it.toInt() and 0xFF) }
    }
}
