package com.saki.videocut.live.login

import com.google.gson.JsonParser
import com.saki.videocut.live.LiveHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OAuth 设备流 / token 响应的纯解析测试：不联网、不需要真实 client id。 */
class LiveOAuthProtocolTest {

    private fun obj(json: String) = JsonParser.parseString(json).asJsonObject

    @Test
    fun deviceStart_googleAndTwitchFields() {
        val google = LiveOAuthProtocol.parseDeviceAuthorization(
            LiveHttp.PLATFORM_YOUTUBE,
            obj(
                """{"device_code":"dev-1","user_code":"ABCD-EFGH","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""
            )
        ) as OAuthStartOutcome.Success
        assertEquals("ABCD-EFGH", google.authorization.userCode)
        assertEquals("https://www.google.com/device", google.authorization.verificationUrl)
        assertEquals(1800, google.authorization.expiresInSec)
        assertEquals(5, google.authorization.intervalSec)

        val twitch = LiveOAuthProtocol.parseDeviceAuthorization(
            LiveHttp.PLATFORM_TWITCH,
            obj(
                """{"device_code":"dev-2","user_code":"QRST","verification_uri":"https://www.twitch.tv/activate?public=true&device-code=QRST","expires_in":1800,"interval":5}"""
            )
        ) as OAuthStartOutcome.Success
        assertEquals("QRST", twitch.authorization.userCode)
        assertEquals("https://www.twitch.tv/activate?public=true&device-code=QRST", twitch.authorization.verificationUrl)
        assertFalse(google.authorization.toString().contains("dev-1"))
        assertFalse(twitch.authorization.toString().contains("dev-2"))
    }

    @Test
    fun deviceStart_rejectsWrongPlatformUrlAndMalformedCodes() {
        fun google(json: String) = LiveOAuthProtocol.parseDeviceAuthorization(LiveHttp.PLATFORM_YOUTUBE, obj(json))
        // 平台给错域名的验证地址绝不接受。
        assertTrue(google("""{"device_code":"d","user_code":"U","verification_url":"https://evil.example/device"}""") is OAuthStartOutcome.Failure)
        assertTrue(google("""{"device_code":"d","user_code":"U","verification_url":"http://www.google.com/device"}""") is OAuthStartOutcome.Failure)
        assertTrue(google("""{"device_code":"d","user_code":"U","verification_url":"https://www.google.com/device","interval":5}""").let {
            (it as? OAuthStartOutcome.Success)?.authorization?.deviceCode == "d"
        })
        // Twitch 的 verification_uri 不能给 Google 用。
        assertTrue(
            LiveOAuthProtocol.parseDeviceAuthorization(
                LiveHttp.PLATFORM_YOUTUBE,
                obj("""{"device_code":"d","user_code":"U","verification_uri":"https://www.twitch.tv/activate"}""")
            ) is OAuthStartOutcome.Failure
        )
        assertTrue(google("""{"error":"invalid_client"}""") is OAuthStartOutcome.Failure)
        assertTrue(google("""{"device_code":"d\r\nu","user_code":"U","verification_url":"https://www.google.com/device"}""") is OAuthStartOutcome.Failure)
        assertTrue(google("""{"device_code":"d","user_code":"U\nV","verification_url":"https://www.google.com/device"}""") is OAuthStartOutcome.Failure)
        assertTrue(google("""{"device_code":"","user_code":"U","verification_url":"https://www.google.com/device"}""") is OAuthStartOutcome.Failure)
    }

    @Test
    fun deviceStart_clampsIntervals() {
        val fast = LiveOAuthProtocol.parseDeviceAuthorization(
            LiveHttp.PLATFORM_YOUTUBE,
            obj("""{"device_code":"d","user_code":"U","verification_url":"https://www.google.com/device","interval":0,"expires_in":5}""")
        ) as OAuthStartOutcome.Success
        assertEquals(5, fast.authorization.intervalSec)
        assertEquals(60, fast.authorization.expiresInSec)
        val slow = LiveOAuthProtocol.parseDeviceAuthorization(
            LiveHttp.PLATFORM_YOUTUBE,
            obj("""{"device_code":"d","user_code":"U","verification_url":"https://www.google.com/device","interval":999,"expires_in":99999}""")
        ) as OAuthStartOutcome.Success
        assertEquals(60, slow.authorization.intervalSec)
        assertEquals(3600, slow.authorization.expiresInSec)
    }

    @Test
    fun tokenPendingAndErrors() {
        assertEquals(
            OAuthTokenOutcome.Pending,
            LiveOAuthProtocol.parseTokenResponse(428, obj("""{"error":"authorization_pending"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.SlowDown,
            LiveOAuthProtocol.parseTokenResponse(403, obj("""{"error":"slow_down"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.Denied,
            LiveOAuthProtocol.parseTokenResponse(403, obj("""{"error":"access_denied"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.Denied,
            LiveOAuthProtocol.parseTokenResponse(400, obj("""{"status":400,"message":"authorization_denied"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.Pending,
            LiveOAuthProtocol.parseTokenResponse(400, obj("""{"status":400,"message":"authorization_pending"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.InvalidGrant,
            LiveOAuthProtocol.parseTokenResponse(400, obj("""{"error":"expired_token"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.InvalidGrant,
            LiveOAuthProtocol.parseTokenResponse(400, obj("""{"status":400,"message":"invalid device code"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.InvalidGrant,
            LiveOAuthProtocol.parseTokenResponse(401, obj("""{"error":"invalid_grant"}"""))
        )
        assertEquals(
            OAuthTokenOutcome.Failure,
            LiveOAuthProtocol.parseTokenResponse(400, obj("""{"error":"invalid_client"}"""))
        )
        assertEquals(OAuthTokenOutcome.Failure, LiveOAuthProtocol.parseTokenResponse(200, null))
        assertEquals(OAuthTokenOutcome.Failure, LiveOAuthProtocol.parseTokenResponse(500, null))
    }

    @Test
    fun tokenSuccess_handlesScopesAndRejectsUnsafeTokens() {
        val google = LiveOAuthProtocol.parseTokenResponse(
            200,
            obj(
                """{"access_token":"ya29.AABBCC","refresh_token":"1//refresh","expires_in":3600,"scope":"https://www.googleapis.com/auth/youtube.readonly","token_type":"Bearer"}"""
            )
        ) as OAuthTokenOutcome.Success
        assertEquals("ya29.AABBCC", google.tokens.accessToken)
        assertEquals("1//refresh", google.tokens.refreshToken)
        assertEquals(3600, google.tokens.expiresInSec)
        assertEquals(LiveOAuthConfig.SCOPES_YOUTUBE, google.tokens.scopes)
        assertFalse(google.tokens.toString().contains("ya29.AABBCC"))
        assertFalse(google.tokens.toString().contains("1//refresh"))

        // Twitch 的 scope 是数组；refresh token 没有返回时允许为空（由管理器判断是否必须轮换）。
        val twitch = LiveOAuthProtocol.parseTokenResponse(
            200,
            obj("""{"access_token":"tw-access","expires_in":14400,"scope":["user:read:follows"],"token_type":"bearer"}""")
        ) as OAuthTokenOutcome.Success
        assertEquals("user:read:follows", twitch.tokens.scopes)
        assertEquals("", twitch.tokens.refreshToken)
        assertEquals(14400, twitch.tokens.expiresInSec)

        // token 里带换行/空格/非 ASCII 一律拒绝，避免拼进 Authorization 头。
        assertTrue(
            LiveOAuthProtocol.parseTokenResponse(200, obj("""{"access_token":"a\r\nX: y","scope":""}""")) is OAuthTokenOutcome.Failure
        )
        assertTrue(
            LiveOAuthProtocol.parseTokenResponse(200, obj("""{"access_token":"has space","scope":""}""")) is OAuthTokenOutcome.Failure
        )
        assertTrue(
            LiveOAuthProtocol.parseTokenResponse(200, obj("""{"access_token":"中文","scope":""}""")) is OAuthTokenOutcome.Failure
        )
        assertTrue(
            LiveOAuthProtocol.parseTokenResponse(200, obj("""{"refresh_token":"r","scope":""}""")) is OAuthTokenOutcome.Failure
        )
        // 空 scope 可以接受（部分 token 响应不返回 scope）。
        assertNotNull(
            LiveOAuthProtocol.parseTokenResponse(200, obj("""{"access_token":"a","scope":""}""")) as? OAuthTokenOutcome.Success
        )
    }

    @Test
    fun verificationUrl_allowlistsOnlyProviderHosts() {
        assertNotNull(LiveOAuthProtocol.trustedVerificationUrl("youtube", "https://www.google.com/device"))
        assertNotNull(LiveOAuthProtocol.trustedVerificationUrl("youtube", "https://accounts.google.com/o/oauth2/device"))
        assertNotNull(LiveOAuthProtocol.trustedVerificationUrl("twitch", "https://www.twitch.tv/activate?public=true"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("youtube", "https://www.google.com.evil.example/device"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("twitch", "https://twitch.tv.evil.example/activate"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("twitch", "https://www.google.com/device"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("youtube", "http://www.google.com/device"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("youtube", "https://user@www.google.com/device"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("youtube", "https://www.google.com:8443/device"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("youtube", "javascript:alert(1)"))
        assertNull(LiveOAuthProtocol.trustedVerificationUrl("nope", "https://www.google.com/device"))
    }
}
