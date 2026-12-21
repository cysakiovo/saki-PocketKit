package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 爱奇艺解析器离线夹具测试：页面 loadInfo → 标题/时长/封面，播放接口 JSON → 各档 m3u8。 */
class IqiyiExtractorTest {

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("iqiyi/" + name)!!
            .bufferedReader().use { it.readText() }

    @Test
    fun pageHtmlProvidesIdsAndMeta() {
        val html = fixture("page.html")
        val ids = IqiyiExtractor.findIds(html)
        assertNotNull("页面里应当能取出 tvid/vid", ids)
        assertEquals("1234567890", ids!!.first)
        assertEquals("0123456789abcdef0123456789abcdef", ids.second)
        val region = IqiyiExtractor.loadInfoRegion(html)
        assertEquals("合成爱奇艺标题", IqiyiExtractor.jsonString(region, "videoName"))
        assertEquals("93", IqiyiExtractor.jsonDigits(region, "duration"))
        assertEquals(
            "https://example.invalid/iqiyi-cover.jpg",
            IqiyiExtractor.fixUrl(IqiyiExtractor.jsonString(region, "imageUrl"))
        )
    }

    @Test
    fun helperFunctionsAreStable() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", IqiyiExtractor.md5("abc"))
        assertEquals(1080, IqiyiExtractor.nearest(1080))
        assertEquals(720, IqiyiExtractor.nearest(700))
        assertEquals(144, IqiyiExtractor.nearest(100))
        assertEquals("中文", IqiyiExtractor.unescapeJson("\\u4e2d\\u6587"))
        assertEquals("https://example.invalid/a.jpg", IqiyiExtractor.fixUrl("//example.invalid/a.jpg"))
        assertEquals("https://example.invalid/a.jpg", IqiyiExtractor.fixUrl("https://example.invalid/a.jpg"))
        assertEquals("", IqiyiExtractor.fixUrl(""))
    }

    @Test
    fun labelsDescribeHeightCodecAndPreview() {
        assertEquals(
            "720P",
            IqiyiExtractor.labelOf(IqiyiExtractor.Cand(4, 720, false, "https://example.invalid/a.m3u8", 0L, false))
        )
        assertEquals(
            "720P H265",
            IqiyiExtractor.labelOf(IqiyiExtractor.Cand(4, 720, true, "https://example.invalid/a.m3u8", 0L, false))
        )
        assertEquals(
            "720P（试看）",
            IqiyiExtractor.labelOf(IqiyiExtractor.Cand(4, 720, false, "https://example.invalid/a.m3u8", 0L, true))
        )
    }

    @Test
    fun playJsonProducesStreamsAndOptions() {
        val play = IqiyiExtractor.parsePlayJson(fixture("play.txt"), 0)
        assertEquals(3, play.streams.size)
        assertEquals(listOf(5, 4, 1), play.streams.map { it.qualityId })
        assertEquals(listOf("1080P H265", "720P", "480P（试看）"), play.streams.map { it.label })
        assertEquals("https://example.invalid/iqiyi-1080.m3u8", play.streams[0].directUrl)
        assertEquals("https://example.invalid/iqiyi-720.m3u8", play.streams[1].directUrl)
        assertEquals("https://example.invalid/iqiyi-480.m3u8?previewType=1", play.streams[2].directUrl)
        assertEquals(listOf(23456789L, 12345678L, 8000000L), play.streams.map { it.sizeBytes })
        assertTrue(play.streams.all { it.container == "m3u8" })
        assertEquals(listOf(false, false, true), play.qualityOptions.map { it.needLogin })
        assertEquals(5, play.currentQuality)
    }

    @Test
    fun playJsonHonoursRequestedQuality() {
        assertEquals(4, IqiyiExtractor.parsePlayJson(fixture("play.txt"), 4).currentQuality)
    }
}
