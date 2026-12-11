// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import java.io.File

data class GpxPoint(val lat: Double, val lon: Double, val ele: Double? = null, val name: String? = null)

data class GpxTrack(
    val name: String,
    val points: List<GpxPoint>,
    /** The stops: every `wpt`, and the named `rtept` (see [GpxParser]). In file order. */
    val waypoints: List<GpxPoint>,
    /** Indices of [points] that begin a stretch more than 1 km from the end of the one before: a jump, not road. */
    val gaps: Set<Int> = emptySet(),
) {
    /** The same route ridden the other way round: the rider's choice ("Reverse"), never a guess. */
    fun reversed(): GpxTrack =
        copy(points = points.asReversed().toList(), gaps = gaps.map { points.size - it }.toSet())

    /**
     * Flip the file order when the rider is clearly going the other way.
     * Organic Maps / OsmAnd do this; we used to always follow the GPX as recorded.
     */
    fun orientedForRider(lat: Double, lon: Double, headingDeg: Float?): Pair<GpxTrack, Boolean> {
        if (points.size < 3) return this to false
        var nearest = 0
        var best = Double.MAX_VALUE
        for (i in points.indices) {
            val d = GpxNav.haversineM(lat, lon, points[i].lat, points[i].lon)
            if (d < best) {
                best = d
                nearest = i
            }
        }
        val i = nearest.coerceIn(0, points.lastIndex - 1)
        val fwd = GpxNav.bearingDeg(points[i].lat, points[i].lon, points[i + 1].lat, points[i + 1].lon)
        val rev = (fwd + 180f) % 360f
        var reverse = false
        if (headingDeg != null) {
            val alignFwd = kotlin.math.abs(GpxNav.normalizeDelta(headingDeg - fwd))
            val alignRev = kotlin.math.abs(GpxNav.normalizeDelta(headingDeg - rev))
            if (alignRev + 25f < alignFwd) reverse = true
        }
        val frac = nearest.toDouble() / points.lastIndex.toDouble()
        if (!reverse && frac > 0.65 && headingDeg == null) reverse = true
        if (!reverse) return this to false
        return copy(points = points.asReversed()) to true
    }
}

/**
 * Minimal GPX reader — tracks (`trkpt`), routes (`rtept`), and waypoints (`wpt`).
 * Regex-based so it runs on device and JVM unit tests (no XmlPullParser factory needed).
 */
object GpxParser {
    private val pointTag = Regex(
        """<(trkpt|rtept|wpt)\b([^>]*)>([\s\S]*?)</\1>""",
        RegexOption.IGNORE_CASE,
    )
    private val selfClose = Regex(
        """<(trkpt|rtept|wpt)\b([^>]*)/>""",
        RegexOption.IGNORE_CASE,
    )
    private val latAttr = Regex("""\blat\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val lonAttr = Regex("""\blon\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val eleTag = Regex("""<ele[^>]*>\s*([^<]+)\s*</ele>""", RegexOption.IGNORE_CASE)
    // The text of a name may hold a CDATA section (with "<" inside) and entities: taken whole, then decoded.
    private val nameTag = Regex("""<name[^>]*>([\s\S]*?)</name>""", RegexOption.IGNORE_CASE)
    private val trkName = Regex(
        """<trk\b[^>]*>[\s\S]*?<name[^>]*>([\s\S]*?)</name>""",
        RegexOption.IGNORE_CASE,
    )
    private val rteName = Regex(
        """<rte\b[^>]*>[\s\S]*?<name[^>]*>([\s\S]*?)</name>""",
        RegexOption.IGNORE_CASE,
    )
    private val cdata = Regex("""<!\[CDATA\[([\s\S]*?)]]>""")
    private val entity = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|amp|lt|gt|quot|apos);""")

    /**
     * The text of an element as an XML reader gives it: CDATA sections as they are, entities decoded (the five
     * named ones and numeric ones). A waypoint called "Bar &amp; Co" is "Bar & Co"; left encoded, its name and its
     * id would not be the ones another reader of the same file gets.
     */
    fun xmlText(raw: String): String {
        val out = StringBuilder()
        var from = 0
        for (m in cdata.findAll(raw)) {
            out.append(decodeEntities(raw.substring(from, m.range.first)))
            out.append(m.groupValues[1])
            from = m.range.last + 1
        }
        out.append(decodeEntities(raw.substring(from)))
        return out.toString()
    }

    private fun decodeEntities(s: String): String = if ('&' !in s) s else entity.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
            else -> {
                val cp = if (e[1] == 'x' || e[1] == 'X') e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
                if (cp != null && Character.isValidCodePoint(cp) && cp != 0) String(Character.toChars(cp)) else m.value
            }
        }
    }

    /** A file beyond these is not read: it would not fit in memory, or would make every fix slow. */
    const val MAX_BYTES = 25L * 1024 * 1024
    const val MAX_POINTS = 200_000
    /** More named `rtept` than this are shaping points of a planner that names every one, not stops. */
    const val MAX_NAMED_ROUTE_STOPS = 50
    /** Two stretches of track farther apart than this are joined with a jump (m). */
    const val GAP_M = 1_000.0

    class TooLarge(message: String) : IllegalArgumentException(message)

    /** Points in the order of the file (self-closing ones too), and the start of every `trkseg`. */
    private val token = Regex(
        """<(trkpt|rtept|wpt)\b([^>]*?)(?:/>|>([\s\S]*?)</\1>)|<(trkseg)\b[^>]*>""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(file: File): GpxTrack {
        if (file.length() > MAX_BYTES) throw TooLarge("GPX larger than ${MAX_BYTES / (1024 * 1024)} MB")
        return parse(file.readText(), file.nameWithoutExtension)
    }

