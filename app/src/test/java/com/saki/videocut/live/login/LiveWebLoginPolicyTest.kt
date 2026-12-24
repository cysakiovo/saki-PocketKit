package com.saki.videocut.live.login

import com.saki.videocut.data.LiveCredentialStore
import com.saki.videocut.data.LiveOAuthCredential
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 官方网页登录的纯策略测试：不联网、不起 WebView。 */
class LiveWebLoginPolicyTest {

    private val bili = LiveWebLoginPolicy.configFor(LiveWebLoginPolicy.BILI)!!
    private val douyu = LiveWebLoginPolicy.configFor(LiveWebLoginPolicy.DOUYU)!!
    private val huya = LiveWebLoginPolicy.configFor(LiveWebLoginPolicy.HUYA)!!
    private val douyin = LiveWebLoginPolicy.configFor(LiveWebLoginPolicy.DOUYIN)!!
    private val kuaishou = LiveWebLoginPolicy.configFor(LiveWebLoginPolicy.KUAISHOU)!!
    private val yy = LiveWebLoginPolicy.configFor(LiveWebLoginPolicy.YY)!!

    @Test
    fun configs_areCompleteAndHttps() {
        assertEquals(
            listOf("douyu", "huya", "douyin", "kuaishou", "yy"),
            LiveWebLoginPolicy.otherLoginKeys
        )
        for (key in LiveWebLoginPolicy.otherLoginKeys + LiveWebLoginPolicy.BILI) {
            val c = LiveWebLoginPolicy.configFor(key)
            assertNotNull(c)
            assertTrue(c!!.pageUrl.startsWith("https://"))
            assertTrue(c.signalCookies.all { it in c.cookieNames })
            assertTrue(c.cookieHosts.isNotEmpty())
            assertTrue(LiveWebLoginPolicy.isAllowedNavigation(c.pageUrl, c))
        }
        assertTrue(bili.biliSessdata)
        assertTrue(huya.desktop && huya.tapSignIn)
        assertTrue(douyin.desktop && douyin.tapSignIn)
        assertTrue(kuaishou.desktop && !kuaishou.tapSignIn)
        assertFalse(douyu.desktop)
        assertFalse(yy.desktop)
    }

