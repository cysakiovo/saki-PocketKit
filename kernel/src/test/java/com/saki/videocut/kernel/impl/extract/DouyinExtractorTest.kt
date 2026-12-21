package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonObject
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 抖音解析器离线夹具测试：分享页 _ROUTER_DATA → VideoInfo，以及播放地址拼装。 */
class DouyinExtractorTest {

    private val id = "7300000000000000001"

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("douyin/" + name)!!
            .bufferedReader().use { it.readText() }

    private fun item(): JsonObject {
        val root = DouyinExtractor.routerJson(fixture("share.html"))
        assertNotNull("分享页里应当能取出 _ROUTER_DATA", root)
        val holder = DouyinExtractor.itemHolder(root!!)
        assertNotNull("应当能定位到 videoInfoRes", holder)
        return holder!!.getAsJsonArray("item_list")[0].asJsonObject
    }

    @Test
    fun sharePageParsesTitleDurationCoverAndAuthor() {
        val info = DouyinExtractor.buildInfo(item(), id)
        assertEquals("合成抖音标题", info.title)
        assertEquals(16, info.durationSec)
        assertEquals("https://example.invalid/dy-cover.jpg", info.coverUrl)
        assertEquals("合成作者", info.ownerName)
        assertEquals(id, info.bvid)
        assertEquals(id, info.sourceId)
        assertEquals("https://www.iesdouyin.com/share/video/" + id, info.sourceUrl)
        assertEquals(Platform.DOUYIN, info.platform)
        assertEquals(1, info.pages.size)
        assertEquals(id, info.pages[0].key)
        assertEquals(16, info.pages[0].durationSec)
    }

    @Test
    fun sharePageParsesStatsAndPubTime() {
        val info = DouyinExtractor.buildInfo(item(), id)
        assertEquals(1700000000L, info.pubTime)
        assertEquals(12345L, info.stats.views)
        assertEquals(678L, info.stats.likes)
        assertEquals(90L, info.stats.favorites)
        assertEquals(12L, info.stats.replies)
        assertEquals(3L, info.stats.shares)
    }

    @Test
    fun playUrlAndRatioAreAssembledFromUri() {
        assertEquals(
            "https://aweme.snssdk.com/aweme/v1/play/?video_id=v0300fg10000synthetic&ratio=720p&line=0",
            DouyinExtractor.playUrl("v0300fg10000synthetic", "720p", 0, false)
        )
        assertEquals(
            "https://aweme.snssdk.com/aweme/v1/playwm/?video_id=v0300fg10000synthetic&ratio=1080p&line=1",
            DouyinExtractor.playUrl("v0300fg10000synthetic", "1080p", 1, true)
        )
        assertEquals("1080p", DouyinExtractor.ratioOf("https://example.invalid/a.mp4?ratio=1080p&line=0"))
        assertEquals("", DouyinExtractor.ratioOf("https://example.invalid/a.mp4"))
    }

    @Test
    fun tiersDependOnShortSide() {
        assertEquals(listOf(1080 to "1080p", 720 to "720p", 540 to "540p"), DouyinExtractor.tiersFor(1080))
        assertEquals(listOf(720 to "720p", 540 to "540p"), DouyinExtractor.tiersFor(720))
        assertEquals(listOf(540 to "540p"), DouyinExtractor.tiersFor(360))
    }

    @Test
    fun routerJsonReturnsNullWithoutRouterData() {
        assertNull(DouyinExtractor.routerJson("<html><body>没有数据</body></html>"))
    }
}
