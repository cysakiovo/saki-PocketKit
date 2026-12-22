package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新源与多源地址的纯逻辑单测（不联网）。
 * schema 2 起下载文件名只来自 payload.assetName：仓库原样 .apk，OSS 换成 .zip；
 * 不再按 versionName 拼旧式 `-debug` 文件名，也不使用顶层 apkUrl。
 */
class UpdateSourceTest {

    private val githubBase = "https://github.com/cysakiovo/saki-PocketKit/releases/latest/download/"
    private val asset = "saki-PocketKit-2.1.3-debug.apk"
    private val ossAsset = "saki-PocketKit-2.1.3-debug.zip"

    @Test
    fun baseOfMirror() {
        assertEquals("https://ghfast.top/" + githubBase, UpdateConfig.baseOf(UpdateSource.MIRROR))
    }

    @Test
    fun baseOfDirect() {
        assertEquals(githubBase, UpdateConfig.baseOf(UpdateSource.DIRECT))
        assertEquals(githubBase, UpdateConfig.githubBase)
    }

    @Test
    fun baseOfOss() {
        val oss = UpdateConfig.baseOf(UpdateSource.OSS)
        assertEquals(UpdateConfig.ossBase, oss)
        assertTrue(oss.startsWith("https://"))
        assertTrue(oss.endsWith("/update/"))
    }

    @Test
    fun versionUrlOfAllSources() {
        for (source in UpdateSource.entries) {
            assertEquals(
                UpdateConfig.baseOf(source) + "version.json",
                UpdateConfig.versionUrlOf(source)
            )
        }
        assertEquals("https://ghfast.top/" + githubBase + "version.json", UpdateConfig.versionUrlOf(UpdateSource.MIRROR))
    }

    /** 仓库（镜像 / 直连）资产名原样使用 payload.assetName */
    @Test
    fun fileNameForRepoSourcesKeepsAssetName() {
        assertEquals(asset, UpdateConfig.fileNameFor(UpdateSource.MIRROR, asset))
        assertEquals(asset, UpdateConfig.fileNameFor(UpdateSource.DIRECT, asset))
        assertEquals(asset, UpdateConfig.fileNameFor(UpdateSource.MIRROR, "  $asset  "))
        assertEquals(
            "saki-PocketKit-2.1.3.apk",
            UpdateConfig.fileNameFor(UpdateSource.DIRECT, "saki-PocketKit-2.1.3.apk")
        )
    }

    /** OSS 资产是 .zip：把 payload.assetName 的 .apk 换成 .zip（D-16） */
    @Test
    fun fileNameForOssConvertsApkToZip() {
        assertEquals(ossAsset, UpdateConfig.fileNameFor(UpdateSource.OSS, asset))
        assertEquals(
            "saki-PocketKit-2.1.3.zip",
            UpdateConfig.fileNameFor(UpdateSource.OSS, "saki-PocketKit-2.1.3.apk")
        )
    }

    /** 换源必须重拼地址：镜像 / 直连 .apk，OSS .zip */
    @Test
    fun apkUrlOfPerSource() {
        assertEquals(
            "https://ghfast.top/" + githubBase + asset,
            UpdateConfig.apkUrlOf(UpdateSource.MIRROR, asset)
        )
        assertEquals(
            githubBase + asset,
            UpdateConfig.apkUrlOf(UpdateSource.DIRECT, asset)
        )
        assertEquals(
            UpdateConfig.ossBase + ossAsset,
            UpdateConfig.apkUrlOf(UpdateSource.OSS, asset)
        )
        for (source in UpdateSource.entries) {
            val url = UpdateConfig.apkUrlOf(source, asset)
            assertEquals(UpdateConfig.baseOf(source) + UpdateConfig.fileNameFor(source, asset), url)
            if (source == UpdateSource.OSS) {
                assertTrue(url.endsWith("-debug.zip"))
            } else {
                assertTrue(url.endsWith("-debug.apk"))
            }
        }
    }

    /** 不能把 versionName 或其它非资产名当 assetName（防止旧式按版本拼名复活） */
    @Test
    fun fileNameForRejectsNonAssetNames() {
        for (source in UpdateSource.entries) {
            for (bad in listOf("2.1.3", "1.2.3", "saki-PocketKit-2.1.3-debug.zip", "evil.apk", "../$asset")) {
                UpdateTestSupport.expectUpdateError(UpdateErrorCode.MANIFEST_ASSET_NAME) {
                    UpdateConfig.fileNameFor(source, bad)
                }
            }
        }
        UpdateTestSupport.expectUpdateError(UpdateErrorCode.MANIFEST_ASSET_NAME) {
            UpdateConfig.apkUrlOf(UpdateSource.OSS, asset.replace(".apk", ".zip"))
        }
    }

