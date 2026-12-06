package com.saki.videocut.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SecretCipherCodecTest {

    private val iv = byteArrayOf(
        0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
        0x88.toByte(), 0x99.toByte(), 0xAA.toByte(), 0xBB.toByte()
    )
    private val body = byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte(), 0x10)

    @Test
    fun sealThenOpenRecoversIvAndBody() {
        val stored = SecretCipherCodec.seal(iv, body)
        val opened = SecretCipherCodec.open(stored)
        assertNotNull(opened)
        assertArrayEquals(iv, opened!!.first)
        assertArrayEquals(body, opened.second)
    }

    @Test
    fun sealedFormHasVersionPrefixAndHidesPlaintext() {
        val plain = "SESSDATA-PLAINTEXT"
        val stored = SecretCipherCodec.seal(iv, plain.toByteArray(Charsets.UTF_8))
        assertTrue(SecretCipherCodec.isSealed(stored))
        assertTrue(stored.startsWith(SecretCipherCodec.PREFIX))
        assertFalse(stored.contains(plain))
    }

    @Test
    fun openRejectsBadPrefix() {
        assertNull(SecretCipherCodec.open("v2:00112233445566778899aabb:0011"))
        assertNull(SecretCipherCodec.open("00112233445566778899aabb:0011"))
        assertNull(SecretCipherCodec.open(""))
    }

    @Test
    fun openRejectsMissingSeparatorOrEmptyIv() {
        assertNull(SecretCipherCodec.open("v1:00112233445566778899aabb"))
        assertNull(SecretCipherCodec.open("v1::0011"))
        assertNull(SecretCipherCodec.open("v1:"))
    }

    @Test
    fun openRejectsInvalidHex() {
        // 偶数长度但含非法字符
        assertNull(SecretCipherCodec.open("v1:0011223344556677889900zz:0011"))
        // 奇数长度
        assertNull(SecretCipherCodec.open("v1:00112233445566778899aabb0:0011"))
    }

    @Test
    fun openRejectsWrongIvLength() {
        assertNull(SecretCipherCodec.open("v1:00112233:0011"))
    }

    @Test
    fun openRejectsEmptyBody() {
        assertNull(SecretCipherCodec.open("v1:00112233445566778899aabb:"))
    }

    @Test
    fun openAcceptsUppercaseHex() {
        val opened = SecretCipherCodec.open("v1:00112233445566778899AABB:AABB")
        assertNotNull(opened)
        assertArrayEquals(iv, opened!!.first)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0xBB.toByte()), opened.second)
    }

    @Test
    fun aesGcmRoundTripThroughCodec() {
        val key = SecretKeySpec(ByteArray(16) { (it + 1).toByte() }, "AES")
        val plain = "bili_sessdata_abc123"
        val enc = Cipher.getInstance("AES/GCM/NoPadding")
        enc.init(Cipher.ENCRYPT_MODE, key)
        val stored = SecretCipherCodec.seal(enc.iv, enc.doFinal(plain.toByteArray(Charsets.UTF_8)))
        assertFalse(stored.contains(plain))

        val opened = SecretCipherCodec.open(stored)!!
        val dec = Cipher.getInstance("AES/GCM/NoPadding")
        dec.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, opened.first))
        assertEquals(plain, String(dec.doFinal(opened.second), Charsets.UTF_8))
    }

    @Test
    fun keystoreCipherReturnsNullInsteadOfCrashingOnJvm() {
        val cipher = KeystoreSecretCipher()
        assertNull(cipher.encrypt("x"))
        assertNull(cipher.encrypt(""))
        assertNull(cipher.decrypt("v1:00112233445566778899aabb:0011"))
        assertNull(cipher.decrypt("not-sealed"))
    }
}
