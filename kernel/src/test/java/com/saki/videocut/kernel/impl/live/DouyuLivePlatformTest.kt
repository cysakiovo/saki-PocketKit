package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 斗鱼平台纯函数测试：只读 kernel/src/test/resources/live/douyu/ 下的手写样本，不打网络。
 * 注意阶段 0 仍拿不到播放地址（风控签名未接入），测的是房间信息 + 预留的 getH5PlayV1 解析。
 */
class DouyuLivePlatformTest {

    private fun sample(path: String): String =
        javaClass.classLoader.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }

    private fun obj(path: String) = JsonParser.parseString(sample(path)).asJsonObject

    @Test
    fun roomIdFromUrl_readsPathOrRidQuery() {
        assertEquals("6979222", DouyuLivePlatform.roomIdFromUrl("https://www.douyu.com/6979222"))
        assertEquals("9999", DouyuLivePlatform.roomIdFromUrl("https://www.douyu.com/topic/foo?rid=9999"))
        assertNull(DouyuLivePlatform.roomIdFromUrl("https://www.douyu.com/"))
    }

    @Test
    fun parseBetard_mapsRoomFields() {
        val room = DouyuLivePlatform.parseBetard(
            obj("live/douyu/betard.json"),
            "6979222",
            "https://www.douyu.com/6979222"
        )
        assertEquals("douyu", room.platform)
        assertEquals("6979222", room.roomId)
        assertEquals("Sample Douyu Room", room.title)
        assertEquals("SampleStreamer", room.anchor)
        assertEquals(99999L, room.online ?: -1L)
        assertTrue(room.isLiving)
        assertNotNull(room.coverUrl)
        assertEquals(listOf("Blu-ray 10M", "Ultra HD"), room.nativeQualities)
    }

    @Test
    fun parseH5PlayV1_buildsHlsStreamFromRtmpFields() {
        val streams = DouyuLivePlatform.parseH5PlayV1(obj("live/douyu/h5play.json"))
        assertEquals(1, streams.size)
        assertTrue(streams[0].isHls)
        assertEquals(
            "https://hls3a.douyucdn.cn/live/12345rSample_mixed.m3u8?wsAuth=sample&token=1",
            streams[0].url
        )
        assertTrue(streams[0].headers.keys.any { it.equals("Referer", ignoreCase = true) })
    }

    @Test
    fun parseH5PlayV1_returnsEmptyOnRiskControlError() {
        assertTrue(DouyuLivePlatform.parseH5PlayV1(obj("live/douyu/h5play_error.json")).isEmpty())
    }
}
