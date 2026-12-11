package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The rules both apps share for names, ids and the text a route travels as. Expected values agreed with the iPhone app. */
class RouteCommonRulesTest {
    private fun id(name: String?, lat: Double, lon: Double) = GpxStops.id(name, lat, lon, HashMap())

    @Test fun namesAreCleanedTheSameWayOnEveryPhone() {
        assertEquals("Bar & Co", GpxStops.cleanName("Bar & Co"))
        // A right-to-left override is dropped: the letters stay as written.
        assertEquals("Mirador odanimret", GpxStops.cleanName("Mirador\u202E odanimret"))
        // A zero-width space is a format character, not white space: dropped without leaving a space.
        assertEquals("FuentedelPuerto", GpxStops.cleanName("Fuente\u200Bdel\u200BPuerto"))
        // The joiner that makes one emoji out of two stays.
        assertEquals("Parada \uD83D\uDC69\u200D\uD83D\uDE80 astronauta", GpxStops.cleanName("Parada \uD83D\uDC69\u200D\uD83D\uDE80 astronauta"))
        assertEquals("Restaurante El Mirador del Collado de la", GpxStops.cleanName("Restaurante El Mirador del Collado de la Creueta, terraza norte"))
        // Two no-break spaces, a tab and soft hyphens.
        assertEquals("Caf\u00E9 del Puerto", GpxStops.cleanName("Caf\u00E9\u00A0\u00A0del\tPuerto \u00AD\u00AD"))
        // A variation selector is a mark, not a format character: it stays.
        assertEquals("\uD83C\uDFCD\uFE0F Punto de encuentro", GpxStops.cleanName("\uD83C\uDFCD\uFE0F Punto de encuentro"))
        // NEL is white space by the closed list; a unit separator is a control character and is dropped.
        assertEquals("Salto NEL aqui y fin", GpxStops.cleanName("Salto NEL\u0085aqui y fin"))
        assertEquals("ab", GpxStops.cleanName("a\u001Fb"))
        assertEquals("ab", GpxStops.cleanName("a\uFEFFb"))
        assertEquals("", GpxStops.cleanName(" \u200B\t "))
    }

    @Test fun aNameIsCutAtFortyCodePointsWithoutBreakingAPairOrLeavingAJoinerBehind() {
        val bike = "\uD83C\uDFCD"                      // one code point, two chars
        assertEquals(40, GpxStops.cleanName(bike.repeat(60)).codePointCount(0, GpxStops.cleanName(bike.repeat(60)).length))
        assertEquals(80, GpxStops.cleanName(bike.repeat(60)).length)
        // 39 letters, then a joiner as the 40th: it is not left hanging.
        assertEquals("a".repeat(39), GpxStops.cleanName("a".repeat(39) + "\u200D" + bike))
        // 39 letters and a space as the 40th.
        assertEquals("a".repeat(39), GpxStops.cleanName("a".repeat(39) + " b"))
        assertEquals("a".repeat(38) + " b", GpxStops.cleanName("a".repeat(38) + "   b" + "c".repeat(9)))
    }

    @Test fun theIdsOfTheThirdCommonFile() {
        assertEquals("7cbdb128", id("Bar & Co", 0.00010, 0.21000))
        assertEquals("638bdde6", id("Mirador\u202E odanimret", 0.00010, 0.21200))
        assertEquals("f6c1aaba", id("Fuente\u200Bdel\u200BPuerto", 0.00010, 0.21400))
        assertEquals("4d7eb57b", id("Parada \uD83D\uDC69\u200D\uD83D\uDE80 astronauta", 0.00010, 0.21600))
        assertEquals("d7be4183", id("Restaurante El Mirador del Collado de la Creueta, terraza norte", 0.00010, 0.21800))
        assertEquals("40ecd52c", id("Caf\u00E9\u00A0\u00A0del\tPuerto \u00AD\u00AD", 0.00010, 0.22000))
        assertEquals("17eef939", id("\uD83C\uDFCD\uFE0F Punto de encuentro", 0.00010, 0.22200))
        assertEquals("43a2b0c6", id("Curva < 30 & subida", 0.00010, 0.22600))
    }