    @Test
    fun assetNameValidation() {
        val valid = listOf(
            "saki-PocketKit-2.1.3.apk",
            "saki-PocketKit-2.1.3-debug.apk",
            "saki-PocketKit-2.1.3-beta_1.apk"
        )
        for (name in valid) {
            assertEquals(name, UpdateConfig.requireAssetName("  $name  "))
        }
        val invalid = listOf(
            "",
            "   ",
            "../saki-PocketKit-2.1.3.apk",
            "saki-PocketKit-2.1.3.apk/../x",
            "saki-PocketKit-2.1.3.apk\\..\\x",
            "saki-PocketKit-..apk",
            "saki-PocketKit-2.1.3.zip",
            "saki-PocketKit-2.1.3-debug.APK",
            "saki-PocketKit-2.1.3 debug.apk",
            "evil.apk",
            "saki-PocketKit-" + "a".repeat(150) + ".apk"
        )
        for (name in invalid) {
            UpdateTestSupport.expectUpdateError(UpdateErrorCode.MANIFEST_ASSET_NAME) {
                UpdateConfig.requireAssetName(name)
            }
        }
    }

    @Test
    fun chainForOrders() {
        assertEquals(
            listOf(UpdateSource.MIRROR, UpdateSource.OSS, UpdateSource.DIRECT),
            UpdateConfig.chainFor(UpdateSource.MIRROR, ossConfigured = true)
        )
        assertEquals(
            listOf(UpdateSource.DIRECT, UpdateSource.MIRROR, UpdateSource.OSS),
            UpdateConfig.chainFor(UpdateSource.DIRECT, ossConfigured = true)
        )
        assertEquals(
            listOf(UpdateSource.OSS, UpdateSource.MIRROR, UpdateSource.DIRECT),
            UpdateConfig.chainFor(UpdateSource.OSS, ossConfigured = true)
        )
    }

    @Test
    fun chainForPrefersFirst() {
        for (source in UpdateSource.entries) {
            val chain = UpdateConfig.chainFor(source, ossConfigured = true)
            assertEquals(source, chain.first())
            assertEquals(3, chain.size)
            assertEquals(3, chain.distinct().size)
        }
    }

    @Test
    fun chainForDropsOssWhenNotConfigured() {
        assertEquals(
            listOf(UpdateSource.MIRROR, UpdateSource.DIRECT),
            UpdateConfig.chainFor(UpdateSource.MIRROR, ossConfigured = false)
        )
        assertEquals(
            listOf(UpdateSource.DIRECT, UpdateSource.MIRROR),
            UpdateConfig.chainFor(UpdateSource.DIRECT, ossConfigured = false)
        )
        assertEquals(
            listOf(UpdateSource.MIRROR, UpdateSource.DIRECT),
            UpdateConfig.chainFor(UpdateSource.OSS, ossConfigured = false)
        )
        for (source in UpdateSource.entries) {
            assertFalse(UpdateConfig.chainFor(source, ossConfigured = false).contains(UpdateSource.OSS))
        }
    }

    @Test
    fun fromIdFallsBackToMirror() {
        assertEquals(UpdateSource.MIRROR, UpdateSource.fromId("mirror"))
        assertEquals(UpdateSource.DIRECT, UpdateSource.fromId("direct"))
        assertEquals(UpdateSource.OSS, UpdateSource.fromId("oss"))
        assertEquals(UpdateSource.MIRROR, UpdateSource.fromId(null))
        assertEquals(UpdateSource.MIRROR, UpdateSource.fromId(""))
        assertEquals(UpdateSource.MIRROR, UpdateSource.fromId("github"))
    }

    @Test
    fun idsAndLabels() {
        assertEquals("mirror", UpdateSource.MIRROR.id)
        assertEquals("direct", UpdateSource.DIRECT.id)
        assertEquals("oss", UpdateSource.OSS.id)
        // 展示名改为按当前语言取资源：单测没有注入 Context，兼容 getter 返回空串
        assertEquals("", UpdateSource.MIRROR.label)
        assertEquals("", UpdateSource.DIRECT.label)
        assertEquals("", UpdateSource.OSS.label)
        assertTrue(UpdateSource.MIRROR.labelRes != 0)
        assertTrue(UpdateSource.DIRECT.labelRes != 0)
        assertTrue(UpdateSource.OSS.labelRes != 0)
        assertTrue(UpdateSource.MIRROR.labelRes != UpdateSource.DIRECT.labelRes)
        assertTrue(UpdateSource.DIRECT.labelRes != UpdateSource.OSS.labelRes)
        assertEquals(UpdateConfig.PLACEHOLDER_HOST, "update.example.invalid")
    }
}
