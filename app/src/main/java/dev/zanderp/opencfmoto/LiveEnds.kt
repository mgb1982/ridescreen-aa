// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject

/** Live links stopped on the phone and still to be ended on the server, as kept on disk (pure). */
internal object LiveEnds {
    fun list(json: String?): List<Pair<String, String>> = try {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("id") to o.optString("token") } }
    } catch (_: Exception) { emptyList() }

    fun add(json: String?, id: String, token: String): String = write(list(json).filter { it.first != id } + (id to token))

    fun remove(json: String?, id: String): String = write(list(json).filter { it.first != id })

    /** 15 s, 30 s, 1 min… up to 10 min between tries. */
    fun waitMs(tries: Int): Long = minOf(15_000L shl tries.coerceIn(0, 10), 10 * 60_000L)

    private fun write(l: List<Pair<String, String>>): String =
        JSONArray().apply { l.forEach { put(JSONObject().put("id", it.first).put("token", it.second)) } }.toString()
}
