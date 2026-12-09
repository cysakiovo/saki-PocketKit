package com.saki.videocut.live

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 虎牙解析器的纯函数测试：只读 app/src/test/resources/live/huya/ 下的手写样本，不打网络。
 */
class HuyaLiveResolverTest {

    private fun sample(path: String): String =
        javaClass.classLoader.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }

    private fun obj(path: String) = JsonParser.parseString(sample(path)).asJsonObject

    @Test
    fun roomIdFromUrl_requiresNumericId() {
        assertEquals("441195", HuyaLiveResolver.roomIdFromUrl("https://www.huya.com/441195"))
        assertNull(HuyaLiveResolver.roomIdFromUrl("https://www.huya.com/baozha"))
    }

    @Test
    fun parseProfileRoom_mapsRoomAndLines() {
        val session = HuyaLiveResolver.parseProfileRoom(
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
        assertNull(session.noteRes)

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
        assertTrue(HuyaLiveResolver.parseStreams(data).isEmpty())
        assertTrue(HuyaLiveResolver.rateNames(data).isEmpty())
    }

    @Test
    fun parseProfileRoom_throwsWhenRoomMissing() {
        try {
            HuyaLiveResolver.parseProfileRoom(
                obj("live/huya/profile_room_missing.json"),
                "999999",
                "https://www.huya.com/999999"
            )
            fail("expected LiveException")
        } catch (e: LiveException) {
            assertEquals(422, e.code)
            assertTrue(e.reasonRes != 0)
        }
    }
}
