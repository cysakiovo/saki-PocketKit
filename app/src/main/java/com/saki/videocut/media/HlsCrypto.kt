package com.saki.videocut.media

import com.saki.videocut.extract.ExtractException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * HLS AES-128 解密。
 *
 * HLS 规范（RFC 8216）里 AES-128 明文先按 PKCS#7 填充再做 CBC 加密；
 * 在 Java/JCE 里 CBC 的 PKCS#7 对应的算法名就是 `AES/CBC/PKCS5Padding`（块长 16 字节时二者等价）。
 * 之前用的 `AES/CBC/NoPadding` 不会去掉尾部填充，解密后的分片会多出 1~16 个填充字节，
 * 拼出来的 TS/fMP4 尾部带垃圾数据，部分分片甚至无法解析。
 */
object HlsCrypto {

    /**
     * 解密一个 AES-128-CBC 分片，去掉 PKCS#7 填充。
     *
     * 去填充失败（密钥/IV 不匹配、分片被截断、发送方没用 PKCS#7 填充）时抛
     * [ExtractException]，消息里明确写出「去填充校验不通过」，避免把坏数据当成明文写进工作目录。
     */
    fun decryptAes128Cbc(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        if (key.size != 16) {
            throw ExtractException("HLS AES-128 密钥长度错误：" + key.size + " 字节（应为 16 字节）")
        }
        if (iv.size != 16) {
            throw ExtractException("HLS AES-128 IV 长度错误：" + iv.size + " 字节（应为 16 字节）")
        }
        if (data.isEmpty() || data.size % 16 != 0) {
            throw ExtractException("HLS AES-128 分片长度不是 16 字节的倍数：" + data.size + " 字节")
        }
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(data)
        } catch (e: BadPaddingException) {
            // 明确区分「去填充失败」与其他解密错误，方便定位是密钥/IV/分片数据的问题
            throw ExtractException(
                "HLS 分片 AES-128 解密失败：PKCS#7 去填充校验不通过" +
                    "（密钥或 IV 不匹配、分片被截断，或发送方未使用 PKCS#7 填充）"
            )
        } catch (e: IllegalBlockSizeException) {
            throw ExtractException("HLS 分片 AES-128 解密失败：密文长度不合法（" + (e.message ?: "未知长度") + "）")
        } catch (e: Exception) {
            throw ExtractException("HLS 分片 AES-128 解密失败：" + (e.message ?: e.javaClass.simpleName))
        }
    }
}
