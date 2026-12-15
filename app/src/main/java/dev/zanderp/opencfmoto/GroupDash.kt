// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// What a dashboard design can show of a group ride: the four readings and the rows of its "group_list" layer
// (format 2 of the designs, agreed with the iPhone app on 15 Dec 2026). No android.* here, so it runs in JVM tests.

enum class GroupSide { AHEAD, BEHIND, UNKNOWN }

/** One rider (never me) as a design lists him. */
data class GroupDashRow(
    val id: String, val initials: String, val name: String, val colourIndex: Int, val state: GroupMemberState,
    /** Metres to me: along the shared route when both of us are on it, else in a straight line. Null without a position. */
    val meters: Double?, val side: GroupSide,
)

data class GroupDashData(
    /** Riders in the group, me included. */
    val count: Int,
    /** Kilometres to the rider furthest behind me / furthest ahead of me; null when there is none. */
    val lastKm: Double?, val firstKm: Double?,
    /** Kilometres to the group's next stop on the shared route; null without one ahead. */
    val stopKm: Double?,
    /** The others, in the order of the list: those ahead (furthest first), unknown, those behind (nearest first). */
    val rows: List<GroupDashRow>,
) {
    /** Changes when what a design would draw does. */
    fun signature(): String = buildString {
        append(count).append('/').append(lastKm?.let { (it * 20).toInt() }).append('/').append(firstKm?.let { (it * 20).toInt() })
        append('/').append(stopKm?.let { (it * 10).toInt() })
        for (r in rows) {
            append('|').append(r.id).append(r.state.ordinal).append(r.side.ordinal).append(r.colourIndex)
            append(r.meters?.let { GroupDashLogic.distanceParts(it).first })
        }
    }
}

object GroupDashLogic {
    /** Nearer than this there is no ahead or behind (two bikes stopped side by side would flip all the time). */
    const val NEAR_M = 30.0

    fun build(
        count: Int, infos: List<GroupMemberInfo>, mineAlong: Double?, along: Map<String, Double>, stopAheadM: Double?,
    ): GroupDashData {
        val rows = rows(infos, mineAlong, along)
        val last = rows.filter { it.side == GroupSide.BEHIND }.mapNotNull { it.meters }.maxOrNull()
        val first = rows.filter { it.side == GroupSide.AHEAD }.mapNotNull { it.meters }.maxOrNull()
        return GroupDashData(count, last?.let { it / 1000.0 }, first?.let { it / 1000.0 }, stopAheadM?.let { it / 1000.0 }, rows)
    }

    /**
     * The others, ordered. With a shared route and both of us on it ([mineAlong] and the rider's entry in [along]),
     * ahead or behind is who is further along it and the distance is the one along it; otherwise my course decides
     * ([GroupMemberInfo.relation]) and the distance is the straight one.
     */
    fun rows(infos: List<GroupMemberInfo>, mineAlong: Double?, along: Map<String, Double>): List<GroupDashRow> {
        val rows = infos.filter { !it.isYou && it.member.state != GroupMemberState.LEFT }.map { i ->
            val theirs = along[i.id]
            var meters = i.distanceMeters
            var side = when (i.relation) {
                GroupRelation.AHEAD -> GroupSide.AHEAD
                GroupRelation.BEHIND -> GroupSide.BEHIND
                else -> GroupSide.UNKNOWN
            }
            if (mineAlong != null && theirs != null) {
                meters = abs(theirs - mineAlong)
                side = if (theirs >= mineAlong) GroupSide.AHEAD else GroupSide.BEHIND
            }
            if (meters == null || meters < NEAR_M) side = GroupSide.UNKNOWN
            GroupDashRow(i.id, i.initials, i.member.name, i.colourIndex, i.member.state, meters, side)
        }
        fun far(r: GroupDashRow) = r.meters ?: Double.MAX_VALUE
        return rows.filter { it.side == GroupSide.AHEAD }.sortedWith(compareByDescending<GroupDashRow> { far(it) }.thenBy { it.id }) +
            rows.filter { it.side == GroupSide.UNKNOWN }.sortedWith(compareBy<GroupDashRow> { far(it) }.thenBy { it.id }) +
            rows.filter { it.side == GroupSide.BEHIND }.sortedWith(compareBy<GroupDashRow> { far(it) }.thenBy { it.id })
    }

    /**
     * The rows that fit in [slots] and how many riders are left out. When they do not all fit, the last slot is the
     * "+N" and the middle ones go: the nearest ahead, the nearest behind and the last of the group always stay, and
     * the other places go to the riders nearest to me. The order of [rows] is kept.
     */
    fun visible(rows: List<GroupDashRow>, slots: Int): Pair<List<GroupDashRow>, Int> {
        if (slots <= 0) return Pair(emptyList(), rows.size)
        if (rows.size <= slots) return Pair(rows, 0)
        val keep = slots - 1
        val chosen = LinkedHashSet<String>()
        fun take(r: GroupDashRow?) { if (r != null && chosen.size < keep) chosen += r.id }
        take(rows.lastOrNull { it.side == GroupSide.AHEAD })      // ahead is furthest first: the last one is the nearest
        take(rows.firstOrNull { it.side == GroupSide.BEHIND })
        take(rows.lastOrNull { it.side == GroupSide.BEHIND })
        for (r in rows.sortedWith(compareBy<GroupDashRow> { it.meters ?: Double.MAX_VALUE }.thenBy { it.id })) take(r)
        return Pair(rows.filter { it.id in chosen }, rows.size - chosen.size)
    }

    /** ("350", "m"), ("1.2", "km"), ("14", "km"): always a point, as every text of a design. Under 10 m it is "0 m". */
    fun distanceParts(meters: Double): Pair<String, String> {
        val m = if (meters.isFinite()) maxOf(0.0, meters) else 0.0
        if (m < 10) return Pair("0", "m")
        val tens = (m / 10).roundToInt() * 10
        if (tens < 1000) return Pair(tens.toString(), "m")
        val km = m / 1000.0
        return if (km < 9.95) Pair(String.format(Locale.US, "%.1f", km), "km") else Pair(km.roundToInt().toString(), "km")
    }

    /** Initials in near-black on a light rider colour, white on a dark one (relative luminance over 0.5). */
    fun darkInitials(rgb: Int): Boolean {
        fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        val l = 0.2126 * lin((rgb shr 16) and 0xFF) + 0.7152 * lin((rgb shr 8) and 0xFF) + 0.0722 * lin(rgb and 0xFF)
        return l > 0.5
    }

    /** The colour of a rider from its index in the shared palette, opaque. */
    fun colour(index: Int): Int = 0xFF000000.toInt() or GroupRideConfig.PALETTE[Math.floorMod(index, GroupRideConfig.PALETTE.size)]
}
