// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.net.URLDecoder
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What a link of Google Maps, Apple Maps or Waze (or a geo: one) points at. Pure reading of the text: nobody is contacted.
 * The same rules as the iPhone app.
 */
sealed class MapLink {
    data class Place(val lat: Double, val lon: Double, val name: String?) : MapLink()
    /** No coordinates, only a name or an address, and the zone the link points at when it says. */
    data class Search(val text: String, val near: Area? = null) : MapLink()
    /** maps.app.goo.gl and the like: the place only exists after following its redirects. */
    data class Short(val url: String) : MapLink()

    /** Where to look for a name, never the destination. */
    data class Area(val lat: Double, val lon: Double)

    /** [pass]: the route goes through it without stopping (a point the line was dragged through). */
    data class Stop(val link: MapLink, val pass: Boolean = false)
    /** A link to a route: where it starts, when it says so, and its places in order, the destination last. */
    data class Route(val origin: Stop?, val places: List<Stop>)

    private class Parts(val scheme: String, val host: String, val path: String, val query: List<Pair<String, String>>) {
        /** Decoded pieces of the path, the empty ones included. */
        val segments: List<String> = path.removePrefix("/").split('/').map { decode(it) }
        operator fun get(vararg keys: String): String? = keys.firstNotNullOfOrNull { k -> query.firstOrNull { it.first == k && it.second.isNotBlank() }?.second }
    }

    sealed class Hop {
        data class Redirect(val location: String?) : Hop()
        data class Page(val status: Int, val html: String) : Hop()
        /** Nobody answered. */
        object Failed : Hop()
    }

    sealed class Resolution {
        /** [source]: the address that gave it. A link to a route says more than its destination. */
        data class Found(val link: MapLink, val source: String) : Resolution()
        /** [reason] is for the log: never the link. */
        data class Lost(val network: Boolean, val reason: String) : Resolution()
    }

