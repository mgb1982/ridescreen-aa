// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BlackBoxFilesTest {
    private val dir = java.nio.file.Files.createTempDirectory("bb").toFile()
    @After fun clean() { dir.deleteRecursively() }

    private val at = 1_000_000L
    private fun names() = dir.list()!!.sorted()
    private fun motion(until: Long) = (at - 70_000L..until step 100).map { BlackBox.Accel(it, 1f, 5f) }
    private fun save(outcome: String, until: Long) = BlackBoxFiles.write(dir, at, outcome, BlackBoxFiles.json(at, outcome, motion(until), listOf(BlackBox.Fix(at - 500, 1.0, 2.0, 50f, 90f, 4f))))
    private fun read() = JSONObject(File(dir, "bb_$at.json").readText())

    @Test fun theFirstSaveIsAlreadyAnEvent() {
        save("watching", at)
        assertEquals(listOf("bb_$at.json"), names())   // the name the list looks for: nothing to rescue at the next start
        assertEquals("watching", read().getString("outcome"))
        assertEquals(1, read().getJSONArray("gps").length())
    }

    @Test fun theLastSaveReplacesItAndHasTheSecondsAfter() {
        save("watching", at)
        save("alarm", at + 32_000L)
        assertEquals(listOf("bb_$at.json"), names())
        val a = read().getJSONArray("accel")
        assertEquals("alarm", read().getString("outcome"))
        assertEquals(-60_000L, a.getJSONArray(0).getLong(0))
        assertEquals(30_000L, a.getJSONArray(a.length() - 1).getLong(0))
    }

    @Test fun aHalfWrittenFileDoesNotTouchTheOneBefore() {
        save("watching", at)
        File(dir, "bb_$at.json.tmp").writeText("{\"v\":1,\"acc")   // died while writing the next one
        assertEquals("watching", read().getString("outcome"))
        assertTrue(BlackBoxPrune.toDelete(names(), 10).isEmpty())
        save("alarm", at + 1_000L)
        assertEquals(listOf("bb_$at.json"), names())
    }

    @Test fun aBumpTakesOnlyItsOwnFileAway() {
        save("watching", at)
        File(dir, "bb_${at}1.json").writeText("{}")
        File(dir, "bb_5.json").writeText("{}")
        BlackBoxFiles.remove(dir, at)
        assertEquals(listOf("bb_${at}1.json", "bb_5.json"), names())
        BlackBoxFiles.remove(File(dir, "missing"), at)
    }
}
