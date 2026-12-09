package com.saki.videocut.live

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * B 站解析器的纯函数测试：只读 app/src/test/resources/live/bilibili/ 下的手写样本，不打网络。
 */
class BiliLiveResolverTest {

    private fun sample(path: String): String =
        javaClass.classLoader.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }

    private fun obj(path: String) = JsonParser.parseString(sample(path)).asJsonObject

    @Test
    fun roomIdFromUrl_takesFirstNumberInPath() {
        assertEquals("5440", BiliLiveResolver.roomIdFromUrl("https://live.bilibili.com/5440"))
        assertEquals("5440", BiliLiveResolver.roomIdFromUrl("live.bilibili.com/h5/5440"))
        assertEquals("26256209", BiliLiveResolver.roomIdFromUrl("https://live.bilibili.com/blanc/26256209?share=1"))
        assertNull(BiliLiveResolver.roomIdFromUrl("https://live.bilibili.com/"))
    }

    @Test
    fun parseRoomInit_readsRealRoomId() {
        assertEquals("5440", BiliLiveResolver.parseRoomInit(obj("live/bilibili/room_init.json")))
    }

    @Test
    fun parseRoomInit_rejectsFailedCode() {
        val failed = JsonParser.parseString("""{"code":-400,"message":"room not exist"}""").asJsonObject
        assertNull(BiliLiveResolver.parseRoomInit(failed))
    }

    @Test
    fun parseRoomBaseInfo_mapsRoomFields() {
        val room = BiliLiveResolver.parseRoomBaseInfo(
            obj("live/bilibili/room_base_info.json"),
            "5440",
            "https://live.bilibili.com/5440"
        )
        assertEquals("bilibili", room.platform)
        assertEquals("5440", room.roomId)
        assertEquals("Sample Room Title", room.title)
        assertEquals("SampleAnchor", room.anchor)
        assertEquals("Sample Area", room.area)
        assertEquals(12345L, room.online ?: -1L)
        assertTrue(room.isLiving)
        assertNotNull(room.coverUrl)
        assertEquals("https://live.bilibili.com/5440", room.sourceUrl)
    }

    @Test
    fun parseRoomBaseInfo_throwsWhenRoomMissing() {
        val failed = JsonParser.parseString("""{"code":0,"data":{"by_room_ids":{}}}""").asJsonObject
        try {
            BiliLiveResolver.parseRoomBaseInfo(failed, "5440", "https://live.bilibili.com/5440")
            fail("expected LiveException")
        } catch (e: LiveException) {
            assertTrue(e.reasonRes != 0)
        }
    }

    @Test
    fun parsePlayInfo_putsHlsFirstAndJoinsHostBaseUrlExtra() {
        val streams = BiliLiveResolver.parsePlayInfo(sample("live/bilibili/play_info.json"))
        assertEquals(2, streams.size)

        val hls = streams[0]
        assertTrue(hls.isHls)
        assertEquals("HD", hls.quality)
        assertEquals(
            "https://d1--cn-gotcha104.bilivideo.com/live-bvc/541386/live_sample_ygdc5_2500.m3u8" +
                "?expires=1796790401&len=0&oi=143243424&pt=web&qn=250",
            hls.url
        )
        assertTrue(hls.headers.keys.any { it.equals("Referer", ignoreCase = true) })

        val flv = streams[1]
        assertTrue(flv.isFlv)
        assertTrue(flv.url.contains(".flv?"))
        assertEquals("HD", flv.quality)
    }

    @Test
    fun parsePlayInfo_fallsBackToQnNumberWhenDescMissing() {
        val json = """
            {"code":0,"data":{"playurl_info":{"playurl":{
              "g_qn_desc":[{"qn":10000,"desc":"Original"}],
              "stream":[{"protocol_name":"http_stream","format":[{"format_name":"flv","codec":[{
                "current_qn":400,
                "base_url":"/live/x.flv?",
                "url_info":[{"host":"https://cdn.example.com","extra":"expires=1"}]}]}]}]}}}}
        """.trimIndent()
        val streams = BiliLiveResolver.parsePlayInfo(json)
        assertEquals(1, streams.size)
        assertEquals("400", streams[0].quality)
        assertEquals("https://cdn.example.com/live/x.flv?expires=1", streams[0].url)
    }

    @Test
    fun parsePlayInfo_throwsReadableErrorOnFailedCode() {
        try {
            BiliLiveResolver.parsePlayInfo(sample("live/bilibili/play_info_error.json"))
            fail("expected LiveException")
        } catch (e: LiveException) {
            assertTrue(e.reasonRes != 0)
            assertEquals(-400, e.code)
        }
    }

    @Test
    fun parsePlayInfo_throwsReadableErrorOnBrokenJson() {
        try {
            BiliLiveResolver.parsePlayInfo("<html>risk control</html>")
            fail("expected LiveException")
        } catch (e: LiveException) {
            assertTrue(e.reasonRes != 0)
        }
    }
}
