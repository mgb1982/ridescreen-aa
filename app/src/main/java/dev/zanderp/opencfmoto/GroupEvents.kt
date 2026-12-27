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
    /** Standing still this long I have stopped too: when I set off again, those already standing are not news. */
    const val MY_STOP_MS = 120_000L
    /** At most one batch of notices per this interval (ENDED ignores it). */
    const val MIN_GAP_MS = 60_000L
    /** A pending notice older than this is dropped. */
    const val PENDING_MAX_MS = 120_000L
    /** The same kind for the same rider is not repeated within this time. */
    const val REPEAT_MS = 300_000L
}

enum class GroupEventKind { LOST, BEHIND, LAST, STOPPED, JOINED, LEFT, ENDED }

data class GroupEvent(
    val kind: GroupEventKind,
    val riderId: String?,
    val name: String?,
    val distanceMeters: Double?,
    /** BEHIND only: how many riders are left behind; the rider named is the farthest of them. */
    val count: Int = 1,
)

/**
 * Where the riders who count are along the group's shared route (m), for the "last of the group" notice. [mine] is
 * null when I am not on the route; [others] holds only the riders who count (see GroupRouteLogic.commonStop).
 */
data class GroupRouteView(val mine: Double?, val others: Map<String, Double>)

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
    /** Riders left behind when the summary was last queued; 0 once nobody is. */
    val behindNotified: Int = 0,
    /** Who holds the "last of the group" title on the shared route. */
    val lastId: String? = null,
    /** LAST already queued for that rider and he has not come back under the re-arm distance. */
    val lastLatched: Boolean = false,
    /** Since when I have been riding; a stop shorter than [GroupEventConfig.MY_STOP_MS] (a traffic light) does not count. */
    val movingSinceMs: Long? = null,
    /** Since when I have been standing still; null while I move. */
    val stillSinceMs: Long? = null,
)

/** Data for one card: the first events and how many more there are. No text. */
data class GroupEventSummary(val shown: List<GroupEvent>, val extra: Int)

object GroupEvents {
    private fun priority(k: GroupEventKind) = when (k) {
        GroupEventKind.ENDED -> -1
        GroupEventKind.LEFT -> 0
        GroupEventKind.LOST -> 1
        GroupEventKind.BEHIND -> 2
        GroupEventKind.LAST -> 2
        GroupEventKind.STOPPED -> 3
        GroupEventKind.JOINED -> 4
    }

    private fun key(kind: GroupEventKind, id: String) = "$kind:$id"

    /** The summary and the "last" notice are about the group, not one rider: one entry in the queue for each. */
    const val GROUP = "*"

