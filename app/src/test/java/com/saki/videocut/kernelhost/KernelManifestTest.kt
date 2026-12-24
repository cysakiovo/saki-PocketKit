package com.saki.videocut.kernelhost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelManifestTest {
    private fun json(
        versionCode: Int = 2,
        versionName: String = "1.0.1",
        apiVersion: Int = 1,
        minAppVersionCode: Int = 6,
        assetName: String = "saki-kernel-2.apk",
        sha: String = "a".repeat(64),
        size: Long = 1234L
    ) = """
        {
          "schema": 1,
          "channel": "stable",
          "versionName": "$versionName",
          "versionCode": $versionCode,
          "apiVersion": $apiVersion,
          "minAppVersionCode": $minAppVersionCode,
          "assetName": "$assetName",
          "size": $size,
          "sha256": "$sha",
          "publishedAt": "2026-12-21T00:00:00Z",
          "changelog": "fix"
        }
    """.trimIndent()

    @Test
    fun parsesValidManifest() {
        val m = KernelManifestParser.parse(json())
        assertEquals(2, m.versionCode)
        assertEquals("1.0.1", m.versionName)
        assertEquals(1, m.apiVersion)
        assertEquals("saki-kernel-2.apk", m.assetName)
        assertEquals("fix", m.changelog)
    }

    @Test
    fun rejectsBadManifest() {
        val bad = listOf(
            json(sha = "xyz"),
            json(assetName = "../evil.apk"),
            json(assetName = "kernel.jar"),
            json(size = 0),
            json(versionCode = 0),
            json(apiVersion = 0)
        )
        bad.forEach { text ->
            val failed = runCatching { KernelManifestParser.parse(text) }.isFailure
            assertTrue("should reject: $text", failed)
        }
        assertTrue(runCatching { KernelManifestParser.parse("{") }.isFailure)
        assertTrue(runCatching { KernelManifestParser.parse("{}") }.isFailure)
    }

    @Test
    fun newerSelectionRespectsBuiltinActivePending() {
        val m = KernelManifestParser.parse(json(versionCode = 3))
        assertTrue(KernelRules.isNewer(m, builtinCode = 1))
        assertFalse(KernelRules.isNewer(m, builtinCode = 3))
        assertFalse(KernelRules.isNewer(m, builtinCode = 1, activeCode = 3))
        assertFalse(KernelRules.isNewer(m, builtinCode = 1, pendingCode = 3))
    }

    @Test
    fun compatibilityChecksApiAndMinApp() {
        val m = KernelManifestParser.parse(json(apiVersion = 2, minAppVersionCode = 9))
        assertEquals(KernelError.INCOMPATIBLE_API, KernelRules.compatError(m, apiVersion = 1, appVersionCode = 6))
        val m2 = KernelManifestParser.parse(json(apiVersion = 1, minAppVersionCode = 9))
        assertEquals(KernelError.NEEDS_APP_UPGRADE, KernelRules.compatError(m2, apiVersion = 1, appVersionCode = 6))
        assertNull(KernelRules.compatError(m2, apiVersion = 1, appVersionCode = 9))
    }

    @Test
    fun upToDateOldApiManifestIsLatestNotIncompatible() {
        // 渠道残留 1.0.0 / API 1，本机内置 1.1.0 / API 4：旧包只是落后，不算不兼容。
        val stale = KernelManifestParser.parse(json(versionCode = 2, apiVersion = 1))
        assertEquals(
            KernelUpdateCheck.UpToDate,
            KernelRules.check(stale, builtinCode = 2, apiVersion = 4, appVersionCode = 12)
        )
        // 已生效 / 待生效版本更高时同理。
        assertEquals(
            KernelUpdateCheck.UpToDate,
            KernelRules.check(stale, builtinCode = 1, activeCode = 3, apiVersion = 4, appVersionCode = 12)
        )
        assertEquals(
            KernelUpdateCheck.UpToDate,
            KernelRules.check(stale, builtinCode = 1, pendingCode = 3, apiVersion = 4, appVersionCode = 12)
        )
    }

    @Test
    fun newerIncompatibleManifestReportsReason() {
        val newerApi = KernelManifestParser.parse(json(versionCode = 3, apiVersion = 5))
        assertEquals(
            KernelUpdateCheck.Incompatible(KernelError.INCOMPATIBLE_API),
            KernelRules.check(newerApi, builtinCode = 2, apiVersion = 4, appVersionCode = 12)
        )
        val needsApp = KernelManifestParser.parse(json(versionCode = 3, apiVersion = 4, minAppVersionCode = 13))
        assertEquals(
            KernelUpdateCheck.Incompatible(KernelError.NEEDS_APP_UPGRADE),
            KernelRules.check(needsApp, builtinCode = 2, apiVersion = 4, appVersionCode = 12)
        )
    }

    @Test
    fun newerCompatibleManifestIsAvailable() {
        val m = KernelManifestParser.parse(json(versionCode = 3, apiVersion = 4, minAppVersionCode = 6))
        assertEquals(
            KernelUpdateCheck.Available(m),
            KernelRules.check(m, builtinCode = 2, apiVersion = 4, appVersionCode = 12)
        )
    }

    @Test
    fun channelUrlsAreFixedReleaseAssets() {
        val stable = KernelConfig.manifestUrl(KernelChannel.STABLE, com.saki.videocut.update.UpdateSource.DIRECT)
        val preview = KernelConfig.manifestUrl(KernelChannel.PREVIEW, com.saki.videocut.update.UpdateSource.DIRECT)
        assertTrue(stable.endsWith("/releases/download/download-kernel-stable/kernel.json"))
        assertTrue(preview.endsWith("/releases/download/download-kernel-preview/kernel.json"))
        val mirror = KernelConfig.manifestUrl(KernelChannel.STABLE, com.saki.videocut.update.UpdateSource.MIRROR)
        assertTrue(mirror.startsWith("https://ghfast.top/https://github.com/"))
    }

    @Test
    fun sourceChainSkipsOssForKernel() {
        assertEquals(
            listOf(com.saki.videocut.update.UpdateSource.DIRECT, com.saki.videocut.update.UpdateSource.MIRROR),
            KernelConfig.chainFor(com.saki.videocut.update.UpdateSource.OSS)
        )
        assertEquals(
            listOf(com.saki.videocut.update.UpdateSource.MIRROR, com.saki.videocut.update.UpdateSource.DIRECT),
            KernelConfig.chainFor(com.saki.videocut.update.UpdateSource.MIRROR)
        )
    }
}
