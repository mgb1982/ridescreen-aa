// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DashGalleryTest {
    private val sha = "a".repeat(64)
    private val shaEn = "b".repeat(64)

    private fun pack(id: String, extra: String = "", version: Int = 1, name: String = """{"es":"$id"}""", file: String = "$id.rsdash", size: Long = 1000, hash: String = sha, platforms: String = """["android","ios"]""") =
        """{"id":"$id","version":$version,"name":$name,"author":"Pablo","file":"$file","size":$size,"sha256":"$hash","preview":"$id-noche.jpg","platforms":$platforms$extra}"""

    private fun read(vararg packs: String, groups: String = "[]", popular: String = "[]", version: Int = 1): DashGallery.Catalogue {
        val p = DashGallery.parse("""{"version":$version,"groups":$groups,"popular":$popular,"packs":[${packs.joinToString(",")}]}""")
        return (p as DashGallery.Parsed.Ok).catalogue
    }

    private fun ids(c: List<DashGallery.Card>) = c.map { it.id }

    @Test
    fun readsADesignWithItsAddresses() {
        val c = read(pack("tokio", ""","hasMap":true,"group":"cities","added":"2026-12-23""""))
        val i = c.cards.single().main
        assertEquals("https://ridescreen.app/dashpacks/tokio.rsdash", i.fileUrl)
        assertEquals("https://ridescreen.app/dashpacks/tokio-noche.jpg", i.previewUrl)
        assertTrue(i.hasMap)
        assertEquals("cities", i.group)
    }

    @Test
    fun aDesignIsCountedByItsFile() {
        assertEquals("tokio", DashGallery.countId("https://ridescreen.app/dashpacks/tokio.rsdash"))
        assertEquals("tokio-en", DashGallery.countId("https://ridescreen.app/dashpacks/en/tokio-en.rsdash"))
        assertNull(DashGallery.countId("https://ridescreen.app/dashpacks/Otro%20nombre.rsdash"))
        assertNull(DashGallery.countId("https://ridescreen.app/dashpacks/${"a".repeat(41)}.rsdash"))
        assertNull(DashGallery.countId("https://ridescreen.app/dashpacks/.rsdash"))
    }

    @Test
    fun aBadEntryIsDroppedNotTheList() {
        val c = read(
            pack("ok"), pack("Bad Id"), pack("sin-hash", hash = "x"), pack("grande", size = DashPack.MAX_ZIP_BYTES + 1), pack("vacio", size = 0),
            pack("v0", version = 0), pack("fuera", file = "../../otro.rsdash"), pack("otro-sitio", file = "https://example.com/dashpacks/a.rsdash"),
            pack("zip", file = "a.zip"), pack("solo-ios", platforms = """["ios"]"""), "7", pack("ok"),
        )
        assertEquals(listOf("ok"), ids(c.cards))
    }

    @Test
    fun aNewerFormatIsHiddenAndCounted() {
        val c = read(pack("uno"), pack("dos", ""","format":${DashPack.FORMAT_MAX}"""), pack("futuro", ""","format":${DashPack.FORMAT_MAX + 1}"""), pack("raro", ""","format":"2""""))
        assertEquals(listOf("uno", "dos"), ids(c.cards))
        assertEquals(1, c.hiddenByFormat)
    }

    @Test
    fun aNewerCatalogueAsksForANewerApp() {
        assertTrue(DashGallery.parse("""{"version":2,"packs":[]}""") is DashGallery.Parsed.TooNew)
        for (bad in listOf("", "[]", "{}", """{"version":0,"packs":[]}""", """{"version":1}""", "<html>")) {
            assertTrue(bad, DashGallery.parse(bad) is DashGallery.Parsed.Invalid)
        }
    }

    @Test
    fun versionsOfADesignShareOneCard() {
        val c = read(pack("neon-obd", ""","versionOf":"neon","hasMap":true"""), pack("neon"), pack("suelto", ""","versionOf":"no-esta""""))
        assertEquals(listOf("neon", "suelto"), ids(c.cards))
        assertEquals(listOf("neon", "neon-obd"), c.cards[0].versions.map { it.id })
        assertTrue(c.cards[0].hasMap)
        assertEquals("neon", c.card("neon-obd")?.id)
    }

    @Test
    fun theEnglishLabelsAreAnotherFileOfTheSameDesign() {
        val c = read(pack("carbono", ""","variants":{"en":{"version":2,"file":"en/carbono-en.rsdash","size":5,"sha256":"$shaEn","preview":"en/carbono-en-noche.jpg"}}"""))
        val en = c.cards.single().main.english
        assertNotNull(en)
        assertEquals("carbono", en!!.id)
        assertEquals("https://ridescreen.app/dashpacks/en/carbono-en.rsdash", en.fileUrl)
        assertNull(read(pack("otro", ""","variants":{"en":{"version":2,"file":"../x.rsdash","size":5,"sha256":"$shaEn","preview":"a.jpg"}}""")).cards.single().main.english)
    }

    @Test
    fun newestAndMostDownloaded() {
        val many = (1..14).map { pack("p$it", ""","added":"2026-12-${"%02d".format(it)}"""") }.toTypedArray()
        val c = read(*many, pack("sin-fecha"), pack("p3b", ""","versionOf":"p3","added":"2026-12-31""""), popular = """["p3b","p1","no-esta","p3"]""")
        assertEquals((14 downTo 3).map { "p$it" }, ids(c.newest))
        assertEquals(listOf("p3", "p1"), ids(c.popular))
    }

    @Test
    fun searchLooksInNamesAuthorAndThemeWithoutAccents() {
        val c = read(
            pack("paris", ""","group":"cities","hasMap":true""", name = """{"es":"París","ru":"Париж"}"""),
            pack("neon", ""","group":"games"""", name = """{"es":"Neón"}"""),
            groups = """[{"id":"cities","name":{"es":"Ciudades"}},{"id":"games","name":{"es":"Videojuegos"}}]""",
        )
        assertEquals(listOf("paris"), ids(c.search("paris", withMap = false)))
        assertEquals(listOf("paris"), ids(c.search(" CIUDADES pablo ", withMap = false)))
        assertEquals(listOf("paris"), ids(c.search("париж", withMap = false)))
        assertEquals(listOf("neon"), ids(c.search("neon", withMap = false)))
        assertEquals(emptyList<String>(), ids(c.search("neon", withMap = true)))
        assertEquals(listOf("paris"), ids(c.search("", withMap = true)))
        assertEquals(listOf("neon"), ids(c.search("pablo", withMap = false, group = "games")))
        // The name counts more than the theme.
        val d = read(pack("arcade", ""","group":"n""""), pack("neon", ""","group":"n""""), groups = """[{"id":"n","name":{"es":"Neón y videojuegos"}}]""")
        assertEquals(listOf("neon", "arcade"), ids(d.search("neon", withMap = false)))
    }

    @Test
    fun aMissingLanguageFallsBackToEnglishThenSpanish() {
        assertEquals("it", DashGallery.text(mapOf("it" to "it", "en" to "en"), "it"))
        assertEquals("en", DashGallery.text(mapOf("es" to "es", "en" to "en"), "ko"))
        assertEquals("es", DashGallery.text(mapOf("ca" to "ca", "es" to "es"), "ko"))
        assertEquals("ca", DashGallery.text(mapOf("ca" to "ca"), "ko"))
        assertNull(DashGallery.text(emptyMap(), "ko"))
    }

    @Test
    fun addressesStayInOurFolder() {
        assertTrue(DashGallery.isConfined(DashGallery.INDEX_URL))
        for (bad in listOf(
            "http://ridescreen.app/dashpacks/a.jpg", "https://www.ridescreen.app/dashpacks/a.jpg", "https://ridescreen.app.evil.com/dashpacks/a.jpg",
            "https://ridescreen.app:8443/dashpacks/a.jpg", "https://u@ridescreen.app/dashpacks/a.jpg", "https://ridescreen.app/dashpacks/../a.jpg",
            "https://ridescreen.app/dashpacks/%2e%2e/a.jpg", "https://ridescreen.app/dashpacks/a.jpg?x=1", "https://ridescreen.app/dashpacks/a.jpg#x",
            "https://ridescreen.app/otra/a.jpg", "https://ridescreen.app/dashpacks\\a.jpg", "",
        )) assertFalse(bad, DashGallery.isConfined(bad))
        assertNull(DashGallery.resolve("//example.com/dashpacks/a.jpg"))
        assertNull(DashGallery.resolve("/index.html"))
        assertEquals("https://ridescreen.app/dashpacks/en/a.jpg", DashGallery.resolve("en/a.jpg"))
    }

    @Test
    fun whatIsOnThePhone() {
        val es = read(pack("carbono", ""","variants":{"en":{"version":3,"file":"en/c.rsdash","size":5,"sha256":"$shaEn","preview":"en/c.jpg"}}""", version = 2)).cards.single().main
        val en = es.english!!
        assertEquals(DashGallery.State.ABSENT, DashGallery.state(es, en, null, null))
        assertEquals(DashGallery.State.INSTALLED, DashGallery.state(es, en, 2, sha))
        // The Spanish one is on the phone: the English one is not "installed", nor an update of it.
        assertEquals(DashGallery.State.ABSENT, DashGallery.state(en, es, 2, sha))
        assertEquals(DashGallery.State.UPDATE, DashGallery.state(es, en, 1, "c".repeat(64)))
        // It came from a chat: only the version tells.
        assertEquals(DashGallery.State.INSTALLED, DashGallery.state(es, en, 2, null))
        assertEquals(DashGallery.State.UPDATE, DashGallery.state(es, en, 1, null))
        assertEquals(DashGallery.State.INSTALLED, DashGallery.state(es, en, 5, null))
    }

    @Test
    fun newLastsAWeek() {
        val today = LocalDate.of(2026, 12, 23)
        assertTrue(DashGallery.isNew("2026-12-23", today))
        assertTrue(DashGallery.isNew("2026-12-17", today))
        assertFalse(DashGallery.isNew("2026-12-16", today))
        assertFalse(DashGallery.isNew("", today))
        assertFalse(DashGallery.isNew("2026-99-99", today))
    }

    private class Pic(val name: String, val bytes: Long, val usedAt: Long)
    private fun gone(max: Long, vararg p: Pic) =
        DashGallery.picturesToDelete(p.asList(), { it.name }, { it.bytes }, { it.usedAt }, 10_000_000L, max).map { it.name }

    @Test
    fun thePicturesUsedLongestAgoGoFirst() {
        val a = Pic("a.jpg", 40, 300); val b = Pic("b.jpg", 40, 100); val c = Pic("c.jpg", 40, 200)
        assertEquals(emptyList<String>(), gone(120, a, b, c))
        assertEquals(listOf("b.jpg"), gone(100, a, b, c))
        assertEquals(listOf("c.jpg", "b.jpg"), gone(60, a, b, c))
    }

    @Test
    fun aDownloadUnderWayIsKept() {
        assertEquals(listOf("old.1.tmp"), gone(100, Pic("now.2.tmp", 90, 9_999_000L), Pic("old.1.tmp", 90, 1_000L), Pic("a.jpg", 90, 5)))
    }

    @Test
    fun datesThatChangeWhileTidyingDoNotCloseTheApp() {
        val r = java.util.Random(7)
        repeat(200) {
            DashGallery.picturesToDelete((0 until 300).toList(), { "$it.jpg" }, { 1L }, { r.nextLong() }, 0L, 100L).let { assertEquals(200, it.size) }
        }
    }
}
