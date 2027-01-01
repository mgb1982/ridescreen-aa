// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * What there is on the road being ridden, and when to tell it: once when setting off, again on getting near, and when
 * something new turns up. Plain arithmetic (unit-tested); [GpxDashUi] shows and speaks it, and [RoadEventText] has the words.
 * All the distances are metres from the start of [route].
 */
class RoadGuide(private val clock: () -> Long) {
    /** An event [metres] ahead (0 inside it). [isNew]: it has just come near enough to be told. */
    class Near(val ahead: RoadEventAhead, val metres: Double, val isNew: Boolean)

    /** Something to tell: what is ahead, and the closed road that the route goes around. */
    class News(val events: List<RoadEventAhead>, val avoided: RoadEventAhead?)

    var route: OsrmRouter.Route? = null
        private set
    var events: List<RoadEventAhead> = emptyList()
        private set
    private var avoided: RoadEventAhead? = null
    private val told = HashSet<String>()
    private var starting = false
    private var lookedMs: Long? = null
    private var pending: News? = null
    private var shown = false

    fun clear() {
        route = null; events = emptyList(); avoided = null; told.clear(); starting = false; lookedMs = null; pending = null
    }

    /** [fresh]: a new trip. If not, another way to the same place: only what has not been told is news. */
    fun take(route: OsrmRouter.Route, fresh: Boolean) {
        val before = if (fresh) null else this
        val waiting = before?.pending?.events.orEmpty().map { it.event.id }.toSet()
        val known = (before?.events.orEmpty().map { it.event.id } + before?.told.orEmpty()).toSet() - waiting
        // Said already, and not waiting for its turn.
        val went = before?.takeIf { it.pending?.avoided == null }?.avoided?.event?.id
        if (fresh) told.clear()
        this.route = route
        events = route.notices?.events.orEmpty()
        avoided = route.notices?.avoided
        // A route from somewhere that does not ask (a loop, a GPX, the usual way): the list is looked at right now.
        starting = route.notices == null && (fresh || starting)
        lookedMs = if (route.notices == null) null else clock()
        val news = if (fresh) events else events.filter { it.event.id in waiting || it.event.id !in known && it.rank <= SERIOUS }
        val around = avoided?.takeIf { it.event.id != went }
        pending = News(news, around).takeIf { news.isNotEmpty() || around != null }
        shown = false
    }

    /** The list should be looked at again. Counts as looked at. */
    fun timeToLook(): Boolean {
        if (route == null || lookedMs?.let { clock() - it < LOOK_MS } == true) return false
        lookedMs = clock()
        return true
    }

    /** The list as it is now, with the rider at [doneM]. True when a road ahead has been closed since: time for another way. */
    fun looked(list: List<RoadEventAhead>, doneM: Double): Boolean {
        val first = starting
        starting = false
        val known = events.map { it.event.id }.toSet()
        events = list
        val news = if (first) events.filter { it.toM > doneM } else events.filter { it.event.id !in known && it.fromM > doneM + 500 && it.rank <= SERIOUS }
        if (news.isEmpty()) return false
        pending = News(pending?.events.orEmpty() + news, pending?.avoided)
        shown = false
        return !first && news.any { it.blocks }
    }

    fun hasNews(): Boolean = pending != null

    /** What to show, at once: the voice may have to wait for the turns ([news]). Once. */
    fun toShow(doneM: Double): News? = if (shown) null else pending?.let { shown = true; ahead(it, doneM) }

    private fun ahead(p: News, doneM: Double): News? =
        News(p.events.filter { it.toM > doneM + 50 }.distinctBy { it.event.id }, p.avoided).takeIf { it.events.isNotEmpty() || it.avoided != null }

    /** What to say now, once. Null when all of it has been left behind meanwhile. */
    fun news(doneM: Double): News? {
        val n = pending?.let { ahead(it, doneM) }
        pending = null
        // Told with the rider almost there: not told again a moment later.
        told += n?.events.orEmpty().filter { it.fromM - doneM < 3_000 }.map { it.event.id }
        return n
    }

    /** What to have on screen at [doneM]. It shows some forty seconds before, and not closer than a kilometre. */
    fun near(doneM: Double, speedMps: Double): Near? {
        val reach = (speedMps * 40).coerceIn(1_000.0, 2_000.0)
        val next = events.filter { it.toM + 50 >= doneM && it.fromM - doneM <= reach }.minByOrNull { it.rank } ?: return null
        val isNew = pending == null && told.add(next.event.id) && doneM - next.fromM < 300
        return Near(next, maxOf(0.0, next.fromM - doneM), isNew)
    }

    companion object {
        /** Up to this [RoadEventAhead.rank] it is worth interrupting: closed, an accident, a long jam, snow, something on the road. */
        const val SERIOUS = 4
        /** How often the list is looked at on the way. */
        const val LOOK_MS = 6 * 60_000L
    }
}
