package com.saki.videocut.media

import com.saki.videocut.extract.ExtractException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-128/PKCS#7 去填充单测：用 JCE 真实加密构造密文，验证解密后的数据逐字节一致。
 * 纯 JVM，不触碰 Android。
 */
class HlsCryptoTest {

    private val key = ByteArray(16) { (0x11 + it).toByte() }
    private val iv = ByteArray(16) { (0x42 + it).toByte() }

    private fun encrypt(plain: ByteArray, transformation: String): ByteArray {
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    @Test
    fun decryptsRealPkcs7PaddedCiphertext() {
        // 模拟真实分片：长度不是 16 的倍数，必须有 1~16 字节 PKCS#7 填充
        val plain = ByteArray(1031) { (it * 31 + 7).toByte() }
        val cipherText = encrypt(plain, "AES/CBC/PKCS5Padding")
        assertEquals(0, cipherText.size % 16)
        assertTrue("密文应比明文长（含填充）", cipherText.size > plain.size)
        assertArrayEquals(plain, HlsCrypto.decryptAes128Cbc(cipherText, key, iv))
    }

    @Test
    fun decryptsBlockAlignedPlaintextWithFullPaddingBlock() {
        // 明文恰好 16 字节的倍数时，PKCS#7 会追加整整一块 16 字节填充，不能少读
        val plain = ByteArray(32) { (it + 1).toByte() }
        val cipherText = encrypt(plain, "AES/CBC/PKCS5Padding")
        assertEquals(48, cipherText.size)
        assertArrayEquals(plain, HlsCrypto.decryptAes128Cbc(cipherText, key, iv))
    }

    @Test
    fun unpaddedCiphertextThrowsClearPaddingError() {
        // 用 NoPadding 加密出「没有 PKCS#7 填充」的密文：最后一块最后一个字节是 0x41（非法填充长度），
        // 解密必须报明确的去填充错误，而不是把 16 字节垃圾当明文写进分片。
        val plain = ByteArray(32) { 0x41 }
        val cipherText = encrypt(plain, "AES/CBC/NoPadding")
        val e = assertThrows(ExtractException::class.java) {
            HlsCrypto.decryptAes128Cbc(cipherText, key, iv)
        }
        assertTrue(e.message.orEmpty().contains("去填充"))
    }

    @Test
    fun ciphertextNotBlockAlignedIsRejected() {
        val e = assertThrows(ExtractException::class.java) {
            HlsCrypto.decryptAes128Cbc(ByteArray(17), key, iv)
        }
        assertTrue(e.message.orEmpty().contains("16"))
    }

    @Test
    fun invalidKeyOrIvLengthIsRejected() {
        val e1 = assertThrows(ExtractException::class.java) {
            HlsCrypto.decryptAes128Cbc(ByteArray(16), ByteArray(15), iv)
        }
        assertTrue(e1.message.orEmpty().contains("密钥长度"))

        val e2 = assertThrows(ExtractException::class.java) {
            HlsCrypto.decryptAes128Cbc(ByteArray(16), key, ByteArray(8))
        }
        assertTrue(e2.message.orEmpty().contains("IV 长度"))
    }
}
