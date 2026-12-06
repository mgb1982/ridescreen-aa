package dev.zanderp.opencfmoto

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("DEPRECATION")
class MemWatchTest {
    @Test fun readableLine() {
        assertEquals("mem java 41/256 MB · native 63 MB", MemWatch.format(41L shl 20, 256L shl 20, 63L shl 20))
    }

    @Test fun cachesGoOnRealWarningsOnly() {
        assertFalse(MemWatch.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertTrue(MemWatch.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(MemWatch.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertFalse(MemWatch.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))   // just "screen went away"
        assertTrue(MemWatch.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertTrue(MemWatch.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test fun levelNames() {
        assertEquals("RUNNING_CRITICAL", MemWatch.levelName(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals("level 3", MemWatch.levelName(3))
    }
}
