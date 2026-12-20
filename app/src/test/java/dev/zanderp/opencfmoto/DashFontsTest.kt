package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashFontsTest {
    private val wanted = listOf(
        "dseg7-classic-bold", "dseg7-classic-bold-italic", "dseg14-classic-bold", "doto-black", "vt323", "press-start-2p",
        "share-tech-mono", "caveat-bold", "cabin-sketch-bold", "permanent-marker", "pacifico", "bebas-neue", "oswald-bold",
        "big-shoulders-stencil-black", "orbitron-black", "russo-one", "bangers", "playfair-display-black", "abril-fatface",
        "cinzel-bold", "eb-garamond-bold", "courier-prime-bold", "special-elite", "limelight", "rye", "unifrakturmaguntia",
    )

    private fun pack(font: String) =
        """{"format":1,"id":"t","name":"T","night":{"layers":[{"type":"text","text":"12","x":10,"y":20,"size":19,"font":"$font","color":"#ffffff"}]}}"""

    @Test
    fun everyNewFontIsAcceptedAndOldOnesStay() {
        assertEquals(26, wanted.size)
        for (id in wanted) { assertTrue(id, id in DashPack.FONTS); DashPack.parse(pack(id)) }
        for (id in listOf("archivo-black", "archivo-extrabold", "archivo-semibold", "archivo-medium", "archivo-regular",
            "barlow-bold", "barlow-bold-italic", "barlow-semibold-italic", "barlow-medium")) {
            assertTrue(id, id in DashPack.FONTS); DashPack.parse(pack(id))
        }
        assertEquals(9 + 26, DashPack.FONTS.size)
    }

    @Test
    fun theTypefaceTableMatchesTheIds() {
        assertEquals(wanted, DashFonts.SPECS.map { it.id })
        assertEquals(DashPack.FONTS_V31, DashFonts.SPECS.map { it.id })
    }

    @Test
    fun anInventedFontIsRefusedCleanly() {
        try { DashPack.parse(pack("comic-sans")); assertTrue("accepted", false) }
        catch (e: DashPack.Invalid) { assertTrue(e.message.orEmpty().endsWith("unknown font \"comic-sans\"")) }
    }
}
