// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

/** Pure decisions of the place search: house numbers, far-away results, which request still counts. */
object PlaceSearchLogic {
    /** With this many results nearer than [NEAR_KM], the ones beyond [FAR_KM] are dropped. */
    const val NEAR_ENOUGH = 3
    const val NEAR_KM = 300.0
    const val FAR_KM = 1_500.0

    /**
     * The house number typed with a street ("Carrer dels Alts Forns 12", "Gran Via 583, Barcelona", "12 Baker St"),
     * or null. A query that is only digits (a postcode) or has no letters has none.
     */
    fun houseNumber(query: String): String? {
        val words = query.replace(',', ' ').split(' ').filter { it.isNotBlank() }
        if (words.size < 2 || words.none { w -> w.any { it.isLetter() } && w.none { it.isDigit() } }) return null
        return words.firstOrNull { isNumber(it) }
    }

    /** "12", "12B", "12-14": one to four digits first, then at most a letter or a second number. Not a postcode. */
    fun isNumber(word: String): Boolean {
        val digits = word.takeWhile { it in '0'..'9' }
        if (digits.isEmpty() || digits.length > 4) return false
        val rest = word.drop(digits.length)
        return rest.isEmpty() || (rest.length == 1 && rest[0].isLetter()) ||
            (rest.length in 2..5 && rest[0] == '-' && rest.drop(1).all { it in '0'..'9' })
    }

    fun sameNumber(a: String?, b: String?): Boolean =
        a != null && b != null && a.trim().equals(b.trim(), ignoreCase = true)

    /** What a result is called: its own name, or "street number" for an address without one. */
    fun displayName(name: String, street: String, houseNumber: String): String = when {
        name.isNotBlank() && houseNumber.isBlank() -> name
        street.isNotBlank() && houseNumber.isNotBlank() && (name.isBlank() || name == houseNumber) -> "$street $houseNumber"
        name.isNotBlank() -> name
        street.isNotBlank() -> street
        else -> "Place"
    }

    /**
     * Three letters match names all over the world. When there is enough to choose from near the rider, what is
     * a continent away goes; when there is not, everything stays (a trip abroad is searched by its full name).
     */
    fun <T> dropFarAway(items: List<T>, distanceKm: (T) -> Double): List<T> =
        if (items.count { distanceKm(it) <= NEAR_KM } >= NEAR_ENOUGH) items.filter { distanceKm(it) <= FAR_KM } else items
}

/** Only the last search asked for is answered: an older one that ends later must not replace its results. */
class LatestOnly {
    private val seq = java.util.concurrent.atomic.AtomicInteger()
    fun next(): Int = seq.incrementAndGet()
    fun isLatest(ticket: Int): Boolean = seq.get() == ticket
}
