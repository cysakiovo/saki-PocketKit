package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Test

/** 优酷解析器离线夹具测试：ups 接口 JSON → VideoInfo 与各档播放地址。 */
class YoukuExtractorTest {

    private val ref = SourceRef(
        Platform.YOUKU,
        "youku123",
        1,
        "",
        "https://v.youku.com/v_show/id_youku123.html"
    )

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("youku/" + name)!!
            .bufferedReader().use { it.readText() }

    private fun data(): JsonObject =
        JsonParser.parseString(fixture("ups.json")).asJsonObject.getAsJsonObject("data")

    @Test
    fun buildInfoReadsVideoBlock() {
        val info = YoukuExtractor.buildInfo(data(), ref)
        assertEquals("合成优酷标题", info.title)
        assertEquals(125, info.durationSec)
        assertEquals("https://example.invalid/youku-cover.jpg", info.coverUrl)
        assertEquals("合成作者", info.ownerName)
        assertEquals(Platform.YOUKU, info.platform)
        assertEquals("youku123", info.sourceId)
        assertEquals(1, info.pages.size)
        assertEquals("youku123", info.pages[0].key)
    }

    @Test
    fun buildSkipsTailAndSortsByQn() {
        val cands = YoukuExtractor.build(data(), ref)
        assertEquals(2, cands.size)
        assertEquals(listOf(4, 3), cands.map { it.qn })
        assertEquals(listOf("720P", "540P H265"), cands.map { it.label })
        assertEquals(listOf(false, true), cands.map { it.vip })
        assertEquals(listOf(12345678L, 8000000L), cands.map { it.size })
        assertEquals("https://example.invalid/youku-720.m3u8", cands[0].m3u8)
        assertEquals(listOf("https://example.invalid/youku-540.mp4"), cands[1].segs)
    }

    @Test
    fun usablePickAndStreams() {
        val list = YoukuExtractor.usable(YoukuExtractor.build(data(), ref))
        assertEquals(2, list.size)
        assertEquals(4, YoukuExtractor.pick(list, 0)!!.qn)
        assertEquals(3, YoukuExtractor.pick(list, 3)!!.qn)
        val streams = with(YoukuExtractor) { list.mapNotNull { it.toStream() } }
        assertEquals("https://example.invalid/youku-720.m3u8", streams[0].directUrl)
        assertEquals("m3u8", streams[0].container)
        assertEquals("https://example.invalid/youku-540.mp4", streams[1].directUrl)
        assertEquals("mp4", streams[1].container)
    }

    @Test
    fun qnOfFallsBackByHeightThenType() {
        assertEquals(6, YoukuExtractor.qnOf(2160, "hd"))
        assertEquals(5, YoukuExtractor.qnOf(1080, "hd"))
        assertEquals(4, YoukuExtractor.qnOf(720, "hd"))
        assertEquals(3, YoukuExtractor.qnOf(540, "x"))
        assertEquals(2, YoukuExtractor.qnOf(360, "x"))
        assertEquals(1, YoukuExtractor.qnOf(100, "x"))
        assertEquals(5, YoukuExtractor.qnOf(0, "hd3"))
        assertEquals(4, YoukuExtractor.qnOf(0, "2v2"))
        assertEquals(3, YoukuExtractor.qnOf(0, "hd"))
        assertEquals(2, YoukuExtractor.qnOf(0, "other"))
    }
}
