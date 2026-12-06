package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 纯 JVM 单测：sha256Hex / isNewer / parseVersionJson */
class UpdateTest {

    private val validJson = """
        {
          "versionCode": 12,
          "versionName": "1.2.0",
          "apkUrl": "https://update.example.invalid/apk/saki-VideoCut-1.2.0.apk",
          "sha256": "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD",
          "size": 10485760,
          "changelog": "1. 修复若干问题",
          "force": true
        }
    """.trimIndent()

    private fun expectUpdateException(block: () -> Unit): UpdateException {
        try {
            block()
        } catch (e: UpdateException) {
            return e
        }
        fail("应当抛出 UpdateException")
        throw AssertionError("unreachable")
    }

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

    // ---------- parseVersionJson：正常 ----------

    @Test
    fun parseFullJson() {
        val info = UpdateManager.parseVersionJson(validJson)
        assertEquals(12, info.versionCode)
        assertEquals("1.2.0", info.versionName)
        assertEquals("https://update.example.invalid/apk/saki-VideoCut-1.2.0.apk", info.apkUrl)
        assertEquals(
            "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD",
            info.sha256
        )
        assertEquals(10485760L, info.size)
        assertEquals("1. 修复若干问题", info.changelog)
        assertTrue(info.force)
    }

    @Test
    fun parseOptionalFieldsDefault() {
        val json = """
            {"versionCode":1,"versionName":"1.0","apkUrl":"http://h/a.apk","sha256":"ab"}
        """.trimIndent()
        val info = UpdateManager.parseVersionJson(json)
        assertEquals(1, info.versionCode)
        assertEquals(0L, info.size)
        assertEquals("", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun parseNullOptionalFieldsFallBackToDefault() {
        val json = """
            {"versionCode":3,"versionName":"1.3","apkUrl":"http://h/a.apk","sha256":"ab",
             "size":null,"changelog":null,"force":null}
        """.trimIndent()
        val info = UpdateManager.parseVersionJson(json)
        assertEquals(0L, info.size)
        assertEquals("", info.changelog)
        assertFalse(info.force)
    }

    @Test
    fun parseAcceptsNumericStringAndIntegralDouble() {
        val json = """
            {"versionCode":"7","versionName":"1.7","apkUrl":"HTTPS://h/a.apk","sha256":"ab","size":"2048"}
        """.trimIndent()
        val info = UpdateManager.parseVersionJson(json)
        assertEquals(7, info.versionCode)
        assertEquals(2048L, info.size)
        assertEquals("HTTPS://h/a.apk", info.apkUrl)

        val doubled = """
            {"versionCode":8.0,"versionName":"1.8","apkUrl":"http://h/a.apk","sha256":"ab"}
        """.trimIndent()
        assertEquals(8, UpdateManager.parseVersionJson(doubled).versionCode)
    }

    @Test
    fun parseAcceptsForceAsString() {
        val json = """
            {"versionCode":2,"versionName":"1.1","apkUrl":"http://h/a.apk","sha256":"ab","force":"TRUE"}
        """.trimIndent()
        assertTrue(UpdateManager.parseVersionJson(json).force)
    }

    @Test
    fun parseTrimsStrings() {
        val json = """
            {"versionCode":2,"versionName":"  1.1  ","apkUrl":"  http://h/a.apk  ","sha256":"  ab  "}
        """.trimIndent()
        val info = UpdateManager.parseVersionJson(json)
        assertEquals("1.1", info.versionName)
        assertEquals("http://h/a.apk", info.apkUrl)
        assertEquals("ab", info.sha256)
    }

    // ---------- parseVersionJson：异常 ----------

    @Test
    fun parseRejectsMissingRequiredFields() {
        val base = mapOf(
            "versionCode" to "2",
            "versionName" to "\"1.1\"",
            "apkUrl" to "\"http://h/a.apk\"",
            "sha256" to "\"ab\""
        )
        for (missing in base.keys) {
            val body = base.filterKeys { it != missing }
                .entries
                .joinToString(",") { "\"" + it.key + "\":" + it.value }
            expectUpdateException { UpdateManager.parseVersionJson("{" + body + "}") }
        }
    }

    @Test
    fun parseRejectsIllegalVersionCode() {
        for (code in listOf("0", "-1", "\"abc\"", "1.5", "null", "\"\"")) {
            val json = """
                {"versionCode":$code,"versionName":"1.1","apkUrl":"http://h/a.apk","sha256":"ab"}
            """.trimIndent()
            expectUpdateException { UpdateManager.parseVersionJson(json) }
        }
    }

    @Test
    fun parseRejectsIllegalApkUrl() {
        for (url in listOf("", "   ", "ftp://h/a.apk", "file:///sdcard/a.apk", "/a.apk")) {
            val json = """
                {"versionCode":2,"versionName":"1.1","apkUrl":"$url","sha256":"ab"}
            """.trimIndent()
            expectUpdateException { UpdateManager.parseVersionJson(json) }
        }
    }

    @Test
    fun parseRejectsWrongFieldTypes() {
        val badSize = """
            {"versionCode":2,"versionName":"1.1","apkUrl":"http://h/a.apk","sha256":"ab","size":"abc"}
        """.trimIndent()
        expectUpdateException { UpdateManager.parseVersionJson(badSize) }

        val badForce = """
            {"versionCode":2,"versionName":"1.1","apkUrl":"http://h/a.apk","sha256":"ab","force":"yes"}
        """.trimIndent()
        expectUpdateException { UpdateManager.parseVersionJson(badForce) }

        val objectField = """
            {"versionCode":2,"versionName":{"a":1},"apkUrl":"http://h/a.apk","sha256":"ab"}
        """.trimIndent()
        expectUpdateException { UpdateManager.parseVersionJson(objectField) }
    }

    @Test
    fun parseRejectsBrokenJson() {
        for (json in listOf("", "   ", "not json", "[1,2,3]", "{\"versionCode\":", "null", "12")) {
            expectUpdateException { UpdateManager.parseVersionJson(json) }
        }
    }

    @Test
    fun parseRejectsNegativeSize() {
        val json = """
            {"versionCode":2,"versionName":"1.1","apkUrl":"http://h/a.apk","sha256":"ab","size":-1}
        """.trimIndent()
        expectUpdateException { UpdateManager.parseVersionJson(json) }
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
