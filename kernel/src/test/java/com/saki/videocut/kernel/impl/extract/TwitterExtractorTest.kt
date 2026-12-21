package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * X（Twitter）解析器的离线夹具测试：只读 app/src/test/resources/twitter/ 下的合成夹具，
 * 不联网、不依赖 Android 框架，覆盖 buildInfo / buildPlay / videoEntries 三条纯解析路径。
 * 夹具全部为合成数据（用户名、推文正文、媒体地址均为虚构）。
 */
class TwitterExtractorTest {

    private fun fixture(name: String): JsonObject {
        val stream = javaClass.classLoader.getResourceAsStream("twitter/" + name)
            ?: error("缺少夹具 twitter/" + name)
        val text = stream.bufferedReader().use { it.readText() }
        return JsonParser.parseString(text).asJsonObject
    }

    private fun ref(id: String) = SourceRef(
        platform = Platform.TWITTER,
        id = id,
        rawInput = "https://x.com/i/status/" + id,
        url = "https://x.com/i/status/" + id,
        extra = mapOf("twid" to id)
    )

    @Test
    fun single夹具解析出标题时长与单个分P() {
        val info = TwitterExtractor.buildInfo(ref("1000000000000000001"), fixture("single.json"))
        assertEquals("单视频回归", info.title)
        assertEquals(45, info.durationSec)
        assertEquals("Solo", info.ownerName)
        assertEquals("https://x.com/i/status/1000000000000000001", info.sourceUrl)
        assertEquals(1, info.pages.size)
        assertEquals("视频 1", info.pages[0].part)
        assertEquals(45, info.pages[0].durationSec)
        assertEquals("0", info.pages[0].key)
        assertTrue(info.coverUrl.endsWith("?name=orig"))
    }

    @Test
    fun single夹具的清晰度档位按分辨率降序排列() {
        val play = TwitterExtractor.buildPlay(fixture("single.json"), "0", 0)
        assertEquals(listOf(1080, 720, 360, 0), play.streams.map { it.qualityId })
        assertEquals(listOf("1080p", "720p", "360p", "默认"), play.streams.map { it.label })
        assertEquals(1080, play.currentQuality)
        assertTrue(play.streams.all { it.container == "mp4" })
        assertEquals(5000000L, play.streams.first().videoBandwidth)
        assertNotNull(play.streams.first().directUrl)
    }

    @Test
    fun 指定清晰度存在时按指定档位返回() {
        val play = TwitterExtractor.buildPlay(fixture("single.json"), "0", 720)
        assertEquals(720, play.currentQuality)
        assertEquals(720, play.streamFor(720)?.qualityId)
    }

    @Test
    fun multi夹具一帖多视频按分P建模且时长求和() {
        val status = fixture("multi.json")
        val info = TwitterExtractor.buildInfo(ref("1000000000000000002"), status)
        assertEquals("两个视频", info.title)
        assertEquals(2, info.pages.size)
        assertEquals(listOf("0", "1"), info.pages.map { it.key })
        assertEquals(listOf(12, 3), info.pages.map { it.durationSec })
        assertEquals(15, info.durationSec)
        assertEquals(listOf(0, 1), TwitterExtractor.videoEntries(status).map { it.first })
    }

    @Test
    fun multi夹具按分Pkey取第二个视频并保留同分辨率最大码率() {
        val status = fixture("multi.json")
        val first = TwitterExtractor.buildPlay(status, "0", 0)
        assertEquals(listOf(720, 360, 180), first.streams.map { it.qualityId })
        val q360 = first.streams.first { it.qualityId == 360 }
        assertEquals(950000L, q360.videoBandwidth)
        assertTrue(q360.directUrl!!.endsWith("vid1-360b.mp4"))

        val second = TwitterExtractor.buildPlay(status, "1", 0)
        assertEquals(listOf(1280, 180), second.streams.map { it.qualityId })
        assertTrue(second.streams.first().directUrl!!.endsWith("vid2-720.mp4"))
    }

    @Test
    fun mixed夹具跳过图片条目且分Pkey沿用合并下标() {
        val status = fixture("mixed.json")
        val info = TwitterExtractor.buildInfo(ref("1000000000000000003"), status)
        assertEquals("图 + 两个视频", info.title)
        assertEquals(2, info.pages.size)
        assertEquals(listOf("1", "2"), info.pages.map { it.key })
        assertEquals(listOf(5, 0), info.pages.map { it.durationSec })
        assertEquals(5, info.durationSec)
        assertEquals(listOf(360, 720), TwitterExtractor.buildPlay(status, "1", 0).streams.map { it.qualityId }.plus(
            TwitterExtractor.buildPlay(status, "2", 0).streams.map { it.qualityId }
        ).sorted())
    }

    @Test
    fun quote夹具合并引用推文里的视频() {
        val status = fixture("quote.json")
        val info = TwitterExtractor.buildInfo(ref("1000000000000000004"), status)
        assertEquals("引用推文", info.title)
        assertEquals("Quoter", info.ownerName)
        assertEquals(2, info.pages.size)
        assertEquals(listOf(8, 20), info.pages.map { it.durationSec })
        assertEquals(28, info.durationSec)
        val quoted = TwitterExtractor.buildPlay(status, "1", 0)
        assertEquals(listOf(1080, 180), quoted.streams.map { it.qualityId })
        assertTrue(quoted.streams.first().directUrl!!.endsWith("b-1080.mp4"))
    }

    @Test
    fun hlsonly夹具只有HLS时回落到m3u8() {
        val play = TwitterExtractor.buildPlay(fixture("hlsonly.json"), "0", 0)
        assertEquals(1, play.streams.size)
        assertEquals(0, play.streams[0].qualityId)
        assertEquals("HLS", play.streams[0].label)
        assertEquals("m3u8", play.streams[0].container)
        assertTrue(play.streams[0].directUrl!!.endsWith(".m3u8"))
    }

    @Test
    fun novideo夹具没有视频时抛异常() {
        val status = fixture("novideo.json")
        try {
            TwitterExtractor.buildInfo(ref("1000000000000000005"), status)
            fail("没有视频的推文应当抛 ExtractException")
        } catch (e: ExtractException) {
            assertTrue(e.message!!.contains("没有视频"))
        }
        try {
            TwitterExtractor.buildPlay(status, null, 0)
            fail("没有视频的推文应当抛 ExtractException")
        } catch (e: ExtractException) {
            assertTrue(e.message!!.contains("没有视频"))
        }
    }

    @Test
    fun key非法或越界时回落到第一个视频() {
        val status = fixture("multi.json")
        val expected = listOf(720, 360, 180)
        assertEquals(expected, TwitterExtractor.buildPlay(status, null, 0).streams.map { it.qualityId })
        assertEquals(expected, TwitterExtractor.buildPlay(status, "", 0).streams.map { it.qualityId })
        assertEquals(expected, TwitterExtractor.buildPlay(status, "abc", 0).streams.map { it.qualityId })
        assertEquals(expected, TwitterExtractor.buildPlay(status, "9", 0).streams.map { it.qualityId })
    }
}