    companion object {
        private const val MAX_CHARS = 8_000
        private val SHORT_HOSTS = setOf("maps.app.goo.gl", "goo.gl", "g.co")
        private val WAZE_HOSTS = setOf("waze.com", "www.waze.com", "ul.waze.com")
        private val TOKEN = Regex("""(?:https?://[A-Za-z0-9\-._~:/?#@!$&'()*+,;=%|]+|(?:waze://|geo:)[^\s<>"]+)""", RegexOption.IGNORE_CASE)
        private val PARAMETER = Regex("^[A-Za-z]{1,5}=.*", RegexOption.DOT_MATCHES_ALL)
        private const val NUM = """(-?\d{1,3}(?:\.\d+)?)"""
        private val PAIR = Regex("""^\s*$NUM\s*[,;]\s*$NUM(?:\s|$|\(|&)""")
        private val PIN = Regex("""!3d(-?\d+(?:\.\d+)?)!4d(-?\d+(?:\.\d+)?)""")
        private val VIEW = Regex("""@(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""")
        private val PLACE_ID = Regex("""(?:!1s|ftid=)0x([0-9a-fA-F]{1,16})(?::|%3[Aa])0x[0-9a-fA-F]{1,16}""")

        /** The link inside a text, without the punctuation of the sentence around it; null when there is none. */
        fun token(text: String): String? {
            if (text.length > MAX_CHARS) return null
            var t = TOKEN.find(text)?.value ?: return null
            if (t.startsWith("http", ignoreCase = true)) {
                while (t.isNotEmpty()) {
                    val c = t.last()
                    if (c in ".,;:!?'" || (c == ')' && t.count { it == ')' } > t.count { it == '(' })) t = t.dropLast(1) else break
                }
            }
            return t
        }

        /** The place a text points at; null when it has no link this app reads. */
        fun parse(text: String): MapLink? {
            val token = token(text) ?: return null
            if (token.startsWith("geo:", ignoreCase = true)) return parseGeo(token)
            consentTarget(token)?.let { return parse(it) }
            val p = split(token) ?: return null
            val isShort = if (p.host in SHORT_HOSTS) p.path.length > 1 else p.host == "maps.apple" && p.path.startsWith("/p/") && p.path.length > 3
            if (isShort) return Short(token)
            if (p.host in WAZE_HOSTS || p.scheme == "waze") return parseWaze(p)
            val google = isGoogle(p.host)
            if (!google && p.host != "maps.apple.com" && p.host != "maps.apple") return null
            val label = cleanName(p["name", "q", "query", "address"])?.takeIf { pair(it) == null }
            val dir = p.segments.indexOf("dir")
            val near = area(token, p, google, last = dir >= 0)
            if (google) {
                // /maps/dir/A/B/...: the destination is the last place named, not the centre of the map.
                if (dir >= 0) {
                    p.segments.drop(dir + 1).filter { it.isNotEmpty() && !it.startsWith("@") && !PARAMETER.matches(it) }.lastOrNull()?.let { last ->
                        // The link carries the exact place next to its name when it was made from Google's own list.
                        if (pair(last) == null) directionPlaces(token)?.lastOrNull()?.at?.let { return Place(it.first, it.second, cleanName(last)) }
                        return placeOrSearch(last, near)
                    }
                }
                val placeName = after(p, "place")?.takeIf { !it.startsWith("@") }
                val searched = after(p, "search")?.takeIf { !it.startsWith("@") }
                (placeName?.let(::pair) ?: searched?.let(::pair))?.let { return Place(it.first, it.second, label) }
                // The exact pin beats the centre of the map, and a search is not the place the map is centred on.
                match(PIN, token)?.let { return Place(it.first, it.second, cleanName(placeName) ?: label) }
                cleanName(searched)?.let { return Search(it, near) }
                match(VIEW, token)?.let { return Place(it.first, it.second, cleanName(placeName) ?: label) }
                p["daddr", "destination"]?.let { return placeOrSearch(it, near) }
                for (key in listOf("ll", "q", "query")) p[key]?.let { v -> pair(v)?.let { return Place(it.first, it.second, if (key == "ll") label else null) } }
                cleanName(p["q", "query"])?.let { return Search(it, near) }
                return cleanName(placeName)?.let { Search(it, near) }
            }
            p["daddr", "destination"]?.let { return placeOrSearch(it, near) }
            for (key in listOf("coordinate", "ll", "q")) p[key]?.let { v -> pair(v)?.let { return Place(it.first, it.second, if (key == "q") null else label) } }
            return cleanName(p["address", "q"])?.let { Search(it, near) }
        }

        /**
         * The places of a link to a route, when it is one; null for a link to a single place, which [parse] reads.
         * Google: `/maps/dir/A/B/C`, `?api=1&waypoints=B|C` and `daddr=B+to:C`. Apple: repeated `waypoint`.
         */
        fun route(text: String): Route? {
            val token = token(text) ?: return null
            consentTarget(token)?.let { return route(it) }
            val p = split(token) ?: return null
            val google = isGoogle(p.host)
            if (!google && p.host != "maps.apple.com") return null
            val dir = p.segments.indexOf("dir")
            if (google && dir >= 0) {
                val names = p.segments.drop(dir + 1).takeWhile { !it.startsWith("@") && !PARAMETER.matches(it) }.dropLastWhile { it.isEmpty() }
                if (names.size >= 2) {
                    // The two lists go together only when they have the same places.
                    val known = directionPlaces(token)?.takeIf { it.size == names.size }
                    val places = ArrayList<Stop>()
                    var origin: Stop? = null
                    for ((i, name) in names.withIndex()) {
                        val at = known?.get(i)?.at
                        val link = when {
                            name.isEmpty() -> null
                            at != null && pair(name) == null -> Place(at.first, at.second, cleanName(name))
                            else -> placeOrSearch(name, null)
                        }
                        if (i == 0) origin = link?.let { Stop(it) } else if (link != null) places.add(Stop(link))
                        // The line dragged by hand between this place and the next one.
                        if (i < names.lastIndex) known?.get(i)?.dragged?.forEach { places.add(Stop(Place(it.first, it.second, null), pass = true)) }
                    }
                    return Route(origin, places)
                }
            }
            val ends = p["destination", "daddr"].orEmpty().split(" to:").filter { it.isNotBlank() }
            if (ends.isEmpty()) return null
            val stops = p.query.filter { it.first == "waypoints" || it.first == "waypoint" }.flatMap { it.second.split('|') }
                .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("optimize:") } + ends.dropLast(1)
            if (stops.isEmpty()) return null
            fun stop(t: String): Stop? {
                val pass = t.startsWith("via:", ignoreCase = true)
                return placeOrSearch(if (pass) t.drop(4) else t, null)?.let { Stop(it, pass) }
            }
            val destination = stop(ends.last())?.copy(pass = false) ?: return null
            return Route(p["origin", "saddr", "source"]?.let(::stop), stops.mapNotNull(::stop) + destination)
        }

