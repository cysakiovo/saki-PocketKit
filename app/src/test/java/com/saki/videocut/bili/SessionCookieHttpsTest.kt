package com.saki.videocut.bili

import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * SESSDATA 只允许走 https。
 * 带 SESSDATA 的请求若 URL 不是 https，直接抛 IOException（不静默降级成 http）；
 * 不带 SESSDATA 的明文请求、以及落到非 B 站域被剥离 SESSDATA 的请求都不受影响。
 */
class SessionCookieHttpsTest {

    // ---------- 纯函数：hasSessionCookie / sessionCookieSchemeOk ----------

    @Test
    fun hasSessionCookieDetectsSessdataNameOnly() {
        assertTrue(hasSessionCookie("SESSDATA=fake"))
        assertTrue(hasSessionCookie("buvid3=fake; SESSDATA=fake"))
        assertTrue(hasSessionCookie("sessdata=fake"))
        assertFalse(hasSessionCookie(null))
        assertFalse(hasSessionCookie(""))
        assertFalse(hasSessionCookie("buvid3=fake; _uuid=fake"))
        // 值里出现 SESSDATA、名字不是 SESSDATA 的都不算
        assertFalse(hasSessionCookie("buvid3=SESSDATA"))
        assertFalse(hasSessionCookie("SESSDATA_X=fake"))
    }

    @Test
    fun schemeOkRejectsHttpWithSessdata() {
        assertFalse(sessionCookieSchemeOk(false, "SESSDATA=fake"))
        assertFalse(sessionCookieSchemeOk(false, "buvid3=fake; SESSDATA=fake"))
        assertFalse(sessionCookieSchemeOk(false, "sessdata=fake"))
    }

    @Test
    fun schemeOkAllowsHttpsWithSessdata() {
        assertTrue(sessionCookieSchemeOk(true, "SESSDATA=fake"))
        assertTrue(sessionCookieSchemeOk(true, "buvid3=fake; SESSDATA=fake"))
    }

    @Test
    fun schemeOkAllowsHttpWithoutSessdata() {
        assertTrue(sessionCookieSchemeOk(false, null))
        assertTrue(sessionCookieSchemeOk(false, ""))
        assertTrue(sessionCookieSchemeOk(false, "buvid3=fake; _uuid=fake"))
    }

    // ---------- 拦截器：http 拒 / https 放行 ----------

    @Test
    fun httpRequestWithTaggedSessdataIsRejected() {
        val chain = FakeChain(request("http://api.bilibili.com/x/player/v2", session = "SESSDATA=fake"))
        try {
            BiliHttp.SessionCookieInterceptor.intercept(chain)
            fail("http + SESSDATA 应当抛 IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("api.bilibili.com"))
        }
        assertNull("被拒绝的请求不应继续发送", chain.proceeded)
    }

    @Test
    fun httpRequestWithSessdataHeaderIsRejected() {
        val req = Request.Builder()
            .url("http://api.bilibili.com/x/web-interface/view")
            .header("Cookie", "buvid3=fake; SESSDATA=fake")
            .build()
        val chain = FakeChain(req)
        try {
            BiliHttp.SessionCookieInterceptor.intercept(chain)
            fail("http + 请求头自带 SESSDATA 应当抛 IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("api.bilibili.com"))
        }
        assertNull("被拒绝的请求不应继续发送", chain.proceeded)
    }

    @Test
    fun httpRedirectTargetWithSessdataIsRejected() {
        // https 页面重定向到 http 的字幕域：network interceptor 会按重定向后的请求再跑一遍
        val chain = FakeChain(request("http://aisubtitle.hdslb.com/subtitle.fake", session = "SESSDATA=fake"))
        try {
            BiliHttp.SessionCookieInterceptor.intercept(chain)
            fail("重定向到 http 且带 SESSDATA 应当抛 IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("aisubtitle.hdslb.com"))
        }
        assertNull(chain.proceeded)
    }

    @Test
    fun httpsRequestWithTaggedSessdataIsSent() {
        val chain = FakeChain(request("https://api.bilibili.com/x/player/v2", session = "SESSDATA=fake"))
        BiliHttp.SessionCookieInterceptor.intercept(chain).close()
        val sent = chain.proceeded
        assertNotNull(sent)
        assertTrue(sent!!.url.isHttps)
        assertEquals("SESSDATA=fake", sent.header("Cookie"))
    }

    @Test
    fun httpRequestWithoutSessdataIsSent() {
        val req = Request.Builder()
            .url("http://data.vod.itc.cn/m3u8.fake")
            .header("Cookie", "buvid3=fake")
            .build()
        val chain = FakeChain(req)
        BiliHttp.SessionCookieInterceptor.intercept(chain).close()
        val sent = chain.proceeded
        assertNotNull(sent)
        assertEquals("buvid3=fake", sent!!.header("Cookie"))
    }

    @Test
    fun httpForeignHostWithTaggedSessdataIsStrippedNotRejected() {
        // 非 B 站域：SESSDATA 被剥离后照常放行，不能误杀通用解析的 http 直链
        val chain = FakeChain(request("http://example.invalid/video.m3u8", session = "SESSDATA=fake"))
        BiliHttp.SessionCookieInterceptor.intercept(chain).close()
        val sent = chain.proceeded
        assertNotNull(sent)
        assertNull(sent!!.header("Cookie"))
    }

    // ---------- 测试替身 ----------

    private fun request(url: String, session: String?): Request {
        val builder = Request.Builder().url(url)
        if (session != null) {
            builder.tag(BiliHttp.SessionCookie::class.java, BiliHttp.SessionCookie(session))
        }
        return builder.build()
    }

    /** 只记录 proceed 的链，不发任何网络请求。 */
    private class FakeChain(private val req: Request) : Interceptor.Chain {
        var proceeded: Request? = null
            private set

        override fun request(): Request = req

        override fun proceed(request: Request): Response {
            proceeded = request
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("".toResponseBody(null))
                .build()
        }

        override fun connection(): Connection? = null

        override fun call(): Call = OkHttpClient().newCall(req)

        override fun connectTimeoutMillis(): Int = 0

        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

        override fun readTimeoutMillis(): Int = 0

        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

        override fun writeTimeoutMillis(): Int = 0

        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }
}