    @Test fun aNameIsTakenAsXmlTextBeforeItIsCleaned() {
        assertEquals("Bar & Co", GpxParser.xmlText("Bar &amp; Co"))
        assertEquals("a<b>\"c'", GpxParser.xmlText("a&lt;b&gt;&quot;c&apos;"))
        assertEquals("x\u202Ey\u200Bz", GpxParser.xmlText("x&#x202E;y&#8203;z"))
        assertEquals("Curva < 30 & subida", GpxParser.xmlText("<![CDATA[Curva < 30 & subida]]>"))
        assertEquals("a &amp; b & c", GpxParser.xmlText("<![CDATA[a &amp; b]]> &amp; c"))
        assertEquals("&nope; &#0;", GpxParser.xmlText("&nope; &#0;"))
        val t = GpxParser.parse(
            """<gpx><wpt lat="0.0001" lon="0.01"><name>Bar &amp; Co</name></wpt>
               <wpt lat="0.0001" lon="0.02"><name><![CDATA[Curva < 30 & subida]]></name></wpt>
               <trk><name>Ida &amp; vuelta</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.03"/></trkseg></trk></gpx>""",
            "x",
        )
        assertEquals("Ida & vuelta", t.name)
        assertEquals(listOf("Bar & Co", "Curva < 30 & subida"), t.waypoints.map { it.name })
    }

    @Test fun theSeriesOfMetresTravelsAsAgreed() {
        assertEquals("?g@g^ozD", RouteCodec.encodeSeries(listOf(0, 20, 520, 3520)))
        assertEquals("??]", RouteCodec.encodeSeries(listOf(0, 0, 15)))
        assertEquals("?_}hQ", RouteCodec.encodeSeries(listOf(0, 300000)))
        assertEquals("?", RouteCodec.encodeSeries(listOf(0)))
        assertEquals("?AAA_AA", RouteCodec.encodeSeries(listOf(0, 1, 2, 3, 35, 36)))
        assertEquals(listOf(0, 20, 520, 3520), RouteCodec.decodeSeries("?g@g^ozD"))
        assertEquals(listOf(0, 300000), RouteCodec.decodeSeries("?_}hQ"))
        assertNull("a number cut short", RouteCodec.decodeSeries("?_}h"))
        assertNull(RouteCodec.decodeSeries("? "))
    }

    @Test fun theLineTravelsAsAgreed() {
        assertEquals(
            "_p~iF~ps|U_ulLnnqC_mqNvxq`@",
            RouteCodec.encodeLine(listOf(38.5 to -120.2, 40.7 to -120.95, 43.252 to -126.453)),
        )
        // Halves go upwards below zero too: -0.000005 is 0 and -0.000015 is -1.
        assertEquals("????A?A@", RouteCodec.encodeLine(listOf(0.0 to 0.0, 4e-06 to -4e-06, 5e-06 to -5e-06, 1.5e-05 to -1.5e-05)))
        // 2.123445 x 1e5 is 212344.4999... in floating point: 212344.
        assertEquals("s|~yFov}KAC", RouteCodec.encodeLine(listOf(41.123455 to 2.123445, 41.123465 to 2.123455)))
        assertEquals(212344, RouteCodec.e5(2.123445))
        assertEquals("??`yumEwt{y[", RouteCodec.encodeLine(listOf(-1e-06 to 0.0, -33.86785 to 151.20732)))
        val back = RouteCodec.decodeLine("_p~iF~ps|U_ulLnnqC_mqNvxq`@")!!
        assertEquals(3, back.size)
        assertEquals(43.252, back[2].first, 1e-9)
        assertEquals(-126.453, back[2].second, 1e-9)
        assertNull("an odd count of numbers is not a line", RouteCodec.decodeLine("???"))
    }

    /** On the developer's PC: the third common file, read as a file (it holds invisible characters), next to its reference. */
    @Test fun writesAndroid03NextToTheReference() {
        val dir = File("D:/Claude/gpx-prueba-comun")
        val file = File(dir, "comun-03.gpx")
        assumeTrue(file.exists())
        val nav = GpxNav(GpxParser.parse(file))
        val lines = nav.stops.map { s ->
            "${s.id}\t${s.alongM.toLong()}\t${s.offsetM.toLong()}\t${if (s.onRoute) "si" else "no"}\t${GpxStops.key(s.name, s.lat, s.lon)}"
        }
        File(dir, "android-03.txt").writeText((listOf("# id\talong_m\tdesvio_m\ten_ruta\tcadena") + lines).joinToString("\n") + "\n")
        val reference = File(dir, "referencia-03.txt")
        if (reference.exists()) {
            val expected = reference.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { l ->
                val f = l.trimEnd('\r').split('\t')
                listOf(f[0], f[1], f[2], f[3], f[5]).joinToString("\t")
            }
            assertEquals(expected, lines)
        }
    }
}
