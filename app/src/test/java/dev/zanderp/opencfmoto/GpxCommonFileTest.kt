package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The file both apps read to check that they turn a GPX into the same stops (ids, place along the route, distance
 * from it). Invented data; the expected values are those of the rule written apart by the two developers.
 */
class GpxCommonFileTest {
    private val gpx = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="prueba-comun" xmlns="http://www.topografix.com/GPX/1/1">
          <metadata><name>Prueba común 01</name></metadata>
          <wpt lat="0.00030" lon="-0.01500"><name>Salida bar</name></wpt>
          <wpt lat="-0.000002" lon="0.000003"><name>Cero</name></wpt>
          <wpt lat="0.00720" lon="0.01000"><name>Mirador</name><desc>a unos 800 m de la traza</desc></wpt>
          <wpt lat="0.02300" lon="0.02000"><name>Lejos</name></wpt>
          <wpt lat="0.00010" lon="0.01800"><name>Bar${'\t'}La   Curva</name></wpt>
          <wpt lat="0.00012" lon="0.02400"/>
          <wpt lat="0.00005" lon="0.00600"><name>Fuente</name></wpt>
          <wpt lat="0.00005" lon="0.00600"><name>Fuente</name></wpt>
          <wpt lat="-0.00020" lon="0.02900"><name>Fin de ida</name><sym>Flag</sym></wpt>
          <rte>
            <name>Forma del planificador</name>
            <rtept lat="0.00000" lon="-0.02000"/>
            <rtept lat="0.00040" lon="0.01200"><name>Gasolinera</name></rtept>
            <rtept lat="0.00000" lon="0.03000"/>
          </rte>
          <trk>
            <name>Ida y vuelta por la misma carretera</name>
            <trkseg>
              <trkpt lat="0.00000" lon="-0.02000"><ele>10</ele></trkpt>
              <trkpt lat="0.00010" lon="-0.01500"/>
              <trkpt lat="0.00020" lon="-0.01000"><ele>12</ele></trkpt>
              <trkpt lat="0.00010" lon="-0.00500"/>
              <trkpt lat="0.00000" lon="0.00000"><ele>15</ele></trkpt>
              <trkpt lat="0.00010" lon="0.00500"/>
              <trkpt lat="0.00030" lon="0.01000"><ele>20</ele></trkpt>
              <trkpt lat="0.00020" lon="0.01500"/>
              <trkpt lat="0.00010" lon="0.02000"><ele>22</ele></trkpt>
              <trkpt lat="0.00000" lon="0.02500"/>
              <trkpt lat="0.00000" lon="0.03000"><ele>25</ele></trkpt>
            </trkseg>
            <trkseg>
              <trkpt lat="0.00000" lon="0.03000"/>
              <trkpt lat="0.00000" lon="0.02500"><ele>22</ele></trkpt>
              <trkpt lat="0.00010" lon="0.02000"/>
              <trkpt lat="0.00020" lon="0.01500"><ele>20</ele></trkpt>
              <trkpt lat="0.00030" lon="0.01000"/>
              <trkpt lat="0.00010" lon="0.00500"><ele>15</ele></trkpt>
              <trkpt lat="0.00000" lon="0.00000"/>
              <trkpt lat="0.00010" lon="-0.00500"><ele>12</ele></trkpt>
              <trkpt lat="0.00020" lon="-0.01000"/>
              <trkpt lat="0.00010" lon="-0.01500"><ele>11</ele></trkpt>
              <trkpt lat="0.00000" lon="-0.02000"/>
            </trkseg>
          </trk>
        </gpx>
    """.trimIndent()

    private fun lines(xml: String): List<String> {
        val track = GpxParser.parse(xml, "x")
        val nav = GpxNav(track)
        return nav.stops.map { s ->
            "${s.id}\t${s.alongM.toLong()}\t${s.offsetM.toLong()}\t${if (s.onRoute) "si" else "no"}\t${GpxStops.key(s.name, s.lat, s.lon)}"
        }
    }

    @Test fun theCommonFileGivesTheAgreedStops() {
        val track = GpxParser.parse(gpx, "x")
        assertEquals("Ida y vuelta por la misma carretera", track.name)
        assertEquals(22, track.points.size)
        // The points in file order, self-closing ones included: the second is the self-closing one.
        assertEquals(0.00010, track.points[1].lat, 1e-9)
        assertEquals(-0.01500, track.points[1].lon, 1e-9)
        assertTrue("two stretches that meet are not a jump", track.gaps.isEmpty())
        assertEquals(11122.0, GpxNav(track).totalM, 1.0)
        assertEquals(
            listOf(
                "f4570c82\t557\t22\tsi\tSalida bar|0.00030|-0.01500",
                "de29ab1e\t2225\t0\tsi\tCero|0.00000|0.00000",
                "7e8b0e01\t2891\t10\tsi\tFuente|0.00005|0.00600",
                "58539a75\t3337\t768\tno\tMirador|0.00720|0.01000",
                "08d44853\t3559\t16\tsi\tGasolinera|0.00040|0.01200",
                "0ae55ada\t4227\t4\tsi\tBar La Curva|0.00010|0.01800",
                "46e6a9b4\t4894\t11\tsi\t|0.00012|0.02400",
                "717877c5\t5450\t22\tsi\tFin de ida|-0.00020|0.02900",
            ),
            lines(gpx),
        )
    }

    /** On the developer's PC: writes what Android gives next to the reference, for the other app's developer. */
    @Test fun writesAndroidTxtNextToTheReference() {
        val dir = File("D:/Claude/gpx-prueba-comun")
        val file = File(dir, "comun-01.gpx")
        assumeTrue(file.exists())
        val track = GpxParser.parse(file)
        val head = listOf(
            "# Android (GpxParser + GpxStops), traza: ${track.points.size} puntos, ${GpxStops.metres(GpxNav(track).totalM).toLong()} m",
            "# id\talong_m\tdesvio_m\ten_ruta\tcadena",
        )
        File(dir, "android.txt").writeText((head + lines(file.readText())).joinToString("\n") + "\n")
        val second = File(dir, "comun-02.gpx")
        if (second.exists()) File(dir, "android-02.txt").writeText((listOf(head[1]) + lines(second.readText())).joinToString("\n") + "\n")
    }

    /** Stops off to one side of the middle of a long straight ridden both ways: at the foot of the perpendicular, on the way out. */
    @Test fun theSecondCommonFileGivesTheAgreedStops() {
        val xml = """<gpx version="1.1"><metadata><name>Prueba común 02</name></metadata>
            <wpt lat="0.00270" lon="0.11000"><name>Area de descanso</name></wpt>
            <wpt lat="-0.01080" lon="0.11000"><name>Pueblo</name></wpt>
            <wpt lat="0.00270" lon="0.13000"><name>Fuente del collado</name></wpt>
            <trk><name>Recta larga, ida y vuelta</name><trkseg>
            <trkpt lat="0.00000" lon="0.10000"/><trkpt lat="0.00000" lon="0.12000"/><trkpt lat="0.00000" lon="0.14000"/>
            <trkpt lat="0.00000" lon="0.12000"/><trkpt lat="0.00000" lon="0.10000"/>
            </trkseg></trk></gpx>"""
        assertEquals(8896.0, GpxNav(GpxParser.parse(xml, "x")).totalM, 1.0)
        assertEquals(
            listOf(
                "7daed66e\t1112\t301\tsi\tArea de descanso|0.00270|0.11000",
                "3bc2fece\t1112\t1202\tno\tPueblo|-0.01080|0.11000",
                "2399f8c8\t3336\t301\tsi\tFuente del collado|0.00270|0.13000",
            ),
            lines(xml),
        )
    }

    @Test fun moreThanFiftyNamedRoutePointsAreNotStopsAndFarStretchesAreAJump() {
        val named = (0 until 51).joinToString("") { """<rtept lat="0.0" lon="${it * 0.001}"><name>p$it</name></rtept>""" }
        val xml = """<gpx><wpt lat="0.0001" lon="0.002"><name>W</name></wpt><rte>$named</rte>
            <trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/></trkseg>
            <trkseg><trkpt lat="0" lon="0.05"/><trkpt lat="0" lon="0.06"/></trkseg></trk></gpx>"""
        val t = GpxParser.parse(xml, "x")
        assertEquals(listOf("W"), t.waypoints.map { it.name })
        assertEquals(setOf(2), t.gaps)
    }
}
