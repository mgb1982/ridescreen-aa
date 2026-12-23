// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PlayBuildTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `other copy notice shows once a week`() {
        val day = 24L * 60 * 60 * 1000
        assertTrue(OtherCopy.due(100 * day, 0))
        assertFalse(OtherCopy.due(100 * day, 98 * day))
        assertTrue(OtherCopy.due(100 * day, 93 * day))
        assertTrue("clock moved back", OtherCopy.due(50 * day, 98 * day))
    }

    /** A backup made by the GitHub build goes into the empty data folder of the Play build (another package name). */
    @Test fun `backup restores into the folder of another package`() {
        val zip = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { z ->
                for ((n, v) in listOf("manifest.json" to "{}", "shared_prefs/bikes.xml" to "<map/>", "files/trips/a.json" to "{\"a\":1}", "databases/pois.db" to "db")) {
                    z.putNextEntry(ZipEntry(n)); z.write(v.toByteArray()); z.closeEntry()
                }
            }
        }.toByteArray()
        val data = tmp.newFolder("io.github.mgb1982.ridescreen")
        assertEquals(3, FullBackup.stage(zip.inputStream(), data))
        FullBackup.applyPending(data)
        assertEquals("<map/>", File(data, "shared_prefs/bikes.xml").readText())
        assertEquals("{\"a\":1}", File(data, "files/trips/a.json").readText())
        assertEquals("db", File(data, "databases/pois.db").readText())
        assertFalse(File(data, "restore_new").exists())
    }
}
