package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 微博解析器离线夹具测试：statuses/show 响应 → VideoInfo 与各档直链。 */
class WeiboExtractorTest {

    private val ref = SourceRef(
        Platform.WEIBO,
        "5000000000000001",
        1,
        "",
        "https://weibo.com/detail/5000000000000001"
    )

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("weibo/" + name)!!
            .bufferedReader().use { it.readText() }

    private fun status(): JsonObject = JsonParser.parseString(fixture("status.json")).asJsonObject

    private fun mediaInfo(): JsonObject =
        status().getAsJsonObject("page_info").getAsJsonObject("media_info")

    @Test
    fun buildInfoReadsTextCoverDurationAndOwner() {
        val info = WeiboExtractor.buildInfo(status(), ref)
        assertEquals("合成微博正文 #合成话题#", info.title)
        assertEquals("https://example.invalid/wb-cover.jpg", info.coverUrl)
        assertEquals(42, info.durationSec)
        assertEquals("合成作者", info.ownerName)
        assertEquals("5000000000000001", info.sourceId)
        assertEquals(1, info.pages.size)
        assertEquals("5000000000000001", info.pages[0].key)
    }

    @Test
    fun hasVideoDetectsPlaybackList() {
        assertTrue(WeiboExtractor.hasVideo(mediaInfo()))
    }

    @Test
    fun buildStreamsSortsByHeightAndSkipsPreviewImages() {
        val streams = WeiboExtractor.buildStreams(mediaInfo())
        assertEquals(3, streams.size)
        assertEquals(listOf(1080, 720, 480), streams.map { it.qualityId })
        assertEquals(listOf("1080P", "720P", "480P"), streams.map { it.label })
        assertEquals("https://example.invalid/wb-1080.mp4", streams[0].directUrl)
        assertEquals(23456789L, streams[0].sizeBytes)
        assertEquals("https://example.invalid/wb-720.mp4", streams[1].directUrl)
        assertEquals("https://example.invalid/wb-480.mp4", streams[2].directUrl)
        assertTrue(streams.all { it.container == "mp4" })
    }

    @Test
    fun parseIdUnderstandsDetailStatusAndTvUrls() {
        val fid = WeiboExtractor.parseId("https://weibo.com/tv/show/1034:abcdef12")
        assertNotNull(fid)
        assertEquals("fid", fid!!.type)
        assertEquals("1034:abcdef12", fid.fid)
        val mid = WeiboExtractor.parseId("https://weibo.com/detail/5000000000000001")
        assertEquals("5000000000000001", mid!!.id)
        assertEquals("mid", mid.type)
        val bid = WeiboExtractor.parseId("https://weibo.com/1234567890/ABCdef123")
        assertEquals("ABCdef123", bid!!.id)
        assertEquals("bid", bid.type)
    }

    @Test
    fun mimeContainerAndJsonpHelpers() {
        assertTrue(WeiboExtractor.isVideoMime("video/mp4"))
        assertTrue(WeiboExtractor.isVideoMime(""))
        assertFalse(WeiboExtractor.isVideoMime("image/jpeg"))
        assertEquals("m3u8", WeiboExtractor.containerOf("https://example.invalid/a.m3u8?token=1"))
        assertEquals("mp4", WeiboExtractor.containerOf("https://example.invalid/a.mp4"))
        val jsonp = WeiboExtractor.extractJsonp("cb({\"a\":1})", "cb")
        assertNotNull(jsonp)
        assertEquals(1, jsonp!!.get("a").asInt)
    }
}
