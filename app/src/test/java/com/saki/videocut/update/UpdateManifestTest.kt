package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * schema 2 签名清单的纯 JVM 单测：验签、篡改检测、信封字段校验、payload 字段校验。
 * 测试密钥由 Java KeyPairGenerator 临时生成；另外保留一个由
 * tools/update_manifest.py（openssl）生成的固定向量，验证 Python/OpenSSL 签名能被
 * Java SHA256withECDSA + X509EncodedKeySpec 验过。生产私钥不参与测试。
 */
class UpdateManifestTest {

    private val support = UpdateTestSupport
    private val signer = UpdateTestSupport.shared

    /** 由 tools/update_manifest.py 用临时 P-256 测试密钥生成的固定向量（私钥未入库）。 */
    private val fixedVectorJson = """{
  "schema": 2,
  "keyId": "test-key-2026",
  "payload": "{\"versionCode\":9,\"versionName\":\"2.1.3\",\"assetName\":\"saki-PocketKit-2.1.3-debug.apk\",\"sha256\":\"03123a93faa3f3339f56363069d21dd5c6fea7d162ddfa4bccb549392df8598c\",\"size\":33,\"changelog\":\"过渡版签名测试\",\"force\":false}",
  "sig": "MEQCICYyqXaQu2ttOkS/yZqLzvqrKmyrbIA/ZXJE29bvque0AiBkaIO6oWi4WEhf0vr03F4ky7hR6zaFSFJ77wopM5FXyQ==",
  "versionCode": 9,
  "versionName": "2.1.3",
  "apkUrl": "https://example.invalid/releases/download/v2.1.3/saki-PocketKit-2.1.3-debug.apk",
  "sha256": "03123a93faa3f3339f56363069d21dd5c6fea7d162ddfa4bccb549392df8598c",
  "size": 33,
  "changelog": "过渡版签名测试",
  "force": false
}"""

    private val fixedTestPublicKeyPem = """-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEtriI0Yy81DZDy+xMchxOZzw14m4G
9Yybml4+6st+QIUWQEB3El8SUBi7KpQv7xFNJHcQTsh2OWshDFg1eVd+mQ==
-----END PUBLIC KEY-----"""

    private fun signed(payload: String = support.payload()): String =
        support.envelope(payload, signer = signer)

    // ---------- 验签通过 ----------

