// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/** One test per defect of the audit of 22 Dec 2026 (second batch), for the parts that run without Android. */
class AuditFixes2Test {
    @Test fun reconnectingEndsAndLeavesYunmoAlone() {
        var n = 0
        while (ReprobePolicy.goOn(true, 0, false, n, 8)) n++
        assertEquals(8, n)
        assertTrue(ReprobePolicy.gaveUp(true, 0, false, n, 8))
        assertFalse(ReprobePolicy.goOn(true, 0, true, 1, 8))      // linked over Yunmo: another lap would cut it
        assertFalse(ReprobePolicy.gaveUp(true, 0, true, 8, 8))
        assertFalse(ReprobePolicy.gaveUp(true, 1, false, 8, 8))   // linked at the last attempt
        assertFalse(ReprobePolicy.gaveUp(false, 0, false, 8, 8))  // stopped by the rider
    }

    @Test fun thereAndBackKeepsTheTurnsInOrder() {
        // 1 km out and the same road back, a point every 100 m; the junction at 500 m is passed twice.
        val pos = DoubleArray(21) { if (it <= 10) it * 100.0 else (20 - it) * 100.0 }
        val cum = DoubleArray(21) { it * 100.0 }
        val at = doubleArrayOf(0.0, 500.0, 1000.0, 500.0, 0.0)
        val got = StepPlacer.place(21, 5, listOf(500.0, 500.0, 500.0, 500.0, 0.0), cum) { s, i -> abs(pos[i] - at[s]) }
        assertEquals(listOf(0, 5, 10, 15, 20), got.toList())
        assertEquals(0, StepPlacer.place(0, 2, listOf(1.0, 1.0), DoubleArray(0)) { _, _ -> 0.0 }[1])
    }

    @Test fun withoutServersTheDownloadedRoadsAreUsed() {
        val line = OsrmRouter.Route(emptyList(), 1.0, 1.0, straight = true)
        val road = OsrmRouter.Route(emptyList(), 2.0, 2.0)
        assertEquals(listOf(road), OfflineRouter.roadOrOffline(listOf(line)) { road })
        assertEquals(listOf(line), OfflineRouter.roadOrOffline(listOf(line)) { null })
        assertEquals(listOf(road), OfflineRouter.roadOrOffline(listOf(road)) { throw AssertionError("not needed") })
    }

    @Test fun everyMphSignReadsAsPosted() {
        for (mph in 5..80 step 5) {
            val kmh = OverpassClient.parseMaxspeedKmh("$mph mph")!!
            assertEquals(mph.toLong(), Math.round(kmh * 0.621371))
        }
    }

    @Test fun aTinyTickStepDoesNotStopTheDash() {
        assertEquals(20.0, DashPack.tickStep(200.0, 20.0), 0.0)
        for (every in listOf(0.0001, 0.0, -1.0)) {
            assertTrue(200.0 / DashPack.tickStep(200.0, every) <= DashPack.MAX_TICKS)
        }
    }

    @Test fun anOldTemperatureIsNotShown() {
        val h = 3_600_000L
        assertTrue(tempIsCurrent(h, h + 30 * 60_000L))
        assertFalse(tempIsCurrent(h, 2 * h + 1))
        assertFalse(tempIsCurrent(h, h - 1))   // the clock was moved back
    }

