package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新源与多源地址的纯逻辑单测（不联网）。
 */
class UpdateSourceTest {

    private val githubBase = "https://github.com/cysakiovo/saki-PocketKit/releases/latest/download/"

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

    /** 仓库（镜像 / 直连）资产是 .apk */
    @Test
    fun fileNameOfRepoSourcesUsesApk() {
        assertEquals("saki-PocketKit-1.2.3-debug.apk", UpdateConfig.fileNameOf(UpdateSource.MIRROR, "1.2.3"))
        assertEquals("saki-PocketKit-1.2.3-debug.apk", UpdateConfig.fileNameOf(UpdateSource.DIRECT, "1.2.3"))
        assertEquals("saki-PocketKit-1.2.3-debug.apk", UpdateConfig.fileNameOf(UpdateSource.MIRROR, "  1.2.3  "))
    }

    /** OSS 资产是 .zip：默认公网域名禁止分发 .apk（DECISIONS.md D-16） */
    @Test
    fun fileNameOfOssUsesZip() {
        assertEquals("saki-PocketKit-1.2.3-debug.zip", UpdateConfig.fileNameOf(UpdateSource.OSS, "1.2.3"))
    }

    /** 传进来的已经是完整文件名 / URL 时不重复拼前缀 */
    @Test
    fun fileNameOfKeepsReadyFileName() {
        assertEquals(
            "saki-PocketKit-1.2.3-debug.apk",
            UpdateConfig.fileNameOf(UpdateSource.MIRROR, "saki-PocketKit-1.2.3-debug.apk")
        )
        assertEquals(
            "saki-PocketKit-1.2.3-debug.zip",
            UpdateConfig.fileNameOf(UpdateSource.OSS, "saki-PocketKit-1.2.3-debug.zip")
        )
        assertEquals(
            "saki-PocketKit-1.2.3-debug.apk",
            UpdateConfig.fileNameOf(UpdateSource.DIRECT, "https://h/a/saki-PocketKit-1.2.3-debug.apk?x=1")
        )
    }

    @Test
    fun fileNameOfRejectsBlankVersionName() {
        for (bad in listOf("", "   ", "https://h/a/")) {
            var thrown = false
            try {
                UpdateConfig.fileNameOf(UpdateSource.MIRROR, bad)
            } catch (e: UpdateException) {
                thrown = true
            }
            assertTrue("应当抛 UpdateException：" + bad, thrown)
        }
    }

    /** 换源必须重拼地址：镜像 / 直连 .apk，OSS .zip */
    @Test
    fun apkUrlOfPerSource() {
        assertEquals(
            "https://ghfast.top/" + githubBase + "saki-PocketKit-1.2.3-debug.apk",
            UpdateConfig.apkUrlOf(UpdateSource.MIRROR, "1.2.3")
        )
        assertEquals(
            githubBase + "saki-PocketKit-1.2.3-debug.apk",
            UpdateConfig.apkUrlOf(UpdateSource.DIRECT, "1.2.3")
        )
        assertEquals(
            UpdateConfig.ossBase + "saki-PocketKit-1.2.3-debug.zip",
            UpdateConfig.apkUrlOf(UpdateSource.OSS, "1.2.3")
        )
        for (source in UpdateSource.entries) {
            val url = UpdateConfig.apkUrlOf(source, "1.2.3")
            assertEquals(UpdateConfig.baseOf(source) + UpdateConfig.fileNameOf(source, "1.2.3"), url)
            if (source == UpdateSource.OSS) {
                assertTrue(url.endsWith("-debug.zip"))
            } else {
                assertTrue(url.endsWith("-debug.apk"))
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

    /** 从 version.json 的 apkUrl 里取末段文件名（去 query / fragment） */
    @Test
    fun fileNameOfUrlStripsQueryAndFragment() {
        assertEquals(
            "saki-PocketKit-1.2.3-debug.apk",
            UpdateConfig.fileNameOf("https://github.com/cysakiovo/saki-PocketKit/releases/latest/download/saki-PocketKit-1.2.3-debug.apk")
        )
        assertEquals(
            "saki-PocketKit-1.2.3-debug.apk",
            UpdateConfig.fileNameOf("https://h/a/saki-PocketKit-1.2.3-debug.apk?token=abc&x=1")
        )
        assertEquals(
            "saki-PocketKit-1.2.3-debug.zip",
            UpdateConfig.fileNameOf("  https://h/a/saki-PocketKit-1.2.3-debug.zip#frag  ")
        )
    }

    @Test
    fun fileNameOfUrlRejectsEmpty() {
        // 只有 path 末段取不到时才抛；带 query 但有末段的（如 https://h/a.apk?x=1）应正常返回 a.apk
        for (bad in listOf("", "   ", "https://h/update/", "https://h/?x=1")) {
            var thrown = false
            try {
                UpdateConfig.fileNameOf(bad)
            } catch (e: UpdateException) {
                thrown = true
            }
            assertTrue("应当抛 UpdateException：" + bad, thrown)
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
