package com.saki.videocut.update

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * 单测专用：Java KeyPairGenerator 生成临时 P-256 密钥并签名 schema 2 清单。
 * 不读取、不依赖生产私钥；Python 工具生成的固定跨语言向量写在 UpdateManifestTest。
 */
internal object UpdateTestSupport {
    const val TEST_KEY_ID = "test-key-2026"
    const val VALID_ASSET_NAME = "saki-PocketKit-2.1.3-debug.apk"
    const val VALID_SHA256 = "03123a93faa3f3339f56363069d21dd5c6fea7d162ddfa4bccb549392df8598c"
    const val DEFAULT_TOP_LEVEL =
        """"versionCode":9,"versionName":"2.1.3","apkUrl":"https://example.invalid/releases/download/v2.1.3/saki-PocketKit-2.1.3-debug.apk","sha256":"03123a93faa3f3339f56363069d21dd5c6fea7d162ddfa4bccb549392df8598c","size":33,"changelog":"过渡版签名测试","force":false"""

    class Signer(
        val keyPair: KeyPair,
        val keyId: String = UpdateTestSupport.TEST_KEY_ID
    ) {
        val publicKeyPem: String = UpdateTestSupport.pem(keyPair.public.encoded)
        val trustedKeys: Map<String, String> get() = mapOf(keyId to publicKeyPem)

        /** 对 payload 原始字符串的 UTF-8 字节签名（DER ECDSA，Base64 编码）。 */
        fun sign(payload: String): String {
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(keyPair.private)
            signer.update(payload.toByteArray(Charsets.UTF_8))
            return Base64.getEncoder().encodeToString(signer.sign())
        }
    }

    val shared: Signer by lazy { newSigner() }

    fun newSigner(keyId: String = TEST_KEY_ID): Signer {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        return Signer(generator.generateKeyPair(), keyId)
    }

    fun pem(der: ByteArray): String {
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        return "-----BEGIN PUBLIC KEY-----\n$b64\n-----END PUBLIC KEY-----\n"
    }

    /** 生成 JSON 字符串字面量（含引号）。 */
    fun quote(text: String): String = buildString {
        append('"')
        for (ch in text) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }

    /**
     * 生成 payload JSON；参数传原始 JSON 片段（字符串值请用 [quote] 包一层）。
     * 默认值就是固定测试向量里的合法 payload。
     */
    fun payload(
        versionCode: String = "9",
        versionName: String = "\"2.1.3\"",
        assetName: String = "\"saki-PocketKit-2.1.3-debug.apk\"",
        sha256: String = "\"03123a93faa3f3339f56363069d21dd5c6fea7d162ddfa4bccb549392df8598c\"",
        size: String = "33",
        changelog: String = "\"过渡版签名测试\"",
        force: String = "false"
    ): String = """{"versionCode":$versionCode,"versionName":$versionName,"assetName":$assetName,"sha256":$sha256,"size":$size,"changelog":$changelog,"force":$force}"""

    /**
     * 生成 schema 2 外层信封；默认用 [shared] 对 payload 签名并带齐旧顶层字段。
     * keyId / schema / sig 传 null 表示该字段缺失；includePayload=false 表示缺 payload 字段。
     */
    fun envelope(
        payload: String,
        signer: Signer = shared,
        keyId: String? = signer.keyId,
        schema: String? = "2",
        sig: String? = signer.sign(payload),
        includePayload: Boolean = true,
        topLevel: String? = DEFAULT_TOP_LEVEL
    ): String {
        val fields = ArrayList<String>()
        if (schema != null) fields.add("\"schema\":" + schema)
        if (keyId != null) fields.add("\"keyId\":" + quote(keyId))
        if (includePayload) fields.add("\"payload\":" + quote(payload))
        if (sig != null) fields.add("\"sig\":" + quote(sig))
        if (topLevel != null && topLevel.isNotEmpty()) fields.add(topLevel)
        return fields.joinToString(prefix = "{", postfix = "}", separator = ",")
    }

    fun parse(json: String, signer: Signer = shared): UpdateInfo =
        UpdateManager.parseVersionJsonWithKeys(json, signer.trustedKeys)

    fun expectUpdateError(expectedCode: Int? = null, block: () -> Unit): UpdateException {
        try {
            block()
        } catch (e: UpdateException) {
            if (expectedCode != null && e.code != expectedCode) {
                throw AssertionError("UpdateException.code 期望 $expectedCode，实际 ${e.code}（${e.message}）")
            }
            return e
        } catch (e: Throwable) {
            throw AssertionError("应当抛 UpdateException，实际抛 ${e.javaClass.name}: ${e.message}")
        }
        throw AssertionError("应当抛 UpdateException")
    }
}
