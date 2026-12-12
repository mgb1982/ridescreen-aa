package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The cases both apps must agree on (reglas-ruta-habitual.md, §8). The expected results come out of this code; with
 * RS_CASES_OUT set to a folder, the cases are written there for the iPhone app to read.
 */
class LearnedRoutesCommonTest {
    private val lat0 = 41.38
    private val lon0 = 2.12
    private val dLat = 10.0 / 111_195.0
    private val day = 86_400_000L
    private val now = 30 * day
    private val endLat = lat0 + 300 * dLat

    private class Case(val name: String, val here: Pair<Double, Double>, val dest: Pair<Double, Double>, val trips: List<Trip>)

    /** North for 3 km, a point every [step] m and [stepMs] ms; [bow] bends it east. */
    private fun line(id: String, start: Long, stepMs: Long, bow: Double = 0.0, step: Double = 10.0): Trip {
        val pts = ArrayList<TrackPoint>()
        var t = start; var m = 0.0
        while (m <= 3000.0) {
            val f = m / 3000.0
            pts += TrackPoint(lat0 + m / 10.0 * dLat, lon0 + bow * 4 * f * (1 - f), t, (step * 1000 / stepMs).toFloat())
            m += step; t += stepMs
        }
        return Trip(id, start, pts.last().time, 3000.0, pts.last().time - start, 10f, pts)
    }

    private fun withStop(t: Trip, at: Int, seconds: Int): Trip {
        val pts = t.points.mapIndexed { i, p -> if (i > at) p.copy(time = p.time + seconds * 1000L) else p }.toMutableList()
        pts.add(at + 1, pts[at].copy(time = pts[at].time + seconds * 1000L, speedMs = 0f))
        return t.copy(points = pts, end = pts.last().time)
    }

    private fun jam(id: String, start: Long): Trip {
        val pts = ArrayList<TrackPoint>()
        var t = start; var m = 0.0
        while (m <= 3000.0) {
            pts += TrackPoint(lat0 + m / 10.0 * dLat, lon0, t, 10f)
            val crawl = m >= 1000.0 && m < 1375.0
            m += if (crawl) 5.0 else 10.0
            t += if (crawl) 4000L else 1000L
        }
        return Trip(id, start, pts.last().time, 3000.0, pts.last().time - start, 10f, pts)
    }

    private fun cases(): List<Case> {
        val a = lat0 to lon0; val b = endLat to lon0
        val whole = line("t1", 1 * day, 2000L)
        return listOf(
            Case("dos-variantes", a, b, listOf(
                line("s1", 1 * day, 2300L), line("s2", 2 * day, 2200L), line("s3", 3 * day, 3000L),
                line("b1", 4 * day, 2000L, 0.012), line("b2", 5 * day, 2100L, 0.012), line("b3", 6 * day, 2050L, 0.012),
            )),
            Case("recado", a, b, listOf(line("ok", 1 * day, 2000L), withStop(line("recado", 2 * day, 1500L), 150, 300))),
            Case("ida-no-vuelta", b, a, listOf(line("ida", 1 * day, 2000L))),
            Case("atasco", a, b, listOf(jam("atasco", 1 * day))),
            Case("tunel", a, b, listOf(whole, whole.copy(id = "t2", start = 2 * day,
                points = whole.points.filterIndexed { i, _ -> i < 60 || i > 200 }.map { it.copy(time = it.time + day) },
                end = whole.end + day))),
        )
    }

    private fun result(c: Case): String =
        LearnedRoutes.variants(c.trips, c.here.first, c.here.second, c.dest.first, c.dest.second, now)
            .joinToString(" | ") { "${it.count}x ${it.seconds}s ${it.minutes}min ${it.latest.tripId}" }

    @Test fun theCommonCases() {
        val got = cases().associate { it.name to result(it) }
        assertEquals("3x 615s 10min b3 | 3x 690s 12min s3", got["dos-variantes"])
        assertEquals("1x 600s 10min ok", got["recado"])
        assertEquals("", got["ida-no-vuelta"])
        assertEquals("1x 562s 9min atasco", got["atasco"])
        assertEquals("2x 600s 10min t2", got["tunel"])

        val dir = System.getenv("RS_CASES_OUT") ?: return
        fun n(v: Double) = String.format(Locale.US, "%.6f", v)
        val json = cases().joinToString(",\n", "[\n", "\n]\n") { c ->
            val trips = c.trips.joinToString(",\n") { t ->
                "    {\"id\":\"${t.id}\",\"start\":${t.start},\"points\":[" +
                    t.points.joinToString(",") { "[${n(it.lat)},${n(it.lon)},${it.time}]" } + "]}"
            }
            " {\"name\":\"${c.name}\",\"now\":$now,\"here\":[${n(c.here.first)},${n(c.here.second)}],\"dest\":[${n(c.dest.first)},${n(c.dest.second)}],\n" +
                "  \"expect\":\"${got[c.name]}\",\n  \"trips\":[\n$trips\n  ]}"
        }
        File(dir, "ruta-habitual-casos.json").writeText(json)
    }
}
