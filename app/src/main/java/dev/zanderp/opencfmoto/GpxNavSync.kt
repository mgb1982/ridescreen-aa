// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Keeps the maps that are alive at the same time on the same navigation.
 *
 * Two maps can be alive at once: the one projected to the bike and the preview on the phone. Each kept its own
 * destination and route, so a destination picked on the phone was navigated (and spoken) by the phone's map only,
 * and the dash went on showing a free ride with no route, no arrival time and no turns (10 Dec 2026 ride log).
 *
 * Whoever starts, re-routes or ends a navigation tells the others, and they follow. While a projected map is
 * alive the phone's one is [passive]: it does not speak and does not re-route on its own, it takes what the
 * projected one decides. Main thread only.
 */
class NavSync<P, R> {
    interface Peer<P, R> {
        val projected: Boolean
        fun adoptStart(place: P, route: R?)
        fun adoptRoute(route: R)
        fun adoptFinish()
        /** Start a navigation of its own to [place], as if the rider had picked it on this map. */
        fun startOwn(place: P)
    }

    private val peers = CopyOnWriteArrayList<Peer<P, R>>()

    fun join(peer: Peer<P, R>) { if (peer !in peers) peers.add(peer) }
    fun leave(peer: Peer<P, R>) { peers.remove(peer) }

    /** The phone's map while a projected one is alive: silent, and it follows. */
    fun passive(peer: Peer<P, R>): Boolean = !peer.projected && peers.any { it.projected }

    fun started(from: Peer<P, R>, place: P, route: R?) = others(from) { it.adoptStart(place, route) }
    fun routed(from: Peer<P, R>, route: R) = others(from) { it.adoptRoute(route) }
    fun finished(from: Peer<P, R>) = others(from) { it.adoptFinish() }

    /** The rider ended the navigation outside any map (the Routes tab): every live map drops it. False when none is alive. */
    fun finishAll(): Boolean {
        if (peers.isEmpty()) return false
        for (p in peers) try { p.adoptFinish() } catch (e: Exception) { /* one map must not break the other */ }
        return true
    }

    /**
     * A destination picked outside any map (the search bar of the home screen): the dash map takes it, else the
     * phone's one. False when no map is alive.
     */
    fun request(place: P): Boolean {
        val peer = peers.firstOrNull { it.projected } ?: peers.firstOrNull() ?: return false
        return try { peer.startOwn(place); true } catch (e: Exception) { false }
    }

    private inline fun others(from: Peer<P, R>, tell: (Peer<P, R>) -> Unit) {
        for (p in peers) if (p !== from) try { tell(p) } catch (e: Exception) { /* one map must not break the other */ }
    }
}

/** The one shared by every [GpxDashUi]. */
val GpxNavSync = NavSync<MapPlace, OsrmRouter.Route>()
