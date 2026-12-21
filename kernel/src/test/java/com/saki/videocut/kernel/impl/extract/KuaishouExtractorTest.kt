package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 快手解析器离线夹具测试：详情页 __APOLLO_STATE__ → KsDetail → VideoInfo / PlayResult。 */
class KuaishouExtractorTest {

    private val photoId = "3xabcdefghijk"

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("kuaishou/" + name)!!
            .bufferedReader().use { it.readText() }

    private fun detail(): KuaishouExtractor.KsDetail {
        val parsed = KuaishouExtractor.parseDetailHtml(fixture("detail.html"), photoId)
        assertNotNull("详情页里应当能解析出 photo 实体", parsed)
        return parsed!!
    }

    @Test
    fun detailHtmlParsesCaptionDurationCountsAndAuthor() {
        val d = detail()
        assertEquals(photoId, d.id)
        assertEquals("合成快手标题", d.caption)
        assertEquals(16033L, d.durationMs)
        assertEquals(16, d.durationSec)
        assertEquals("https://example.invalid/ks-cover.jpg", d.coverUrl)
        assertEquals("合成作者", d.authorName)
        assertEquals("ksuser001", d.authorId)
        assertEquals(1700000000000L, d.timestampMs)
        assertEquals(12000L, d.views)
        assertEquals(52238L, d.likes)
        assertEquals(3, d.reps.size)
    }

    @Test
    fun buildInfoUsesDetailFields() {
        val info = KuaishouExtractor.buildInfo(detail())
        assertEquals("合成快手标题", info.title)
        assertEquals(16, info.durationSec)
        assertEquals("https://example.invalid/ks-cover.jpg", info.coverUrl)
        assertEquals("合成作者", info.ownerName)
        assertEquals(photoId, info.bvid)
        assertEquals("https://www.kuaishou.com/short-video/" + photoId, info.sourceUrl)
        assertEquals(1, info.pages.size)
        assertEquals(photoId, info.pages[0].key)
        assertEquals(12000L, info.stats.views)
        assertEquals(52238L, info.stats.likes)
    }

    @Test
    fun buildPlaySortsByShortSideAndKeepsHevc() {
        val play = KuaishouExtractor.buildPlay(detail(), 0)
        assertEquals(3, play.streams.size)
        assertEquals(listOf(10, 20, 30), play.streams.map { it.qualityId })
        assertEquals(
            listOf("标清 540P H264", "高清 720P H264", "高清 720P HEVC"),
            play.streams.map { it.label }
        )
        assertEquals("https://example.invalid/ks-540.mp4", play.streams[0].directUrl)
        val hd = play.streams[1]
        assertEquals("https://example.invalid/ks-720.mp4", hd.directUrl)
        assertEquals(listOf("https://example.invalid/ks-720-bak.mp4"), hd.directBackupUrls)
        assertEquals(1200000L, hd.videoBandwidth)
        assertEquals(2400000L, hd.sizeBytes)
        assertEquals(7, hd.codecId)
        assertEquals("mp4", hd.container)
        assertEquals(12, play.streams[2].codecId)
        assertEquals(20, play.currentQuality)
    }

    @Test
    fun buildPlayHonoursRequestedQuality() {
        val play = KuaishouExtractor.buildPlay(detail(), 30)
        assertEquals(30, play.currentQuality)
        assertEquals(listOf(10, 20, 30), play.qualityOptions.map { it.qn })
    }

    @Test
    fun parseDetailHtmlReturnsNullWithoutApolloState() {
        assertNull(KuaishouExtractor.parseDetailHtml("<html><body>风控退化页</body></html>", photoId))
    }
}
