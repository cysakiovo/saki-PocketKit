package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 更新模块通用纯 JVM 单测：sha256Hex / isNewer / 签名 payload 的字段解析 */
class UpdateTest {

    private val support = UpdateTestSupport
    private val signer = UpdateTestSupport.shared

    private fun signed(payload: String): String = support.envelope(payload, signer = signer)

    // ---------- sha256Hex ----------

    @Test
    fun sha256HexEmpty() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            UpdateManager.sha256Hex(ByteArray(0))
        )
    }

    @Test
    fun sha256HexAbc() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            UpdateManager.sha256Hex("abc".toByteArray(Charsets.UTF_8))
        )
    }

    @Test
    fun sha256HexIsLowercaseHexOf64Chars() {
        val hex = UpdateManager.sha256Hex("saki-VideoCut".toByteArray(Charsets.UTF_8))
        assertEquals(64, hex.length)
        assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
    }

    // ---------- isNewer ----------

    @Test
    fun isNewerBoundary() {
        assertTrue(UpdateManager.isNewer(2, 1))
        assertFalse(UpdateManager.isNewer(1, 1))
        assertFalse(UpdateManager.isNewer(0, 1))
        assertFalse(UpdateManager.isNewer(-1, 0))
        assertTrue(UpdateManager.isNewer(Int.MAX_VALUE, Int.MAX_VALUE - 1))
        assertFalse(UpdateManager.isNewer(Int.MIN_VALUE, Int.MAX_VALUE))
    }

    // ---------- 签名 payload 字段解析 ----------

    @Test
    fun parseFullPayload() {
        val info = support.parse(signed(support.payload()))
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
    fun parseOptionalFieldsDefault() {
        val payload = """{"versionCode":1,"versionName":"1.0","assetName":"saki-PocketKit-1.0.apk","sha256":"${UpdateTestSupport.VALID_SHA256}","size":1}"""
        val info = support.parse(signed(payload))
        assertEquals(1, info.versionCode)
        assertEquals("1.0", info.versionName)
        assertEquals(1L, info.size)
        assertEquals("", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun parseNullOptionalFieldsFallBackToDefault() {
        val payload = """{"versionCode":3,"versionName":"1.3","assetName":"saki-PocketKit-1.3.apk","sha256":"${UpdateTestSupport.VALID_SHA256}","size":3,"changelog":null,"force":null}"""
        val info = support.parse(signed(payload))
        assertEquals(3L, info.size)
        assertEquals("", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun parseAcceptsNumericStringAndIntegralDouble() {
        val info = support.parse(
            signed(support.payload(versionCode = "\"7\"", size = "\"2048\""))
        )
        assertEquals(7, info.versionCode)
        assertEquals(2048L, info.size)

        val doubled = support.parse(
            signed(support.payload(versionCode = "8.0", size = "2048.0"))
        )
        assertEquals(8, doubled.versionCode)
        assertEquals(2048L, doubled.size)
    }

    @Test
    fun parseAcceptsForceAsString() {
        assertTrue(support.parse(signed(support.payload(force = "\"TRUE\""))).force)
    }

    @Test
    fun parseTrimsStrings() {
        val info = support.parse(
            signed(
                support.payload(
                    versionName = "\"  1.1  \"",
                    assetName = "\"  saki-PocketKit-1.1.apk  \"",
                    sha256 = "\"  ${UpdateTestSupport.VALID_SHA256}  \"",
                    changelog = "\"  log  \""
                )
            )
        )
        assertEquals("1.1", info.versionName)
        assertEquals("saki-PocketKit-1.1.apk", info.assetName)
        assertEquals(UpdateTestSupport.VALID_SHA256, info.sha256)
        // changelog 只去类型校验、不裁剪（保留更新说明原有空白）
        assertEquals("  log  ", info.changelog)
    }

    @Test
    fun parseRejectsMissingRequiredFields() {
        val fields = linkedMapOf(
            "versionCode" to "2",
            "versionName" to "\"1.1\"",
            "assetName" to "\"saki-PocketKit-1.1.apk\"",
            "sha256" to "\"${UpdateTestSupport.VALID_SHA256}\"",
            "size" to "2"
        )
        for (missing in fields.keys) {
            val payload = fields.filterKeys { it != missing }
                .entries
                .joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
            support.expectUpdateError {
                support.parse(signed(payload))
            }
        }
    }

    @Test
    fun parseRejectsIllegalVersionCodeAndFields() {
        for (code in listOf("0", "-1", "\"abc\"", "1.5", "null", "\"\"")) {
            support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
                support.parse(signed(support.payload(versionCode = code)))
            }
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
            support.parse(signed(support.payload(versionName = "{\"a\":1}")))
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
            support.parse(signed(support.payload(size = "-1")))
        }
        support.expectUpdateError(UpdateErrorCode.MANIFEST_FIELD) {
            support.parse(signed(support.payload(force = "\"yes\"")))
        }
    }

    @Test
    fun parseRejectsBrokenJson() {
        for (json in listOf("", "   ", "not json", "[1,2,3]", "{\"versionCode\":", "null", "12")) {
            support.expectUpdateError {
                UpdateManager.parseVersionJsonWithKeys(json, signer.trustedKeys)
            }
        }
    }

    @Test
    fun downloadOnlyAcceptsNewerVersions() {
        // 下载门槛：9 > 8 允许；同版本 / 回滚 / 非法值拒绝
        UpdateManager.requireDownloadableVersion(9, 8)
        for (bad in listOf(8, 7, 0, -1, Int.MIN_VALUE)) {
            support.expectUpdateError(UpdateErrorCode.VERSION_NOT_NEWER) {
                UpdateManager.requireDownloadableVersion(bad, 8)
            }
        }
    }

    // ---------- UpdateException ----------

    @Test
    fun updateExceptionCode() {
        val plain = UpdateException("boom")
        assertEquals(-1, plain.code)
        assertEquals("boom", plain.message)
        val coded = UpdateException("http", 404)
        assertEquals(404, coded.code)
    }
}
