// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/**
 * What the sign over an exit or a junction says: its [number], the roads it leads to ([refs]: "A-4") and the [places].
 * The routers give it and nobody read it: an exit was "take the exit" and no more (ride of 31 Dec 2026).
 */
data class RoadSign(val number: String? = null, val refs: List<String> = emptyList(), val places: List<String> = emptyList()) {
    /** What is worth saying of it: the road and the first place, or the first two places. A sign can list six. */
    val towards: List<String> get() = if (refs.isNotEmpty()) refs.take(1) + places.take(1) else places.take(2)

    /** Only the number: what is said at the exit itself, where there is no time for more. */
    fun numberOnly(): RoadSign = RoadSign(number)

    companion object {
        /** A road and its number, as on the signs: "A-42", "C-16", "AP-7", "SS36", "N-IIa". */
        private val REF = Regex("""[A-Z]{1,4}[-\s]?\d{1,4}[A-Za-z]{0,2}|[A-Z]{1,3}-[IVX]{1,5}[a-z]?""")
        private val ROMAN = Regex("""([A-Z]{1,3})-([IVX]{1,5})([a-z]?)""")
        private val ROMANS = mapOf("I" to 1, "II" to 2, "III" to 3, "IV" to 4, "V" to 5, "VI" to 6, "VII" to 7, "VIII" to 8, "IX" to 9, "X" to 10)

        fun isRef(text: String): Boolean = REF.matches(text.trim())

        /** Null when the sign says nothing. */
        fun of(number: String?, signs: List<String>): RoadSign? {
            val n = number?.split(';', ',', '/')?.first()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 6 }
            val all = signs.map(::tidy).filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            val (refs, places) = all.partition(::isRef)
            return if (n == null && all.isEmpty()) null else RoadSign(n, refs, places)
        }

        /** OSRM: `exits` "21" and `destinations` "A5, A51: Venezia, Tangenziale Est" (the roads, if any, before the colon). */
        fun osrm(exits: String?, destinations: String?): RoadSign? =
            of(exits, destinations.orEmpty().replace(": ", ", ").split(',', ';'))

        /** "Figueres S (train)(AVE)" -> "Figueres S"; "VENEZIA" -> "Venezia", which a voice may spell letter by letter. */
        private fun tidy(raw: String): String {
            val s = raw.replace(Regex("""\([^)]*\)"""), " ").replace(Regex("""\s+"""), " ").trim()
            if (isRef(s)) return s
            return s.split(' ').joinToString(" ") { w ->
                if (w.length > 3 && w.none { it.isLowerCase() || it.isDigit() } && w.any { it.isLetter() }) w.lowercase().replaceFirstChar { it.uppercase() } else w
            }
        }

        /** The first road of a list of them ("C-58;C-33"). */
        fun firstRef(ref: String?): String? = ref?.split(';')?.first()?.trim()?.takeIf { it.isNotEmpty() }

        /** As a voice should read it: "A-42" -> "A 42" (never "A minus 42"), "N-IIa" -> "N 2 A". Anything else as it is. */
        fun spoken(text: String): String {
            if (!isRef(text)) return text
            ROMAN.matchEntire(text.trim())?.let { m ->
                val (road, roman, letter) = m.destructured
                ROMANS[roman]?.let { return listOf(road, "$it", letter.uppercase()).filter { p -> p.isNotEmpty() }.joinToString(" ") }
            }
            return text.trim().replace(Regex("""^([A-Z]+)[-\s]?(\d)"""), "$1 $2")
        }
    }
}
