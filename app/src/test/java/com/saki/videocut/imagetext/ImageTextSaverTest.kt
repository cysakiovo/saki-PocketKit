package com.saki.videocut.imagetext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 图文保存的纯策略测试：请求头白名单、候选顺序、图片魔数（不联网）。 */
class ImageTextSaverTest {

    @Test
    fun safeHeadersDropsCredentialsAndControlChars() {
        val headers = ImageTextSaver.safeHeaders(
            mapOf(
                "User-Agent" to "TestUA",
                "Referer" to "https://www.xiaohongshu.com/",
                "Cookie" to "SESSDATA=secret",
                "Authorization" to "Bearer secret",
                "Accept" to "image/*",
                "X-Evil" to "bad\r\nvalue",
                "Referer2" to "https://evil.example/"
            )
        )
        assertEquals("TestUA", headers["User-Agent"])
        assertEquals("https://www.xiaohongshu.com/", headers["Referer"])
        assertEquals("image/*", headers["Accept"])
        assertFalse(headers.keys.any { it.equals("Cookie", true) || it.equals("Authorization", true) })
        assertFalse(headers.keys.any { it == "Referer2" || it == "X-Evil" })
        assertTrue(headers.keys.none { it.contains("\r") || it.contains("\n") })

        val defaults = ImageTextSaver.safeHeaders(emptyMap())
        assertNotNull(defaults["User-Agent"])
        assertNotNull(defaults["Accept"])
        assertEquals(2, defaults.size)
    }

    @Test
    fun candidatesPreferHttpsWithRefererThenFallbacks() {
        val post = mapOf("Referer" to "https://www.weibo.com/", "Cookie" to "secret")
        val https = ImageTextSaver.candidates("https://wx1.sinaimg.cn/large/a.jpg", post)
        assertEquals(4, https.size)
        assertEquals("https://wx1.sinaimg.cn/large/a.jpg", https[0].first)
        assertEquals("https://www.weibo.com/", https[0].second["Referer"])
        assertEquals("https://wx1.sinaimg.cn/large/a.jpg", https[1].first)
        assertFalse(https[1].second.containsKey("Referer"))
        assertEquals("http://wx1.sinaimg.cn/large/a.jpg", https[2].first)
        assertEquals("http://wx1.sinaimg.cn/large/a.jpg", https[3].first)
        // Cookie 绝不能出现在下载请求头
        assertTrue(https.all { it.second.keys.none { k -> k.equals("Cookie", true) } })

        val schemeRelative = ImageTextSaver.candidates("//wx1.sinaimg.cn/large/b.jpg", post)
        assertEquals("https://wx1.sinaimg.cn/large/b.jpg", schemeRelative.first().first)

        val httpOnly = ImageTextSaver.candidates("http://wx1.sinaimg.cn/large/c.jpg", emptyMap())
        assertEquals(
            listOf("https://wx1.sinaimg.cn/large/c.jpg", "http://wx1.sinaimg.cn/large/c.jpg"),
            httpOnly.map { it.first }.distinct()
        )

        assertTrue(ImageTextSaver.candidates("javascript:alert(1)", post).isEmpty())
        assertTrue(ImageTextSaver.candidates("file:///sdcard/a.jpg", post).isEmpty())
        assertTrue(ImageTextSaver.candidates("https://a.jpg\nX: y", post).isEmpty())
        assertTrue(ImageTextSaver.candidates("   ", post).isEmpty())
    }

    @Test
    fun imageMagicRecognizesCommonFormats() {
        fun tmp(bytes: ByteArray): File {
            val f = File.createTempFile("imgtext-test", ".bin")
            f.writeBytes(bytes)
            return f
        }
        fun check(bytes: ByteArray, expected: String?) {
            val f = tmp(bytes)
            try {
                assertEquals(expected, ImageTextSaver.imageExtension(f))
            } finally {
                f.delete()
            }
        }
        check(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte()), "jpg")
        check(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a), "png")
        check("GIF89a".toByteArray(), "gif")
        check("RIFF1234WEBP".toByteArray(), "webp")
        check("BM1234".toByteArray(), "bmp")
        check("not an image".toByteArray(), null)
        check(byteArrayOf(0x89.toByte(), 0x50), null)
        assertNull(ImageTextSaver.imageExtension(File("/does/not/exist")))
    }
}
