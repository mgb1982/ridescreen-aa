// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureMatchTest {
    private val handlebar = FeatureMatch.Entry("Los botones del manillar controlan Android Auto", listOf("mandos", "piña", "teclas"), "Ajustes Manillar")
    private val film = FeatureMatch.Entry("Despegue", listOf("película", "intro", "cohete"), "Antes de salir, desde el espacio hasta tu moto. Moto")
    private val limit = FeatureMatch.Entry("Aviso de límite de velocidad", listOf("exceso", "multa"), "Voz cuando te pasas. Mapa")
    private val speed = FeatureMatch.Entry("Velocidad máxima del cuadro", listOf("escala"), "Ajustes Dashboard")
    private val all = listOf(handlebar, film, limit, speed)
    private fun find(q: String) = all.map { it to FeatureMatch.score(q, it) }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }

    @Test fun byWhatPeopleCallIt() {
        assertEquals(listOf(handlebar), find("mandos"))
        assertEquals(listOf(film), find("pelicula"))
        assertEquals(listOf(film), find("INTRO"))
    }
    @Test fun anyOrderAndOnlyBegun() {
        assertEquals(listOf(handlebar), find("manillar botones"))
        assertEquals(listOf(handlebar), find("boton manill"))
        assertEquals(listOf(limit), find("limite velocidad"))
        assertEquals(listOf(limit), find("el limite de la velocidad"))
    }
    @Test fun theNameBeforeTheDescription() = assertEquals(film, find("despegue").first())
    @Test fun aLetterWrong() {
        assertEquals(listOf(film), find("despege"))
        assertEquals(listOf(handlebar), find("maniyar").ifEmpty { find("manilar") })
        assertTrue(FeatureMatch.near("velicidad", "velocidad"))
        assertTrue(FeatureMatch.near("vleocidad", "velocidad"))
        assertFalse(FeatureMatch.near("radar", "rueda"))
    }
    @Test fun everyWordCounts() = assertEquals(emptyList<FeatureMatch.Entry>(), find("botones gasolina"))
    @Test fun nothingTypedFindsNothing() = assertEquals(emptyList<FeatureMatch.Entry>(), find("  "))
    @Test fun withoutSpaces() = assertTrue(FeatureMatch.score("限速", FeatureMatch.Entry("语音限速提醒", emptyList(), "")) > 0)
}
