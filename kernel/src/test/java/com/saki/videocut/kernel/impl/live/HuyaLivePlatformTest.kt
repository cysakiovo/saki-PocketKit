package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonParser
import com.saki.videocut.live.LiveErrorCode
import com.saki.videocut.live.LiveException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 虎牙平台纯函数测试：只读 kernel/src/test/resources/live/huya/ 下的手写样本，不打网络。
 */
class HuyaLivePlatformTest {

    private fun sample(path: String): String =
        javaClass.classLoader.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }

    private fun obj(path: String) = JsonParser.parseString(sample(path)).asJsonObject

    @Test
    fun roomIdFromUrl_requiresNumericId() {
        assertEquals("441195", HuyaLivePlatform.roomIdFromUrl("https://www.huya.com/441195"))
        assertNull(HuyaLivePlatform.roomIdFromUrl("https://www.huya.com/baozha"))
    }

    @Test
    fun parseProfileRoom_mapsRoomAndLines() {
        val session = HuyaLivePlatform.parseProfileRoom(
            obj("live/huya/profile_room.json"),
            "441195",
            "https://www.huya.com/441195"
        )
        val room = session.room
        assertEquals("huya", room.platform)
        assertEquals("441195", room.roomId)
        assertEquals("Sample Huya Room", room.title)
        assertEquals("HuyaAnchor", room.anchor)
        assertEquals("Sample Game", room.area)
        assertEquals(55555L, room.online ?: -1L)
        assertTrue(room.isLiving)
        assertEquals(listOf("Blu-ray 8M", "Original"), room.nativeQualities)
        assertNull(session.noteCode)

        assertEquals(2, session.streams.size)
        val flv = session.streams[0]
        assertTrue(flv.isFlv)
        assertTrue(flv.quality.startsWith("Blu-ray 8M"))
        assertTrue(flv.quality.endsWith("TX"))
        assertTrue(flv.url.contains(".flv?"))

        val hls = session.streams[1]
        assertTrue(hls.isHls)
        assertTrue(hls.url.contains(".m3u8?"))
        assertFalse(hls.quality.isBlank())
    }

    @Test
    fun parseStreams_returnsEmptyWhenNoStream() {
        val data = JsonParser.parseString("""{"liveStatus":"OFF"}""").asJsonObject
        assertTrue(HuyaLivePlatform.parseStreams(data).isEmpty())
        assertTrue(HuyaLivePlatform.rateNames(data).isEmpty())
    }

    @Test
    fun parseAreas_usesDesktopHomeMarkup() {
        val html = """
            <a href="https://www.huya.com/g/1" target="_blank" data-gid="1">LOL</a>
            <a href="https://www.huya.com/g/4" target="_blank">穿越火线</a>
            <a href="https://www.huya.com/g/1" target="_blank">重复</a>
            <a href="//m.huya.com/g/9">手机版链接不参与</a>
        """.trimIndent()
        val groups = HuyaLivePlatform.parseAreas(html)
        assertEquals(1, groups.size)
        assertEquals(listOf("1", "4"), groups[0].areas.map { it.id })
        assertEquals(listOf("LOL", "穿越火线"), groups[0].areas.map { it.name })
    }

    @Test
    fun parseSearch_readsDesktopSsrCards() {
        val html = """
            <div class="game-live-item">
              <a href="https://www.huya.com/201905" class="video-info">
                <img data-original="https://anchor.msstatic.com/cover.jpg">
                <span class="title" title="样例标题"></span>
                <span class="nick" title="样例主播"></span>
                <i class="js-num">18.7万</i>
                <a href="https://www.huya.com/g/1" title="英雄联盟"></a>
              </a>
            </div>
        """.trimIndent()
        val page = HuyaLivePlatform.parseSearch(html)
        assertEquals(1, page.cards.size)
        val card = page.cards[0]
        assertEquals("201905", card.roomId)
        assertEquals("样例标题", card.title)
        assertEquals("样例主播", card.anchor)
        assertEquals("https://www.huya.com/201905", card.sourceUrl)
        assertEquals("英雄联盟", card.area)
        assertEquals(187000L, card.online)
    }

    @Test
    fun parseProfileRoom_throwsWhenRoomMissing() {
        try {
            HuyaLivePlatform.parseProfileRoom(
                obj("live/huya/profile_room_missing.json"),
                "999999",
                "https://www.huya.com/999999"
            )
            fail("expected LiveException")
        } catch (e: LiveException) {
            assertEquals(LiveErrorCode.ROOM_MISSING, e.code)
            assertEquals(422, e.detail)
        }
    }
}
