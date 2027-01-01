package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PkeUnlockTest {
    @Test fun `unlock when connecting leaves an open bike alone`() {
        assertFalse(PkeUnlock.unlockNeeded(locked = false, rpmRunning = false, voltageRunning = false))
        assertFalse(PkeUnlock.unlockNeeded(locked = true, rpmRunning = true, voltageRunning = false))
        assertFalse(PkeUnlock.unlockNeeded(locked = null, rpmRunning = false, voltageRunning = true))
        // Locked, or nothing known: as before. A voltage read minutes ago does not outweigh the box.
        assertTrue(PkeUnlock.unlockNeeded(locked = true, rpmRunning = false, voltageRunning = true))
        assertTrue(PkeUnlock.unlockNeeded(locked = null, rpmRunning = false, voltageRunning = false))
    }

    @Test
    fun mcuIdMustBeExactlyOneHexEncodedAesBlock() {
        assertTrue(PkeUnlock.isValidMcuId("0123456789ABCDEF0123456789ABCDEF"))
        assertTrue(PkeUnlock.isValidMcuId("abcdef0123456789abcdef0123456789"))
        assertFalse(PkeUnlock.isValidMcuId("A1B2"))
        assertFalse(PkeUnlock.isValidMcuId("0123456789ABCDEF0123456789ABCDE"))
        assertFalse(PkeUnlock.isValidMcuId("0123456789ABCDEF0123456789ABCDEFG"))
        assertFalse(PkeUnlock.isValidMcuId("0123456789ABCDEF0123456789ABCDEG"))
    }

    @Test
    fun deriveRejectsMalformedMcuIdBeforeAes() {
        assertEquals(
            PkeUnlock.Derived.BadMcuId,
            PkeUnlock.derive("123456789012345", "A1B2", byteArrayOf(1, 2, 3, 4))
        )
    }

    @Test
    fun mcuIdExtractedFromInfoQrText() {
        val id = "A1B2C3D4E5F60718293A4B5C6D7E8F90"
        // A key named mcuid/McuID wins, as a URL param, JSON field or key:value line.
        assertEquals(id, PkeUnlock.mcuIdFromQr("https://x/y?sn=abc&McuID=$id&color=black"))
        assertEquals(id, PkeUnlock.mcuIdFromQr("{\"vin\":\"XXX\",\"mcuid\":\"$id\"}"))
        assertEquals(id, PkeUnlock.mcuIdFromQr("model:125X\nMcuId: $id\ncolor:black"))
        // No key, but a single 32-hex run in the text: take it.
        assertEquals(id, PkeUnlock.mcuIdFromQr("$id"))
        assertEquals(id, PkeUnlock.mcuIdFromQr("random preamble $id trailing"))
        // The real Zontes 125X information QR: 10 ';'-separated positional fields, no key names,
        // the McuID the only 32-hex field (shape confirmed from Manel's bike, 28 Oct 2026).
        assertEquals(id, PkeUnlock.mcuIdFromQr("1A2;B3C;0123456789ABCDE;AABBCCDD;11223344;;;$id;;99887766"))
        // Lower case is normalised up.
        assertEquals(id, PkeUnlock.mcuIdFromQr("mcuid=${id.lowercase()}"))
        // Nothing usable.
        assertNull(PkeUnlock.mcuIdFromQr("no hex here at all"))
        assertNull(PkeUnlock.mcuIdFromQr("sn=0501234567890123"))
        // Several unkeyed 32-hex runs are ambiguous, so give up rather than guess.
        assertNull(PkeUnlock.mcuIdFromQr("$id and also 00112233445566778899AABBCCDDEEFF"))
        // A 40-hex token must not yield a 32-char slice of it.
        assertNull(PkeUnlock.mcuIdFromQr("hash=A1B2C3D4E5F60718293A4B5C6D7E8F9000112233"))
    }

    @Test
    fun controlFrameUsesTheExpectedActionCode() {
        val frame = PkeUnlock.frame("123456789012345", PkeUnlock.Action.UNLOCK, "00112233445566778899AABBCCDDEEFF")
        assertEquals("*BT,123456789012345,10,001,2,00112233445566778899AABBCCDDEEFF#", String(frame, Charsets.US_ASCII))
    }

    @Test
    fun readBackFlagsOnlyALockOrUnlockThatEndedTheOtherWayRound() {
        fun r(a: PkeUnlock.Action, after: Boolean?) = PkeUnlock.Result(true, null, a, after)
        assertTrue(r(PkeUnlock.Action.LOCK, false).mismatch)
        assertTrue(r(PkeUnlock.Action.UNLOCK, true).mismatch)
        assertFalse(r(PkeUnlock.Action.LOCK, true).mismatch)
        assertFalse(r(PkeUnlock.Action.UNLOCK, false).mismatch)
        assertFalse(r(PkeUnlock.Action.LOCK, null).mismatch)
        assertFalse(r(PkeUnlock.Action.CUSHION, true).mismatch)
        assertFalse(PkeUnlock.Result(false, PkeUnlock.Failure.NOT_FOUND).mismatch)
    }

    @Test
    fun stateReadBackParsesTheBoxReplyFromTheCase() {
        assertEquals(false, PkeBattery.lockedFrom("*AT,…4404,10,001,7,2#"))
        assertEquals(true, PkeBattery.lockedFrom("*AT,…4404,10,001,7,1#"))
        assertNull(PkeBattery.lockedFrom("*AT,…4404,10,001,1,1#"))
    }

    @Test fun pkeCodeFromBikeInfoQr() {
        val qr = "125;010;123456789012345;0A1B2C3D;4E5F6A7B;;;00112233445566778899AABBCCDDEEFF;;8C9D0E1F"
        assertEquals("123456789012345", PkeUnlock.pkeCodeFromQr(qr))
        assertEquals("00112233445566778899AABBCCDDEEFF", PkeUnlock.mcuIdFromQr(qr))
        assertNull(PkeUnlock.pkeCodeFromQr("125;010;12345"))
    }

    @Test
    fun btPasswordChangesOnlyTheKeyAndZeroIsNeutral() {
        val code = "123456789012345"; val mcu = "00112233445566778899AABBCCDDEEFF"; val ch = byteArrayOf(1, 2, 3, 4)
        val mcuBytes = mcu.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        val plain = hex(PkeUnlock.cipherBytes(code, mcuBytes, ch))
        val zero = hex(PkeUnlock.cipherBytes(code, mcuBytes, ch, "000000"))
        val pwd = hex(PkeUnlock.cipherBytes(code, mcuBytes, ch, "482913"))
        assertEquals(plain, zero)
        assertNotEquals(plain, pwd)
        // Reference from the official app's a()/j(): AES(TAYO, mcu), [12..15]^=challenge, [0..2]^=48 29 13.
        assertEquals(referenceCipher(code, mcu, ch, byteArrayOf(0x48, 0x29, 0x13)), pwd)
        assertEquals(referenceCipher(code, mcu, ch, byteArrayOf(0, 0, 0)), plain)
        assertTrue(PkeUnlock.isValidBtPassword("")); assertTrue(PkeUnlock.isValidBtPassword("12ab56"))
        assertFalse(PkeUnlock.isValidBtPassword("12345")); assertFalse(PkeUnlock.isValidBtPassword("12345g"))
    }

    private fun referenceCipher(code: String, mcuHex: String, ch: ByteArray, pwd: ByteArray): String {
        fun aes(k: ByteArray, b: ByteArray) = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding").run {
            init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(k, "AES")); doFinal(b)
        }
        val k = aes("TAYOBTa1YCWc2gTS".toByteArray(), mcuHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        for (i in 0 until 4) k[12 + i] = (k[12 + i].toInt() xor ch[i].toInt()).toByte()
        for (i in 0 until 3) k[i] = (k[i].toInt() xor pwd[i].toInt()).toByte()
        return aes(k, code.toByteArray() + 0).joinToString("") { "%02x".format(it) }
    }
}
