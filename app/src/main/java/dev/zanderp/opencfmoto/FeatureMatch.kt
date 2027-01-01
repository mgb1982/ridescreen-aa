// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.text.Normalizer
import java.util.Locale

/**
 * How the search of the app's own functions finds them. Every word typed has to be somewhere, in any order and only begun;
 * accents and capitals do not count, and a long word may have one letter wrong. No Android types, so it is unit tested.
 */
internal object FeatureMatch {
    /** [title], [words] = what people call it, [text] = its description and where it is. */
    class Entry(title: String, words: List<String>, text: String) {
        internal val title = tokens(title)
        internal val flat = this.title.joinToString(" ")
        internal val words = words.map(::tokens).filter { it.isNotEmpty() }
        internal val text = tokens(text)
    }

    fun tokens(s: String): List<String> =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "")
            // Letters that are not an accent over another one (Polish, Turkish, German).
            .replace('ł', 'l').replace('ı', 'i').replace("ß", "ss")
            // Written in all ways, and one word for everybody.
            .replace(WIFI, "wifi").split(CUTS).filter { it.isNotEmpty() }

    /**
     * What is found, the best first. Everything typed has to be there; if nothing has it all, those that have the most of it:
     * one word too many must not leave the rider with an empty page.
     */
    fun <T> find(query: String, among: List<T>, entry: (T) -> Entry): List<T> {
        // As it is written first: a letter is only forgiven when there is nothing else ("comprar" is not "compartir").
        fun by(q: String) = listOf(false, true).firstNotNullOfOrNull { loose -> among.map { it to score(q, entry(it), loose) }.filter { it.second > 0 }.ifEmpty { null } }.orEmpty()
        val all = by(query)
        if (all.isNotEmpty()) return all.sortedByDescending { it.second }.map { it.first }
        val asked = tokens(query).filterNot { it in SMALL || it.length < 3 && it[0].isAscii() }.distinct()
        if (asked.size < 2) return emptyList()
        val some = asked.flatMap(::by).groupBy({ it.first }, { it.second })
        val most = some.values.maxOfOrNull { it.size } ?: return emptyList()
        return some.filterValues { it.size == most }.entries.sortedByDescending { it.value.sum() }.map { it.key }
    }

    /** 0 = not it; the higher the better. */
    fun score(query: String, e: Entry, loose: Boolean = true): Int {
        val asked = tokens(query).filterNot { it in SMALL && tokens(query).size > 1 }
        if (asked.isEmpty()) return 0
        var total = 0
        for (q in asked) {
            val best = maxOf(
                best(q, e.title, loose) * 4,
                (e.words.maxOfOrNull { best(q, it, loose) } ?: 0) * 3,
                best(q, e.text, loose),
            )
            if (best == 0) return 0
            total += best
        }
        val whole = asked.joinToString(" ")
        if (e.flat == whole) total += 400 else if (e.flat.startsWith(whole)) total += 200
        if (e.words.any { it.joinToString(" ") == whole }) total += 250
        // Of two that say the same, the one that says nothing else.
        return total * 10 / asked.size + maxOf(0, 9 - e.title.size)
    }

    private fun best(q: String, among: List<String>, loose: Boolean): Int = among.maxOfOrNull { w ->
        when {
            w == q -> 30
            w.startsWith(q) -> 24
            // Without spaces between its words (Chinese) it may be anywhere.
            !q[0].isAscii() && w.contains(q) -> 22
            loose && q.length >= 5 && near(q, w) -> 12
            q.length >= 4 && w.length >= q.length + 2 && w.contains(q) -> 8
            else -> 0
        }
    } ?: 0

    private fun Char.isAscii() = code < 128

    /** One letter changed, missing, too many or out of place, in what there is of [w] to compare. */
    internal fun near(q: String, w: String): Boolean {
        for (n in q.length - 1..q.length + 1) if (n in 4..w.length && oneOff(q, w.substring(0, n))) return true
        return false
    }

    private fun oneOff(a: String, b: String): Boolean {
        if (Math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        val ra = a.substring(i); val rb = b.substring(i)
        return when {
            a.length == b.length -> ra.drop(1) == rb.drop(1) || (ra.length >= 2 && ra[0] == rb[1] && ra[1] == rb[0] && ra.drop(2) == rb.drop(2))
            a.length > b.length -> ra.drop(1) == rb
            else -> ra == rb.drop(1)
        }
    }

    private val MARKS = Regex("\\p{Mn}+")
    /** "Tolerance: %1$d%%" → "Tolerance". */
    fun plain(s: String): String = s.replace(Regex("[:：]?\\s*%(\\d\\$)?[sd]\\s*(%%|km/h)?"), "").trim()

    private val WIFI = Regex("wi[-‑– ]fi")
    private val CUTS = Regex("[^\\p{L}\\p{N}]+")
    /** Words that say nothing, in the languages that have them short. */
    private val SMALL = setOf("sin", "sense", "without", "senza", "sans", "ohne", "sem", "de", "del", "la", "el", "los", "las", "en", "a", "al", "y", "o", "un", "una", "para", "por", "con", "the", "of", "to", "in", "on", "and", "for", "my", "mi", "di", "da", "do", "il", "le", "les", "der", "die", "das", "und", "et", "i", "e", "amb", "per", "donde", "esta", "estan", "que", "como", "lo", "se", "es", "hay", "quiero", "poner", "cambiar", "where", "is", "how", "what", "change", "set", "dove", "come", "ou", "est", "comment", "wo", "ist", "wie", "onde", "fica", "com")
}
