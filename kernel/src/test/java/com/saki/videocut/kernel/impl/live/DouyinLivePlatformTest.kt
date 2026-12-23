package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonParser
import com.saki.videocut.live.LiveErrorCode
import com.saki.videocut.live.LiveException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 抖音平台纯函数测试：只读 kernel/src/test/resources/live/douyin/ 下的手写样本，不打网络。
 * 样本结构按 2026-12-23 实测匿名接口的真实响应裁剪。
 */
class DouyinLivePlatformTest {

    private fun sample(path: String): String =
        javaClass.classLoader.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }

    private fun obj(path: String) = JsonParser.parseString(sample(path)).asJsonObject

    /* ------------------------------------------------------------ 链接 */

    @Test
    fun matches_recognizesLiveLinksOnly() {
        assertTrue(DouyinLivePlatform.matches("https://live.douyin.com/604512334242"))
        assertTrue(DouyinLivePlatform.matches("https://v.douyin.com/iRNBho6u/"))
        assertTrue(DouyinLivePlatform.matches("https://www.iesdouyin.com/share/live/7722459729020799778"))
        assertTrue(DouyinLivePlatform.matches("https://webcast.amemv.com/webcast/reflow/7722459729020799778"))
        assertFalse(DouyinLivePlatform.matches("https://www.douyin.com/video/123456"))
        assertFalse(DouyinLivePlatform.matches("https://www.douyin.com/"))
        assertFalse(DouyinLivePlatform.matches("https://www.douyin.com/share/video/123456"))
    }

    @Test
    fun roomIdFromUrl_coversWebRidShareReflowAndQuery() {
        assertEquals(
            "604512334242",
            DouyinLivePlatform.roomIdFromUrl("https://live.douyin.com/604512334242?is_from_web=1")
        )
        assertEquals(
            "7722459729020799778",
            DouyinLivePlatform.roomIdFromUrl("https://www.iesdouyin.com/share/live/7722459729020799778?region=CN")
        )
        assertEquals(
            "7722459729020799778",
            DouyinLivePlatform.roomIdFromUrl("https://webcast.amemv.com/webcast/reflow/7722459729020799778")
        )
        assertEquals(
            "123456",
            DouyinLivePlatform.roomIdFromUrl("https://live.douyin.com/?web_rid=123456")
        )
        // 短链在纯函数里不展开（要联网），由 resolveRoomId 处理
        assertNull(DouyinLivePlatform.roomIdFromUrl("https://v.douyin.com/iRNBho6u/"))
    }

    /* ------------------------------------------------------------ 房间 */

    @Test
    fun parseRoomEnter_mapsRoomAndDedupesQualities() {
        val session = DouyinLivePlatform.parseRoomEnter(
            obj("live/douyin/room_enter.json"),
            "604512334242",
            "https://live.douyin.com/604512334242"
        )
        val room = session.room
        assertEquals("douyin", room.platform)
        assertEquals("604512334242", room.roomId)
        assertEquals("Sample Douyin Room", room.title)
        assertEquals("DouyinAnchor", room.anchor)
        assertEquals("王者荣耀", room.area)
        assertEquals(12345L, room.online ?: -1L)
        assertTrue(room.isLiving)
        assertEquals("https://live.douyin.com/604512334242", room.sourceUrl)
        assertEquals("https://p3-webcast-sign.douyinpic.com/cover.webp", room.coverUrl)
        // 原画 > 蓝光 > 超清 > 高清 > 标清 > 流畅；FULL_HD1/HD1 等别名按 URL 集合去重，ao 纯音频档剔除
        assertEquals(listOf("原画", "蓝光", "超清", "高清", "标清", "流畅"), room.nativeQualities)
        assertNull(session.noteCode)
        assertEquals(12, session.streams.size)
        assertEquals(12, session.streams.map { it.url }.distinct().size)

        val first = session.streams[0]
        assertTrue(first.isHls)
        assertEquals("原画", first.quality)
        assertTrue(first.url.startsWith("https://"))
        assertTrue(first.url.contains("_or4/index.m3u8"))
        assertEquals("https://live.douyin.com", first.headers["Referer"])
        assertEquals(DouyinSign.USER_AGENT, first.headers["User-Agent"])
        assertFalse(first.headers.containsKey("Cookie"))

        val second = session.streams[1]
        assertTrue(second.isFlv)
        assertEquals("原画", second.quality)
        assertTrue(second.url.startsWith("https://"))
        assertTrue(second.url.contains("_or4.flv"))

        assertTrue(session.streams.none { it.url.contains("only_audio") })
        assertTrue(session.streams.none { it.url.contains("_ao.") || it.url.contains("_ao/") })
    }

    @Test
    fun parseRoomEnter_offlineRoomHasNoStreamsAndOfflineNote() {
        val root = obj("live/douyin/room_enter.json").deepCopy()
        val room = root.getAsJsonObject("data").getAsJsonArray("data")[0].asJsonObject
        room.addProperty("status", 4)
        val session = DouyinLivePlatform.parseRoomEnter(root, "604512334242", "")
        assertFalse(session.room.isLiving)
        assertTrue(session.streams.isEmpty())
        assertTrue(session.room.nativeQualities.isEmpty())
        assertNull(session.room.online)
        assertEquals(LiveErrorCode.OFFLINE, session.noteCode)
    }

    @Test
    fun parseRoomEnter_nonZeroStatusThrowsRoomMissing() {
        val root = JsonParser.parseString("""{"status_code":4001038,"data":{"prompts":"该内容暂时无法查看"}}""")
            .asJsonObject
        try {
            DouyinLivePlatform.parseRoomEnter(root, "999999999999", "")
            fail("expected LiveException")
        } catch (e: LiveException) {
            assertEquals(LiveErrorCode.ROOM_MISSING, e.code)
            assertEquals(4001038, e.detail)
        }
    }

    @Test
    fun parseReflow_prefersOwnerWebRidAsRoomId() {
        val root = JsonParser.parseString(
            """
            {"status_code":0,"data":{
              "room":{"title":"Reflow Room","status":2,
                "owner":{"nickname":"ReflowAnchor","web_rid":"604512334242"},
                "cover":{"url_list":["https://p3-webcast-sign.douyinpic.com/r.webp"]},
                "room_view_stats":{"display_value":321}},
              "user":{"nickname":"U"}
            }}
            """.trimIndent()
        ).asJsonObject
        val session = DouyinLivePlatform.parseReflow(root, "7722459729020799778")
        assertEquals("604512334242", session.room.roomId)
        assertEquals("https://live.douyin.com/604512334242", session.room.sourceUrl)
        assertEquals("Reflow Room", session.room.title)
        assertEquals("ReflowAnchor", session.room.anchor)
        assertEquals(321L, session.room.online ?: -1L)
        assertTrue(session.room.isLiving)
        // 样本里没有 stream_url → 在播但无线索
        assertTrue(session.streams.isEmpty())
        assertEquals(LiveErrorCode.EMPTY, session.noteCode)
    }

    /* ------------------------------------------------------------ 清晰度 / 线路 */

    @Test
    fun normalizeQualityLabel_mapsDouyinTokens() {
        assertEquals("原画", DouyinLivePlatform.normalizeQualityLabel("origin", "origin"))
        assertEquals("蓝光", DouyinLivePlatform.normalizeQualityLabel("FULL_HD1", "FULL_HD1"))
        assertEquals("超清", DouyinLivePlatform.normalizeQualityLabel("HD1", "HD1"))
        assertEquals("高清", DouyinLivePlatform.normalizeQualityLabel("SD2", "SD2"))
        assertEquals("标清", DouyinLivePlatform.normalizeQualityLabel("sd1", "sd1"))
        assertEquals("流畅", DouyinLivePlatform.normalizeQualityLabel("md", "md"))
        assertEquals("超清", DouyinLivePlatform.normalizeQualityLabel("超清", "hd"))
    }

    @Test
    fun parseQualities_returnsEmptyForNullStreamUrl() {
        assertTrue(DouyinLivePlatform.parseQualities(null).isEmpty())
        assertTrue(DouyinLivePlatform.parseStreams(null).isEmpty())
    }

    /* ------------------------------------------------------------ 广场 / 分区 */

    @Test
    fun parseFeed_mapsCardsAndFallbackArea() {
        val cards = DouyinLivePlatform.parseFeed(obj("live/douyin/feed.json"))
        assertEquals(2, cards.size)

        val first = cards[0]
        assertEquals("douyin", first.platform)
        assertEquals("604512334242", first.roomId)
        assertEquals("Feed Room", first.title)
        assertEquals("FeedAnchor", first.anchor)
        assertEquals("游戏", first.area)
        assertEquals(9876L, first.online ?: -1L)
        assertEquals("https://live.douyin.com/604512334242", first.sourceUrl)
        assertTrue(first.coverUrl!!.startsWith("https://p3-webcast-sign.douyinpic.com/c.webp"))
        assertTrue(first.avatarUrl!!.startsWith("https://p3.douyinpic.com/a.jpeg"))

        val second = cards[1]
        assertEquals("148108118778", second.roomId)
        assertEquals("Second Room", second.title)
        assertEquals("Anchor2", second.anchor)
        assertEquals("热门推荐", second.area)
        assertEquals(42L, second.online ?: -1L)
        assertNull(second.coverUrl)
        assertNull(second.avatarUrl)
    }

    @Test
    fun extractCategoryData_readsEscapedNextPayload() {
        val data = DouyinLivePlatform.extractCategoryData(sample("live/douyin/categories.html"))
        assertNotNull(data)
        val groups = DouyinLivePlatform.parseAreas(data!!)
        assertEquals(2, groups.size)

        assertEquals("聊天", groups[0].name)
        assertEquals(listOf("聊天"), groups[0].areas.map { it.name })
        assertEquals("101,4", groups[0].areas[0].id)

        assertEquals("游戏", groups[1].name)
        assertEquals(listOf("游戏", "王者荣耀", "王者荣耀：世界"), groups[1].areas.map { it.name })
        assertEquals("103,4", groups[1].areas[0].id)
        assertEquals("1010045,1", groups[1].areas[1].id)
        assertEquals("103,4", groups[1].areas[1].parentId)
        assertEquals("游戏", groups[1].areas[1].group)
    }

    @Test
    fun extractCategoryData_returnsNullWhenMarkerMissing() {
        assertNull(DouyinLivePlatform.extractCategoryData("<html></html>"))
    }

    @Test
    fun parsePartitionCards_mapsCards() {
        val cards = DouyinLivePlatform.parsePartitionCards(obj("live/douyin/partition_rooms.json"))
        assertEquals(2, cards.size)

        val first = cards[0]
        assertEquals("802636221848", first.roomId)
        assertEquals("Sample Partition Room", first.title)
        assertEquals("PAnchor", first.anchor)
        assertEquals("星尘", first.area)
        assertEquals(52L, first.online ?: -1L)
        assertTrue(first.coverUrl!!.startsWith("https://p3-webcast-sign.douyinpic.com/pc.webp"))
        assertTrue(first.avatarUrl!!.startsWith("https://p3.douyinpic.com/p.jpeg"))

        val second = cards[1]
        assertEquals("808227475041", second.roomId)
        assertEquals("AnchorN", second.title)
        assertNull(second.area)
        assertEquals(7L, second.online ?: -1L)
    }
}