        internal class DirectionPlace(val at: Pair<Double, Double>?, val dragged: List<Pair<Double, Double>>)

        /**
         * The places in the `data=` part of a Google directions link, in order. It is a list of `!<field><type><value>` where an
         * `m` says how many of the next pieces are inside it. A place is a `!1m…` with its coordinates in `!2m2!1d<lon>!2d<lat>`;
         * each point the line was dragged through is a `!3m…` with them in `!1m2`.
         */
        internal fun directionPlaces(link: String): List<DirectionPlace>? {
            val body = link.substringAfter("/data=!", "").takeWhile { it != '/' && it != '?' && it != '#' }
            if (body.isEmpty()) return null
            class Piece(val field: Int, val type: Char, val value: String)
            val pieces = body.split('!').map { raw ->
                val digits = raw.takeWhile { it in '0'..'9' }
                val type = raw.getOrNull(digits.length) ?: return null
                Piece(digits.toIntOrNull() ?: return null, type, raw.drop(digits.length + 1))
            }
            fun children(from: Int, to: Int): List<Triple<Piece, Int, Int>> {
                val out = ArrayList<Triple<Piece, Int, Int>>()
                var i = from
                while (i < to) {
                    val count = if (pieces[i].type == 'm') (pieces[i].value.toIntOrNull() ?: 0).coerceIn(0, to - i - 1) else 0
                    out.add(Triple(pieces[i], i + 1, i + 1 + count))
                    i += 1 + count
                }
                return out
            }
            fun List<Triple<Piece, Int, Int>>.inside(field: Int) = filter { it.first.field == field && it.first.type == 'm' }.map { children(it.second, it.third) }
            fun point(inside: List<Triple<Piece, Int, Int>>?): Pair<Double, Double>? {
                fun number(field: Int) = inside?.firstOrNull { it.first.field == field && it.first.type == 'd' }?.first?.value?.toDoubleOrNull()
                val lon = number(1) ?: return null
                val lat = number(2) ?: return null
                return (lat to lon).takeIf { valid(lat, lon) }
            }
            val list = children(0, pieces.size).inside(4).firstOrNull()?.inside(4)?.firstOrNull() ?: return null
            return list.inside(1).map { place ->
                DirectionPlace(point(place.inside(2).firstOrNull()), place.inside(3).mapNotNull { via -> point(via.inside(1).firstOrNull()) })
            }.takeIf { it.isNotEmpty() }
        }

        // ── following a short link ───────────────────────────────────────────────────────────────

        private val TRUSTED = Regex("""(?:[a-z0-9-]+\.)*(?:google\.(?:com|(?:com?\.)?[a-z]{2})|goo\.gl|g\.co|maps\.apple|apple\.com)""")

        /** Hosts a request may be sent to while following a link: Google, Apple and their short forms. */
        internal fun isTrusted(host: String?): Boolean = host != null && TRUSTED.matches(host.lowercase())

        /** consent.google.<tld>/...?continue=<link>: the link behind the page about cookies. */
        internal fun consentTarget(url: String): String? {
            val p = split(url) ?: return null
            if (!p.host.startsWith("consent.google.") || !isTrusted(p.host)) return null
            return p["continue"]?.takeIf { it.startsWith("http", ignoreCase = true) && isTrusted(split(it)?.host) }
        }

        /** Where a redirect goes: only web links to Google or Apple are followed, and always over https. */
        internal fun redirectTarget(location: String?, base: String): String? {
            if (location.isNullOrEmpty() || location.length > MAX_CHARS) return null
            val full = when {
                location.startsWith("//") -> "https:$location"
                location.startsWith("/") -> "https://" + (split(base)?.host ?: return null) + location
                else -> location
            }
            val p = split(full) ?: return null
            if ((p.scheme != "https" && p.scheme != "http") || !isTrusted(p.host) || '@' in full.substringAfter("://").substringBefore('/')) return null
            return "https://" + full.substringAfter("://")
        }

        /** What the page at the end of a short link says about the place: its own address, then the pin and the map in the text. */
        internal fun parsePage(html: String): MapLink? {
            val text = html.take(65_536).replace("&quot;", "\"").replace("&#39;", "'").replace("&#x2F;", "/").replace("&amp;", "&")
            var name: MapLink? = null
            for (m in PAGE_LINK.findAll(text)) when (val link = parse(m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty())) {
                is Place -> return link
                is Search -> if (name == null) name = link
                else -> {}
            }
            (match(PIN, text) ?: match(VIEW, text))?.let { return Place(it.first, it.second, null) }
            return name
        }
        private val PAGE_LINK = Regex(
            """<meta[^>]*og:url[^>]*content="([^"]*)"|<meta[^>]*content="([^"]*)"[^>]*og:url|<link[^>]*canonical[^>]*href="([^"]*)"|<meta[^>]*refresh[^>]*url=([^"'>\s]+)""",
            RegexOption.IGNORE_CASE,
        )

