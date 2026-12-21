package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonParser
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 芒果TV解析器离线夹具测试：player/video → VideoInfo，getSource → 各档 m3u8 候选。 */
class MgtvExtractorTest {

    private val ref = SourceRef(
        Platform.MGTV,
        "1234567",
        1,
        "",
        "https://www.mgtv.com/b/1/1234567.html"
    )

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("mgtv/" + name)!!
            .bufferedReader().use { it.readText() }

    @Test
    fun buildInfoReadsInfoBlock() {
        val data = JsonParser.parseString(fixture("player_video.json")).asJsonObject.getAsJsonObject("data")
        val info = MgtvExtractor.buildInfo(data, ref)
        assertEquals("合成芒果标题", info.title)
        assertEquals(93, info.durationSec)
        assertEquals("https://example.invalid/mgtv-cover.jpg", info.coverUrl)
        assertEquals("芒果TV", info.ownerName)
        assertEquals(Platform.MGTV, info.platform)
        assertEquals("1234567", info.sourceId)
        assertEquals(1, info.pages.size)
        assertEquals("1234567", info.pages[0].key)
    }

    @Test
    fun candidatesJoinDomainAndSkipBlankPaths() {
        val src = JsonParser.parseString(fixture("get_source.json")).asJsonObject.getAsJsonObject("data")
        val cands = MgtvExtractor.candidatesOf(src)
        assertEquals(3, cands.size)
        assertEquals(listOf(720, 1080, 360), cands.map { it.def })
        assertEquals(listOf("高清", "超清", "流畅"), cands.map { it.label })
        assertEquals("https://example.invalid/mgtv-cdn/s1/720.m3u8", cands[0].m3u8)
        assertEquals("https://example.invalid/mgtv-cdn/s1/1080.m3u8", cands[1].m3u8)
        assertEquals("https://example.invalid/abs/360.m3u8", cands[2].m3u8)
    }

    @Test
    fun fixUrlAndVideoIdHelpers() {
        assertEquals("https://example.invalid/a.jpg", MgtvExtractor.fixUrl("//example.invalid/a.jpg"))
        assertEquals("https://example.invalid/a.jpg", MgtvExtractor.fixUrl("example.invalid/a.jpg"))
        assertEquals("http://example.invalid/a.jpg", MgtvExtractor.fixUrl("http://example.invalid/a.jpg"))
        assertEquals("", MgtvExtractor.fixUrl(""))
        assertEquals("1234567", MgtvExtractor.videoIdOf("https://www.mgtv.com/b/1/1234567.html"))
        assertNull(MgtvExtractor.videoIdOf("https://www.mgtv.com/x/1/1234567.html"))
    }
}
