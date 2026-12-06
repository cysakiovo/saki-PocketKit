package com.saki.videocut.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 凭据加解密：SESSDATA 落盘前加密、读取时解密。
 *
 * 约定（实现必须满足）：
 *  - 任何失败（Keystore 不可用、密钥丢失、密文损坏、格式不对）都返回 null，绝不抛异常、绝不崩；
 *  - 只用 javax.crypto + AndroidKeyStore，不引入任何额外依赖；
 *  - 存的是密文，绝不把明文写回存储。
 */
interface SecretCipher {

    /** 加密明文；Keystore 不可用等任何失败返回 null（调用方据此不落盘） */
    fun encrypt(plain: String): String?

    /** 解密；Keystore 不可用、密钥不匹配、密文损坏等任何失败返回 null（调用方按未登录处理） */
    fun decrypt(stored: String): String?
}

/**
 * 密文落盘格式：`v1:<IV 十六进制>:<密文+认证标签 十六进制>`。
 *
 * 纯 Kotlin、不碰 Android API，JVM 单测可以直接覆盖；格式不对一律返回 null。
 */
internal object SecretCipherCodec {

    const val PREFIX = "v1:"

    /** AES/GCM 在 AndroidKeyStore 下固定给 12 字节 IV */
    const val IV_BYTES = 12

    private const val HEX = "0123456789abcdef"

    fun seal(iv: ByteArray, body: ByteArray): String = PREFIX + toHex(iv) + ":" + toHex(body)

    /** 解析出 (IV, 密文)；前缀不对、缺分隔符、十六进制非法、IV 长度不对都返回 null */
    fun open(stored: String): Pair<ByteArray, ByteArray>? {
        if (!stored.startsWith(PREFIX)) return null
        val rest = stored.substring(PREFIX.length)
        val sep = rest.indexOf(':')
        if (sep <= 0) return null
        val iv = fromHex(rest.substring(0, sep)) ?: return null
        val body = fromHex(rest.substring(sep + 1)) ?: return null
        if (iv.size != IV_BYTES || body.isEmpty()) return null
        return iv to body
    }

    fun isSealed(stored: String): Boolean = stored.startsWith(PREFIX)

    private fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4])
            out.append(HEX[v and 0x0F])
        }
        return out.toString()
    }

    private fun fromHex(text: String): ByteArray? {
        if (text.isEmpty() || text.length % 2 != 0) return null
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            val hi = digit(text[i * 2])
            val lo = digit(text[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun digit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}

/**
 * AndroidKeyStore + AES/GCM/NoPadding 实现：密钥生成后留在系统密钥库里，导出不了，
 * 只能在本机本应用内加解密；密文被备份或拷走也解不开。
 *
 * 所有异常（Provider 缺失、设备不支持、密钥被系统吊销、认证标签不匹配……）都吞掉返回 null。
 */
class KeystoreSecretCipher : SecretCipher {

    override fun encrypt(plain: String): String? {
        if (plain.isEmpty()) return null
        return try {
            val key = obtainKey(createIfMissing = true) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            SecretCipherCodec.seal(cipher.iv, body)
        } catch (t: Throwable) {
            // Keystore 不可用 / 硬件不支持 / 系统异常：一律当作加密失败，绝不让应用崩
            null
        }
    }

    override fun decrypt(stored: String): String? {
        return try {
            val (iv, body) = SecretCipherCodec.open(stored) ?: return null
            // 解密时绝不新建密钥：没有就是没有，生成一把新的只会把旧密文永远判死
            val key = obtainKey(createIfMissing = false) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        } catch (t: Throwable) {
            // 密钥丢失 / 密文被改 / Keystore 异常：按解不开处理
            null
        }
    }

    private fun obtainKey(createIfMissing: Boolean): SecretKey? {
        return try {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE)
            store.load(null)
            val existing = (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            if (existing != null || !createIfMissing) return existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(KEY_BITS)
                    .build()
            )
            generator.generateKey()
        } catch (t: Throwable) {
            null
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "saki_videocut_sessdata"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val KEY_BITS = 256
    }
}