        private const val MAX_HOPS = 5

        /** Follows a short link one request at a time and stops at the first address that gives a place. */
        fun resolve(start: String, fetch: (String) -> Hop): Resolution {
            var url = start
            repeat(MAX_HOPS + 1) { asked ->
                url = consentTarget(url) ?: url
                parse(url)?.takeIf { it !is Short }?.let { return Resolution.Found(it, url) }
                if (asked == MAX_HOPS) return Resolution.Lost(false, "too many redirects")
                when (val hop = fetch("https://" + url.substringAfter("://"))) {
                    is Hop.Redirect -> url = redirectTarget(hop.location, url) ?: return Resolution.Lost(false, "it goes somewhere else")
                    is Hop.Page -> {
                        if (hop.status == 200) parsePage(hop.html)?.takeIf { it !is Short }?.let { return Resolution.Found(it, "") }
                        return Resolution.Lost(hop.status >= 500 || hop.status == 429, "page ${hop.status} without a place")
                    }
                    Hop.Failed -> return Resolution.Lost(true, "no answer")
                }
            }
            return Resolution.Lost(false, "too many redirects")
        }

        // ── pieces ───────────────────────────────────────────────────────────────────────────────

        private fun isGoogle(host: String) = host.contains("google.") && isTrusted(host)

