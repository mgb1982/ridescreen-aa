// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * "The weather on the route": one multi-point Open-Meteo request (free, no account, no key) for the places chosen by
 * [RouteWeatherLogic], rounded to ~1 km. The data must be shown with its attribution ([R.string.rain_source], a link
 * to https://open-meteo.com/). Blocking: call it off the main thread.
 */
object RouteWeather {
    const val ATTRIBUTION_URL = "https://open-meteo.com/"
    private const val PREFS = "route_weather"
    private const val KEY_ON = "on"

    /** The one switch of the card (Route options). On by default. */
    fun enabled(ctx: Context): Boolean = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
    }

    fun url(samples: List<RouteWeatherLogic.Sample>): String {
        fun c(v: Double) = String.format(Locale.ROOT, "%.2f", v)
        return "https://api.open-meteo.com/v1/forecast" +
            "?latitude=" + samples.joinToString(",") { c(it.lat) } +
            "&longitude=" + samples.joinToString(",") { c(it.lon) } +
            "&hourly=temperature_2m,precipitation,precipitation_probability,weather_code" +
            "&past_hours=1&forecast_hours=48&timezone=GMT&timeformat=unixtime"
    }

    /**
     * The answer of [url]: with one place Open-Meteo gives an object, with several an array of them (same order as the
     * places). One list of hours per place; null when the body is not what was asked for.
     */
    fun parse(body: String, places: Int): List<List<RouteWeatherLogic.Hour>>? {
        val objs: List<JSONObject> = try {
            if (body.trimStart().startsWith("[")) {
                val a = JSONArray(body)
                List(a.length()) { a.getJSONObject(it) }
            } else listOf(JSONObject(body))
        } catch (_: Exception) { return null }
        if (objs.size != places) return null
        return objs.map { hoursOf(it) }
    }

    private fun hoursOf(o: JSONObject): List<RouteWeatherLogic.Hour> {
        val h = o.optJSONObject("hourly") ?: return emptyList()
        val time = h.optJSONArray("time") ?: return emptyList()
        val temp = h.optJSONArray("temperature_2m")
        val mm = h.optJSONArray("precipitation")
        val prob = h.optJSONArray("precipitation_probability")
        val code = h.optJSONArray("weather_code")
        fun num(a: JSONArray?, i: Int): Double = if (a == null || a.isNull(i)) Double.NaN else a.optDouble(i, Double.NaN)
        return List(time.length()) { i ->
            val p = num(prob, i)
            RouteWeatherLogic.Hour(
                startMs = time.getLong(i) * 1000L,
                temperatureC = num(temp, i),
                chance = if (p.isNaN()) Double.NaN else p / 100.0,
                amountMm = num(mm, i),
                code = if (code == null || code.isNull(i)) -1 else code.optInt(i, -1),
            )
        }
    }

    /** The points of what is left of [route] from [here] (all of it when unknown) with their forecast, leaving at [departureMs]. Null when the request failed. */
    fun load(route: ActiveRoute.Snapshot, departureMs: Long, here: RouteWeatherLogic.LatLon? = null): List<RouteWeatherLogic.Point>? {
        val (left, share) = RouteWeatherLogic.remaining(route.points, here)
        val samples = RouteWeatherLogic.samples(left, departureMs, route.durationSec * share)
        if (samples.isEmpty()) return null
        return try {
            val body = AppHttp.getText(url(samples))
            val hours = parse(body, samples.size) ?: return null
            RouteWeatherLogic.points(samples, hours)
        } catch (e: Exception) {
            LogBus.log("[WEATHER] route forecast failed: ${e.message}")
            null
        }
    }
}
