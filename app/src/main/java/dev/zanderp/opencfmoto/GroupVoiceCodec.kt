// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The messages of the group's voice (trial), shared with the iPhone app. No android.* here, so it runs in JVM tests.
 *
 * `[version=1][type][nonce: 8 random bytes of the turn + 4 of a counter][AES-256-GCM: content + 16 bytes tag]`, the first
 * two bytes authenticated. Content: START = the speaker's name (UTF-8); SOUND = Opus packets, each with its length in one
 * byte; END = nothing. The room's name and the key both come from the group's code, so phones need to agree on nothing else.
 */
object GroupVoiceCodec {
    const val START = 0
    const val SOUND = 1
    const val END = 2
    const val PRE_SKIP = 312
    private const val VERSION: Byte = 1
    private const val HEAD = 14
    private const val TAG_BITS = 128

    private fun derive(code: String, what: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec("ridescreen-voice-1".toByteArray(), "HmacSHA256"))
        doFinal("$code|$what".toByteArray())
    }

    /** [code]: the eight characters, without the dash. */
    fun room(code: String): String = derive(code, "room").joinToString("") { "%02x".format(it) }
    fun key(code: String): ByteArray = derive(code, "key")

    class Message(val type: Int, val turn: Long, val count: Int, val content: ByteArray)

    /** One turn of one speaker: its own random part, so a nonce is never used twice. */
    class Sealer(key: ByteArray, random: SecureRandom = SecureRandom()) {
        private val spec = SecretKeySpec(key, "AES")
        private val turn = ByteArray(8).also { random.nextBytes(it) }
        private var count = 0

        fun seal(type: Int, content: ByteArray): ByteArray {
            val head = ByteBuffer.allocate(HEAD).put(VERSION).put(type.toByte()).put(turn).putInt(count++).array()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(TAG_BITS, head, 2, 12))
            c.updateAAD(head, 0, 2)
            return head + c.doFinal(content)
        }
    }

    /** Null when it is not ours: another version, cut, or sealed with another group's key. */
    fun open(key: ByteArray, b: ByteArray): Message? {
        if (b.size < HEAD + TAG_BITS / 8 || b[0] != VERSION || b[1] !in 0..2) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, b, 2, 12))
            c.updateAAD(b, 0, 2)
            val head = ByteBuffer.wrap(b, 2, 12)
            Message(b[1].toInt(), head.long, head.int, c.doFinal(b, HEAD, b.size - HEAD))
        } catch (_: java.security.GeneralSecurityException) {
            null
        }
    }

    fun pack(packets: List<ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (p in packets) if (p.size in 1..255) { out.write(p.size); out.write(p) }
        return out.toByteArray()
    }

    fun unpack(b: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var at = 0
        while (at < b.size) {
            val n = b[at].toInt() and 0xFF
            if (n == 0 || at + 1 + n > b.size) break
            out.add(b.copyOfRange(at + 1, at + 1 + n))
            at += 1 + n
        }
        return out
    }

    /** The header an Opus decoder asks for: one channel, sound taken at 16 kHz. */
    fun opusHead(): ByteArray = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        .put("OpusHead".toByteArray()).put(1.toByte()).put(1.toByte())
        .putShort(PRE_SKIP.toShort()).putInt(16_000).putShort(0.toShort()).put(0.toByte()).array()
}
