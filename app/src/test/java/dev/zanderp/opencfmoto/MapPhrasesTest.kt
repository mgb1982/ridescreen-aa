package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class MapPhrasesTest {
    private val en = MapPhrases.English
    private val es = MapPhrases.Spanish
    private val ca = MapPhrases.Catalan

    @Test fun languageChoiceFallsBackToEnglish() {
        assertSame(es, MapPhrases.forLanguage("es"))
        assertSame(ca, MapPhrases.forLanguage("CA"))
        assertSame(en, MapPhrases.forLanguage("de"))
        assertSame(en, MapPhrases.forLanguage(null))
    }

    @Test fun englishKeepsTheOriginalWording() {
        assertEquals("turn right onto Main St", en.instruction("turn", "right", "Main St", null))
        assertEquals("at the roundabout take exit 2", en.instruction("roundabout", null, null, 2))
        assertEquals("keep left", en.instruction("fork", "slight left", null, null))
        assertEquals("continue straight", en.instruction("continue", null, null, null))
        assertEquals("make a U-turn", en.instruction("turn", "uturn", null, null))
        assertEquals("you have arrived", en.instruction("arrive", null, null, null))
        assertEquals("In 300 meters, turn left", en.inDistance(en.meters(300), "turn left"))
    }

    @Test fun spanishTurns() {
        assertEquals("gira a la derecha por Calle Mayor", es.instruction("turn", "right", "Calle Mayor", null))
        assertEquals("gira cerrado a la izquierda", es.instruction("turn", "sharp left", null, null))
        assertEquals("sigue recto", es.instruction("turn", "straight", null, null))
        assertEquals("cambia de sentido", es.instruction("turn", "uturn", null, null))
        assertEquals("continúa por N-340", es.instruction("new name", null, "N-340", null))
        assertEquals("has llegado a tu destino", es.instruction("arrive", null, null, null))
    }

    @Test fun spanishRoundaboutsAndRamps() {
        assertEquals("en la rotonda, toma la segunda salida", es.instruction("roundabout", "right", null, 2))
        assertEquals("en la rotonda, toma la tercera salida hacia C-31", es.instruction("rotary", null, "C-31", 3))
        assertEquals("en la rotonda, toma la salida 9", es.instruction("roundabout", null, null, 9))
        assertEquals("en la rotonda, sigue recto", es.instruction("roundabout", null, null, null))
        assertEquals("toma la salida a la derecha hacia B-20", es.instruction("off ramp", "slight right", "B-20", null))
        assertEquals("incorpórate por la izquierda a A-2", es.instruction("merge", "slight left", "A-2", null))
        assertEquals("mantente a la derecha", es.instruction("fork", "slight right", null, null))
        assertEquals("al final de la calle, gira a la izquierda", es.instruction("end of road", "left", null, null))
    }

    @Test fun catalanTurns() {
        assertEquals("gira a l'esquerra per Carrer Major", ca.instruction("turn", "left", "Carrer Major", null))
        assertEquals("a la rotonda, agafa la primera sortida", ca.instruction("roundabout", null, null, 1))
        assertEquals("agafa la sortida a la dreta", ca.instruction("off ramp", "right", null, null))
        assertEquals("has arribat a la destinació", ca.instruction("arrive", null, null, null))
    }

    @Test fun spokenDistancesAndCues() {
        assertEquals("En 300 metros, gira a la derecha", es.inDistance(es.meters(300), "gira a la derecha"))
        assertEquals("1,2 kilómetros", es.kilometers(1.2))
        assertEquals("1.2 kilometers", en.kilometers(1.2))
        assertEquals("D'aquí a 200 metres, gira a la dreta", ca.inDistance(ca.meters(200), "gira a la dreta"))
        assertEquals("Llegando a un punto de paso", es.approaching(null))
        assertEquals("Approaching Fuel", en.approaching("Fuel"))
    }

    @Test fun everyDirectionHasWordsInEveryLanguage() {
        for (p in listOf(en, es, ca)) for (d in GpxNav.TurnDir.entries) {
            assert(p.dirPhrase(d).isNotBlank())
            assert(p.joinRouteWord(d).isNotBlank())
            assert(p.joinRouteSpeak(d).isNotBlank())
            assert(p.bendWord(d).isNotBlank())
        }
    }
}