    fun parse(xml: String, fallbackName: String): GpxTrack {
        val trackPts = ArrayList<GpxPoint>()
        val routePts = ArrayList<GpxPoint>()
        val wpts = ArrayList<Pair<Int, GpxPoint>>()       // (order in the file, point)
        val namedRte = ArrayList<Pair<Int, GpxPoint>>()
        val gaps = HashSet<Int>()
        var newSegment = false
        var order = 0
        for (m in token.findAll(xml)) {
            if (m.groupValues[4].isNotEmpty()) { newSegment = true; continue }
            val attrs = m.groupValues[2]
            val body = m.groupValues[3]
            val lat = latAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val lon = lonAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            if (lat < -90 || lat > 90 || lon < -180 || lon > 180) continue
            val ele = eleTag.find(body)?.groupValues?.get(1)?.toDoubleOrNull()
            val name = nameTag.find(body)?.groupValues?.get(1)?.let { xmlText(it).trim() }?.takeIf { it.isNotEmpty() }
            val pt = GpxPoint(lat, lon, ele, name)
            when (m.groupValues[1].lowercase()) {
                "trkpt" -> {
                    val last = trackPts.lastOrNull()
                    if (newSegment && last != null && GpxNav.haversineM(last.lat, last.lon, lat, lon) > GAP_M) gaps.add(trackPts.size)
                    newSegment = false
                    trackPts.add(pt)
                    if (trackPts.size > MAX_POINTS) throw TooLarge("GPX with more than $MAX_POINTS points")
                }
                "rtept" -> {
                    routePts.add(pt)
                    if (routePts.size > MAX_POINTS) throw TooLarge("GPX with more than $MAX_POINTS points")
                    if (name != null) namedRte.add(order to pt)
                    order++
                }
                "wpt" -> { wpts.add(order to pt); order++ }
            }
        }

        val name = trkName.find(xml)?.groupValues?.get(1)?.let { xmlText(it).trim() }?.takeIf { it.isNotEmpty() }
            ?: rteName.find(xml)?.groupValues?.get(1)?.let { xmlText(it).trim() }?.takeIf { it.isNotEmpty() }
            ?: fallbackName

        val points = when {
            trackPts.isNotEmpty() -> trackPts
            routePts.isNotEmpty() -> routePts
            else -> emptyList()
        }
        // Stops: every wpt, and the rtept that carry a name (Basecamp, MyRouteApp), unless the planner named them all.
        val stops = (wpts + if (namedRte.size <= MAX_NAMED_ROUTE_STOPS) namedRte else emptyList())
            .sortedBy { it.first }.map { it.second }
        return GpxTrack(name, points, stops, if (trackPts.isNotEmpty()) gaps else emptySet())
    }
}
