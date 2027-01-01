// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import java.util.Locale

/**
 * The words of the map's guidance (spoken turns, the join-the-route cues, the status line) in the
 * rider's language. Pure Kotlin on purpose: [GpxNav] builds its texts without a Context, and a turn
 * instruction is grammar ("gira a la derecha por Calle Mayor"), not a fixed string.
 * English is the original wording and the fallback; Spanish, Catalan and (Simplified) Chinese are complete.
 */
abstract class MapPhrases(val language: String) {
    /** Locale the prompts must be spoken in (a Spanish voice reading English is what this fixes). */
    val speechLocale: Locale
        get() {
            val phone = Locale.getDefault()
            return if (phone.language == language) phone else Locale(language)
        }

    /**
     * A manoeuvre of the router (OSRM vocabulary), without distance: "turn right onto Main St". [exit]: which one of a
     * roundabout; [sign]: what the sign over an exit or a junction says ("take exit 21 toward Terrassa").
     */
    abstract fun instruction(type: String, modifier: String?, road: String?, exit: Int?, sign: RoadSign? = null): String
    /** An exit as the card shows it: "Exit 21"; without its number, just "Exit". */
    abstract fun exitTitle(number: String?): String
    /** Added to a turn when the next one comes right after it. */
    abstract fun andThen(phrase: String): String
    /** The same, on the card, before the arrow of the next turn. */
    abstract val then: String
    /** A bend found in a plain GPX track (no router): left, right, sharp left, sharp right, else continue. */
    abstract fun bendWord(dir: GpxNav.TurnDir): String
    /** The same, as the short dash label that goes with an arrow. */
    abstract fun bendLabel(dir: GpxNav.TurnDir): String
    /** Fallback when a cue has no instruction text. */
    abstract fun dirPhrase(dir: GpxNav.TurnDir): String
    abstract fun joinRouteWord(dir: GpxNav.TurnDir): String
    abstract fun joinRouteSpeak(dir: GpxNav.TurnDir): String
    /** "In 300 meters, turn right". */
    abstract fun inDistance(distance: String, phrase: String): String
    abstract fun approaching(name: String?): String
    abstract fun meters(n: Int): String
    abstract fun kilometers(km: Double): String
    abstract fun feet(n: Int): String
    abstract fun miles(mi: Double): String
    /** Status line pieces. */
    abstract val off: String
    abstract val avg: String
    abstract val waypointShort: String
    /** "Next stop" before its name and distance on the dash. */
    abstract val nextStop: String
    /** Said and shown at a stop: the route goes on by itself. */
    abstract fun stopReached(name: String?): String
    /** Passing the point of a stop that is off the route: "Mirador, 800 m from the route". */
    abstract fun stopOffRoute(name: String?, distance: String): String
    abstract val route: String

    protected fun decimal(v: Double): String = String.format(speechLocale, "%.1f", v)

    protected fun side(m: String?): Side? = when {
        m == null -> null
        m.contains("left") -> Side.LEFT
        m.contains("right") -> Side.RIGHT
        else -> null
    }

    protected enum class Side { LEFT, RIGHT }

    /** A way out of the road one is on: the router calls some of them forks, but the sign gives the number of an exit. */
    protected fun isExit(type: String, sign: RoadSign?): Boolean = GpxNav.isExit(type, sign)

    /** "1,2", and "2" rather than "2,0". */
    protected fun rounded(v: Double): String = decimal(v).removeSuffix(".0").removeSuffix(",0")

