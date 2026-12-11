// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * How a route travels between the riders of a group (docs/GROUP-RIDES.md, "Shared route"): the line as an encoded
 * polyline with five decimals, and whole numbers (the metres along the full track at each point of the line) in the
 * same encoding. Both apps and the server must give the same text for the same numbers; the vectors agreed with the
 * iPhone app are in the tests.
 */
object RouteCodec {
    /** A coordinate as the whole number that is sent: nearest, halves upwards (also below zero). */
    fun e5(v: Double): Int = Math.floor(v * 1e5 + 0.5).toInt()

    /** The line: each coordinate rounded first, then the differences between the rounded numbers. */
    fun encodeLine(points: List<Pair<Double, Double>>): String = encodeE5(points.map { e5(it.first) to e5(it.second) })

    /** The line from coordinates already as whole numbers (degrees x 1e5). */
    fun encodeE5(points: List<Pair<Int, Int>>): String {
        val out = StringBuilder()
        var lastLat = 0
        var lastLon = 0
        for ((la, lo) in points) {
            append(out, la - lastLat)
            append(out, lo - lastLon)
            lastLat = la
            lastLon = lo
        }
        return out.toString()
    }

    /** The points of a line as whole numbers (degrees x 1e5); null when malformed. */
    fun decodeE5(text: String): List<Pair<Int, Int>>? {
        val deltas = decodeDeltas(text) ?: return null
        if (deltas.size % 2 != 0) return null
        val out = ArrayList<Pair<Int, Int>>(deltas.size / 2)
        var lat = 0
        var lon = 0
        var i = 0
        while (i < deltas.size) {
            lat += deltas[i]; lon += deltas[i + 1]
            out.add(lat to lon)
            i += 2
        }
        return out
    }

    /** A coordinate with exactly five decimals from its whole number: "-0.00000" cannot come out. */
    fun fixed5(e5: Int): String {
        val a = Math.abs(e5.toLong())
        return (if (e5 < 0) "-" else "") + (a / 100_000) + "." + (a % 100_000).toString().padStart(5, '0')
    }

    /** One series of whole numbers: each as the difference from the one before (the first from zero). */
    fun encodeSeries(values: List<Int>): String {
        val out = StringBuilder()
        var last = 0
        for (v in values) { append(out, v - last); last = v }
        return out.toString()
    }

    /** The numbers of [text] with the differences added up; null when it is not a complete, well-formed text. */
    fun decodeSeries(text: String): List<Int>? {
        val deltas = decodeDeltas(text) ?: return null
        var acc = 0
        return deltas.map { acc += it; acc }
    }

    /** The points of a line (degrees); null when the text is malformed or holds an odd count of numbers. */
    fun decodeLine(text: String): List<Pair<Double, Double>>? {
        val deltas = decodeDeltas(text) ?: return null
        if (deltas.size % 2 != 0) return null
        val out = ArrayList<Pair<Double, Double>>(deltas.size / 2)
        var lat = 0
        var lon = 0
        var i = 0
        while (i < deltas.size) {
            lat += deltas[i]; lon += deltas[i + 1]
            out.add(lat / 1e5 to lon / 1e5)
            i += 2
        }
        return out
    }

    private fun append(out: StringBuilder, delta: Int) {
        var v = (delta shl 1) xor (delta shr 31)   // zigzag: the sign goes to the lowest bit
        while (v >= 0x20) {
            out.append(((0x20 or (v and 0x1F)) + 63).toChar())
            v = v ushr 5
        }
        out.append((v + 63).toChar())
    }

    private fun decodeDeltas(text: String): List<Int>? {
        val out = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            var result = 0
            var shift = 0
            while (true) {
                if (i >= text.length) return null            // a number cut short
                val b = text[i++].code - 63
                if (b < 0 || b > 63 || shift > 30) return null
                result = result or ((b and 0x1F) shl shift)
                shift += 5
                if (b < 0x20) break
            }
            out.add((result ushr 1) xor -(result and 1))
        }
        return out
    }
}