    /** The last of the group only changes hands to a rider this much farther back (m): two at the tail do not swap it. */
    const val LAST_SWAP_METERS = 100.0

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
        route: GroupRouteView? = null,
    ): Pair<GroupEventState, List<GroupEvent>> {
        val others = LinkedHashMap<String, GroupMemberInfo>()
        for (i in now) if (!i.isYou) others[i.id] = i
        val first = !state.started
        val pending = state.pending.toMutableList()
        val stillSince = if (iAmMoving) null else state.stillSinceMs ?: nowMs
        val movingSince = when {
            iAmMoving -> state.movingSinceMs ?: nowMs
            nowMs - stillSince!! >= GroupEventConfig.MY_STOP_MS -> null
            else -> state.movingSinceMs
        }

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

            // Left behind: in from the threshold, out below the lower distance or once it no longer applies (ahead,
            // without signal, gone). Nobody is announced one by one: see the summary below.
            val d = info.distanceMeters
            val applies = m.hasPosition && d != null && info.relation != GroupRelation.AHEAD &&
                (m.state == GroupMemberState.MOVING || m.state == GroupMemberState.STOPPED)
            if (!applies || d!! < GroupEventConfig.BEHIND_REARM_METERS) t = t.copy(behindLatched = false)
            if (!t.behindLatched && behindCandidate(info)) t = t.copy(behindLatched = true)

            // LOST / STOPPED: once per state episode.
            if (!t.noticed) {
                if (m.state == GroupMemberState.LOST && t.hadPosition &&
                    nowMs - t.sinceMs > GroupEventConfig.LOST_NOTICE_MS
                ) {
                    t = t.copy(noticed = true)
                    queue(GroupEventKind.LOST, id, m.name, d)
                } else if (m.state == GroupMemberState.STOPPED && iAmMoving && movingSince != null &&
                    nowMs - t.sinceMs >= GroupEventConfig.STOPPED_NOTICE_MS - GroupEventConfig.SERVER_STOPPED_AFTER_MS &&
                    // Already standing when I set off: the first to leave a stop is not told that the rest "have stopped",
                    // only who is still there two minutes later.
                    (t.sinceMs >= movingSince || nowMs - movingSince >= GroupEventConfig.STOPPED_NOTICE_MS)
                ) {
                    t = t.copy(noticed = true)
                    queue(GroupEventKind.STOPPED, id, m.name, d)
                }
            }
            tracks[id] = t
        }

        val fired = state.lastFiredMs.filterValues { nowMs - it < GroupEventConfig.REPEAT_MS }
        fun quiet(kind: GroupEventKind) = fired.containsKey(key(kind, GROUP))

        // With the group's route and me on it, one notice: who rides last, measured along the route. A stretched
        // group of forty would otherwise announce half of itself, one by one, to whoever leads.
        var lastId: String? = null
        var lastLatched = false
        var lastGap: Double? = null
        var behindNotified = state.behindNotified
        val behind = tracks.filterValues { it.behindLatched }.keys
        val mine = route?.mine
        if (route != null && mine != null) {
            val candidate = route.others.minByOrNull { it.value }
            val holder = state.lastId?.takeIf { it in route.others }
            val who = when {
                candidate == null -> null
                holder != null && candidate.value >= route.others.getValue(holder) - LAST_SWAP_METERS -> holder
                else -> candidate.key
            }
            if (who != null && route.others.getValue(who) < mine) {
                lastId = who
                val gap = mine - route.others.getValue(who)
                lastGap = gap
                lastLatched = state.lastLatched && who == state.lastId && gap >= GroupEventConfig.BEHIND_REARM_METERS
                if (!lastLatched && gap > GroupEventConfig.BEHIND_METERS && !quiet(GroupEventKind.LAST)) {
                    lastLatched = true
                    queue(GroupEventKind.LAST, GROUP, tracks[who]?.name, gap)
                }
            }
            behindNotified = 0
        } else {
            // Without a route: one summary when somebody first falls behind, and again only if more do, later.
            if (behind.isEmpty()) behindNotified = 0
            else if (iAmMoving && behind.size > behindNotified && !quiet(GroupEventKind.BEHIND)) {
                // Only while I ride: from the meeting point, whoever is still on the way is not "falling behind".
                behindNotified = behind.size
                queue(GroupEventKind.BEHIND, GROUP, null, null)
            }
        }
        val farthest = behind.mapNotNull { others[it] }.maxByOrNull { it.distanceMeters ?: 0.0 }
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
                GroupEventKind.BEHIND -> farthest != null && (route?.mine == null) && iAmMoving
                GroupEventKind.LAST -> lastId != null && (lastGap ?: 0.0) >= GroupEventConfig.BEHIND_REARM_METERS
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
            val out = keep.sortedWith(compareBy({ priority(it.kind) }, { it.queuedMs })).map {
                when (it.kind) {
                    // Said as they stand when the notice goes out, not as they were when it was queued.
                    GroupEventKind.BEHIND -> GroupEvent(it.kind, farthest?.id, farthest?.member?.name, farthest?.distanceMeters, behind.size)
                    GroupEventKind.LAST -> GroupEvent(it.kind, lastId, lastId?.let { id -> tracks[id]?.name }, lastGap)
                    else -> GroupEvent(it.kind, it.riderId, it.name, it.distanceMeters)
                }
            }
            val newFired = HashMap(fired)
            for (p in keep) newFired[key(p.kind, p.riderId)] = nowMs
            GroupEventState(true, tracks, emptyList(), newFired, nowMs, behindNotified, lastId, lastLatched, movingSince, stillSince) to out
        } else {
            GroupEventState(true, tracks, keep, fired, last, behindNotified, lastId, lastLatched, movingSince, stillSince) to emptyList()
        }
    }

    /**
     * The detector without rider [id], who has just been hidden: he is not in the next list, and that is not "left the
     * group". The others keep their state.
     */
    fun forgetting(id: String, state: GroupEventState): GroupEventState = state.copy(
        tracks = state.tracks - id,
        pending = state.pending.filter { it.riderId != id },
        lastFiredMs = state.lastFiredMs.filterKeys { !it.endsWith(":$id") },
        lastId = state.lastId.takeIf { it != id },
        lastLatched = state.lastLatched && state.lastId != id,
    )

    /** The detector with rider [m] back in, shown again: from what he is now, so it is not "joined the group". */
    fun adopting(m: GroupMember, state: GroupEventState, nowMs: Long): GroupEventState =
        if (!state.started || m.id in state.tracks) state
        else state.copy(tracks = state.tracks + (m.id to GroupRiderTrack(m.name, m.state, nowMs, m.hasPosition, false, false)))

    /** The group is over: always announce, immediately, and forget everything. */
    fun ended(state: GroupEventState, nowMs: Long): Pair<GroupEventState, List<GroupEvent>> =
        GroupEventState() to listOf(GroupEvent(GroupEventKind.ENDED, null, null, null))

    /** First [maxNamed] events for one card plus how many more were left out. */
    fun summary(events: List<GroupEvent>, maxNamed: Int = 2): GroupEventSummary {
        val n = maxNamed.coerceAtLeast(0)
        return GroupEventSummary(events.take(n), (events.size - n).coerceAtLeast(0))
    }
}
