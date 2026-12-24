package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonParser
import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Twitch OAuth / Cookie 请求头隔离测试（不发网络请求）。 */
class TwitchLivePlatformTest {

    @Test
    fun oauthTokenTakesPriorityOverCookieAuthToken() {
        val auth = LiveAuth(
            cookies = mapOf("twitch" to "auth-token=cookie-secret; other=1"),
            tokens = mapOf("twitch" to "oauth-secret")
        )
        val headers = TwitchLivePlatform.gqlHeaders(auth)
        assertEquals("OAuth oauth-secret", headers["Authorization"])
        assertEquals("kimne78kx3ncx6brgo4mv6wki5h1ko", headers["Client-ID"])
        assertNull("带 token 时不再附带旧的 Twitch Cookie", headers["Cookie"])
    }

    @Test
    fun cookieAuthTokenRemainsFallbackWithoutOAuthToken() {
        val auth = LiveAuth(cookies = mapOf("twitch" to "auth-token=cookie-secret; other=1"))
        val headers = TwitchLivePlatform.gqlHeaders(auth)
        assertEquals("OAuth cookie-secret", headers["Authorization"])
        assertEquals("auth-token=cookie-secret; other=1", headers["Cookie"])
    }

    @Test
    fun invalidTokenFallsBackToCookiePath() {
        val auth = LiveAuth(
            cookies = mapOf("twitch" to "auth-token=cookie-secret"),
            tokens = mapOf("twitch" to "bad\r\nX-Evil: 1")
        )
        val headers = TwitchLivePlatform.gqlHeaders(auth)
        assertEquals("OAuth cookie-secret", headers["Authorization"])
        assertEquals("auth-token=cookie-secret", headers["Cookie"])
    }

    @Test
    fun noCredentialsMeansNoAuthorization() {
        assertNull(TwitchLivePlatform.gqlHeaders(LiveAuth.NONE)["Authorization"])
        assertNull(TwitchLivePlatform.gqlHeaders(LiveAuth.NONE)["Cookie"])
    }

    @Test
    fun helixHeadersCarryBearerAndPublicClientId() {
        val headers = TwitchLivePlatform.helixHeaders("oauth-secret", "public-client")
        assertEquals("Bearer oauth-secret", headers["Authorization"])
        assertEquals("public-client", headers["Client-Id"])
        assertFalse(headers.containsKey("Cookie"))
        // Helix 请求头与 GQL 的 OAuth 头分开；不要把 Helix token 放进 usher/媒体头。
        val usher = TwitchLivePlatform.usherHeaders()
        assertFalse(usher.containsKey("Authorization"))
        assertFalse(usher.containsKey("Client-Id"))
        assertTrue(usher.values.none { it.contains("oauth-secret") })
    }

    @Test
    fun followedLiveParsing_keepsOnlyLivePeopleAndSafeFields() {
        val root = JsonParser.parseString(
            """
            {"data":[
              {"id":"1","user_login":"alice","user_name":"Alice","game_name":"Just Chatting","title":"Hi","viewer_count":1234,
               "thumbnail_url":"https://static-cdn.jtvnw.net/previews-ttv/live_user_alice-{width}x{height}.jpg"},
              {"id":"2","user_login":"bad login","user_name":"x","title":"x","viewer_count":1,
               "thumbnail_url":"http://evil.example/a.jpg"},
              {"id":"3","user_login":"bob","user_name":"Bob","title":"","viewer_count":7,
               "thumbnail_url":"https://static-cdn.jtvnw.net/previews-ttv/live_user_bob-{width}x{height}.jpg"},
              {"id":"4","user_login":"alice","user_name":"dupe","title":"dupe","viewer_count":1},
              {"id":"5","user_login":"search","user_name":"reserved","title":"x","viewer_count":1}
            ]}
            """.trimIndent()
        ).asJsonObject
        val cards = TwitchLivePlatform.parseFollowedLiveCards(root)
        assertEquals(2, cards?.size)
        assertEquals("alice", cards?.get(0)?.roomId)
        assertEquals("Alice", cards?.get(0)?.anchor)
        assertEquals("https://www.twitch.tv/alice", cards?.get(0)?.sourceUrl)
        assertEquals("https://static-cdn.jtvnw.net/previews-ttv/live_user_alice-440x248.jpg", cards?.get(0)?.coverUrl)
        assertEquals("Just Chatting", cards?.get(0)?.area)
        assertEquals(1234L, cards?.get(0)?.online ?: -1L)
        // 标题为空时回落为主播名；非法 login 和保留路径被丢弃。
        assertEquals("Bob", cards?.get(1)?.title)
        // Helix 出错响应没有 data：视为失败，调用方降级。
        assertNull(TwitchLivePlatform.parseFollowedLiveCards(JsonParser.parseString("{\"error\":\"Unauthorized\",\"status\":401}").asJsonObject))
        assertNotNull(TwitchLivePlatform.parseFollowedLiveCards(JsonParser.parseString("{\"data\":[]}").asJsonObject))
    }

    @Test
    fun followedLiveCardsMergeBeforeBaseAndDedupe() {
        fun card(id: String, title: String) = LiveCard(
            platform = "twitch",
            roomId = id,
            title = title,
            anchor = id,
            sourceUrl = "https://www.twitch.tv/$id"
        )
        val merged = TwitchLivePlatform.mergeFollowedCards(
            followed = listOf(card("alice", "followed"), card("alice", "dupe")),
            base = listOf(card("alice", "base"), card("bob", "base"))
        )
        assertEquals(listOf("alice", "bob"), merged.map { it.roomId })
        assertEquals("followed", merged.first().title)
    }

    @Test
    fun usherAndMediaHeadersNeverCarryCredentials() {
        val auth = LiveAuth(
            cookies = mapOf("twitch" to "auth-token=cookie-secret"),
            tokens = mapOf("twitch" to "oauth-secret")
        )
        val gql = TwitchLivePlatform.gqlHeaders(auth)
        assertEquals("OAuth oauth-secret", gql["Authorization"])

        val usher = TwitchLivePlatform.usherHeaders()
        assertFalse(usher.containsKey("Authorization"))
        assertFalse(usher.containsKey("Cookie"))
        assertTrue(usher.values.none { it.contains("oauth-secret") || it.contains("cookie-secret") })

        val media = TwitchLivePlatform.mediaHeaders("xqc")
        assertFalse(media.containsKey("Authorization"))
        assertFalse(media.containsKey("Cookie"))
        assertTrue(media.values.none { it.contains("oauth-secret") || it.contains("cookie-secret") })
    }
}
