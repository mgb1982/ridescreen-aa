// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * Event detection for group rides: decides when the Android Auto card should speak up, instead of
 * showing a periodic card. Pure Kotlin, no Android classes. The caller keeps the [GroupEventState]
 * and feeds it every new member list; texts are chosen by the Android side.
 */
object GroupEventConfig {
    /** A rider has had no signal for longer than this (counted from when this client saw it). */
    const val LOST_NOTICE_MS = 60_000L
    /** Farther than this from me, and not ahead of me, counts as left behind. */
    const val BEHIND_METERS = 2_000.0
    /** Must come closer than this before BEHIND can fire again for the same rider. */
    const val BEHIND_REARM_METERS = 1_500.0
    /** Total stopped time that justifies a notice (server credit included). */
    const val STOPPED_NOTICE_MS = 120_000L
    /** The server only marks STOPPED after this long standing still; that time is already spent. */
    const val SERVER_STOPPED_AFTER_MS = 60_000L
    /** At most one batch of notices per this interval (ENDED ignores it). */
    const val MIN_GAP_MS = 60_000L
    /** A pending notice older than this is dropped. */
    const val PENDING_MAX_MS = 120_000L
    /** The same kind for the same rider is not repeated within this time. */
    const val REPEAT_MS = 300_000L
}

enum class GroupEventKind { LOST, BEHIND, STOPPED, JOINED, LEFT, ENDED }

data class GroupEvent(
    val kind: GroupEventKind,
    val riderId: String?,
    val name: String?,
    val distanceMeters: Double?,
)

/** What this client knows about one other rider. [sinceMs] is when this client first saw [state]. */
data class GroupRiderTrack(
    val name: String,
    val state: GroupMemberState,
    val sinceMs: Long,
    val hadPosition: Boolean,
    /** BEHIND already fired and the rider has not come back under the re-arm distance. */
    val behindLatched: Boolean,
    /** LOST or STOPPED already queued for the current state episode. */
    val noticed: Boolean,
)

data class GroupPendingEvent(
    val kind: GroupEventKind,
    val riderId: String,
    val name: String?,
    val distanceMeters: Double?,
    val queuedMs: Long,
)

/** Immutable detector state; the caller stores the one returned by the last call. */
data class GroupEventState(
    val started: Boolean = false,
    val tracks: Map<String, GroupRiderTrack> = emptyMap(),
    val pending: List<GroupPendingEvent> = emptyList(),
    val lastFiredMs: Map<String, Long> = emptyMap(),
    val lastBatchMs: Long? = null,
)

/** Data for one card: the first events and how many more there are. No text. */
data class GroupEventSummary(val shown: List<GroupEvent>, val extra: Int)

object GroupEvents {
    private fun priority(k: GroupEventKind) = when (k) {
        GroupEventKind.ENDED -> -1
        GroupEventKind.LEFT -> 0
        GroupEventKind.LOST -> 1
        GroupEventKind.BEHIND -> 2
        GroupEventKind.STOPPED -> 3
        GroupEventKind.JOINED -> 4
    }

    private fun key(kind: GroupEventKind, id: String) = "$kind:$id"

    private fun behindCandidate(i: GroupMemberInfo): Boolean {
        val m = i.member
        val d = i.distanceMeters ?: return false
        return m.hasPosition &&
            (m.state == GroupMemberState.MOVING || m.state == GroupMemberState.STOPPED) &&
            i.relation != GroupRelation.AHEAD &&
            d > GroupEventConfig.BEHIND_METERS
    }

