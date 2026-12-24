package com.saki.videocut.kernel.impl.live

import com.saki.videocut.live.LiveAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
