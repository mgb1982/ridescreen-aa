// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context

/** What is said and shown of the events of a route: aloud when setting off and on getting near, and as a line on the map. */
object RoadEventText {
    private fun title(e: RoadEventAhead): Int = when {
        e.blocks -> R.string.road_closed
        else -> when (e.event.kind) {
            RoadEvent.Kind.ACCIDENT -> R.string.road_accident
            RoadEvent.Kind.JAM -> R.string.road_jam
            RoadEvent.Kind.SNOW -> R.string.road_snow
            RoadEvent.Kind.HAZARD -> R.string.road_hazard
            RoadEvent.Kind.WEATHER -> R.string.road_weather
            RoadEvent.Kind.WORKS -> R.string.road_works
        }
    }

    /** "Obras en N-340". */
    fun name(ctx: Context, e: RoadEventAhead, aloud: Boolean = false): String {
        val what = ctx.getString(title(e))
        val road = e.event.road.let { if (aloud) RoadSign.spoken(it) else it }
        return if (road.isBlank()) what else ctx.getString(R.string.road_event_on, what, road)
    }

    /**
     * Which ones to tell first: what stops or delays the rider, then the rest, and in each case the nearest. Works of every day
     * are many: with something worse on the way they only add to the count.
     */
    fun pick(events: List<RoadEventAhead>, max: Int): List<RoadEventAhead> =
        events.sortedWith(compareBy({ it.rank }, { it.fromM })).take(max).sortedBy { it.fromM }

    /** What is shown under the route previewed: "Obras en N-340 · Accidente en C-58 · y 2 avisos más". Null with nothing to tell. */
    fun line(ctx: Context, events: List<RoadEventAhead>, avoided: RoadEventAhead? = null, max: Int = 2, between: String = " · "): String? {
        val parts = listOfNotNull(avoided?.let { avoidedText(ctx, it, aloud = false) }) + pick(events, max).map { name(ctx, it) } + listOfNotNull(more(ctx, events.size - max))
        return parts.takeIf { it.isNotEmpty() }?.joinToString(between)
    }

    /** The same aloud, with how far each one is for a rider at [doneM]. [ctx] in the language of the voice. */
    fun aloud(ctx: Context, news: RoadGuide.News, doneM: Double, units: MapUnits): String? {
        val around = news.avoided?.let { avoidedText(ctx, it, aloud = true) }
        val two = pick(news.events, 2).map { withDistance(ctx, it, it.fromM - doneM, units) }
        val told = if (two.isEmpty()) null else ctx.getString(R.string.road_voice_start, two.joinToString(". ") + (more(ctx, news.events.size - 2)?.let { ", $it" } ?: ""))
        return listOfNotNull(around, told).takeIf { it.isNotEmpty() }?.joinToString(". ")
    }

    /** "Atención. Accidente en C-58, a 2 kilómetros". */
    fun ahead(ctx: Context, e: RoadEventAhead, metres: Double, units: MapUnits): String =
        ctx.getString(R.string.road_voice_ahead, withDistance(ctx, e, metres, units))

    private fun withDistance(ctx: Context, e: RoadEventAhead, metres: Double, units: MapUnits): String {
        val n = name(ctx, e, aloud = true)
        // At the door there is nothing to count; far away, the hundreds of metres are noise.
        if (metres < 200) return n
        val m = if (metres >= 9_500) Math.round(metres / 1_000) * 1_000.0 else metres
        return ctx.getString(R.string.road_event_at, n, GpxNav.roundedSpokenDistance(m, units))
    }

    private fun more(ctx: Context, n: Int): String? = if (n > 0) ctx.resources.getQuantityString(R.plurals.road_more, n, n) else null

    private fun avoidedText(ctx: Context, e: RoadEventAhead, aloud: Boolean): String {
        val road = e.event.road.let { if (aloud) RoadSign.spoken(it) else it }
        return if (road.isBlank()) ctx.getString(R.string.road_avoided_unnamed) else ctx.getString(R.string.road_avoided, road)
    }
}
