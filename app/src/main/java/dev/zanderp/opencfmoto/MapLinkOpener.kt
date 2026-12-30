// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.net.HttpURLConnection
import java.util.Locale

/** Turns a shared or pasted link into places. Blocking: never from the main thread. */
object MapLinkOpener {
    sealed class Outcome {
        data class Go(val place: MapPlace) : Outcome()
        /** Found by the name in the link: the rider picks one. */
        data class Choose(val places: List<MapPlace>) : Outcome()
        /** A route with stops, the destination last, to look over before setting off. [missing]: names that were not found. */
        data class Stops(val places: List<RouteStop>, val missing: List<String>) : Outcome()
        /** Why not, for the rider. */
        data class Failed(val textId: Int) : Outcome()
    }

    /** [here]: where the rider is, to look for a name near when the link says no zone. */
    fun open(text: String, here: Pair<Double, Double>?, defaultName: String): Outcome {
        var link = MapLink.parse(text)
        var source = text
        if (link is MapLink.Short) {
            when (val r = MapLink.resolve(link.url, ::fetch)) {
                is MapLink.Resolution.Found -> { link = r.link; source = r.source }
                is MapLink.Resolution.Lost -> {
                    LogBus.log("[LINK] short link: ${r.reason}")
                    return Outcome.Failed(if (r.network) R.string.link_network else R.string.link_no_place)
                }
            }
        }
        // Never the link nor the place: logs are shared.
        LogBus.log("[LINK] " + when (link) { is MapLink.Place -> "a place"; is MapLink.Search -> "a name${if (link.near != null) " in its zone" else ""}"; else -> "not understood" })
        if (link == null) return Outcome.Failed(R.string.link_unreadable)
        MapLink.route(source)?.takeIf { it.places.size > 1 }?.let { return stops(it, here, defaultName) }
        return when (link) {
            is MapLink.Place -> Outcome.Go(MapPlace(link.name ?: title(text) ?: defaultName, link.lat, link.lon))
            is MapLink.Search -> when (val found = find(link, here)) {
                null -> Outcome.Failed(R.string.link_search_failed)
                else -> if (found.isEmpty()) Outcome.Failed(R.string.link_not_found) else Outcome.Choose(found)
            }
            is MapLink.Short -> Outcome.Failed(R.string.link_unreadable)
        }
    }

    private fun stops(route: MapLink.Route, here: Pair<Double, Double>?, defaultName: String): Outcome {
        val links = ArrayList(route.places)
        // The start counts only when the link says exactly where it is and the rider is somewhere else.
        (route.origin?.link as? MapLink.Place)?.let { o ->
            if (here != null && PlanarGeo.distance(SafetyPoint(here.first, here.second), SafetyPoint(o.lat, o.lon)) > RouteStopRules.ORIGIN_M) links.add(0, route.origin)
        }
        val out = ArrayList<RouteStop>()
        val missing = ArrayList<String>()
        for ((i, s) in links.withIndex()) {
            val last = i == links.lastIndex
            when (val l = s.link) {
                is MapLink.Place -> out.add(RouteStop(l.name ?: if (last) defaultName else "", l.lat, l.lon, pass = s.pass && !last))
                is MapLink.Search -> {
                    val near = out.lastOrNull()?.let { it.lat to it.lon } ?: here
                    val found = find(l, near) ?: return Outcome.Failed(R.string.link_search_failed)
                    found.firstOrNull()?.let { out.add(RouteStop.of(it, s.pass && !last)) } ?: missing.add(l.text)
                }
                is MapLink.Short -> {}
            }
        }
        LogBus.log("[LINK] a route with ${out.size} places, ${missing.size} not found")
        if (out.isEmpty()) return Outcome.Failed(R.string.link_not_found)
        return Outcome.Stops(trimmed(out), missing)
    }

    /** No more than the app takes: the ones that only shape the line go first, then the last ones. */
    internal fun trimmed(places: List<RouteStop>): List<RouteStop> {
        val out = ArrayList(places)
        while (out.size > RouteStopRules.MAX_STOPS + 1) {
            out.removeAt(out.dropLast(1).indexOfLast { it.pass }.takeIf { it >= 0 } ?: (out.size - 2))
        }
        return out
    }

    /**
     * What to look for, one thing after another: a link says "name, street, town", and the map may know the street and not the
     * name. The name alone only in the zone of the link: anywhere else it would bring another place called the same.
     */
    internal fun steps(text: String, hasZone: Boolean): List<Pair<String, Boolean>> {
        val pieces = text.split(',', '،', '，').map { it.trim() }.filter { it.isNotEmpty() }
        val address = pieces.drop(1).takeIf { rest -> rest.any { p -> p.any { it.isDigit() } } && pieces[0].none { it.isDigit() } }?.joinToString(", ")
        val name = pieces.firstOrNull()?.takeIf { pieces.size > 1 && it.any(Char::isLetter) }
        val out = ArrayList<Pair<String, Boolean>>()
        if (hasZone) { out.add(text to true); address?.let { out.add(it to true) }; name?.let { out.add(it to true) } }
        out.add(text to false)
        address?.let { out.add(it to false) }
        return out.distinct()
    }

    /** Null when nobody answered. */
    private fun find(link: MapLink.Search, here: Pair<Double, Double>?): List<MapPlace>? {
        var answered = false
        for ((text, inZone) in steps(link.text, link.near != null)) {
            val near = if (inZone) link.near?.let { it.lat to it.lon } else here
            try {
                val found = NominatimSearch.search(text, near?.first, near?.second)
                answered = true
                if (found.isNotEmpty()) return found.take(8)
            } catch (e: Exception) { LogBus.log("[LINK] search failed: ${e.javaClass.simpleName}") }
        }
        return if (answered) emptyList() else null
    }

    /** The name some maps write before the link they share ("Bar Pepe https://…"). */
    internal fun title(text: String): String? {
        val token = MapLink.token(text) ?: return null
        return text.substringBefore(token).lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.takeIf { it.length <= 60 && MapLink.pair(it) == null }
    }

    /** One request without cookies that does not follow the redirect by itself. */
    private fun fetch(url: String): MapLink.Hop {
        var c: HttpURLConnection? = null
        return try {
            AppHttp.ensureCellularUplink()
            c = AppHttp.openUrl(url).apply {
                instanceFollowRedirects = false
                connectTimeout = 8_000
                readTimeout = 8_000
                // The same text for every rider, as the iPhone app sends: with it the answer is a redirect that names the place.
                setRequestProperty("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1")
                setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag() + ",en;q=0.8")
                setRequestProperty("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
            }
            val code = c.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) MapLink.Hop.Redirect(c.getHeaderField("Location"))
            else {
                val buf = ByteArray(65_536)
                var n = 0
                (if (code >= 400) c.errorStream else c.inputStream)?.use { s ->
                    while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                }
                MapLink.Hop.Page(code, String(buf, 0, n, Charsets.UTF_8))
            }
        } catch (_: java.io.IOException) { MapLink.Hop.Failed } finally { c?.disconnect() }
    }
}