    fun step(
        state: GroupEventState,
        now: List<GroupMemberInfo>,
        iAmMoving: Boolean,
        nowMs: Long,
    ): Pair<GroupEventState, List<GroupEvent>> {
        val others = LinkedHashMap<String, GroupMemberInfo>()
        for (i in now) if (!i.isYou) others[i.id] = i
        val first = !state.started
        val pending = state.pending.toMutableList()

        fun queue(kind: GroupEventKind, id: String, name: String?, dist: Double?) {
            val opposite = when (kind) {
                GroupEventKind.JOINED -> GroupEventKind.LEFT
                GroupEventKind.LEFT -> GroupEventKind.JOINED
                else -> null
            }
            if (opposite != null && pending.removeAll { it.kind == opposite && it.riderId == id }) return
            if (pending.any { it.kind == kind && it.riderId == id }) return
            pending.add(GroupPendingEvent(kind, id, name, dist, nowMs))
        }

        // Riders that vanished from the list (a LOST one that vanishes also left).
        for ((id, t) in state.tracks) {
            if (id !in others && t.state != GroupMemberState.LEFT) queue(GroupEventKind.LEFT, id, t.name, null)
        }

        val tracks = LinkedHashMap<String, GroupRiderTrack>()
        for ((id, info) in others) {
            val m = info.member
            val prev = state.tracks[id]
            var t: GroupRiderTrack
            if (prev == null) {
                t = GroupRiderTrack(m.name, m.state, nowMs, m.hasPosition, false, false)
                if (!first && m.state != GroupMemberState.LEFT) queue(GroupEventKind.JOINED, id, m.name, info.distanceMeters)
            } else {
                t = prev.copy(name = m.name, hadPosition = prev.hadPosition || m.hasPosition)
                if (m.state != prev.state) {
                    t = t.copy(state = m.state, sinceMs = nowMs, noticed = false)
                    if (m.state == GroupMemberState.LEFT) queue(GroupEventKind.LEFT, id, m.name, info.distanceMeters)
                    else if (prev.state == GroupMemberState.LEFT) queue(GroupEventKind.JOINED, id, m.name, info.distanceMeters)
                }
            }

            // BEHIND: fires on crossing the threshold, re-arms below the lower distance.
            val d = info.distanceMeters
            if (d != null && d < GroupEventConfig.BEHIND_REARM_METERS) t = t.copy(behindLatched = false)
            if (!t.behindLatched && behindCandidate(info)) {
                t = t.copy(behindLatched = true)
                queue(GroupEventKind.BEHIND, id, m.name, d)
            }

            // LOST / STOPPED: once per state episode.
            if (!t.noticed) {
                if (m.state == GroupMemberState.LOST && t.hadPosition &&
                    nowMs - t.sinceMs > GroupEventConfig.LOST_NOTICE_MS
                ) {
                    t = t.copy(noticed = true)
                    queue(GroupEventKind.LOST, id, m.name, d)
                } else if (m.state == GroupMemberState.STOPPED && iAmMoving &&
                    nowMs - t.sinceMs >= GroupEventConfig.STOPPED_NOTICE_MS - GroupEventConfig.SERVER_STOPPED_AFTER_MS
                ) {
                    t = t.copy(noticed = true)
                    queue(GroupEventKind.STOPPED, id, m.name, d)
                }
            }
            tracks[id] = t
        }

        val fired = state.lastFiredMs.filterValues { nowMs - it < GroupEventConfig.REPEAT_MS }
        // Drop what expired, is no longer true, or was announced too recently.
        val keep = pending.filter { p ->
            if (nowMs - p.queuedMs > GroupEventConfig.PENDING_MAX_MS) return@filter false
            if ((fired[key(p.kind, p.riderId)] ?: Long.MIN_VALUE).let { nowMs - it < GroupEventConfig.REPEAT_MS && it != Long.MIN_VALUE }) return@filter false
            val info = others[p.riderId]
            val t = tracks[p.riderId]
            when (p.kind) {
                GroupEventKind.LEFT -> true
                GroupEventKind.LOST -> t != null && t.state == GroupMemberState.LOST
                GroupEventKind.STOPPED -> t != null && t.state == GroupMemberState.STOPPED && iAmMoving
                GroupEventKind.BEHIND -> info != null && behindCandidate(info)
                GroupEventKind.JOINED -> t != null && t.state != GroupMemberState.LEFT
                GroupEventKind.ENDED -> false
            }
        }.map { p ->
            val info = others[p.riderId]
            if (info == null) p else p.copy(name = info.member.name, distanceMeters = info.distanceMeters ?: p.distanceMeters)
        }

        val last = state.lastBatchMs
        val due = keep.isNotEmpty() && (last == null || nowMs - last >= GroupEventConfig.MIN_GAP_MS)
        return if (due) {
            val out = keep.sortedWith(compareBy({ priority(it.kind) }, { it.queuedMs }))
                .map { GroupEvent(it.kind, it.riderId, it.name, it.distanceMeters) }
            val newFired = HashMap(fired)
            for (p in keep) newFired[key(p.kind, p.riderId)] = nowMs
            GroupEventState(true, tracks, emptyList(), newFired, nowMs) to out
        } else {
            GroupEventState(true, tracks, keep, fired, last) to emptyList()
        }
    }

    /** The group is over: always announce, immediately, and forget everything. */
    fun ended(state: GroupEventState, nowMs: Long): Pair<GroupEventState, List<GroupEvent>> =
        GroupEventState() to listOf(GroupEvent(GroupEventKind.ENDED, null, null, null))

    /** First [maxNamed] events for one card plus how many more were left out. */
    fun summary(events: List<GroupEvent>, maxNamed: Int = 2): GroupEventSummary {
        val n = maxNamed.coerceAtLeast(0)
        return GroupEventSummary(events.take(n), (events.size - n).coerceAtLeast(0))
    }
}
