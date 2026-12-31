package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class DashOwnPacksTest {
    private class P(val id: String, val tall: Boolean = false)
    private fun offered(packs: List<P>, tallDash: Boolean, inUse: String? = null) = DashOwnPacks.offered(packs, tallDash, inUse, { it.id }, { it.tall }).map { it.id }

    /** The files in the app are the ones of the list, can be read, and have a name in each language of the app. */
    @Test fun eachDesignIsInTheAppAndReadable() {
        for (e in DashOwnPacks.ALL) ZipFile(File("src/main/assets/dashpacks/${e.id}.rsdash")).use { zip ->
            val pack = DashPack.parse(zip.getInputStream(zip.getEntry(DashPack.MANIFEST)).use { String(it.readBytes(), Charsets.UTF_8) })
            assertEquals(e.id, pack.id)
            assertEquals(e.version, pack.version)
            assertEquals("RideScreen", pack.author)
            val inside = zip.entries().toList().map { it.name }
            assertTrue(e.id, inside.all { DashPack.isAllowedEntry(it) } && inside.containsAll(pack.images))
            for (l in LANGUAGES) assertTrue("${e.id} $l", !pack.names[l].isNullOrBlank())
        }
        val files = File("src/main/assets/dashpacks").list()!!.filter { it.startsWith("rs-") }.map { it.removeSuffix(".rsdash") }
        assertEquals(DashOwnPacks.ALL.map { it.id }.toSet(), files.toSet())
    }

    @Test fun onlyWhatIsMissingOrOlderIsPutInPlace() {
        assertEquals(DashOwnPacks.ALL, DashOwnPacks.missing(emptyMap()))
        val all = DashOwnPacks.ALL.associate { it.id to it.version }
        assertTrue(DashOwnPacks.missing(all).isEmpty())
        assertEquals(listOf("rs-arcade"), DashOwnPacks.missing(all + ("rs-arcade" to 1)).map { it.id })
        assertTrue(DashOwnPacks.missing(all + ("rs-arcade" to 9)).isEmpty())
    }

    @Test fun theyKeepTheirOrderAndLeaveOutTheRidersOwn() {
        val packs = listOf(P("arcade"), P("rs-sprint"), P("rs-de-fabrica"), P("grupo"))
        assertEquals(listOf("rs-de-fabrica", "rs-sprint"), offered(packs, tallDash = false))
        assertFalse(DashOwnPacks.isOwn("arcade"))
        assertTrue(DashOwnPacks.isOwn("rs-arcade"))
    }

    @Test fun aPortraitDashIsOfferedOnlyWhatFitsIt() {
        val packs = listOf(P("rs-sprint"), P("rs-arcade", tall = true), P("rs-cronografo"))
        assertEquals(listOf("rs-arcade"), offered(packs, tallDash = true))
        assertEquals(listOf("rs-cronografo", "rs-arcade"), offered(packs, tallDash = true, inUse = "rs-cronografo"))
    }

    private companion object {
        val LANGUAGES = "es ca en it fr de pt nl pl cs hu ro bg el ru uk tr ko zh th ms".split(" ")
    }
}
