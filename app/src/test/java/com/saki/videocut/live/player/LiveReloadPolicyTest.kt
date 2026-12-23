package com.saki.videocut.live.player

import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveStream
import org.junit.Assert.assertEquals
import org.junit.Test

/** 重新解析后线路选择的纯函数测试：优先保持同清晰度，否则按平台偏好挑 HLS / FLV。 */
class LiveReloadPolicyTest {

    private fun hls(quality: String, host: String = "hls") =
        LiveStream(url = "https://$host.example.com/a.m3u8", mimeType = LiveHttp.HLS_MIME, quality = quality)

    private fun flv(quality: String, host: String = "flv") =
        LiveStream(url = "https://$host.example.com/a.flv", mimeType = LiveHttp.FLV_MIME, quality = quality)

    @Test
    fun keepsSameQualityWhenAvailable() {
        val old = hls("HD")
        val list = listOf(flv("LD"), hls("HD"), flv("HD"))
        assertEquals(1, liveReloadIndex(LiveHttp.PLATFORM_BILIBILI, old, list))
    }

    @Test
    fun prefersHlsForNonHuyaWhenQualityMissing() {
        val old = hls("HD")
        val list = listOf(flv("LD"), hls("SD"))
        assertEquals(1, liveReloadIndex(LiveHttp.PLATFORM_BILIBILI, old, list))
    }

    @Test
    fun prefersFlvForHuya() {
        val old = hls("HD")
        val list = listOf(hls("HD2"), flv("SD"))
        assertEquals(1, liveReloadIndex(LiveHttp.PLATFORM_HUYA, old, list))
    }

    @Test
    fun emptyListReturnsZero() {
        assertEquals(0, liveReloadIndex(LiveHttp.PLATFORM_BILIBILI, null, emptyList()))
    }
}
