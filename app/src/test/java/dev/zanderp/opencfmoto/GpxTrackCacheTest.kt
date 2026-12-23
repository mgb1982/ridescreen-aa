// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Test
import java.io.File

class GpxTrackCacheTest {
    private val gpx = """<gpx><trk><trkseg><trkpt lat="40.0" lon="-3.0"/><trkpt lat="40.1" lon="-3.0"/></trkseg></trk></gpx>"""

    @Test fun theSameFileIsParsedOnce() {
        val f = File.createTempFile("trk", ".gpx").apply { writeText(gpx); deleteOnExit() }
        val a = GpxTrackCache.get(f)
        assertSame(a, GpxTrackCache.get(f))
        // A different size is a different file: parsed again.
        f.writeText(gpx.replace("40.1", "40.15"))
        f.setLastModified(f.lastModified() + 5_000)
        assertNotSame(a, GpxTrackCache.get(f))
    }
}
