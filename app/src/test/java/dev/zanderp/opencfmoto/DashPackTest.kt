package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DashPackTest {

    private fun pack(night: String = LAYERS, extra: String = "") = """
        {"format":1,"id":"vice-neon","name":"Vice Neon","author":"RideScreen","version":2$extra,
         "night":{"layers":$night}}
    """.trimIndent()

    private val LAYERS = """[
        {"type":"image","src":"bg.png","x":0,"y":0,"w":800,"h":416},
        {"type":"text","bind":"speed","x":400,"y":200,"size":110,"font":"archivo-black","align":"center",
         "gradient":["#FFFFFF","#FF2E93"],"stroke":{"color":"#1A0533","width":2},"glow":{"color":"#19E6FF","radius":8}},
        {"type":"arc","bind":"rpm","cx":400,"cy":236,"r":170,"width":6,"start":196,"sweep":148,"min":0,"max":14000,
         "colors":["#19E6FF","#FF3FB4"],"track":"#2A1440","glow":{"color":"#FF3FB4","radius":6}},
        {"type":"bar","bind":"throttle","x":610,"y":138,"w":156,"h":14,"max":100,"src":"vu_on.png","steps":20},
        {"type":"needle","bind":"coolant","cx":100,"cy":300,"min":40,"max":130,"start":135,"sweep":270,
         "length":60,"width":3,"color":"#FFFFFF"},
        {"type":"lamps","bind":"rpm","max":14000,"items":[
            {"x":10,"y":10,"w":20,"h":28,"on":"bulbs/b0_on.png","off":"bulbs/b0_off.png"},
            {"x":40,"y":10,"w":20,"h":28,"rot":12,"on":"bulbs/b1_on.png"}]}
    ]"""

    @Test fun parsesEveryLayerType() {
        val p = DashPack.parse(pack())
        assertEquals("vice-neon", p.id)
        assertEquals(2, p.version)
        assertEquals(6, p.night.size)
        assertEquals(setOf("bg.png", "vu_on.png", "bulbs/b0_on.png", "bulbs/b0_off.png", "bulbs/b1_on.png"), p.images)
        val text = p.night[1] as DashPack.Layer.Text
        assertTrue(text.live)
        assertEquals(DashPack.Align.CENTER, text.align)
        assertEquals(0xFF19E6FF.toInt(), text.glow!!.color)
        assertFalse(p.night[0].live)
        // No day variant: the night one is used by day too.
        assertEquals(p.night, p.layers(day = true))
    }

    @Test fun aPortraitVersionIsUsedOnlyOnAPortraitDash() {
        val tall = ""","portrait":{"night":{"layers":[
            {"type":"image","src":"tall.png","x":-14,"y":-75,"w":428,"h":658},
            {"type":"screen","x":10,"y":30,"w":380,"h":320},
            {"type":"text","bind":"speed","x":200,"y":440,"size":90,"color":"#FFFFFF"}]}}"""
        val p = DashPack.parse(pack(extra = tall))
        assertEquals(p, p.on(800, 416))
        assertEquals(p, p.on(1024, 464))
        val v = p.on(592, 752)
        assertEquals(3, v.night.size)
        assertEquals(400f, v.w); assertEquals(508f, v.h)
        assertEquals(v.night, v.layers(day = true))
        assertEquals(p.id, v.id)
        assertEquals(380f, v.screen(false)!!.w)
        assertNull(p.screen(false))
        // The background is a portrait one, and each version counts only its own pictures; the file needs them all.
        assertEquals("tall.png", with(DashPack) { v.backdrop(false) }!!.src)
        assertEquals(setOf("tall.png"), v.images)
        assertTrue("tall.png" in p.images && "bg.png" in p.images)
        assertFalse("tall.png" in p.wideImages)
        // Without it, the same design everywhere, as before.
        val plain = DashPack.parse(pack())
        assertEquals(plain, plain.on(592, 752))
    }

    @Test fun aWrongPortraitVersionRefusesTheDesign() {
        fun bad(portrait: String, part: String) = try {
            DashPack.parse(pack(extra = ""","portrait":$portrait""")); fail("accepted: $portrait")
        } catch (e: DashPack.Invalid) { assertTrue("${e.message} should mention $part", e.message!!.contains(part)) }
        bad("3", "portrait")
        bad("""{"day":{"layers":[]}}""", "night")
        bad("""{"night":{"layers":[]}}""", "no layers")
        bad("""{"night":{"layers":[{"type":"text","bind":"tyre_front_bar","x":1,"y":1,"size":9,"color":"#FFFFFF"}]}}""", "format")
    }

    @Test fun refusesWhatTheAppCantDraw() {
        fun bad(json: String, part: String) {
            try { DashPack.parse(json); fail("accepted: $part") } catch (e: DashPack.Invalid) {
                assertTrue("${e.message} should mention $part", e.message!!.contains(part))
            }
        }
        bad(pack().replace("\"format\":1", "\"format\":4"), "format")   // 2 is read since 3.0-rc3 (group designs), 3 by the tyre test
        bad(pack(night = """[{"type":"text","bind":"tyre_front_bar","x":0,"y":0,"size":10,"color":"#ffffff"}]"""), "\"format\": 3")
        bad(pack().replace("vice-neon", "Vice Neon!"), "id")
        bad(pack(night = """[{"type":"script","code":"x"}]"""), "unknown type")
        bad(pack(night = """[{"type":"text","bind":"secret","x":0,"y":0,"size":10,"color":"#fff"}]"""), "bind")
        bad(pack(night = """[{"type":"text","text":"hi","x":0,"y":0,"size":10,"font":"comic","color":"#ffffff"}]"""), "font")
        bad(pack(night = """[{"type":"image","src":"../etc/passwd.png","x":0,"y":0,"w":1,"h":1}]"""), "picture name")
        bad(pack(night = """[{"type":"image","src":"bg.svg","x":0,"y":0,"w":1,"h":1}]"""), "picture name")
        bad(pack(night = """[{"type":"text","text":"hi","x":0,"y":0,"size":10,"color":"red"}]"""), "colour")
        bad(pack(night = "[]"), "no layers")
        bad("""{"format":1,"id":"a","name":"A"}""", "night")
        bad("not json", "JSON")
    }

    @Test fun screenLayerSaysWhereAndroidAutoGoes() {
        val bg = """{"type":"image","src":"bg.png","x":0,"y":0,"w":800,"h":416}"""
        val p = DashPack.parse(pack("""[$bg, {"type":"screen","x":22,"y":120,"w":260,"h":170,"fit":"cover","color":"#101418"}]"""))
        val s = p.screen(day = false)!!
        assertEquals(22f, s.x); assertEquals(120f, s.y); assertEquals(260f, s.w); assertEquals(170f, s.h)
        assertTrue(s.cover)
        assertEquals(0xFF101418.toInt(), s.color)
        assertFalse(s.live)
        assertEquals(s, p.screen(day = true))   // no day variant: night is used by day too
        // defaults: fitted, black ground; a design without the layer has none
        val d = DashPack.parse(pack("""[$bg, {"type":"screen","x":0,"y":0,"w":300,"h":200}]""")).screen(false)!!
        assertFalse(d.cover); assertEquals(0xFF000000.toInt(), d.color)
        assertNull(DashPack.parse(pack()).screen(false))
        fun bad(layers: String, part: String) {
            try { DashPack.parse(pack(layers)); fail("accepted: $layers") } catch (e: DashPack.Invalid) { assertTrue(e.message, e.message!!.contains(part)) }
        }
        bad("""[$bg, {"type":"screen","x":0,"y":0,"w":300,"h":200}, {"type":"screen","x":400,"y":0,"w":300,"h":200}]""", "only one")
        bad("""[$bg, {"type":"screen","x":0,"y":0,"w":40,"h":200}]""", "at least")
        bad("""[$bg, {"type":"screen","x":0,"y":0,"w":300,"h":200,"fit":"stretch"}]""", "fit")
    }

    @Test fun manyLayersAreRefusedNotTrimmed() {
        val one = """{"type":"text","text":"x","x":0,"y":10,"size":10,"color":"#ffffff"}"""
        val json = pack(night = "[" + List(DashPack.MAX_LAYERS + 1) { one }.joinToString(",") + "]")
        try { DashPack.parse(json); fail() } catch (e: DashPack.Invalid) { assertTrue(e.message!!.contains("layers")) }
    }

    @Test fun christmasWindowWrapsOverNewYear() {
        val p = DashPack.parse(pack(extra = ""","available":{"from":"12-01","until":"01-06"}"""))
        assertTrue(p.availableOn(12, 1))
        assertTrue(p.availableOn(12, 25))
        assertTrue(p.availableOn(1, 1))
        assertTrue(p.availableOn(1, 6))
        assertFalse(p.availableOn(1, 7))
        assertFalse(p.availableOn(11, 30))
        assertFalse(p.availableOn(7, 15))
        // Without dates a pack is always available.
        assertTrue(DashPack.parse(pack()).availableOn(7, 15))
    }

    @Test fun summerWindowDoesNotWrap() {
        val w = DashPack.Window(6, 21, 9, 22)
        assertTrue(w.contains(7, 1)); assertFalse(w.contains(1, 1)); assertFalse(w.contains(9, 23))
    }

    @Test fun valuesFillGaugesAndLamps() {
        assertEquals(0.5f, DashPack.fraction(7000.0, 0.0, 14000.0)!!, 1e-6f)
        assertEquals(1f, DashPack.fraction(20000.0, 0.0, 14000.0)!!, 1e-6f)
        assertEquals(0f, DashPack.fraction(-5.0, 0.0, 100.0)!!, 1e-6f)
        assertNull(DashPack.fraction(null, 0.0, 100.0))
        // 14 bulbs, 6,420 rpm out of 14,000: six lit.
        assertEquals(6, DashPack.litCount(DashPack.fraction(6420.0, 0.0, 14000.0), 14))
        assertEquals(14, DashPack.litCount(1f, 14))
        assertEquals(0, DashPack.litCount(null, 14))
        assertEquals(0.3f, DashPack.stepped(0.34f, 20), 1e-6f)
        assertEquals(0.34f, DashPack.stepped(0.34f, 0), 1e-6f)
    }

    @Test fun formatsReadings() {
        assertEquals("87", DashPack.format("speed", 87.4, 0, 1.0, "—"))
        assertEquals("6.4", DashPack.format("rpm", 6420.0, 1, 1000.0, "—"))
        assertEquals("14.3", DashPack.format("volt", 14.28, 1, 1.0, "—"))
        assertEquals("—", DashPack.format("coolant", null, 0, 1.0, "—"))
        assertEquals("07:05", DashPack.format("clock", 425.0, 0, 1.0, "—"))
    }

    @Test fun colours() {
        assertEquals(0xFFFF2E93.toInt(), DashPack.color("#FF2E93"))
        assertEquals(0x80FF2E93.toInt(), DashPack.color("#80FF2E93"))
    }

    @Test fun zipEntries() {
        assertTrue(DashPack.isAllowedEntry("dash.json"))
        assertTrue(DashPack.isAllowedEntry("bg_night.png"))
        assertTrue(DashPack.isAllowedEntry("bulbs/b0_on.webp"))
        assertFalse(DashPack.isAllowedEntry("../x.png"))
        assertFalse(DashPack.isAllowedEntry("/abs.png"))
        assertFalse(DashPack.isAllowedEntry("a/b/c.png"))
        assertFalse(DashPack.isAllowedEntry("classes.dex"))
        assertFalse(DashPack.isAllowedEntry("run.sh"))
    }

    @Test fun localisedName() {
        val p = DashPack.parse(pack(extra = ""","names":{"es":"Neón Vice","ca":"Neó Vice"}"""))
        assertEquals("Neón Vice", p.displayName("es"))
        assertEquals("Vice Neon", p.displayName("de"))
    }

    @Test fun textExtrasAndTurns() {
        val p = DashPack.parse(pack(night = """[
            {"type":"image","src":"bg.png","x":0,"y":0,"w":800,"h":416},
            {"type":"text","bind":"coolant","unit":"°C","unitSize":12,"maxWidth":90,"x":10,"y":20,"size":24,
             "gradient":["#ffffff","#000000","#ff0000"],"stops":[0,0.5,1],"rot":-4,"rx":5,"ry":6},
            {"type":"bar","bind":"load","max":100,"x":0,"y":0,"w":10,"h":10,"color":"#ffffff","rot":3,"rx":1,"ry":2}]"""))
        val t = p.night[1] as DashPack.Layer.Text
        assertEquals(12f, t.unitSize!!, 0f)
        assertEquals(90f, t.maxWidth!!, 0f)
        assertEquals(DashPack.Turn(-4f, 5f, 6f), t.turn)
        assertEquals(DashPack.Turn(3f, 1f, 2f), p.night[2].turn)
        // A full-size first picture is the backdrop that fills a wider dash's sides.
        assertEquals("bg.png", with(DashPack) { p.backdrop(day = false) }!!.src)
        val bad = pack(night = """[{"type":"text","text":"x","x":0,"y":0,"size":9,"gradient":["#ffffff","#000000"],"stops":[0.6,0.2]}]""")
        try { DashPack.parse(bad); fail() } catch (e: DashPack.Invalid) { assertTrue(e.message!!.contains("stops")) }
    }

    @Test fun noBackdropWhenTheFirstPictureIsSmall() {
        val p = DashPack.parse(pack(night = """[{"type":"image","src":"a.png","x":10,"y":0,"w":100,"h":100}]"""))
        assertNull(with(DashPack) { p.backdrop(day = false) })
    }

    @Test fun gaugesCanFollowTheBikesScale() {
        val p = DashPack.parse(pack(night = """[
            {"type":"arc","bind":"rpm","scale":"rpm","cx":400,"cy":230,"r":160,"width":8,"start":200,"sweep":140,"color":"#ffffff"},
            {"type":"ticks","scale":"speed","cx":400,"cy":200,"r":66,"start":135,"sweep":270,"size":10,"color":"#e8c370",
             "tick":{"r1":78,"r2":84,"width":2,"color":"#e8c370"},"minorPer":3}]"""))
        val arc = p.night[0] as DashPack.Layer.Arc
        assertEquals(DashPack.Scale.RPM, arc.scale)
        assertEquals(14000.0, arc.max, 0.0)   // preview value when "max" is left out
        assertEquals(10000.0, DashPack.maxOf(arc.max, arc.scale, 140, 10_000), 0.0)
        assertEquals(500.0, DashPack.maxOf(500.0, null, 140, 10_000), 0.0)
        val t = p.night[1] as DashPack.Layer.Ticks
        assertEquals(DashPack.Scale.SPEED, t.scale)
        assertFalse(t.live)
        try { DashPack.parse(pack(night = """[{"type":"arc","bind":"rpm","cx":1,"cy":1,"r":1,"width":1,"start":0,"sweep":90,"color":"#ffffff"}]""")); fail() }
        catch (e: DashPack.Invalid) { assertTrue(e.message!!.contains("max")) }
        try { DashPack.parse(pack(night = """[{"type":"ticks","scale":"gear","cx":1,"cy":1,"r":1,"start":0,"sweep":90,"size":9,"color":"#ffffff"}]""")); fail() }
        catch (e: DashPack.Invalid) { assertTrue(e.message!!.contains("scale")) }
    }

    @Test fun dialLabelsStayReadable() {
        assertEquals(40.0, DashPack.labelStep(240.0), 0.0)
        assertEquals(20.0, DashPack.labelStep(140.0), 0.0)
        assertEquals(2.0, DashPack.labelStep(14.0), 0.0)
        assertEquals(2.0, DashPack.labelStep(10.0), 0.0)
        assertEquals(1.0, DashPack.labelStep(6.0), 0.0)
    }

    @Test fun swipingWrapsRound() {
        assertEquals(0, DashStyleRows.wrap(15, 15))
        assertEquals(14, DashStyleRows.wrap(-1, 15))
        assertEquals(3, DashStyleRows.wrap(3, 15))
        assertEquals(0, DashStyleRows.wrap(5, 0))
    }

    @Test fun swipeRuleIsTheIphoneOne() {
        assertTrue(DashStyleRows.isSwipe(-60f, 10f, 40f))
        assertTrue(DashStyleRows.isSwipe(45f, -30f, 40f))
        assertFalse(DashStyleRows.isSwipe(35f, 0f, 40f))       // too short
        assertFalse(DashStyleRows.isSwipe(60f, 80f, 40f))      // more vertical than horizontal
    }
}