        private fun split(url: String): Parts? {
            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme.isEmpty()) return null
            val rest = url.substringAfter("://").substringBefore('#')
            val host = rest.takeWhile { it != '/' && it != '?' }.substringBefore(':').lowercase()
            val path = rest.drop(rest.takeWhile { it != '/' && it != '?' }.length).substringBefore('?')
            val query = rest.substringAfter('?', "").split('&').filter { '=' in it }
                .map { decode(it.substringBefore('=')).lowercase() to decode(it.substringAfter('=')) }
            return Parts(scheme, host, path, query)
        }

        /** "+" is a space; a real plus comes as %2B. Text that is not well encoded stays as it is. */
        private fun decode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: IllegalArgumentException) { s.replace('+', ' ') }

        private fun after(p: Parts, key: String): String? = p.segments.indexOf(key).takeIf { it >= 0 }?.let { p.segments.getOrNull(it + 1) }?.takeIf { it.isNotEmpty() }

        private fun valid(lat: Double, lon: Double) = abs(lat) <= 90 && abs(lon) <= 180 && !(lat == 0.0 && lon == 0.0)

        /** "41.38, 2.17" at the start of a text. */
        internal fun pair(text: String): Pair<Double, Double>? {
            val t = text.trim().let { if (it.startsWith("loc:", ignoreCase = true)) it.drop(4) else it }
            val m = PAIR.find(t) ?: return null
            val a = m.groupValues[1].toDouble()
            val b = m.groupValues[2].toDouble()
            return if (valid(a, b)) a to b else if (abs(a) > 90 && valid(b, a)) b to a else null   // some write the longitude first
        }

        private fun match(re: Regex, text: String): Pair<Double, Double>? =
            re.find(text)?.let { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }?.takeIf { valid(it.first, it.second) }

        private fun placeOrSearch(text: String, near: Area?): MapLink? =
            pair(text)?.let { Place(it.first, it.second, null) } ?: cleanName(text)?.let { Search(it, near) }

        private fun cleanName(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() }?.take(120)

        private fun parseGeo(token: String): MapLink? {
            val body = token.drop(4)
            val q = body.substringAfter('?', "").split('&').firstOrNull { it.startsWith("q=", ignoreCase = true) }?.let { decode(it.drop(2)) }
            // geo:0,0?q=41.38,2.17(Name) and geo:0,0?q=Name; a real pair before the "?" is the place itself.
            val named = q?.let { it.substringAfter('(', "").substringBeforeLast(')').takeIf { n -> n.isNotBlank() } }
            val at = pair(body.substringBefore('?').substringBefore(';').split(',').take(2).joinToString(","))
            q?.let(::pair)?.let { return Place(it.first, it.second, cleanName(named)) }
            if (at != null) return Place(at.first, at.second, cleanName(named ?: q))
            return cleanName(q)?.let { Search(it) }
        }

        private fun parseWaze(p: Parts): MapLink? {
            p["to"]?.let { t -> pair(t.removePrefix("ll.")) }?.let { return Place(it.first, it.second, null) }
            val hash = p["h"] ?: Regex("^/ul/h([0-9b-hjkmnp-z]{5,12})/?$", RegexOption.IGNORE_CASE).find(p.path)?.groupValues?.get(1)
            hash?.let { geohash(it.lowercase()) }?.let { return Place(it.first, it.second, null) }
            val ll = p["ll"]?.let(::pair)
            p["q"]?.let { return placeOrSearch(it, ll?.let { a -> Area(a.first, a.second) }) }
            return ll?.let { Place(it.first, it.second, null) }
        }

        private fun geohash(hash: String): Pair<Double, Double>? {
            val alphabet = "0123456789bcdefghjkmnpqrstuvwxyz"
            var latLow = -90.0; var latHigh = 90.0; var lonLow = -180.0; var lonHigh = 180.0
            var onLon = true
            for (c in hash) {
                val v = alphabet.indexOf(c).takeIf { it >= 0 } ?: return null
                for (bit in intArrayOf(16, 8, 4, 2, 1)) {
                    val set = v and bit != 0
                    if (onLon) { val mid = (lonLow + lonHigh) / 2; if (set) lonLow = mid else lonHigh = mid }
                    else { val mid = (latLow + latHigh) / 2; if (set) latLow = mid else latHigh = mid }
                    onLon = !onLon
                }
            }
            return ((latLow + latHigh) / 2 to (lonLow + lonHigh) / 2).takeIf { valid(it.first, it.second) }
        }

        /** Where the link points at: the number of the place (a cell of about 20 km), the view of the map, or its search position. */
        private fun area(link: String, p: Parts, google: Boolean, last: Boolean): Area? {
            if (google) {
                val cells = PLACE_ID.findAll(link).mapNotNull { m -> m.groupValues[1].toULongOrNull(16)?.let { cellCenter(it) } }.toList()
                (if (last) cells.lastOrNull() else cells.firstOrNull())?.let { return Area(it.first, it.second) }
                if (!last) match(VIEW, link)?.let { return Area(it.first, it.second) }
            }
            return p["sll", "near", "ll"]?.let(::pair)?.let { Area(it.first, it.second) }
        }

        /**
         * Centre of the cell of Google's grid (S2) that the first half of a place number `0x…:0x…` stands for: the face in the top
         * three bits, two bits per level down the Hilbert curve, then a marker bit. Only good to know where to look.
         */
        internal fun cellCenter(id: ULong): Pair<Double, Double>? {
            val face = (id shr 61).toInt()
            val trailing = id.countTrailingZeroBits()
            if (id == 0uL || face > 5 || trailing % 2 != 0 || trailing > 60) return null
            val level = 30 - trailing / 2
            val curve = arrayOf(intArrayOf(0, 1, 3, 2), intArrayOf(0, 2, 3, 1), intArrayOf(3, 2, 0, 1), intArrayOf(3, 1, 0, 2))
            val flips = intArrayOf(1, 0, 0, 3)
            var orientation = face and 1
            var i = 0L
            var j = 0L
            for (k in 0 until level) {
                val quarter = ((id shr (2 * (29 - k) + 1)) and 3uL).toInt()
                val ij = curve[orientation][quarter]
                i = (i shl 1) or (ij shr 1).toLong()
                j = (j shl 1) or (ij and 1).toLong()
                orientation = orientation xor flips[quarter]
            }
            val size = 2.0.pow(level)
            fun warp(x: Double) = if (x >= 0.5) (4 * x * x - 1) / 3 else (1 - 4 * (1 - x) * (1 - x)) / 3
            val u = warp((i + 0.5) / size)
            val v = warp((j + 0.5) / size)
            val (x, y, z) = when (face) {
                0 -> Triple(1.0, u, v)
                1 -> Triple(-u, 1.0, v)
                2 -> Triple(-u, -v, 1.0)
                3 -> Triple(-1.0, -v, -u)
                4 -> Triple(v, -1.0, -u)
                else -> Triple(v, u, -1.0)
            }
            return (Math.toDegrees(atan2(z, sqrt(x * x + y * y))) to Math.toDegrees(atan2(y, x))).takeIf { valid(it.first, it.second) }
        }
    }
}
