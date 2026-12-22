// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

/**
 * Builds the access unit the bike receives from one encoder output buffer, in a single allocation:
 * the SPS/PPS first when there is one (keyframes only), then the frame itself.
 * Before, a keyframe cost two arrays (the frame, then `config + frame`).
 * Pure Kotlin: [copyFrame] fills `size` bytes at the given offset (MediaCodec's ByteBuffer in the app).
 */
object EncodedFrame {
    inline fun assemble(prefix: ByteArray?, size: Int, copyFrame: (dst: ByteArray, offset: Int) -> Unit): ByteArray {
        val pre = prefix?.size ?: 0
        val out = ByteArray(pre + size)
        if (prefix != null) System.arraycopy(prefix, 0, out, 0, pre)
        copyFrame(out, pre)
        return out
    }
}
