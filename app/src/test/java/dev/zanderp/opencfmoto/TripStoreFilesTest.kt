// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Rides must never be lost, wherever the process dies or the disk fails (audit of 22 Dec 2026). Real files. */
class TripStoreFilesTest {
    /** Only a folder: made without running Android's constructor, which does not exist on the JVM. */
    private class Folder : ContextWrapper(null) {
        lateinit var root: File
        override fun getFilesDir(): File = root
        override fun getApplicationContext(): Context = this
    }

    private lateinit var ctx: Folder
    private lateinit var root: File

    private fun forget() = TripStore::class.java.getDeclaredField("summaryCache").apply { isAccessible = true }.set(TripStore, null)

    @Before fun setUp() {
        root = Files.createTempDirectory("trips").toFile()
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
        ctx = (unsafe.allocateInstance(Folder::class.java) as Folder).also { it.root = root }
        forget()
    }

    @After fun tearDown() { TripStore.failWriting = null; forget(); root.deleteRecursively() }

    private fun trip(id: Long) = Trip(
        id = id.toString(), start = id, end = id + 60_000, distanceMeters = 5_000.0, movingTimeMs = 60_000, maxSpeedMs = 20f,
        points = listOf(TrackPoint(41.0, 2.0, id, 10f), TrackPoint(41.01, 2.0, id + 60_000, 12f)),
    )

    private fun shown() = TripStore.summaries(ctx).map { it.id }.toSet()

    @Test fun theCopyOfARideOutlivesTheNextLegAndGoesOnlyWithItsOwn() {
        TripStore.writeCheckpoint(ctx, trip(1_000))
        TripStore.clearCheckpoint(ctx, "999")
        assertEquals("another ride's clean-up", "1000", TripStore.leftCheckpoint(ctx)?.id)
        assertNotNull("looking does not delete it", TripStore.leftCheckpoint(ctx))
        TripStore.writeCheckpoint(ctx, trip(2_000))
        TripStore.clearCheckpoint(ctx, "1000")
        assertEquals("the next leg's copy stays", "2000", TripStore.leftCheckpoint(ctx)?.id)
        TripStore.clearCheckpoint(ctx, "2000")
        assertNull(TripStore.leftCheckpoint(ctx))
    }

    @Test fun aFailedMergeHidesNothing() {
        TripStore.save(ctx, trip(1_000)); TripStore.save(ctx, trip(2_000_000))
        TripStore.failWriting = { it.name.startsWith("merge-") }   // a full disk
        assertNull(TripStore.merge(ctx, listOf("1000", "2000000")))
        assertEquals(setOf("1000", "2000000"), shown())
        forget()
        assertEquals("also after a restart", setOf("1000", "2000000"), shown())
    }

    @Test fun mergeAndUndoKeepEveryRide() {
        TripStore.save(ctx, trip(1_000)); TripStore.save(ctx, trip(2_000_000))
        val m = TripStore.merge(ctx, listOf("1000", "2000000"))!!
        assertEquals(setOf(m.id), shown())
        assertEquals(4, TripStore.get(ctx, m.id)!!.points.size)
        assertTrue(TripStore.unmerge(ctx, m.id))
        assertEquals(setOf("1000", "2000000"), shown())
        val again = TripStore.merge(ctx, listOf("1000", "2000000"))!!
        TripStore.delete(ctx, again.id)
        assertEquals("deleting the merged ride brings the originals back", setOf("1000", "2000000"), shown())
        assertFalse(File(root, "trips").listFiles()!!.any { it.name.endsWith(".tmp") })
    }

    @Test fun aHalfWrittenFileNeverReplacesARide() {
        TripStore.save(ctx, trip(1_000))
        File(root, "trips/1000.json.tmp").writeText("{\"id\":\"1000\",\"poi")   // the process died here
        forget()
        assertEquals(setOf("1000"), shown())
        assertEquals(2, TripStore.get(ctx, "1000")!!.points.size)
    }
}
