// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class EncodedFrameTest {
    private val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0, 0, 0, 1, 0x68)
    private val idr = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3)

    private fun fromBuffer(prefix: ByteArray?, frame: ByteArray, offset: Int = 0): ByteArray {
        val raw = ByteArray(offset) + frame
        val buf = ByteBuffer.wrap(raw)
        buf.position(offset); buf.limit(offset + frame.size)
        return EncodedFrame.assemble(prefix, frame.size) { dst, off -> buf.get(dst, off, frame.size) }
    }

    @Test fun keyframeGetsTheConfigInFront() {
        assertArrayEquals(sps + idr, fromBuffer(sps, idr))
    }

    @Test fun frameWithoutConfigIsCopiedAsIs() {
        assertArrayEquals(idr, fromBuffer(null, idr))
    }

    @Test fun respectsTheBufferOffset() {
        assertArrayEquals(sps + idr, fromBuffer(sps, idr, offset = 5))
    }

    @Test fun resultHasExactlyTheRightSize() {
        val out = EncodedFrame.assemble(sps, 1000) { _, _ -> }
        assertEquals(sps.size + 1000, out.size)
    }

    @Test fun emptyPrefixIsFine() {
        assertArrayEquals(idr, fromBuffer(ByteArray(0), idr))
    }
}
