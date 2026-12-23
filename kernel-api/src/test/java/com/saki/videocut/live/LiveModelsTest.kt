package com.saki.videocut.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** kernel-api 直播共享模型的纯函数测试（不依赖 Android）。 */
class LiveModelsTest {

    @Test
    fun liveAuthTrimsBlankSessdata() {
        assertEquals("abc", LiveAuth("  abc  ").sessdataOrNull)
        assertNull(LiveAuth("   ").sessdataOrNull)
        assertNull(LiveAuth.NONE.sessdataOrNull)
    }

    @Test
    fun liveQualityAllIsAll() {
        assertTrue(LiveQuality.ALL.isAll)
        assertTrue(!LiveQuality("hd", "高清").isAll)
    }

    @Test
    fun autoStartIndexPrefersHlsExceptHuya() {
        val hls = LiveStream("https://x/a.m3u8", LiveHttp.HLS_MIME, "HD")
        val flv = LiveStream("https://x/a.flv", LiveHttp.FLV_MIME, "HD")
        val biliRoom = LiveRoom("bilibili", "1", "t", "a", "https://live.bilibili.com/1")
        val huyaRoom = LiveRoom("huya", "1", "t", "a", "https://www.huya.com/1")
        assertEquals(1, LiveSession(biliRoom, listOf(flv, hls)).autoStartIndex())
        assertEquals(1, LiveSession(huyaRoom, listOf(hls, flv)).autoStartIndex())
    }
}
