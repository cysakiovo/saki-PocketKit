package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 搜狐解析器离线夹具测试：v4 info → VideoInfo / 各档 m3u8，文章页 → bid/vid 候选。 */
class SohuExtractorTest {

    private val ref = SourceRef(Platform.SOHU, "762973697", 1, "", "https://www.sohu.com/a/762973697_1")

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("sohu/" + name)!!
            .bufferedReader().use { it.readText() }

    private fun info(): JsonObject =
        JsonParser.parseString(fixture("info.json")).asJsonObject.getAsJsonObject("data")

    @Test
    fun buildInfoReadsTitleCoverDurationAndOwner() {
        val v = SohuExtractor.buildInfo(info(), ref)
        assertEquals("合成搜狐标题", v.title)
        assertEquals("https://example.invalid/sohu-cover.jpg", v.coverUrl)
        assertEquals(180, v.durationSec)
        assertEquals("合成作者", v.ownerName)
        assertEquals(Platform.SOHU, v.platform)
        assertEquals("762973697", v.sourceId)
        assertEquals(1, v.pages.size)
        assertEquals("762973697", v.pages[0].key)
    }

    @Test
    fun candidatesKeepOnlyHttpUrlsInQualityOrder() {
        val cands = SohuExtractor.candidatesOf(info())
        assertEquals(listOf("nor", "high", "super", "super_265"), cands.map { it.first.key })
        assertEquals(listOf(10, 20, 30, 35), cands.map { it.first.qn })
        assertEquals(listOf("流畅", "标清", "高清", "高清 H265"), cands.map { it.first.label })
        assertEquals("https://example.invalid/sohu-nor.m3u8", cands[0].second)
        assertEquals("https://example.invalid/sohu-super-265.m3u8", cands[3].second)
    }

    @Test
    fun feeFlagIsFalseForFreeVideo() {
        assertFalse(SohuExtractor.feeOf(info()))
    }

    @Test
    fun bidAndVidCandidatesComeFromArticleHtml() {
        val html = fixture("article.html")
        assertTrue(SohuExtractor.bidCandidates(html).contains("762973697"))
        val vids = SohuExtractor.vidCandidates(html, "https://www.sohu.com/v123456789.shtml")
        assertTrue(vids.contains("987654321"))
        assertTrue(vids.contains("123456789"))
    }

    @Test
    fun siteOfReadsExtra() {
        assertEquals("2", SohuExtractor.siteOf(ref.copy(extra = mapOf("site" to "2"))))
        assertEquals("", SohuExtractor.siteOf(ref))
    }
}
