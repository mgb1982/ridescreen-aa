package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.aa.AaReceiver
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PxcFrameCapTest {
    private fun header(cmd: Int, totalLen: Int, magic: Int = cmd xor totalLen): ByteArray =
        ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, cmd).putInt(4, totalLen).putInt(8, magic).array()

    private fun readOrError(bytes: ByteArray): Result<PxcFrame?> =
        runCatching { PxcFrame.read(ByteArrayInputStream(bytes)) }

    @Test
    fun hostileHugeLengthIsRejectedWithoutAllocating() {
        val r = readOrError(header(32, 2_000_000_000))
        val e = r.exceptionOrNull()
        assertTrue("expected IllegalStateException, got $e", e is IllegalStateException)
    }

    @Test
    fun negativeAndTooSmallLengthsAreRejected() {
        for (len in listOf(Int.MIN_VALUE, -1, 0, 15)) {
            val e = readOrError(header(32, len)).exceptionOrNull()
            assertTrue("len=$len -> $e", e is IllegalStateException)
        }
    }

    @Test
    fun lengthJustOverTheCapIsRejectedAndTheCapItselfIsAccepted() {
        assertTrue(readOrError(header(1, PxcFrame.MAX_FRAME_LEN + 1)).exceptionOrNull() is IllegalStateException)
        // Exactly the cap: header is fine, the body is simply short -> "short payload", not "bad length".
        val e = readOrError(header(1, PxcFrame.MAX_FRAME_LEN)).exceptionOrNull()
        assertTrue(e is IllegalStateException && e.message!!.startsWith("short payload"))
    }

    @Test
    fun headerOnlyFrameAndNormalFrameStillWork() {
        val empty = readOrError(header(0x70000011, 16)).getOrThrow()
        assertNotNull(empty)
        assertEquals(0, empty!!.payload.size)

        val body = "{\"a\":1}".toByteArray()
        val out = java.io.ByteArrayOutputStream()
        PxcFrame(PxcFrame.CMD_MDNS_RESPOND, body).write(out)
        val back = PxcFrame.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(PxcFrame.CMD_MDNS_RESPOND, back!!.cmd)
        assertArrayEquals(body, back.payload)
    }

    @Test
    fun eofStillReturnsNull() {
        assertNull(PxcFrame.read(ByteArrayInputStream(ByteArray(0))))
    }

    // ---- AaReceiver.bindWithRetry (port 5288 retry) ----

    @Test
    fun bindRetriesThenSucceeds() {
        var tries = 0
        val waits = mutableListOf<Long>()
        val real = ServerSocket(0)
        try {
            val got = AaReceiver.bindWithRetry(
                open = { if (++tries < 3) throw IOException("Address already in use") else real },
                attempts = 4, waitMs = 100, sleep = { waits += it },
            )
            assertEquals(real, got)
            assertEquals(3, tries)
            assertEquals(listOf(100L, 200L), waits)
        } finally { real.close() }
    }

    @Test
    fun bindGivesUpAfterTheLastAttempt() {
        var tries = 0
        val failures = mutableListOf<Int>()
        val waits = mutableListOf<Long>()
        val got = AaReceiver.bindWithRetry(
            open = { tries++; throw IOException("busy") },
            attempts = 4, waitMs = 10, sleep = { waits += it },
            onFail = { n, _ -> failures += n },
        )
        assertNull(got)
        assertEquals(4, tries)
        assertEquals(listOf(1, 2, 3, 4), failures)
        assertEquals(3, waits.size)   // no wait after the final failure
    }

    @Test
    fun bindStopsWhenInterrupted() {
        var tries = 0
        val got = AaReceiver.bindWithRetry(
            open = { tries++; throw IOException("busy") },
            attempts = 4, sleep = { throw InterruptedException() },
        )
        assertNull(got)
        assertEquals(1, tries)
        Thread.interrupted() // clear the flag we re-set
    }
}
