// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [QrEncoder] against matrices made by an independent encoder (segno 1.6.6, Python): version 1, level M, alphanumeric
 * mode, automatic mask, no quiet zone. The same symbols were also decoded back with zxing-cpp when the references were
 * made. Two codes of 9 and 11 characters, the 20-character maximum and a single character cover the length cases.
 */
class QrEncoderTest {

    private fun rowsOf(text: String): List<String> {
        val m = QrEncoder.encodeAlphanumeric(text)
        assertNotNull("'$text' should encode", m)
        return m!!.toRows()
    }

    @Test
    fun matchesReferenceForGroupCodes() {
        assertEquals(REF_K7QM_3WXD, rowsOf("K7QM-3WXD"))
        assertEquals(REF_ABCD_2345, rowsOf("ABCD-2345"))
    }

    @Test
    fun matchesReferenceForClassicHelloWorld() {
        assertEquals(REF_HELLO_WORLD, rowsOf("HELLO WORLD"))
    }

    @Test
    fun matchesReferenceAtLimitsOfLength() {
        assertEquals(REF_MAX_20, rowsOf("0123456789ABCDEFGHIJ"))
        assertEquals(REF_SINGLE, rowsOf("A"))
    }

    @Test
    fun rejectsLowercaseAndForeignCharacters() {
        assertNull(QrEncoder.encodeAlphanumeric("k7qm-3wxd"))
        assertNull(QrEncoder.encodeAlphanumeric("K7QM_3WXD"))
        assertNull(QrEncoder.encodeAlphanumeric("K7QM-3WXÉ"))
        assertNull(QrEncoder.encodeAlphanumeric("K7QM 3WX#"))
        assertNull(QrEncoder.encodeAlphanumeric("K7QM-3WXD\n"))
    }

    @Test
    fun rejectsEmptyAndTooLong() {
        assertNull(QrEncoder.encodeAlphanumeric(""))
        assertNull(QrEncoder.encodeAlphanumeric("0123456789ABCDEFGHIJK")) // 21 characters
        assertNotNull(QrEncoder.encodeAlphanumeric("0123456789ABCDEFGHIJ")) // 20 characters
    }

    @Test
    fun acceptsWholeAlphanumericSet() {
        assertNotNull(QrEncoder.encodeAlphanumeric(" $%*+-./:0Z"))
    }

    @Test
    fun sizeIs21() {
        val m = QrEncoder.encodeAlphanumeric("K7QM-3WXD")!!
        assertEquals(21, m.size)
        assertEquals(21, m.toRows().size)
        assertTrue(m.toRows().all { it.length == 21 })
    }

    @Test
    fun finderPatternsInThreeCorners() {
        val m = QrEncoder.encodeAlphanumeric("ABCD-2345")!!
        for ((ox, oy) in listOf(0 to 0, 14 to 0, 0 to 14)) {
            for (dy in 0..6) for (dx in 0..6) {
                val ring = maxOf(Math.abs(dx - 3), Math.abs(dy - 3))
                assertEquals("finder at ($ox,$oy) module ($dx,$dy)", ring != 2, m[ox + dx, oy + dy])
            }
        }
        // Separators: light rings next to each finder, inside the symbol.
        for (i in 0..7) {
            assertTrue(!m[7, i] && !m[i, 7])
            assertTrue(!m[13, i] && !m[20 - i, 7])
            assertTrue(!m[7, 20 - i] && !m[i, 13])
        }
    }

    @Test
    fun timingPatternAlternates() {
        val m = QrEncoder.encodeAlphanumeric("HELLO WORLD")!!
        for (i in 8..12) {
            assertEquals(i % 2 == 0, m[i, 6])
            assertEquals(i % 2 == 0, m[6, i])
        }
    }

    @Test
    fun darkModuleIsSet() {
        for (t in listOf("K7QM-3WXD", "ABCD-2345", "HELLO WORLD", "A")) {
            assertTrue(t, QrEncoder.encodeAlphanumeric(t)!![8, 13])
        }
    }

    @Test
    fun formatBitsAreCoherent() {
        for (t in listOf("K7QM-3WXD", "ABCD-2345", "HELLO WORLD", "0123456789ABCDEFGHIJ")) {
            val m = QrEncoder.encodeAlphanumeric(t)!!
            // First copy (around the top-left finder) and second copy (split over the other two) read as bit 0..14.
            val first = IntArray(15)
            for (i in 0..5) first[i] = bit(m[8, i])
            first[6] = bit(m[8, 7]); first[7] = bit(m[8, 8]); first[8] = bit(m[7, 8])
            for (i in 9..14) first[i] = bit(m[14 - i, 8])
            val second = IntArray(15)
            for (i in 0..7) second[i] = bit(m[20 - i, 8])
            for (i in 8..14) second[i] = bit(m[8, 6 + i])
            assertEquals(t, first.toList(), second.toList())
            var word = 0
            for (i in 14 downTo 0) word = (word shl 1) or first[i]
            word = word xor 0x5412
            assertEquals("$t: level M is 00", 0, word shr 13)
            var rem = word
            for (i in 14 downTo 10) if ((rem shr i) and 1 == 1) rem = rem xor (0x537 shl (i - 10))
            assertEquals("$t: BCH remainder", 0, rem)
        }
    }

