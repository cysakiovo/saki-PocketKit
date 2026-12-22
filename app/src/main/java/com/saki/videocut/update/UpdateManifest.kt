package com.saki.videocut.update

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap

/**
 * 更新清单（schema 2）的固定信任锚与验签实现。
 *
 * 外层 JSON 至少包含 `schema` / `keyId` / `payload` / `sig`：
 * - `payload` 是原始 JSON 字符串（内含 versionCode / versionName / assetName /
 *   sha256 / size / changelog / force）；
 * - `sig` 是对 `payload` 字符串 UTF-8 原始字节做的 ECDSA P-256 SHA-256 DER 签名
 *   （Base64），**不做 JSON canonicalization**；
 * - 新客户端验签后只信任 payload；顶层 versionCode/versionName/apkUrl/sha256/size/
 *   changelog/force 只给 <= 2.1.2 旧客户端解析。
 *
 * 生产公钥固定为 [PUBLIC_KEY_PEM]（keyId = [KEY_ID]），私钥不在仓库；测试通过
 * [UpdateManager.parseVersionJsonWithKeys] 注入临时测试密钥，不接触生产私钥。
 */
internal object UpdateManifest {
    const val SCHEMA = 2
    const val KEY_ID = "pocketkit-2026-12"

    /** 生产清单验签公钥（P-256）；与 tools/update_manifest.py 内置公钥一致。 */
    const val PUBLIC_KEY_PEM = """-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEiou0UBvJq8Qq0S0tEmwU6SLkhf6G
XERNMFK8IOZTIDT2twlwtkiEEGNuaWdOk+fXoqJEcfez7gszA7WCT8nzbQ==
-----END PUBLIC KEY-----"""

    /** 生产只信任这一个 keyId -> 公钥；新增 keyId 必须发版并同步更新客户端。 */
    val TRUSTED_KEYS: Map<String, String> = mapOf(KEY_ID to PUBLIC_KEY_PEM)

    private val keyCache = ConcurrentHashMap<String, PublicKey>()

    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private fun b64Value(c: Char): Int = B64_ALPHABET.indexOf(c)

    /**
     * 严格标准 Base64 解码：只接受 A-Z a-z 0-9 + / 和末尾 '='，长度必须是 4 的倍数；
     * 拒绝空白、URL-safe 字符、缺失 padding 和非法 '=' 位置。
     * 不依赖 java.util.Base64（minSdk 24 上没有），也不依赖 android.util（纯 JVM 单测可用）。
     * 输入非法返回 null。
     */
    fun decodeBase64Strict(text: String): ByteArray? {
        if (text.isEmpty() || text.length % 4 != 0) return null
        val pad = when {
            text.endsWith("==") -> 2
            text.endsWith("=") -> 1
            else -> 0
        }
        val dataEnd = text.length - pad
        for (i in 0 until dataEnd) {
            if (text[i] == '=' || b64Value(text[i]) < 0) return null
        }
        for (i in dataEnd until text.length) {
            if (text[i] != '=') return null
        }
        val out = ByteArray(text.length / 4 * 3 - pad)
        var oi = 0
        var i = 0
        while (i < text.length) {
            val c0 = b64Value(text[i])
            val c1 = b64Value(text[i + 1])
            val c2 = if (text[i + 2] == '=') -1 else b64Value(text[i + 2])
            val c3 = if (text[i + 3] == '=') -1 else b64Value(text[i + 3])
            if (c0 < 0 || c1 < 0) return null
            val head = (c0 shl 18) or (c1 shl 12)
            if (c2 >= 0) {
                val v = head or (c2 shl 6)
                if (c3 >= 0) {
                    val full = v or c3
                    out[oi++] = (full ushr 16).toByte()
                    out[oi++] = (full ushr 8).toByte()
                    out[oi++] = full.toByte()
                } else {
                    out[oi++] = (v ushr 16).toByte()
                    out[oi++] = (v ushr 8).toByte()
                }
            } else {
                out[oi++] = (head ushr 16).toByte()
            }
            i += 4
        }
        return if (oi == out.size) out else null
    }

    /** 解析 PEM 公钥（X.509 SubjectPublicKeyInfo）；失败返回 null。 */
    fun publicKeyOf(pem: String): PublicKey? {
        keyCache[pem]?.let { return it }
        val body = pem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .filterNot { it.isWhitespace() }
        val der = decodeBase64Strict(body) ?: return null
        return try {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
            keyCache[pem] = key
            key
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 用 `SHA256withECDSA` 校验 `sig`（Base64 DER）是否对应 `payload` 的 UTF-8 原始字节。
     * 任何解析/密钥/签名异常都返回 false（调用方按坏签名处理）。
     */
    fun verifySha256Ecdsa(payload: String, sigBase64: String, publicKeyPem: String): Boolean {
        val sig = decodeBase64Strict(sigBase64) ?: return false
        // P-256 DER 签名约 70-72 字节；上限放宽到 256 字节，防止拿超大输入消耗验签。
        if (sig.isEmpty() || sig.size > 256) return false
        val key = publicKeyOf(publicKeyPem) ?: return false
        return try {
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(key)
            verifier.update(payload.toByteArray(Charsets.UTF_8))
            verifier.verify(sig)
        } catch (e: Exception) {
            false
        }
    }
}