    @Test fun theCrashMessageSaysWhereAndHowOldItIs() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale("es", "ES"))   // a comma as decimal separator broke links
            assertEquals("https://maps.google.com/?q=41.500000,2.100000 · 41.500000, 2.100000 (±8 m)", CrashPlace.text(41.5, 2.1, 8, china = false))
            assertEquals("https://uri.amap.com/marker?position=121.470000,31.230000&coordinate=wgs84 · 31.230000, 121.470000",
                CrashPlace.text(31.23, 121.47, null, china = true))
        } finally { Locale.setDefault(old) }
        assertNull(CrashPlace.ageMinutes(1_000L, 60_999L))
        assertEquals(1, CrashPlace.ageMinutes(0L, 60_000L))
        assertEquals(12, CrashPlace.ageMinutes(0L, 12 * 60_000L))
    }

    @Test fun engineVibrationIsToldApartFromMovement() {
        val s = StillStats()
        // 10 s stopped with the engine running: ±4 m/s² at 25 Hz, sampled at 50 Hz.
        for (i in 0..500) s.add(1_000L + i * 20L, if (i % 2 == 0) 4f else -4f, 2.5f)
        assertTrue(s.rawMs < 100)
        assertTrue(s.smoothMs > 8_000)
        s.reset()
        for (i in 0..500) s.add(1_000L + i * 20L, 0.2f, 2.5f)
        assertEquals(10_000L, s.rawMs)
    }

    @Test fun aStoppedLiveLinkIsKeptUntilTheServerConfirms() {
        val one = LiveEnds.add(null, "A", "t1")
        val two = LiveEnds.add(one, "B", "t2")
        assertEquals(listOf("A" to "t1", "B" to "t2"), LiveEnds.list(two))
        assertEquals(listOf("B" to "t2"), LiveEnds.list(LiveEnds.remove(two, "A")))
        assertEquals(2, LiveEnds.list(LiveEnds.add(two, "A", "t1")).size)
        assertTrue(LiveEnds.list("broken").isEmpty())
        assertEquals(15_000L, LiveEnds.waitMs(0))
        assertEquals(600_000L, LiveEnds.waitMs(10_000))
    }

    // ── full backup

    private fun zip(vararg f: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> f.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun inTemp(body: (File) -> Unit) {
        val d = java.nio.file.Files.createTempDirectory("rsbackup").toFile()
        try { body(d) } finally { d.deleteRecursively() }
    }

    private fun File.put(path: String, text: String) = File(this, path).run { parentFile!!.mkdirs(); writeText(text) }
    private fun File.text(path: String) = File(this, path).readText()

    @Test fun aCutBackupChangesNothing() = inTemp { d ->
        d.put("shared_prefs/a.xml", "mine")
        val noise = java.util.Random(1).let { r -> String(CharArray(20_000) { ('a' + r.nextInt(26)) }) }
        val whole = zip("shared_prefs/a.xml" to "backup", "files/b" to noise)
        assertTrue(runCatching { FullBackup.stage(ByteArrayInputStream(whole.copyOf(whole.size / 2)), d) }.isFailure)
        FullBackup.applyPending(d)
        assertEquals("mine", d.text("shared_prefs/a.xml"))
        assertEquals(listOf("shared_prefs"), d.list()!!.toList())
        assertTrue(runCatching { FullBackup.stage(ByteArrayInputStream(zip("other/x" to "1")), d) }.isFailure)
    }

    @Test fun aBackupGoesInWholeAndResumes() = inTemp { d ->
        d.put("shared_prefs/a.xml", "mine"); d.put("shared_prefs/a.xml.bak", "older")
        d.put("databases/t.db", "mine"); d.put("databases/t.db-wal", "journal of mine")
        val z = zip("shared_prefs/a.xml" to "backup", "files/sub/b" to "2", "databases/t.db" to "backup", "files/../../out" to "bad", "x/y" to "no")
        FullBackup.stage(ByteArrayInputStream(z), d)
        assertEquals("mine", d.text("shared_prefs/a.xml"))   // nothing until the restart
        assertFalse(File(d.parentFile, "out").exists())
        // The phone died after the first file: that one is in place and gone from the folder.
        File(d, "restore_new/files/sub/b").let { d.put("files/sub/b", it.readText()); it.delete() }
        FullBackup.applyPending(d)
        assertEquals(listOf("backup", "2", "backup"), listOf("shared_prefs/a.xml", "files/sub/b", "databases/t.db").map { d.text(it) })
        assertFalse(File(d, "shared_prefs/a.xml.bak").exists() || File(d, "databases/t.db-wal").exists() || File(d, "restore_new").exists())
        FullBackup.applyPending(d)   // nothing pending: nothing happens
    }

    // ── miles

    @Test fun shortDistancesAndLabelsInMiles() {
        assertEquals("850 m", FmtCore.short(850, false, Locale.US))
        assertEquals("1.2 km", FmtCore.short(1200, false, Locale.US))
        assertEquals("330 ft", FmtCore.short(100, true, Locale.US))
        assertEquals("0.7 mi", FmtCore.short(1200, true, Locale.US))
        for ((a, b) in listOf("km today" to "mi today", "max km/h" to "max mph", "maks. km/sa" to "maks. mph", "макс. км/ч" to "макс. mph", "км сегодня" to "mi сегодня")) {
            assertEquals(b, FmtCore.relabel(a, true))
            assertEquals(a, FmtCore.relabel(a, false))
        }
    }

    // ── what the watch is told

    @Test fun theWatchIsToldWhatBecameOfAMessage() {
        assertEquals("sent", GroupRideLogic.quickAnswer(200, null, null))
        assertEquals("offline", GroupRideLogic.quickAnswer(0, null, null))
        assertEquals("wait:13", GroupRideLogic.quickAnswer(429, "slow_down", 12_001L))
        assertEquals("nogroup", GroupRideLogic.quickAnswer(410, "ended", null))
        assertEquals("nogroup", GroupRideLogic.quickAnswer(404, "unknown_group", null))
        assertEquals("failed", GroupRideLogic.quickAnswer(500, null, null))
    }
}
