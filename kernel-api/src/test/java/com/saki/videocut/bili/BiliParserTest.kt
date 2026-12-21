package com.saki.videocut.bili

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BiliParserTest {

    private fun fixture(name: String): String {
        val stream = javaClass.classLoader.getResourceAsStream("bili/" + name)
            ?: throw IllegalStateException("缺少测试夹具 bili/" + name)
        return stream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    // ---------- parseInput ----------

    @Test
    fun parseInputBv() {
        val ref = BiliParser.parseInput("BV1GJ411x7h7")
        assertNotNull(ref)
        assertEquals("BV1GJ411x7h7", ref!!.bvid)
        assertNull(ref.aid)
        assertEquals(1, ref.page)
        assertEquals("BV1GJ411x7h7", ref.rawInput)
    }

    @Test
    fun parseInputLowercasePrefix() {
        assertEquals("BV1gj411x7h7", BiliParser.parseInput("bv1gj411x7h7")?.bvid)
        assertEquals("BV1GJ411x7h7", BiliParser.parseInput("Bv1GJ411x7h7")?.bvid)
    }

    @Test
    fun parseInputAv() {
        val ref = BiliParser.parseInput("av80433022")
        assertNotNull(ref)
        assertNull(ref!!.bvid)
        assertEquals(80433022L, ref.aid)
        assertEquals(1, ref.page)
    }

    @Test
    fun parseInputUrlWithPage() {
        val ref = BiliParser.parseInput("https://www.bilibili.com/video/BV1GJ411x7h7/?p=3&vd_source=abc123")
        assertEquals("BV1GJ411x7h7", ref?.bvid)
        assertEquals(3, ref?.page)
    }

    @Test
    fun parseInputShareText() {
        val text = "【官方 MV】Never Gonna Give You Up https://www.bilibili.com/video/BV1GJ411x7h7/?share_source=copy_web&vd_source=xyz，复制这段话打开B站"
        val ref = BiliParser.parseInput(text)
        assertEquals("BV1GJ411x7h7", ref?.bvid)
        assertEquals(1, ref?.page)
        assertEquals(text, ref?.rawInput)
    }

    @Test
    fun parseInputShortLinkNeedsRedirect() {
        assertNull(BiliParser.parseInput("https://b23.tv/Ab3dEf9x"))
        assertNull(BiliParser.parseInput("https://b23.tv/BV1GJ411x7h7"))
        assertNull(BiliParser.parseInput("https://b23.tv/av80433022"))
        assertNull(BiliParser.parseInput("https://bili2233.cn/BV1GJ411x7h7"))
    }

    @Test
    fun parseInputInvalid() {
        assertNull(BiliParser.parseInput("今天天气不错"))
        assertNull(BiliParser.parseInput(""))
        assertNull(BiliParser.parseInput("   "))
        assertNull(BiliParser.parseInput("BV123"))
        assertNull(BiliParser.parseInput("https://www.bilibili.com/"))
        assertNull(BiliParser.parseInput("https://www.google.com/search?q=BV1GJ411x7h7x"))
    }

    // ---------- parseView ----------

    @Test
    fun parseViewFixture() {
        val info = BiliParser.parseView(fixture("view.json"))
        assertEquals("BV1GJ411x7h7", info.bvid)
        assertEquals(80433022L, info.aid)
        assertTrue(info.title.contains("Never Gonna Give You Up"))
        assertTrue(info.coverUrl.startsWith("http"))
        assertEquals(213, info.durationSec)
        assertEquals("索尼音乐中国", info.ownerName)
        assertEquals(1, info.pages.size)
        val page = info.pages[0]
        assertEquals(137649199L, page.cid)
        assertEquals(1, page.page)
        assertEquals("Never Gonna Give You Up - Rick Astley", page.part)
        assertEquals(213, page.durationSec)
    }

    @Test
    fun parseViewErrorThrows() {
        try {
            BiliParser.parseView(fixture("play_error.json"))
            fail("应当抛出 BiliException")
        } catch (e: BiliException) {
            assertEquals(-404, e.code)
            assertEquals("啥都木有", e.message)
        }
    }

    @Test
    fun parseViewWithoutPagesFallsBackToCid() {
        val json = """{"code":0,"message":"0","data":{"bvid":"BV1xx411c7mD","aid":123,"title":"t","pic":"http://x/y.jpg","duration":10,"cid":456,"owner":{"name":"up"}}}"""
        val info = BiliParser.parseView(json)
        assertEquals(1, info.pages.size)
        assertEquals(456L, info.pages[0].cid)
        assertEquals("up", info.ownerName)
    }

    // ---------- parsePlay ----------

    @Test
    fun parsePlayDashFixture() {
        val play = BiliParser.parsePlay(fixture("play.json"))
        assertEquals(64, play.currentQuality)
        // 每档清晰度只保留一条视频轨，AVC 优先；按清晰度降序
        assertEquals(listOf(32, 16), play.streams.map { it.qualityId })
        val top = play.streams[0]
        assertTrue(top.isDash)
        assertEquals(7, top.codecId)
        assertEquals("480P 清晰", top.label)
        assertTrue(!top.videoUrl.isNullOrEmpty())
        assertEquals(2, top.videoBackupUrls.size)
        assertTrue(!top.audioUrl.isNullOrEmpty())
        assertEquals(2, top.audioBackupUrls.size)
        assertEquals(30280, top.audioId)
        assertEquals(786766L, top.videoBandwidth)
        assertEquals(203786L, top.audioBandwidth)
        assertNull(top.directUrl)
        for (stream in play.streams) {
            assertTrue(!stream.videoUrl.isNullOrEmpty())
            assertTrue(!stream.audioUrl.isNullOrEmpty())
            assertEquals(7, stream.codecId)
            assertEquals(30280, stream.audioId)
        }
        assertEquals(350253L, play.streams[1].videoBandwidth)
        // 清晰度列表来自 accept_quality / accept_description
        assertEquals(listOf(112, 80, 64, 32, 16), play.qualityOptions.map { it.qn })
        assertEquals("高清 1080P+", play.qualityOptions[0].label)
        assertEquals("流畅 360P", play.qualityOptions[4].label)
        assertEquals(listOf(true, true, true, false, false), play.qualityOptions.map { it.needLogin })
        // streamFor：精确匹配，匹配不到回退最高清晰度
        assertEquals(32, play.streamFor(0)?.qualityId)
        assertEquals(16, play.streamFor(16)?.qualityId)
        assertEquals(32, play.streamFor(80)?.qualityId)
    }

    @Test
    fun parsePlayDurlFixture() {
        val play = BiliParser.parsePlay(fixture("play_durl.json"))
        assertEquals(64, play.currentQuality)
        assertEquals(1, play.streams.size)
        val stream = play.streams[0]
        assertFalse(stream.isDash)
        assertEquals(64, stream.qualityId)
        assertEquals("720P 高清", stream.label)
        assertEquals(7, stream.codecId)
        assertTrue(!stream.directUrl.isNullOrEmpty())
        assertEquals(51973319L, stream.sizeBytes)
        assertNull(stream.videoUrl)
        assertNull(stream.audioUrl)
        assertEquals(listOf(64, 16), play.qualityOptions.map { it.qn })
        assertEquals(listOf(false, true), play.qualityOptions.map { it.needLogin })
    }

    @Test
    fun parsePlayErrorThrows() {
        try {
            BiliParser.parsePlay(fixture("play_error.json"))
            fail("应当抛出 BiliException")
        } catch (e: BiliException) {
            assertEquals(-404, e.code)
            assertEquals("啥都木有", e.message)
        }
    }

    @Test
    fun parsePlayWithoutStreams() {
        val play = BiliParser.parsePlay("""{"code":0,"message":"0","data":{"quality":0}}""")
        assertTrue(play.streams.isEmpty())
        assertTrue(play.qualityOptions.isEmpty())
        assertNull(play.streamFor(0))
    }

    @Test
    fun parsePlaySkipsDolbyAndFlacAudio() {
        val json = """{"code":0,"data":{"quality":80,"accept_quality":[80],"accept_description":["高清 1080P"],"dash":{
            "video":[{"id":80,"codecid":7,"baseUrl":"https://v/avc.m4s","backupUrl":["https://v/avc-b1.m4s"],"bandwidth":100}],
            "audio":[{"id":30250,"baseUrl":"https://a/dolby.m4s","bandwidth":300},
                     {"id":30251,"baseUrl":"https://a/flac.m4s","bandwidth":400},
                     {"id":30216,"baseUrl":"https://a/aac16.m4s","backup_url":["https://a/aac16-b1.m4s"],"bandwidth":50}]}}}"""
        val play = BiliParser.parsePlay(json)
        assertEquals(1, play.streams.size)
        val stream = play.streams[0]
        assertEquals(30216, stream.audioId)
        assertEquals("https://a/aac16.m4s", stream.audioUrl)
        assertEquals(listOf("https://a/aac16-b1.m4s"), stream.audioBackupUrls)
        assertEquals(listOf("https://v/avc-b1.m4s"), stream.videoBackupUrls)
        assertEquals(listOf(false), play.qualityOptions.map { it.needLogin })
    }

    @Test
    fun parsePlayPrefersAvcOverHevc() {
        val json = """{"code":0,"data":{"quality":64,"dash":{"video":[
            {"id":64,"codecid":12,"baseUrl":"https://v/hevc.m4s","bandwidth":10},
            {"id":64,"codecid":13,"baseUrl":"https://v/av1.m4s","bandwidth":20},
            {"id":64,"codecid":7,"baseUrl":"https://v/avc.m4s","bandwidth":30}],"audio":[]}}}"""
        val play = BiliParser.parsePlay(json)
        assertEquals(1, play.streams.size)
        assertEquals("https://v/avc.m4s", play.streams[0].videoUrl)
        assertEquals(7, play.streams[0].codecId)
        assertNull(play.streams[0].audioUrl)
    }

    // ---------- qualityLabel ----------

    @Test
    fun qualityLabelTable() {
        assertEquals("240P 极速", BiliParser.qualityLabel(6))
        assertEquals("360P 流畅", BiliParser.qualityLabel(16))
        assertEquals("480P 清晰", BiliParser.qualityLabel(32))
        assertEquals("720P 高清", BiliParser.qualityLabel(64))
        assertEquals("1080P 高清", BiliParser.qualityLabel(80))
        assertEquals("1080P+ 高码率", BiliParser.qualityLabel(112))
        assertEquals("1080P60", BiliParser.qualityLabel(116))
        assertEquals("4K", BiliParser.qualityLabel(120))
        assertEquals("HDR 真彩", BiliParser.qualityLabel(125))
        assertEquals("杜比视界", BiliParser.qualityLabel(126))
        assertEquals("8K 超高清", BiliParser.qualityLabel(127))
    }
}
