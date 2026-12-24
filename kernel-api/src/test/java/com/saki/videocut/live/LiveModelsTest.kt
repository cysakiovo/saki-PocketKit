package com.saki.videocut.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun liveAuthTokensAreScopedAndSanitized() {
        val auth = LiveAuth(
            tokens = mapOf(
                "youtube" to "  ya29.valid  ",
                "twitch" to "bad\r\nX-Evil: 1",
                "kick" to "   ",
                "soop" to "A".repeat(8193),
                "bigo" to "ok-token",
                "x" to "a\u0001b",
                "y" to "caf\u00e9"
            )
        )
        assertEquals("ya29.valid", auth.tokenFor("youtube"))
        assertEquals("ok-token", auth.tokenFor("bigo"))
        assertNull("CR/LF must be rejected", auth.tokenFor("twitch"))
        assertNull(auth.tokenFor("kick"))
        assertNull("over 8192 chars must be rejected", auth.tokenFor("soop"))
        assertNull("control chars must be rejected", auth.tokenFor("x"))
        assertNull("non-ASCII must be rejected", auth.tokenFor("y"))
        assertNull(auth.tokenFor("missing"))
        assertNull(LiveAuth.NONE.tokenFor("youtube"))
        // 8192 长度边界仍允许，8193 拒绝
        val maxLength = LiveAuth(tokens = mapOf("youtube" to "A".repeat(8192))).tokenFor("youtube")?.length ?: -1
        assertEquals(8192, maxLength)
    }

    @Test
    fun publicClientIdsAreScopedAndSanitized() {
        val auth = LiveAuth(
            clientIds = mapOf(
                "twitch" to "  public-client-id  ",
                "youtube" to "bad\r\nX-Evil: 1",
                "kick" to "has space",
                "soop" to "A".repeat(257)
            )
        )
        assertEquals("public-client-id", auth.clientIdFor("twitch"))
        assertNull(auth.clientIdFor("youtube"))
        assertNull(auth.clientIdFor("kick"))
        assertNull(auth.clientIdFor("soop"))
        assertNull(auth.clientIdFor("missing"))
        assertNull(LiveAuth.NONE.clientIdFor("twitch"))
        assertEquals(
            "A".repeat(256),
            LiveAuth(clientIds = mapOf("twitch" to "A".repeat(256))).clientIdFor("twitch")
        )
        // toString 只显示平台 key，不把值带出来；client id 虽非机密，也统一不打印。
        val text = auth.toString()
        assertTrue(text.contains("clientIds=[kick,soop,twitch,youtube]"))
        assertFalse(text.contains("public-client-id"))
    }

    @Test
    fun liveAuthToStringNeverLeaksCredentials() {
        val auth = LiveAuth(
            sessdata = "SESSDATA-secret-value",
            cookies = mapOf(
                "twitch" to "auth-token=cookie-secret-value",
                "youtube" to "SID=youtube-cookie-secret"
            ),
            tokens = mapOf(
                "youtube" to "ya29-token-secret-value",
                "twitch" to "oauth-twitch-secret-value"
            )
        )
        val text = auth.toString()
        assertFalse(text.contains("SESSDATA-secret-value"))
        assertFalse(text.contains("cookie-secret-value"))
        assertFalse(text.contains("youtube-cookie-secret"))
        assertFalse(text.contains("ya29-token-secret-value"))
        assertFalse(text.contains("oauth-twitch-secret-value"))
        assertTrue(text.contains("sessdata=<redacted>"))
        assertTrue(text.contains("cookies=[twitch,youtube]"))
        assertTrue(text.contains("tokens=[twitch,youtube]"))
        assertTrue(LiveAuth.NONE.toString().contains("sessdata=null"))
    }

    @Test
    fun livePageNoteCodeDefaultsToNull() {
        assertNull(LivePage(emptyList(), false).noteCode)
        assertEquals(
            LiveErrorCode.RATE_LIMITED,
            LivePage(emptyList(), false, LiveErrorCode.RATE_LIMITED).noteCode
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
