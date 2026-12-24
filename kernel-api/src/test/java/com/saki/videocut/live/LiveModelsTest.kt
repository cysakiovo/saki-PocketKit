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
    fun liveAuthCookiesAreScopedAndSanitized() {
        val auth = LiveAuth(
            cookies = mapOf(
                "twitch" to "auth-token=abc; other=1",
                "douyu" to "good=1\r\nX-Evil: 1",
                "youtube" to "   "
            )
        )
        assertEquals("auth-token=abc; other=1", auth.cookieFor("twitch"))
        assertNull("CR/LF must be rejected", auth.cookieFor("douyu"))
        assertNull(auth.cookieFor("youtube"))
        assertNull(auth.cookieFor("missing"))

        val headers = auth.headersFor("twitch", mapOf("Referer" to "https://www.twitch.tv/"))
        assertEquals("auth-token=abc; other=1", headers["Cookie"])
        assertNull(auth.headersFor("douyu", emptyMap())["Cookie"])
        // 调用方已有 Cookie 时不覆盖
        assertEquals(
            "keep=me",
            auth.headersFor("twitch", mapOf("Cookie" to "keep=me"))["Cookie"]
        )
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