    companion object {
        fun forLanguage(language: String?): MapPhrases = when (language?.lowercase()) {
            "es" -> Spanish
            "ca" -> Catalan
            "zh" -> Chinese
            else -> English
        }

        /** The app's Chinese is the Simplified one: a phone in Traditional Chinese shows the app in English, and so does the guidance. */
        fun forLocale(locale: Locale): MapPhrases {
            val traditional = locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))
            return if (locale.language == "zh" && traditional) English else forLanguage(locale.language)
        }

        /** Read on every use: the phone's language can change while the app is alive. */
        fun current(): MapPhrases = forLocale(Locale.getDefault())
    }

    object English : MapPhrases("en") {
        override fun exitTitle(number: String?) = if (number != null) "Exit $number" else "Exit"
        override fun andThen(phrase: String) = ", then $phrase"
        override val then = "Then"

        override fun instruction(type: String, modifier: String?, road: String?, exit: Int?, sign: RoadSign?): String {
            val m = modifier?.lowercase()
            val onto = if (road != null) " onto ${RoadSign.spoken(road)}" else ""
            val toward = sign?.towards?.takeIf { it.isNotEmpty() }?.joinToString(", ") { RoadSign.spoken(it) }?.let { " toward $it" } ?: onto
            if (isExit(type, sign)) {
                val number = sign?.number?.let { "exit $it" } ?: "the exit"
                val where = side(m)?.takeIf { it == Side.LEFT || toward.isEmpty() && sign?.number == null }?.let { if (it == Side.LEFT) " on the left" else " on the right" }.orEmpty()
                return "take $number$where$toward"
            }
            return when (type.lowercase()) {
                "roundabout", "rotary", "roundabout turn" ->
                    if (exit != null) "at the roundabout take exit $exit$onto"
                    else "at the roundabout${modWord(m)?.let { ", $it" } ?: ""}$onto"
                "merge" -> "merge${modWord(m)?.let { " $it" } ?: ""}$onto"
                "fork" -> "keep ${sideWord(m) ?: "ahead"}$toward"
                "on ramp" -> "take the ramp${sideWord(m)?.let { " on the $it" } ?: ""}$toward"
                "end of road" -> "turn ${sideWord(m) ?: "ahead"}$onto"
                "new name", "continue" -> if (road != null) "continue onto $road" else "continue straight"
                "arrive" -> "you have arrived"
                else -> when (m) {
                    "uturn" -> "make a U-turn$onto"
                    null, "straight" -> "continue straight$onto"
                    else -> "turn ${modWord(m)}$onto"
                }
            }
        }

        private fun modWord(m: String?): String? = when (m) {
            "sharp left" -> "sharp left"
            "sharp right" -> "sharp right"
            "slight left" -> "slight left"
            "slight right" -> "slight right"
            "left" -> "left"
            "right" -> "right"
            "straight" -> "straight"
            "uturn" -> "around"
            else -> null
        }

        private fun sideWord(m: String?): String? = when (side(m)) {
            Side.LEFT -> "left"
            Side.RIGHT -> "right"
            null -> null
        }

        override fun bendWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "turn left"
            GpxNav.TurnDir.RIGHT -> "turn right"
            GpxNav.TurnDir.SHARP_LEFT -> "sharp left"
            GpxNav.TurnDir.SHARP_RIGHT -> "sharp right"
            else -> "continue"
        }

        override fun bendLabel(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "← Left"
            GpxNav.TurnDir.RIGHT -> "Right →"
            GpxNav.TurnDir.SHARP_LEFT -> "←← Sharp"
            GpxNav.TurnDir.SHARP_RIGHT -> "Sharp →→"
            else -> "↑"
        }

        override fun dirPhrase(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "turn left"
            GpxNav.TurnDir.RIGHT -> "turn right"
            GpxNav.TurnDir.SHARP_LEFT -> "make a sharp left"
            GpxNav.TurnDir.SHARP_RIGHT -> "make a sharp right"
            GpxNav.TurnDir.SLIGHT_LEFT -> "keep left"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "keep right"
            GpxNav.TurnDir.UTURN -> "make a U-turn"
            GpxNav.TurnDir.ROUNDABOUT -> "enter the roundabout"
            GpxNav.TurnDir.MERGE_LEFT -> "merge left"
            GpxNav.TurnDir.MERGE_RIGHT -> "merge right"
            GpxNav.TurnDir.FORK_LEFT -> "keep left at the fork"
            GpxNav.TurnDir.FORK_RIGHT -> "keep right at the fork"
            GpxNav.TurnDir.EXIT_LEFT -> "take the exit on the left"
            GpxNav.TurnDir.EXIT_RIGHT -> "take the exit"
            GpxNav.TurnDir.ARRIVE -> "you have arrived"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "continue straight"
        }

        override fun joinRouteWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "Turn left"
            GpxNav.TurnDir.RIGHT -> "Turn right"
            GpxNav.TurnDir.SHARP_LEFT -> "Sharp left"
            GpxNav.TurnDir.SHARP_RIGHT -> "Sharp right"
            GpxNav.TurnDir.SLIGHT_LEFT -> "Bear left"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "Bear right"
            GpxNav.TurnDir.UTURN -> "Turn around"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "Go ahead"
            else -> "To route"
        }

        override fun joinRouteSpeak(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "turn left toward the route"
            GpxNav.TurnDir.RIGHT -> "turn right toward the route"
            GpxNav.TurnDir.SHARP_LEFT -> "sharp left toward the route"
            GpxNav.TurnDir.SHARP_RIGHT -> "sharp right toward the route"
            GpxNav.TurnDir.SLIGHT_LEFT -> "bear left toward the route"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "bear right toward the route"
            GpxNav.TurnDir.UTURN -> "turn around toward the route"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "go ahead to the route"
            else -> "head to the route"
        }

        override fun inDistance(distance: String, phrase: String) = "In $distance, $phrase"
        override fun approaching(name: String?) = "Approaching ${name ?: "waypoint"}"
        override fun meters(n: Int) = "$n meters"
        override fun kilometers(km: Double) = rounded(km).let { if (it == "1") "1 kilometer" else "$it kilometers" }
        override fun feet(n: Int) = "$n feet"
        override fun miles(mi: Double) = rounded(mi).let { if (it == "1") "1 mile" else "$it miles" }
        override val off = "OFF"
        override val avg = "avg"
        override val waypointShort = "wpt"
        override val nextStop = "Next stop"
        override fun stopReached(name: String?) = "Stop: ${name ?: "waypoint"}"
        override fun stopOffRoute(name: String?, distance: String) = "${name ?: "Stop"}, $distance from the route"
        override val route = "Route"
    }

    object Spanish : MapPhrases("es") {
        private fun aLa(s: Side) = if (s == Side.LEFT) "a la izquierda" else "a la derecha"

        /** "gira a la derecha", "gira cerrado a la izquierda", "sigue recto", "cambia de sentido". */
        private fun turn(m: String?): String = when (m) {
            "sharp left" -> "gira cerrado a la izquierda"
            "sharp right" -> "gira cerrado a la derecha"
            "slight left" -> "gira ligeramente a la izquierda"
            "slight right" -> "gira ligeramente a la derecha"
            "left" -> "gira a la izquierda"
            "right" -> "gira a la derecha"
            "uturn" -> "cambia de sentido"
            else -> "sigue recto"
        }

        private fun exitOrdinal(n: Int): String = when (n) {
            1 -> "la primera salida"
            2 -> "la segunda salida"
            3 -> "la tercera salida"
            4 -> "la cuarta salida"
            5 -> "la quinta salida"
            6 -> "la sexta salida"
            else -> "la salida $n"
        }

        override fun exitTitle(number: String?) = if (number != null) "Salida $number" else "Salida"
        override fun andThen(phrase: String) = ", y después $phrase"
        override val then = "Luego"

        /** "la A 42", "Calle Mayor". */
        private fun the(road: String) = if (RoadSign.isRef(road)) "la ${RoadSign.spoken(road)}" else road

        override fun instruction(type: String, modifier: String?, road: String?, exit: Int?, sign: RoadSign?): String {
            val m = modifier?.lowercase()
            val por = if (road != null) " por ${the(road)}" else ""
            val hacia = sign?.towards?.takeIf { it.isNotEmpty() }?.joinToString(", ", transform = ::the)?.let { " hacia $it" }
                ?: if (road != null) " hacia ${the(road)}" else ""
            val s = side(m)
            if (isExit(type, sign)) {
                val number = sign?.number?.let { " $it" }.orEmpty()
                val where = s?.takeIf { it == Side.LEFT || hacia.isEmpty() && number.isEmpty() }?.let { " ${aLa(it)}" }.orEmpty()
                return "toma la salida$number$where$hacia"
            }
            return when (type.lowercase()) {
                "roundabout", "rotary", "roundabout turn" ->
                    if (exit != null) "en la rotonda, toma ${exitOrdinal(exit)}$hacia"
                    else if (m != null && m != "straight") "en la rotonda, ${turn(m)}$por"
                    else "en la rotonda, sigue recto$por"
                // Where to is worth more than the side, which the road itself shows.
                "merge" -> "incorpórate${s?.takeIf { road == null }?.let { " por ${if (it == Side.LEFT) "la izquierda" else "la derecha"}" } ?: ""}" +
                    (if (road != null) " a ${the(road)}" else "")
                "fork" -> (s?.let { "mantente ${aLa(it)}" } ?: "sigue recto") + if (sign?.towards.isNullOrEmpty()) por else hacia
                "on ramp" -> "toma la incorporación${s?.let { " ${aLa(it)}" } ?: ""}$hacia"
                "end of road" -> "al final de la calle, " + (s?.let { "gira ${aLa(it)}" } ?: "sigue recto") + por
                "new name", "continue" -> if (road != null) "continúa$por" else "sigue recto"
                "arrive" -> "has llegado a tu destino"
                else -> turn(m) + por
            }
        }

        override fun bendWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "gira a la izquierda"
            GpxNav.TurnDir.RIGHT -> "gira a la derecha"
            GpxNav.TurnDir.SHARP_LEFT -> "curva cerrada a la izquierda"
            GpxNav.TurnDir.SHARP_RIGHT -> "curva cerrada a la derecha"
            else -> "sigue recto"
        }

        override fun bendLabel(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "← Izquierda"
            GpxNav.TurnDir.RIGHT -> "Derecha →"
            GpxNav.TurnDir.SHARP_LEFT -> "←← Cerrada"
            GpxNav.TurnDir.SHARP_RIGHT -> "Cerrada →→"
            else -> "↑"
        }

        override fun dirPhrase(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "gira a la izquierda"
            GpxNav.TurnDir.RIGHT -> "gira a la derecha"
            GpxNav.TurnDir.SHARP_LEFT -> "gira cerrado a la izquierda"
            GpxNav.TurnDir.SHARP_RIGHT -> "gira cerrado a la derecha"
            GpxNav.TurnDir.SLIGHT_LEFT -> "mantente a la izquierda"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "mantente a la derecha"
            GpxNav.TurnDir.UTURN -> "cambia de sentido"
            GpxNav.TurnDir.ROUNDABOUT -> "entra en la rotonda"
            GpxNav.TurnDir.MERGE_LEFT -> "incorpórate por la izquierda"
            GpxNav.TurnDir.MERGE_RIGHT -> "incorpórate por la derecha"
            GpxNav.TurnDir.FORK_LEFT -> "en la bifurcación, mantente a la izquierda"
            GpxNav.TurnDir.FORK_RIGHT -> "en la bifurcación, mantente a la derecha"
            GpxNav.TurnDir.EXIT_LEFT -> "toma la salida a la izquierda"
            GpxNav.TurnDir.EXIT_RIGHT -> "toma la salida"
            GpxNav.TurnDir.ARRIVE -> "has llegado a tu destino"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "sigue recto"
        }

        override fun joinRouteWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "Gira a la izquierda"
            GpxNav.TurnDir.RIGHT -> "Gira a la derecha"
            GpxNav.TurnDir.SHARP_LEFT -> "Cerrado a la izquierda"
            GpxNav.TurnDir.SHARP_RIGHT -> "Cerrado a la derecha"
            GpxNav.TurnDir.SLIGHT_LEFT -> "Un poco a la izquierda"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "Un poco a la derecha"
            GpxNav.TurnDir.UTURN -> "Da la vuelta"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "Sigue recto"
            else -> "A la ruta"
        }

        override fun joinRouteSpeak(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "gira a la izquierda hacia la ruta"
            GpxNav.TurnDir.RIGHT -> "gira a la derecha hacia la ruta"
            GpxNav.TurnDir.SHARP_LEFT -> "gira cerrado a la izquierda hacia la ruta"
            GpxNav.TurnDir.SHARP_RIGHT -> "gira cerrado a la derecha hacia la ruta"
            GpxNav.TurnDir.SLIGHT_LEFT -> "un poco a la izquierda hacia la ruta"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "un poco a la derecha hacia la ruta"
            GpxNav.TurnDir.UTURN -> "da la vuelta hacia la ruta"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "sigue recto hacia la ruta"
            else -> "ve hacia la ruta"
        }

        override fun inDistance(distance: String, phrase: String) = "En $distance, $phrase"
        override fun approaching(name: String?) = "Llegando a ${name ?: "un punto de paso"}"
        override fun meters(n: Int) = "$n metros"
        override fun kilometers(km: Double) = rounded(km).let { if (it == "1") "un kilómetro" else "$it kilómetros" }
        override fun feet(n: Int) = "$n pies"
        override fun miles(mi: Double) = rounded(mi).let { if (it == "1") "una milla" else "$it millas" }
        override val off = "FUERA"
        override val avg = "media"
        override val waypointShort = "punto"
        override val nextStop = "Siguiente parada"
        override fun stopReached(name: String?) = "Parada: ${name ?: "punto de paso"}"
        override fun stopOffRoute(name: String?, distance: String) = "${name ?: "Parada"}, a $distance de la ruta"
        override val route = "Ruta"
    }

    object Catalan : MapPhrases("ca") {
        private fun aLa(s: Side) = if (s == Side.LEFT) "a l'esquerra" else "a la dreta"

        private fun turn(m: String?): String = when (m) {
            "sharp left" -> "gira tancat a l'esquerra"
            "sharp right" -> "gira tancat a la dreta"
            "slight left" -> "gira lleugerament a l'esquerra"
            "slight right" -> "gira lleugerament a la dreta"
            "left" -> "gira a l'esquerra"
            "right" -> "gira a la dreta"
            "uturn" -> "canvia de sentit"
            else -> "continua recte"
        }

        private fun exitOrdinal(n: Int): String = when (n) {
            1 -> "la primera sortida"
            2 -> "la segona sortida"
            3 -> "la tercera sortida"
            4 -> "la quarta sortida"
            5 -> "la cinquena sortida"
            6 -> "la sisena sortida"
            else -> "la sortida $n"
        }

        override fun exitTitle(number: String?) = if (number != null) "Sortida $number" else "Sortida"
        override fun andThen(phrase: String) = ", i després $phrase"
        override val then = "Després"

        /** "l'A 2", "la C 16", "Carrer Major". */
        private fun the(road: String) = if (!RoadSign.isRef(road)) road else if (road.startsWith("A")) "l'${RoadSign.spoken(road)}" else "la ${RoadSign.spoken(road)}"

        override fun instruction(type: String, modifier: String?, road: String?, exit: Int?, sign: RoadSign?): String {
            val m = modifier?.lowercase()
            val per = if (road != null) " per ${the(road)}" else ""
            val cap = sign?.towards?.takeIf { it.isNotEmpty() }?.joinToString(", ", transform = ::the)?.let { " cap a $it" }
                ?: if (road != null) " cap a ${the(road)}" else ""
            val s = side(m)
            if (isExit(type, sign)) {
                val number = sign?.number?.let { " $it" }.orEmpty()
                val where = s?.takeIf { it == Side.LEFT || cap.isEmpty() && number.isEmpty() }?.let { " ${aLa(it)}" }.orEmpty()
                return "agafa la sortida$number$where$cap"
            }
            return when (type.lowercase()) {
                "roundabout", "rotary", "roundabout turn" ->
                    if (exit != null) "a la rotonda, agafa ${exitOrdinal(exit)}$cap"
                    else if (m != null && m != "straight") "a la rotonda, ${turn(m)}$per"
                    else "a la rotonda, continua recte$per"
                "merge" -> "incorpora't${s?.takeIf { road == null }?.let { " per ${if (it == Side.LEFT) "l'esquerra" else "la dreta"}" } ?: ""}" +
                    (if (road != null) " a ${the(road)}" else "")
                "fork" -> (s?.let { "mantén-te ${aLa(it)}" } ?: "continua recte") + if (sign?.towards.isNullOrEmpty()) per else cap
                "on ramp" -> "agafa la incorporació${s?.let { " ${aLa(it)}" } ?: ""}$cap"
                "end of road" -> "al final del carrer, " + (s?.let { "gira ${aLa(it)}" } ?: "continua recte") + per
                "new name", "continue" -> if (road != null) "continua$per" else "continua recte"
                "arrive" -> "has arribat a la destinació"
                else -> turn(m) + per
            }
        }

        override fun bendWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "gira a l'esquerra"
            GpxNav.TurnDir.RIGHT -> "gira a la dreta"
            GpxNav.TurnDir.SHARP_LEFT -> "revolt tancat a l'esquerra"
            GpxNav.TurnDir.SHARP_RIGHT -> "revolt tancat a la dreta"
            else -> "continua recte"
        }

        override fun bendLabel(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "← Esquerra"
            GpxNav.TurnDir.RIGHT -> "Dreta →"
            GpxNav.TurnDir.SHARP_LEFT -> "←← Tancat"
            GpxNav.TurnDir.SHARP_RIGHT -> "Tancat →→"
            else -> "↑"
        }

        override fun dirPhrase(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "gira a l'esquerra"
            GpxNav.TurnDir.RIGHT -> "gira a la dreta"
            GpxNav.TurnDir.SHARP_LEFT -> "gira tancat a l'esquerra"
            GpxNav.TurnDir.SHARP_RIGHT -> "gira tancat a la dreta"
            GpxNav.TurnDir.SLIGHT_LEFT -> "mantén-te a l'esquerra"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "mantén-te a la dreta"
            GpxNav.TurnDir.UTURN -> "canvia de sentit"
            GpxNav.TurnDir.ROUNDABOUT -> "entra a la rotonda"
            GpxNav.TurnDir.MERGE_LEFT -> "incorpora't per l'esquerra"
            GpxNav.TurnDir.MERGE_RIGHT -> "incorpora't per la dreta"
            GpxNav.TurnDir.FORK_LEFT -> "a la bifurcació, mantén-te a l'esquerra"
            GpxNav.TurnDir.FORK_RIGHT -> "a la bifurcació, mantén-te a la dreta"
            GpxNav.TurnDir.EXIT_LEFT -> "agafa la sortida a l'esquerra"
            GpxNav.TurnDir.EXIT_RIGHT -> "agafa la sortida"
            GpxNav.TurnDir.ARRIVE -> "has arribat a la destinació"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "continua recte"
        }

        override fun joinRouteWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "Gira a l'esquerra"
            GpxNav.TurnDir.RIGHT -> "Gira a la dreta"
            GpxNav.TurnDir.SHARP_LEFT -> "Tancat a l'esquerra"
            GpxNav.TurnDir.SHARP_RIGHT -> "Tancat a la dreta"
            GpxNav.TurnDir.SLIGHT_LEFT -> "Una mica a l'esquerra"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "Una mica a la dreta"
            GpxNav.TurnDir.UTURN -> "Fes mitja volta"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "Continua recte"
            else -> "Cap a la ruta"
        }

        override fun joinRouteSpeak(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "gira a l'esquerra cap a la ruta"
            GpxNav.TurnDir.RIGHT -> "gira a la dreta cap a la ruta"
            GpxNav.TurnDir.SHARP_LEFT -> "gira tancat a l'esquerra cap a la ruta"
            GpxNav.TurnDir.SHARP_RIGHT -> "gira tancat a la dreta cap a la ruta"
            GpxNav.TurnDir.SLIGHT_LEFT -> "una mica a l'esquerra cap a la ruta"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "una mica a la dreta cap a la ruta"
            GpxNav.TurnDir.UTURN -> "fes mitja volta cap a la ruta"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "continua recte cap a la ruta"
            else -> "ves cap a la ruta"
        }

        override fun inDistance(distance: String, phrase: String) = "D'aquí a $distance, $phrase"
        override fun approaching(name: String?) = "Arribant a ${name ?: "un punt de pas"}"
        override fun meters(n: Int) = "$n metres"
        override fun kilometers(km: Double) = rounded(km).let { if (it == "1") "un quilòmetre" else "$it quilòmetres" }
        override fun feet(n: Int) = "$n peus"
        override fun miles(mi: Double) = rounded(mi).let { if (it == "1") "una milla" else "$it milles" }
        override val off = "FORA"
        override val avg = "mitjana"
        override val waypointShort = "punt"
        override val nextStop = "Següent parada"
        override fun stopReached(name: String?) = "Parada: ${name ?: "punt de pas"}"
        override fun stopOffRoute(name: String?, distance: String) = "${name ?: "Parada"}, a $distance de la ruta"
        override val route = "Ruta"
    }

    /** Simplified Chinese, in the words of the navigation apps used there. No spaces between the words, full-width comma. */
    object Chinese : MapPhrases("zh") {
        private fun turn(m: String?): String = when (m) {
            "sharp left" -> "向左后方转弯"
            "sharp right" -> "向右后方转弯"
            "slight left" -> "向左前方行驶"
            "slight right" -> "向右前方行驶"
            "left" -> "左转"
            "right" -> "右转"
            "uturn" -> "掉头"
            else -> "直行"
        }

        override fun exitTitle(number: String?) = if (number != null) "${number}号出口" else "出口"
        override fun andThen(phrase: String) = "，然后$phrase"
        override val then = "然后"

        override fun instruction(type: String, modifier: String?, road: String?, exit: Int?, sign: RoadSign?): String {
            val m = modifier?.lowercase()
            val s = side(m)
            val into = if (road != null) "进入$road" else ""
            val signed = sign?.towards?.takeIf { it.isNotEmpty() }?.joinToString("、")
            val toward = (signed ?: road)?.let { "，前往$it" }.orEmpty()
            if (isExit(type, sign)) {
                val side = when (s) {
                    Side.LEFT -> "左侧"
                    Side.RIGHT -> if (sign?.number == null) "右侧" else ""
                    null -> ""
                }
                return "从$side${sign?.number?.let { "${it}号" }.orEmpty()}出口驶出$toward"
            }
            return when (type.lowercase()) {
                "roundabout", "rotary", "roundabout turn" ->
                    if (exit != null) "进入环岛，从第${exit}个出口驶出" + (if (road != null) "，进入$road" else "")
                    else "进入环岛，" + turn(m) + into
                "merge" -> when (s) {
                    Side.LEFT -> "向左汇入"
                    Side.RIGHT -> "向右汇入"
                    null -> "汇入"
                } + (road ?: "主路")
                "fork" -> when (s) {
                    Side.LEFT -> "靠左行驶"
                    Side.RIGHT -> "靠右行驶"
                    null -> "直行"
                } + (if (signed != null) toward else if (road != null) "，进入$road" else "")
                "on ramp" -> when (s) {
                    Side.LEFT -> "向左进入匝道"
                    Side.RIGHT -> "向右进入匝道"
                    null -> "进入匝道"
                } + toward
                "end of road" -> "在道路尽头" + when (s) {
                    Side.LEFT -> "左转"
                    Side.RIGHT -> "右转"
                    null -> "直行"
                } + into
                "new name", "continue" -> if (road != null) "继续沿${road}行驶" else "继续直行"
                "arrive" -> "您已到达目的地"
                else -> turn(m) + into
            }
        }

        override fun bendWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "左转"
            GpxNav.TurnDir.RIGHT -> "右转"
            GpxNav.TurnDir.SHARP_LEFT -> "左急弯"
            GpxNav.TurnDir.SHARP_RIGHT -> "右急弯"
            else -> "直行"
        }

        override fun bendLabel(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "← 左转"
            GpxNav.TurnDir.RIGHT -> "右转 →"
            GpxNav.TurnDir.SHARP_LEFT -> "←← 急弯"
            GpxNav.TurnDir.SHARP_RIGHT -> "急弯 →→"
            else -> "↑"
        }

        override fun dirPhrase(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "左转"
            GpxNav.TurnDir.RIGHT -> "右转"
            GpxNav.TurnDir.SHARP_LEFT -> "向左后方转弯"
            GpxNav.TurnDir.SHARP_RIGHT -> "向右后方转弯"
            GpxNav.TurnDir.SLIGHT_LEFT -> "靠左行驶"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "靠右行驶"
            GpxNav.TurnDir.UTURN -> "掉头"
            GpxNav.TurnDir.ROUNDABOUT -> "进入环岛"
            GpxNav.TurnDir.MERGE_LEFT -> "向左汇入"
            GpxNav.TurnDir.MERGE_RIGHT -> "向右汇入"
            GpxNav.TurnDir.FORK_LEFT -> "在岔路口靠左行驶"
            GpxNav.TurnDir.FORK_RIGHT -> "在岔路口靠右行驶"
            GpxNav.TurnDir.EXIT_LEFT -> "从左侧出口驶出"
            GpxNav.TurnDir.EXIT_RIGHT -> "从出口驶出"
            GpxNav.TurnDir.ARRIVE -> "您已到达目的地"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "直行"
        }

        override fun joinRouteWord(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "左转"
            GpxNav.TurnDir.RIGHT -> "右转"
            GpxNav.TurnDir.SHARP_LEFT -> "左后方"
            GpxNav.TurnDir.SHARP_RIGHT -> "右后方"
            GpxNav.TurnDir.SLIGHT_LEFT -> "左前方"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "右前方"
            GpxNav.TurnDir.UTURN -> "掉头"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "直行"
            else -> "前往路线"
        }

        override fun joinRouteSpeak(dir: GpxNav.TurnDir) = when (dir) {
            GpxNav.TurnDir.LEFT -> "左转返回路线"
            GpxNav.TurnDir.RIGHT -> "右转返回路线"
            GpxNav.TurnDir.SHARP_LEFT -> "向左后方转弯返回路线"
            GpxNav.TurnDir.SHARP_RIGHT -> "向右后方转弯返回路线"
            GpxNav.TurnDir.SLIGHT_LEFT -> "向左前方行驶返回路线"
            GpxNav.TurnDir.SLIGHT_RIGHT -> "向右前方行驶返回路线"
            GpxNav.TurnDir.UTURN -> "掉头返回路线"
            GpxNav.TurnDir.STRAIGHT, GpxNav.TurnDir.CONTINUE -> "直行返回路线"
            else -> "请返回路线"
        }

        override fun inDistance(distance: String, phrase: String) = "前方$distance，$phrase"
        override fun approaching(name: String?) = "即将到达${name ?: "途经点"}"
        override fun meters(n: Int) = "${n}米"
        override fun kilometers(km: Double) = "${rounded(km)}公里"
        override fun feet(n: Int) = "${n}英尺"
        override fun miles(mi: Double) = "${rounded(mi)}英里"
        override val off = "偏航"
        override val avg = "平均"
        override val waypointShort = "途经点"
        override val nextStop = "下一站"
        override fun stopReached(name: String?) = "停靠点：${name ?: "途经点"}"
        override fun stopOffRoute(name: String?, distance: String) = "${name ?: "停靠点"}，距路线$distance"
        override val route = "路线"
    }
}
