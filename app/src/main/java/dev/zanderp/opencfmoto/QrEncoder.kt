// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * A square QR symbol: [size] modules per side, [get] is true for a dark module. Coordinates are (x = column, y = row)
 * with (0, 0) at the top-left corner. The quiet zone is not included; the screen that draws it adds the border.
 */
class QrMatrix(val size: Int, private val dark: BooleanArray) {
    init {
        require(dark.size == size * size) { "matrix needs size*size modules" }
    }

    operator fun get(x: Int, y: Int): Boolean = dark[y * size + x]

    /** One string per row, '#' for a dark module and '.' for a light one (handy for tests). */
    fun toRows(): List<String> = (0 until size).map { y ->
        buildString(size) { for (x in 0 until size) append(if (get(x, y)) '#' else '.') }
    }
}

/**
 * Tiny pure QR encoder (ISO/IEC 18004) for one fixed shape: version 1 (21x21), error correction level M, alphanumeric
 * mode. That is enough for a group code such as "K7QM-3WXD" (9 characters; the limit is 20). No Android classes and
 * no dependencies, so the JVM tests run it. Anything that does not fit returns null instead of a wrong symbol.
 */
object QrEncoder {
    private const val SIZE = 21
    private const val DATA_CODEWORDS = 16
    private const val EC_CODEWORDS = 10
    private const val MAX_CHARS = 20

    /** The 45 alphanumeric symbols, in value order (value = index). */
    private const val ALPHANUMERIC = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

    /** Level M format indicator is 00; the format word is (00 shl 3 or mask) with BCH(15,5), xor 0x5412. */
    private const val FORMAT_MASK = 0x5412

    /**
     * Encodes [text] (digits, A-Z, space and $ % * + - . / : only, 1 to 20 characters) as a version 1-M symbol, or
     * returns null when a character is outside that set, the text is empty or it does not fit.
     */
    fun encodeAlphanumeric(text: String): QrMatrix? {
        if (text.isEmpty() || text.length > MAX_CHARS) return null
        val values = IntArray(text.length)
        for (i in text.indices) {
            val v = ALPHANUMERIC.indexOf(text[i])
            if (v < 0) return null
            values[i] = v
        }
        val data = buildDataCodewords(values) ?: return null
        val all = data + reedSolomon(data)
        return buildBest(all)
    }

    // ---- Data bits ----

