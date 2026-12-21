package com.saki.videocut.splash

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.1.1 新品牌资源的 JVM 静态核对：
 * - 四语言都有非空 splash_tagline（开屏副标）；
 * - 三张开屏字标位图存在、切分画布一致（三段叠画必须同尺寸）；
 * - 旧开屏插画/工具 drawable 已移除。
 */
class SplashBrandTest {

    private val languages = listOf("values", "values-en", "values-ja", "values-zh-rTW")

    @Test
    fun taglineExistsInEveryLanguage() {
        val expected = mapOf(
            "values" to "全渠道链接解析与下载工具箱",
            "values-en" to "All-in-one link parsing and download toolkit",
            "values-ja" to "リンク解析・ダウンロードツールキット",
            "values-zh-rTW" to "全渠道連結解析與下載工具箱"
        )
        for (dir in languages) {
            val text = resFile("$dir/strings_splash_ui.xml").readText()
            val m = Regex("""<string name="splash_tagline">([^<]+)</string>""").find(text)
            assertTrue("$dir 缺少 splash_tagline", m != null)
            val value = m!!.groupValues[1].trim()
            assertTrue("$dir 的 splash_tagline 为空", value.isNotEmpty())
            assertEquals("$dir 的 splash_tagline 文案", expected.getValue(dir), value)
        }
    }

    @Test
    fun wordmarkPartsExistAndShareCanvas() {
        val dims = (0 until SplashTimeline.WORDMARK_COUNT).map { index ->
            val file = resFile("drawable-nodpi/ic_splash_wordmark_$index.png")
            assertTrue("缺少 $file 或文件过小", file.length() > 5_000)
            pngSize(file)
        }
        assertEquals("三段字标必须同画布尺寸", dims[0], dims[1])
        assertEquals("三段字标必须同画布尺寸", dims[0], dims[2])
        assertTrue("字标位图应足够清晰（宽 ≥ 2000）", dims[0].first >= 2000)
    }

    @Test
    fun oldSplashDrawablesAreRemoved() {
        for (name in listOf(
            "ic_splash_pocket.xml",
            "ic_splash_tool_cassette.xml",
            "ic_splash_tool_folder.xml",
            "ic_splash_tool_tv.xml",
            "ic_splash_tool_photo.xml"
        )) {
            assertFalse("旧开屏资源仍存在：$name", resCandidates("drawable/$name").any { it.isFile })
        }
    }

    private fun pngSize(file: File): Pair<Int, Int> {
        val bytes = file.inputStream().use { input ->
            val header = ByteArray(24)
            val n = input.read(header)
            assertEquals("PNG 头不完整：$file", 24, n)
            header
        }
        assertTrue("不是 PNG：$file", (bytes[0].toInt() and 0xff) == 0x89 && (bytes[1].toInt() and 0xff) == 0x50)
        fun be32(offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)
        return be32(16) to be32(20)
    }

    private fun resCandidates(relPath: String): List<File> = listOf(
        File(relPath),
        File("src/main/res/$relPath"),
        File("app/src/main/res/$relPath"),
        File("../app/src/main/res/$relPath")
    )

    private fun resFile(relPath: String): File =
        resCandidates(relPath).firstOrNull { it.isFile }
            ?: throw AssertionError("resource not found: $relPath, tried ${resCandidates(relPath).map { it.absolutePath }}")
}