    private fun bit(dark: Boolean) = if (dark) 1 else 0

    private companion object {
    // segno 1.6.6 (version 1, M, alphanumeric, automatic mask 7), no border.
    private val REF_K7QM_3WXD = listOf(
        "#######...###.#######",
        "#.....#....##.#.....#",
        "#.###.#..###..#.###.#",
        "#.###.#..#..#.#.###.#",
        "#.###.#..##.#.#.###.#",
        "#.....#.##.##.#.....#",
        "#######.#.#.#.#######",
        ".........####........",
        "#..#.##.##...#.#.....",
        "#.####..##....##.##.#",
        ".##...#..#..##...###.",
        "###..#...###...#.#.##",
        ".#..###.#...#.#.###..",
        "........#.##...#.#.##",
        "#######......#....#.#",
        "#.....#.#.####....##.",
        "#.###.#..###..#.#.#.#",
        "#.###.#.#..#...#.####",
        "#.###.#...#.#...#...#",
        "#.....#..#...###.#..#",
        "#######.#.###..#.#..."
    )

    // segno 1.6.6 (version 1, M, alphanumeric, automatic mask 1), no border.
    private val REF_ABCD_2345 = listOf(
        "#######.##.#..#######",
        "#.....#...###.#.....#",
        "#.###.#.##..#.#.###.#",
        "#.###.#..#....#.###.#",
        "#.###.#..#.##.#.###.#",
        "#.....#.#####.#.....#",
        "#######.#.#.#.#######",
        ".........#..#........",
        "#.#...##.##....#..#.#",
        ".###....#.##.##..#.#.",
        "##.#..#.#..###.####..",
        "#.#..#.###.#.##..#...",
        ".####.###.#######.#..",
        "........#.#.....#..#.",
        "#######.##....##...#.",
        "#.....#..#..#....##..",
        "#.###.#..#....##.##.#",
        "#.###.#..#.#.###.##..",
        "#.###.#.#.####..#.###",
        "#.....#....#.##..##.#",
        "#######.#.#####.#####"
    )

    // segno 1.6.6 (version 1, M, alphanumeric, automatic mask 0), no border.
    private val REF_HELLO_WORLD = listOf(
        "#######...#.#.#######",
        "#.....#.###...#.....#",
        "#.###.#...#.#.#.###.#",
        "#.###.#...#.#.#.###.#",
        "#.###.#.#.###.#.###.#",
        "#.....#..###..#.....#",
        "#######.#.#.#.#######",
        ".....................",
        "#.#.#.#..#..#...#..#.",
        ".####...#..#....#...#",
        "...#######.#..#.##...",
        "####.#.##..###.#.###.",
        ".#..####.#.#..###.#.#",
        "........#.#...#...#.#",
        "#######.....#..#.##..",
        "#.....#..##...##.#...",
        "#.###.#.##..#.#######",
        "#.###.#...##.#.#...#.",
        "#.###.#.####.###.#..#",
        "#.....#....###...#.##",
        "#######.##.#.###....#"
    )

    // segno 1.6.6 (version 1, M, alphanumeric, automatic mask 1), no border.
    private val REF_MAX_20 = listOf(
        "#######.##..#.#######",
        "#.....#...##..#.....#",
        "#.###.#.###.#.#.###.#",
        "#.###.#....##.#.###.#",
        "#.###.#..####.#.###.#",
        "#.....#.#.#...#.....#",
        "#######.#.#.#.#######",
        ".........##.#........",
        "#.#...##.###...#..#.#",
        "#....#..##.##.###..#.",
        "####.####.#.#.#######",
        "..#.#....#..#.##..#..",
        "#.#####...#.##.##..##",
        "........#.##..###.#..",
        "#######.#.#####.##.##",
        "#.....#..#..#.##....#",
        "#.###.#..##..#.#.#.#.",
        "#.###.#.....##..###..",
        "#.###.#.#.##..##.#.##",
        "#.....#..#..##...#..#",
        "#######.##.#####.####"
    )

    // segno 1.6.6 (version 1, M, alphanumeric, automatic mask 3), no border.
    private val REF_SINGLE = listOf(
        "#######.##.#..#######",
        "#.....#.##..#.#.....#",
        "#.###.#...###.#.###.#",
        "#.###.#.#.#...#.###.#",
        "#.###.#...##..#.###.#",
        "#.....#..#.##.#.....#",
        "#######.#.#.#.#######",
        "........#..##........",
        "#.##.###...##.#..#.##",
        "##.##....######..#...",
        "#..##.##.#.#.....##.#",
        ".#.#.#.....#..######.",
        "########.##.#..#..##.",
        "........#..#..#..#.##",
        "#######.#####..#.#.##",
        "#.....#.##.....##.#..",
        "#.###.#..##.#####...#",
        "#.###.#.##.#..######.",
        "#.###.#.##..#.##.....",
        "#.....#..##..#.#..#..",
        "#######.##...#..#..#."
    )
    }
}