    private fun buildDataCodewords(values: IntArray): IntArray? {
        val bits = ArrayList<Boolean>()
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add(((value shr i) and 1) == 1)
        }
        put(0b0010, 4)
        put(values.size, 9)
        var i = 0
        while (i + 1 < values.size) {
            put(values[i] * 45 + values[i + 1], 11)
            i += 2
        }
        if (i < values.size) put(values[i], 6)
        val capacity = DATA_CODEWORDS * 8
        if (bits.size > capacity) return null
        put(0, minOf(4, capacity - bits.size))
        while (bits.size % 8 != 0) bits.add(false)
        val out = IntArray(DATA_CODEWORDS)
        val used = bits.size / 8
        for (b in 0 until used) {
            var v = 0
            for (k in 0 until 8) v = (v shl 1) or (if (bits[b * 8 + k]) 1 else 0)
            out[b] = v
        }
        var pad = 0xEC
        for (b in used until DATA_CODEWORDS) {
            out[b] = pad
            pad = if (pad == 0xEC) 0x11 else 0xEC
        }
        return out
    }

    // ---- Reed-Solomon over GF(256), polynomial 0x11D ----

    private val EXP = IntArray(512)
    private val LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            EXP[i] = x
            LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

    /** Remainder of data(x) * x^10 divided by the generator prod (x - a^i), i = 0..9. */
    private fun reedSolomon(data: IntArray): IntArray {
        var gen = intArrayOf(1)
        for (i in 0 until EC_CODEWORDS) {
            val next = IntArray(gen.size + 1)
            for (j in gen.indices) {
                next[j] = next[j] xor gen[j]
                next[j + 1] = next[j + 1] xor gfMul(gen[j], EXP[i])
            }
            gen = next
        }
        // gen is stored highest degree first and gen[0] is the leading 1, which the division leaves out.
        val rem = IntArray(EC_CODEWORDS)
        for (d in data) {
            val factor = d xor rem[0]
            for (k in 0 until EC_CODEWORDS - 1) rem[k] = rem[k + 1]
            rem[EC_CODEWORDS - 1] = 0
            for (k in 0 until EC_CODEWORDS) rem[k] = rem[k] xor gfMul(gen[k + 1], factor)
        }
        return rem
    }

    // ---- Matrix ----

    private fun buildBest(codewords: IntArray): QrMatrix {
        val base = BooleanArray(SIZE * SIZE)
        val isFunction = BooleanArray(SIZE * SIZE)
        drawFunctionPatterns(base, isFunction)
        placeData(base, isFunction, codewords)
        var best: BooleanArray? = null
        var bestScore = Int.MAX_VALUE
        for (mask in 0 until 8) {
            val m = base.copyOf()
            for (y in 0 until SIZE) for (x in 0 until SIZE) {
                if (!isFunction[y * SIZE + x] && maskBit(mask, x, y)) m[y * SIZE + x] = !m[y * SIZE + x]
            }
            // Scored before the format bits go in, as the reference encoder (segno) does: the same mask gets chosen.
            m[(SIZE - 8) * SIZE + 8] = false   // the always-dark module goes in with them
            val score = penalty(m)
            drawFormat(m, mask)
            if (score < bestScore) {
                bestScore = score
                best = m
            }
        }
        return QrMatrix(SIZE, best!!)
    }

    private fun maskBit(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (x / 3 + y / 2) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
    }

    private fun drawFunctionPatterns(m: BooleanArray, f: BooleanArray) {
        fun set(x: Int, y: Int, dark: Boolean) {
            m[y * SIZE + x] = dark
            f[y * SIZE + x] = true
        }
        // Timing patterns.
        for (i in 0 until SIZE) {
            set(6, i, i % 2 == 0)
            set(i, 6, i % 2 == 0)
        }
        // Finder patterns with their separators (7x7 plus a one-module light ring, clipped to the symbol).
        for ((cx, cy) in listOf(3 to 3, SIZE - 4 to 3, 3 to SIZE - 4)) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x < 0 || y < 0 || x >= SIZE || y >= SIZE) continue
                val dist = maxOf(Math.abs(dx), Math.abs(dy))
                set(x, y, dist != 2 && dist != 4)
            }
        }
        // Reserve the format areas (real bits are written per mask) and the always-dark module.
        for (i in 0 until 9) {
            f[8 * SIZE + i] = true
            f[i * SIZE + 8] = true
        }
        for (i in 0 until 8) {
            f[8 * SIZE + SIZE - 1 - i] = true
            f[(SIZE - 1 - i) * SIZE + 8] = true
        }
        set(8, SIZE - 8, true)
    }

    /** Zigzag placement: two-column strips from the right, upwards then downwards, skipping the timing column. */
    private fun placeData(m: BooleanArray, f: BooleanArray, codewords: IntArray) {
        var bit = 0
        val total = codewords.size * 8
        var right = SIZE - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right = 5
            for (n in 0 until SIZE) {
                val y = if (upward) SIZE - 1 - n else n
                for (dx in 0..1) {
                    val x = right - dx
                    if (f[y * SIZE + x]) continue
                    // Remainder bits (none in version 1) would stay light.
                    if (bit < total) {
                        m[y * SIZE + x] = ((codewords[bit shr 3] shr (7 - (bit and 7))) and 1) == 1
                        bit++
                    }
                }
            }
            upward = !upward
            right -= 2
        }
    }

    private fun formatBits(mask: Int): Int {
        val data = mask // level M is 00 in the two high bits
        var rem = data
        for (i in 0 until 10) rem = (rem shl 1) xor ((rem shr 9) * 0x537)
        return ((data shl 10) or rem) xor FORMAT_MASK
    }

    private fun drawFormat(m: BooleanArray, mask: Int) {
        val bits = formatBits(mask)
        fun bit(i: Int) = ((bits shr i) and 1) == 1
        // First copy, around the top-left finder.
        for (i in 0..5) m[i * SIZE + 8] = bit(i)
        m[7 * SIZE + 8] = bit(6)
        m[8 * SIZE + 8] = bit(7)
        m[8 * SIZE + 7] = bit(8)
        for (i in 9..14) m[8 * SIZE + (14 - i)] = bit(i)
        // Second copy, split between the other two finders.
        for (i in 0..7) m[8 * SIZE + SIZE - 1 - i] = bit(i)
        for (i in 8..14) m[(SIZE - 15 + i) * SIZE + 8] = bit(i)
        m[(SIZE - 8) * SIZE + 8] = true
    }

    // ---- Mask choice: the four standard penalty rules ----

    private fun penalty(m: BooleanArray): Int {
        fun at(x: Int, y: Int) = m[y * SIZE + x]
        var score = 0
        // Rule 1: runs of five or more same-colour modules in a row or column.
        for (line in 0 until SIZE) {
            for (horizontal in listOf(true, false)) {
                var run = 1
                for (i in 1 until SIZE) {
                    val cur = if (horizontal) at(i, line) else at(line, i)
                    val prev = if (horizontal) at(i - 1, line) else at(line, i - 1)
                    if (cur == prev) {
                        run++
                    } else {
                        if (run >= 5) score += run - 2
                        run = 1
                    }
                }
                if (run >= 5) score += run - 2
            }
        }
        // Rule 2: 2x2 blocks of one colour.
        for (y in 0 until SIZE - 1) for (x in 0 until SIZE - 1) {
            val c = at(x, y)
            if (c == at(x + 1, y) && c == at(x, y + 1) && c == at(x + 1, y + 1)) score += 3
        }
        // Rule 3: the finder-like 1:1:3:1:1 pattern with four light modules before or after it.
        // One penalty per pattern, also when both sides are light; the search then moves past it.
        val finder = booleanArrayOf(true, false, true, true, true, false, true)
        for (line in 0 until SIZE) {
            for (horizontal in listOf(true, false)) {
                fun cell(i: Int) = if (horizontal) at(i, line) else at(line, i)
                // Outside the symbol counts as light (the quiet zone).
                fun light(from: Int, to: Int): Boolean {
                    for (i in maxOf(from, 0) until minOf(to, SIZE)) if (cell(i)) return false
                    return true
                }
                var i = 0
                while (i + 7 <= SIZE) {
                    var match = true
                    for (k in 0 until 7) if (cell(i + k) != finder[k]) { match = false; break }
                    if (!match) { i++; continue }
                    if (light(i - 4, i) || light(i + 7, i + 11)) { score += 40; i += 7 } else i += 4
                }
            }
        }
        // Rule 4: distance of the dark share from 50 percent, in steps of 5.
        var dark = 0
        for (v in m) if (v) dark++
        val total = SIZE * SIZE
        val k = Math.abs(dark * 100 - total * 50) / (total * 5)   // floor(|percent - 50| / 5) without rounding the percent first
        score += k * 10
        return score
    }
}
