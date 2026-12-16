package dev.zanderp.opencfmoto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GroupVoiceCodecTest {
    private val code = "K7QM3WXD"
    private val key = GroupVoiceCodec.key(code)

    /** The figures both apps have to get from the same code (worked out apart, in Python). */
    @Test fun roomAndKeyComeFromTheCode() {
        assertEquals("5f9e961ddea505410a17aaaf4af1c3a85830b059fa1ee4142acf17db2f65bc41", GroupVoiceCodec.room(code))
        assertEquals("3ed2a5e15e4b2b7bb91490105645277b30044e626488b3369377d737afc6618b", key.joinToString("") { "%02x".format(it) })
    }

    @Test fun aMessageOpensOnlyWithItsGroupsKeyAndUntouched() {
        val s = GroupVoiceCodec.Sealer(key)
        val a = s.seal(GroupVoiceCodec.START, "Núria".toByteArray())
        val b = s.seal(GroupVoiceCodec.END, ByteArray(0))
        val m = GroupVoiceCodec.open(key, a)!!
        assertEquals(GroupVoiceCodec.START, m.type)
        assertEquals("Núria", String(m.content))
        assertEquals(0, m.count)
        val e = GroupVoiceCodec.open(key, b)!!
        assertEquals(m.turn, e.turn)
        assertEquals(1, e.count)
        assertFalse(a.copyOfRange(2, 14).contentEquals(b.copyOfRange(2, 14)))
        assertNull(GroupVoiceCodec.open(GroupVoiceCodec.key("K7QM3WXE"), a))
        assertNull(GroupVoiceCodec.open(key, a.clone().also { it[1] = 2 }))
        assertNull(GroupVoiceCodec.open(key, ByteArray(5)))
    }

    @Test fun packetsComeBackAsTheyWent() {
        val p = listOf(byteArrayOf(1, 2, 3), ByteArray(255) { it.toByte() }, byteArrayOf(9))
        val u = GroupVoiceCodec.unpack(GroupVoiceCodec.pack(p))
        assertEquals(3, u.size)
        for (i in p.indices) assertArrayEquals(p[i], u[i])
        assertEquals(1, GroupVoiceCodec.unpack(byteArrayOf(1, 7, 40, 1)).size)   // cut short: what is whole
    }
}