    @Test
    fun fixedVectorFromPythonToolVerifies() {
        val info = UpdateManager.parseVersionJsonWithKeys(
            fixedVectorJson,
            mapOf("test-key-2026" to fixedTestPublicKeyPem)
        )
        assertEquals(9, info.versionCode)
        assertEquals("2.1.3", info.versionName)
        assertEquals("saki-PocketKit-2.1.3-debug.apk", info.assetName)
        assertEquals(
            "03123a93faa3f3339f56363069d21dd5c6fea7d162ddfa4bccb549392df8598c",
            info.sha256
        )
        assertEquals(33L, info.size)
        assertEquals("过渡版签名测试", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun generatedKeyPairSignatureVerifies() {
        val info = support.parse(signed())
        assertEquals(9, info.versionCode)
        assertEquals("2.1.3", info.versionName)
        assertEquals(UpdateTestSupport.VALID_ASSET_NAME, info.assetName)
        assertEquals(UpdateTestSupport.VALID_SHA256, info.sha256)
        assertEquals(33L, info.size)
        assertEquals("过渡版签名测试", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun productionKeyRejectsTestKeyId() {
        // 生产固定信任锚只认 pocketkit-2026-12；测试 keyId 直接拒绝。
        support.expectUpdateError(UpdateErrorCode.MANIFEST_KEY_ID) {
            UpdateManager.parseVersionJson(fixedVectorJson)
        }
    }

    @Test
    fun productionKeyRejectsTestSignatureUnderProductionKeyId() {
        // 把 keyId 改成生产 keyId，但签名仍由测试私钥生成：必须按坏签名拒绝（证明用了生产公钥验签）。
        val swapped = fixedVectorJson.replace("\"test-key-2026\"", "\"" + UpdateManifest.KEY_ID + "\"")
        support.expectUpdateError(UpdateErrorCode.MANIFEST_SIGNATURE) {
            UpdateManager.parseVersionJson(swapped)
        }
    }

    // ---------- 篡改 ----------

    @Test
    fun tamperedPayloadRejected() {
        val payload = support.payload()
        val modified = payload.replace("\"versionCode\":9", "\"versionCode\":10")
        assertTrue(modified != payload)
        support.expectUpdateError(UpdateErrorCode.MANIFEST_SIGNATURE) {
            support.parse(support.envelope(modified, sig = signer.sign(payload)))
        }
    }

    @Test
    fun tamperedPayloadInsideOuterStringRejected() {
        val payload = support.payload()
        val json = support.envelope(payload)
        val tampered = json.replace(
            support.quote(payload),
            support.quote(payload.replace("\"size\":33", "\"size\":34"))
        )
        assertTrue(tampered != json)
        support.expectUpdateError(UpdateErrorCode.MANIFEST_SIGNATURE) {
            support.parse(tampered)
        }
    }

    @Test
    fun signatureFromAnotherKeyRejected() {
        val payload = support.payload()
        val other = support.newSigner()
        support.expectUpdateError(UpdateErrorCode.MANIFEST_SIGNATURE) {
            support.parse(support.envelope(payload, sig = other.sign(payload)))
        }
    }

    @Test
    fun malformedSignatureBase64Rejected() {
        val payload = support.payload()
        for (badSig in listOf("not base64!", "AAAA", "AAAA====", "A===", "YWJj\nZGVm", "====")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_SIGNATURE) {
                support.parse(support.envelope(payload, sig = badSig))
            }
        }
    }

    @Test
    fun payloadWhitespaceChangeBreaksSignature() {
        // 签名对象是 payload 原始字节，不做 JSON 规范化：只加一个空格也必须验签失败。
        val payload = support.payload()
        val reformatted = payload.replace("\"versionCode\":9", "\"versionCode\": 9")
        support.expectUpdateError(UpdateErrorCode.MANIFEST_SIGNATURE) {
            support.parse(support.envelope(reformatted, sig = signer.sign(payload)))
        }
    }

    @Test
    fun escapedPayloadBytesAreSignedExactly() {
        val changelog = "行1\n\"引号\"\\反斜杠\t制表"
        val payload = support.payload(changelog = support.quote(changelog))
        val info = support.parse(signed(payload))
        assertEquals(changelog, info.changelog)
    }

    // ---------- 顶层旧字段不参与新客户端决策 ----------

    @Test
    fun tamperedTopLevelFieldsDoNotAffectPayload() {
        val evilTop = """"versionCode":999,"versionName":"9.9.9","apkUrl":"https://evil.invalid/x.apk","sha256":"${"0".repeat(64)}","size":1,"changelog":"evil","force":true"""
        val info = support.parse(support.envelope(support.payload(), topLevel = evilTop))
        assertEquals(9, info.versionCode)
        assertEquals("2.1.3", info.versionName)
        assertEquals(UpdateTestSupport.VALID_ASSET_NAME, info.assetName)
        assertEquals(UpdateTestSupport.VALID_SHA256, info.sha256)
        assertEquals(33L, info.size)
        assertEquals("过渡版签名测试", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun topLevelLegacyFieldsCanBeMissing() {
        val payload = support.payload()
        val info1 = support.parse(support.envelope(payload, topLevel = null))
        assertEquals(9, info1.versionCode)
        val info2 = support.parse(support.envelope(payload, topLevel = ""))
        assertEquals(UpdateTestSupport.VALID_ASSET_NAME, info2.assetName)
    }

    // ---------- 信封字段校验 ----------

    @Test
    fun missingOrBlankSigIsUnsigned() {
        val payload = support.payload()
        support.expectUpdateError(UpdateErrorCode.MANIFEST_UNSIGNED) {
            support.parse(support.envelope(payload, sig = null))
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_UNSIGNED) {
            support.parse(support.envelope(payload, sig = ""))
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_UNSIGNED) {
            support.parse(support.envelope(payload, sig = "   "))
        }
    }

    @Test
    fun unknownOrMissingKeyIdRejected() {
        val payload = support.payload()
        support.expectUpdateError(UpdateErrorCode.MANIFEST_KEY_ID) {
            support.parse(support.envelope(payload, keyId = "other-key"))
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_KEY_ID) {
            support.parse(support.envelope(payload, keyId = null))
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_KEY_ID) {
            support.parse(support.envelope(payload, keyId = ""))
        }
    }

    @Test
    fun schemaMustBeIntegerTwo() {
        val payload = support.payload()
        for (schema in listOf("1", "3", "0", "\"2\"", "2.0", "null", "true", "[]")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_SCHEMA) {
                support.parse(support.envelope(payload, schema = schema))
            }
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_SCHEMA) {
            support.parse(support.envelope(payload, schema = null))
        }
    }

    @Test
    fun missingOrNonStringPayloadRejected() {
        val payload = support.payload()
        support.expectUpdateError(UpdateErrorCode.MANIFEST_PAYLOAD) {
            support.parse(support.envelope(payload, includePayload = false))
        }
        val nonString = """{"schema":2,"keyId":${support.quote(signer.keyId)},"payload":{"versionCode":9},"sig":${support.quote(signer.sign(payload))}}"""
        support.expectUpdateError(UpdateErrorCode.MANIFEST_PAYLOAD) {
            support.parse(nonString)
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_PAYLOAD) {
            support.parse(support.envelope(payload = "   ", sig = signer.sign("   ")))
        }
    }

    @Test
    fun payloadMustBeJsonObject() {
        for (badPayload in listOf("not json", "{\"versionCode\":", "[1,2,3]", "null", "12", "\"text\"")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_PAYLOAD) {
                support.parse(support.envelope(badPayload, sig = signer.sign(badPayload)))
            }
        }
    }

    // ---------- assetName ----------

    @Test
    fun illegalAssetNamesRejected() {
        val badNames = listOf(
            "",
            "   ",
            "../saki-PocketKit-2.1.3.apk",
            "saki-PocketKit-../2.1.3.apk",
            "saki-PocketKit-2.1.3.apk/../x",
            "saki-PocketKit-2.1.3.apk\\..\\x",
            "saki-PocketKit-2.1.3-debug.zip",
            "saki-PocketKit-2.1.3-debug.APK",
            "saki-PocketKit-..apk",
            "saki-PocketKit-2.1.3 debug.apk",
            "saki-PocketKit-2.1.3-debug.apk%2f..",
            "saki-PocketKit-2.1.3-debug\n.apk",
            "evil.apk",
            "saki-PocketKit-2.1.3-debug.apk;rm",
            "saki-PocketKit-" + "a".repeat(150) + ".apk"
        )
        for (bad in badNames) {
            val payload = support.payload(assetName = support.quote(bad))
            support.expectUpdateError(UpdateErrorCode.MANIFEST_ASSET_NAME) {
                support.parse(signed(payload))
            }
        }
    }

    @Test
    fun safeAssetNamesAccepted() {
        for (good in listOf(
            "saki-PocketKit-2.1.3.apk",
            "saki-PocketKit-2.1.3-debug.apk",
            "saki-PocketKit-2.1.3-beta_1.apk",
            "saki-PocketKit-0.apk"
        )) {
            val payload = support.payload(assetName = support.quote(good))
            assertEquals(good, support.parse(signed(payload)).assetName)
        }
    }

    // ---------- payload 字段校验 ----------

    @Test
    fun requiredPayloadFieldsMissingRejected() {
        val fields = linkedMapOf(
            "versionCode" to "9",
            "versionName" to "\"2.1.3\"",
            "assetName" to "\"" + UpdateTestSupport.VALID_ASSET_NAME + "\"",
            "sha256" to "\"" + UpdateTestSupport.VALID_SHA256 + "\"",
            "size" to "33"
        )
        for (missing in fields.keys) {
            val payload = fields.filterKeys { it != missing }
                .entries
                .joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
            val expected = if (missing == "assetName") {
                UpdateErrorCode.MANIFEST_ASSET_NAME
            } else {
                UpdateErrorCode.MANIFEST_FIELD
            }
            support.expectUpdateError(expected) {
                support.parse(signed(payload))
            }
        }
    }

    @Test
    fun changelogAndForceAreOptionalDefaults() {
        val payload = """{"versionCode":9,"versionName":"2.1.3","assetName":"${UpdateTestSupport.VALID_ASSET_NAME}","sha256":"${UpdateTestSupport.VALID_SHA256}","size":33}"""
        val info = support.parse(signed(payload))
        assertEquals("", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun illegalVersionCodeAndVersionNameRejected() {
        for (badCode in listOf("0", "-1", "\"abc\"", "1.5", "null", "\"\"")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
                support.parse(signed(support.payload(versionCode = badCode)))
            }
        }
        for (badName in listOf("\"\"", "\"   \"", "\"1.2 3\"", "\"1.2\\n3\"", "\"" + "v".repeat(65) + "\"")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
                support.parse(signed(support.payload(versionName = badName)))
            }
        }
    }

    @Test
    fun illegalSha256Rejected() {
        val badHex = "g".repeat(64)
        for (badSha in listOf("\"ab\"", "\"$badHex\"", "\"${"0".repeat(63)}\"", "null", "123")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
                support.parse(signed(support.payload(sha256 = badSha)))
            }
        }
    }

    @Test
    fun illegalSizeRejected() {
        for (badSize in listOf("0", "-1", "\"abc\"", "null", "33.5", "\"\"")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
                support.parse(signed(support.payload(size = badSize)))
            }
        }
    }

    @Test
    fun illegalForceAndChangelogRejected() {
        for (badForce in listOf("\"yes\"", "1", "{}", "[]")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
                support.parse(signed(support.payload(force = badForce)))
            }
        }
        for (badLog in listOf("{\"a\":1}", "123", "true", "[]")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
                support.parse(signed(support.payload(changelog = badLog)))
            }
        }
    }

    @Test
    fun nullOptionalFieldsFallBackToDefault() {
        val payload = support.payload(changelog = "null", force = "null")
        val info = support.parse(signed(payload))
        assertEquals("", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun numericStringsAndIntegralDoublesAccepted() {
        val info = support.parse(
            signed(
                support.payload(
                    versionCode = "\"9\"",
                    size = "\"33\"",
                    force = "\"TRUE\""
                )
            )
        )
        assertEquals(9, info.versionCode)
        assertEquals(33L, info.size)
        assertTrue(info.force)

        val info2 = support.parse(
            signed(support.payload(versionCode = "9.0", size = "33.0"))
        )
        assertEquals(9, info2.versionCode)
        assertEquals(33L, info2.size)
    }

    @Test
    fun uppercaseSha256NormalizedToLowercase() {
        val info = support.parse(
            signed(support.payload(sha256 = "\"" + UpdateTestSupport.VALID_SHA256.uppercase() + "\""))
        )
        assertEquals(UpdateTestSupport.VALID_SHA256, info.sha256)
    }

    @Test
    fun leadingTrailingWhitespaceTrimmed() {
        val info = support.parse(
            signed(
                support.payload(
                    versionName = "\"  2.1.3  \"",
                    assetName = "\"  " + UpdateTestSupport.VALID_ASSET_NAME + "  \"",
                    sha256 = "\"  " + UpdateTestSupport.VALID_SHA256 + "  \""
                )
            )
        )
        assertEquals("2.1.3", info.versionName)
        assertEquals(UpdateTestSupport.VALID_ASSET_NAME, info.assetName)
        assertEquals(UpdateTestSupport.VALID_SHA256, info.sha256)
    }

    // ---------- JSON / Base64 边界 ----------

    @Test
    fun jsonBoundaries() {
        for (empty in listOf("", "   ", "\n")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_EMPTY) {
                UpdateManager.parseVersionJsonWithKeys(empty, signer.trustedKeys)
            }
        }
        for (broken in listOf("{", "{\"schema\":", "{\"schema\":2,", "[1,2,")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_PARSE) {
                UpdateManager.parseVersionJsonWithKeys(broken, signer.trustedKeys)
            }
        }
        for (notObject in listOf("[1,2,3]", "[]", "null", "12", "\"text\"", "true")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_SCHEMA) {
                UpdateManager.parseVersionJsonWithKeys(notObject, signer.trustedKeys)
            }
        }
    }

    @Test
    fun base64StrictDecoder() {
        assertTrue(UpdateManifest.decodeBase64Strict("YWJj")!!.contentEquals("abc".toByteArray()))
        assertTrue(UpdateManifest.decodeBase64Strict("YQ==")!!.contentEquals("a".toByteArray()))
        assertTrue(UpdateManifest.decodeBase64Strict("YWI=")!!.contentEquals("ab".toByteArray()))
        for (bad in listOf("", "YWJ", "YW Jj", "YWJj\n", "YQ=", "====", "A===", "YWJj====", "YW-j", "YWJj!")) {
            assertTrue("应该拒绝非法 Base64：$bad", UpdateManifest.decodeBase64Strict(bad) == null)
        }
    }

    @Test
    fun productionPublicKeyParsesAndRejectsGarbageSignature() {
        assertTrue(UpdateManifest.publicKeyOf(UpdateManifest.PUBLIC_KEY_PEM) != null)
        assertTrue(UpdateManifest.verifySha256Ecdsa("payload", "AAAA", UpdateManifest.PUBLIC_KEY_PEM).not())
    }
}
