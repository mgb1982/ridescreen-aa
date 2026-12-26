// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject

/**
 * The group ride for the watch (3.2, the same fields as the Apple Watch): how many ride, the next common stop, up to 6
 * riders in the dash's order and selection (initials, name of 16 characters at most, moving / stopped / lost, metres
 * rounded to 10, ahead / behind / unknown), and the two latest quick messages with the sender's name.
 * Key "grp" in the watch snapshot; absent when not in a group.
 */
object WearGroup {
    fun put(o: JSONObject, nowMs: Long = System.currentTimeMillis()) {
        val d = GroupRide.dashData() ?: return
        val names = GroupRide.shown(GroupRide.members).associate { it.id to it.name }
        // A hidden rider's message is still given (it may be a call for help), without any text of his own.
        val msgs = GroupRide.msgs.map { if (GroupRide.isHidden(it.from)) it.copy(name = null) else it }
        o.put("grp", WearGroupRules.json(d, msgs, names, GroupRide.you, nowMs + GroupRide.skewMs))
    }
}

/** Pure parts (JVM tests). */
object WearGroupRules {
    fun json(d: GroupDashData, msgs: List<GroupMsg>, names: Map<String, String>, me: String?, nowMs: Long): JSONObject {
        val g = JSONObject().put("n", d.count)
        d.stopKm?.let { g.put("stop", WearSafetyRules.roundTen(it * 1000.0)) }
        val riders = JSONArray()
        for (r in d.rows.take(6)) {
            val x = JSONObject()
                .put("i", r.initials)
                .put("n", r.name.take(16))
                .put("st", when (r.state) { GroupMemberState.STOPPED -> "stopped"; GroupMemberState.LOST -> "lost"; else -> "moving" })
                .put("d", when (r.side) { GroupSide.AHEAD -> "ahead"; GroupSide.BEHIND -> "behind"; else -> "unknown" })
            r.meters?.let { x.put("m", WearSafetyRules.roundTen(it)) }
            riders.put(x)
        }
        g.put("r", riders)
        val al = JSONArray()
        // Newest first, the watch shows two; "ok" is an answer, shown only when it is the latest news.
        for (m in msgs.sortedByDescending { it.tMs }.take(2)) {
            val a = JSONObject()
                .put("id", m.id)
                .put("from", if (m.from == me) "" else (names[m.from] ?: "?").take(16))
                .put("k", m.k)
                .put("ago", ((nowMs - m.tMs) / 1000L).coerceAtLeast(0L))
            m.name?.let { a.put("x", it.take(24)) }
            al.put(a)
        }
        g.put("al", al)
        return g
    }
}