    @Test
    fun navigation_allowsOnlyPlatformHttpsHosts() {
        assertTrue(LiveWebLoginPolicy.isAllowedNavigation("https://passport.douyu.com/h5/loginActivity", douyu))
        assertTrue(LiveWebLoginPolicy.isAllowedNavigation("https://www.douyu.com/", douyu))
        assertTrue(LiveWebLoginPolicy.isAllowedNavigation("https://douyu.com/", douyu))
        assertTrue(LiveWebLoginPolicy.isAllowedNavigation("https://sub.douyu.com:443/x", douyu))

        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("http://www.douyu.com/", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("https://douyu.com.evil.com/", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("https://evil-douyu.com/", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("https://www.douyu.com@evil.com/", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("https://user:pass@www.douyu.com/", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("https://www.douyu.com:8443/", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("javascript:alert(1)", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("file:///sdcard/x.html", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("intent://www.douyu.com/#Intent;end", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("https://www.douyu.com/\nX: y", douyu))
        assertFalse(LiveWebLoginPolicy.isAllowedNavigation("", douyu))
    }

    @Test
    fun parseCookies_filtersUnsafeAndDeletedValues() {
        val parsed = LiveWebLoginPolicy.parseCookieHeader(
            "acf_auth=abc; bad=; =x; noeq; acf_uid=123; acf_auth=later; weird=a b; deleted=deleted; nl=a%0Ab"
        )
        assertEquals(listOf("acf_auth", "acf_uid", "acf_auth", "nl"), parsed.map { it.name })
        assertEquals("abc", parsed.first().value)
        assertEquals("a%0Ab", parsed.last().value)
        assertTrue(parsed.first().toString().contains("<redacted>"))
        assertFalse(parsed.first().toString().contains("abc"))
        assertTrue(LiveWebLoginPolicy.parseCookieHeader("x=\u0000").isEmpty())
        assertTrue(LiveWebLoginPolicy.parseCookieHeader("a=1\nb=2").isEmpty())
        assertTrue(LiveWebLoginPolicy.parseCookieHeader("a=中文").isEmpty())
    }

    @Test
    fun captureDouyu_usesWhitelistAndSignalOnly() {
        val raw = listOf(
            "acf_auth=authValue; acf_uid=42; tracking=drop; acf_stk=stk",
            "acf_auth=staleValue; dy_auth=dyValue; acf_biz=biz"
        )
        val cookies = LiveWebLoginPolicy.collectCookies(raw, douyu)
        assertEquals("authValue", cookies.first { it.name == "acf_auth" }.value)
        assertFalse(cookies.any { it.name == "tracking" })
        assertTrue(LiveWebLoginPolicy.hasLoginSignal(cookies, douyu))
        val header = LiveWebLoginPolicy.captureCookie(raw, douyu)
        assertNotNull(header)
        assertEquals(
            "acf_auth=authValue; acf_uid=42; acf_stk=stk; dy_auth=dyValue; acf_biz=biz",
            header
        )
        // 没有登录标志 Cookie（只有普通 Cookie）不算登录。
        assertNull(LiveWebLoginPolicy.captureCookie(listOf("acf_stk=stk; tracking=x"), douyu))
        assertNull(LiveWebLoginPolicy.buildCookieHeader(LiveWebLoginPolicy.parseCookieHeader("bad=x"), douyu))
    }

    @Test
    fun bili_webLoginExtractsSessdataAndDecodesPercent() {
        val raw = listOf(
            "buvid3=x; SESSDATA=abc%2Cdef%2A123%2C1700000000%2Cxyz%2A; other=y",
            "SESSDATA=stale; bili_jct=csrf"
        )
        assertEquals("abc,def*123,1700000000,xyz*", LiveWebLoginPolicy.captureSessdata(raw))
        assertEquals(
            "SESSDATA=abc%2Cdef%2A123%2C1700000000%2Cxyz%2A",
            LiveWebLoginPolicy.captureCookie(raw, bili)
        )
        // 加号不能被 URLDecoder 误当空格。
        assertEquals("a+b", LiveWebLoginPolicy.captureSessdata(listOf("SESSDATA=a+b")))
        // B 站只取 SESSDATA，不把其他 Cookie 保存成通用 Cookie。
        assertNull(LiveWebLoginPolicy.captureCookie(listOf("buvid3=x; bili_jct=csrf"), bili))
        assertNull(LiveWebLoginPolicy.captureSessdata(listOf("buvid3=x")))
        assertNull(LiveWebLoginPolicy.captureSessdata(emptyList()))
    }

    @Test
    fun captureOtherPlatforms_requiresTheirOwnSignals() {
        val cases = listOf(
            Triple(huya, "udb_biztoken=abc; yyuid=1; tracking=x", "udb_biztoken=abc; yyuid=1"),
            Triple(douyin, "sessionid=abc; ttwid=tw; tracking=x", "sessionid=abc; ttwid=tw"),
            Triple(kuaishou, "kuaishou.live.web_st=st; userId=42; tracking=x", "kuaishou.live.web_st=st; userId=42"),
            Triple(yy, "udb_biztoken=abc; yyuid=1", "udb_biztoken=abc; yyuid=1")
        )
        for ((config, raw, expected) in cases) {
            val got = LiveWebLoginPolicy.captureCookie(listOf(raw), config)
            assertEquals("platform=${config.platform}", expected, got)
        }
        // 虎牙的 yyuid 不能当作抖音的登录标志。
        assertNull(LiveWebLoginPolicy.captureCookie(listOf("yyuid=1; udb_biztoken=x"), douyin))
        // 快手缺少 userId / kuaishou.live.web_st。
        assertNull(LiveWebLoginPolicy.captureCookie(listOf("passToken=x; did=y"), kuaishou))
        // 相同名字只保留第一段来源（cookieHosts 优先）。
        assertEquals(
            "userId=first; kuaishou.live.web_st=st",
            LiveWebLoginPolicy.captureCookie(
                listOf("kuaishou.live.web_st=st; userId=first", "userId=second"),
                kuaishou
            )
        )
    }

    @Test
    fun credentialValidation_rejectsHeaderInjectionAndRedacts() {
        assertNotNull(LiveCredentialStore.normalizeToken("ya29.a-b_c.d~e"))
        assertNull(LiveCredentialStore.normalizeToken("token\r\nX-Injected: 1"))
        assertNull(LiveCredentialStore.normalizeToken("token with space"))
        assertNull(LiveCredentialStore.normalizeToken("token\u0000"))
        assertNull(LiveCredentialStore.normalizeToken(""))
        assertNull(LiveCredentialStore.normalizeToken("a".repeat(LiveCredentialStore.MAX_TOKEN_LENGTH + 1)))
        assertEquals("Alice", LiveCredentialStore.sanitizeAccountName("  Alice\n\u202E  "))
        assertTrue(LiveCredentialStore.sanitizeAccountName("A".repeat(200)).length <= 80)
        val credential = LiveOAuthCredential(
            accessToken = "access-secret",
            refreshToken = "refresh-secret",
            expiresAtMs = 123L,
            accountName = "Alice"
        )
        val text = credential.toString()
        assertFalse(text.contains("access-secret"))
        assertFalse(text.contains("refresh-secret"))
        assertTrue(text.contains("<redacted>"))
    }
}
