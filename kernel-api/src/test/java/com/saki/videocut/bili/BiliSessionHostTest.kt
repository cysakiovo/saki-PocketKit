package com.saki.videocut.bili

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A1：SESSDATA 只发给 B 站自有域。
 * 覆盖白名单判定的正确与错误用例，以及 Cookie 头合并 / 剥离逻辑（含重定向落到其它 host 的情形）。
 */
class BiliSessionHostTest {

    // ---------- 白名单：正确 ----------

    @Test
    fun allowsBilibiliApiHost() {
        assertTrue(isBiliSessionHost("api.bilibili.com"))
    }

    @Test
    fun allowsBilibiliRootAndSubdomains() {
        assertTrue(isBiliSessionHost("bilibili.com"))
        assertTrue(isBiliSessionHost("www.bilibili.com"))
        assertTrue(isBiliSessionHost("m.bilibili.com"))
    }

    @Test
    fun allowsBiliOwnedCdnHosts() {
        assertTrue(isBiliSessionHost("hdslb.com"))
        assertTrue(isBiliSessionHost("aisubtitle.hdslb.com"))
        assertTrue(isBiliSessionHost("i0.hdslb.com"))
    }

    @Test
    fun hostMatchIsCaseInsensitiveAndToleratesTrailingDot() {
        assertTrue(isBiliSessionHost("API.Bilibili.COM"))
        assertTrue(isBiliSessionHost("api.bilibili.com."))
    }

    // ---------- 白名单：错误 ----------

    @Test
    fun rejectsUnrelatedHost() {
        assertFalse(isBiliSessionHost("evil.com"))
    }

    @Test
    fun rejectsSuffixLookalike() {
        assertFalse(isBiliSessionHost("bilibili.com.evil.com"))
        assertFalse(isBiliSessionHost("hdslb.com.evil.com"))
        assertFalse(isBiliSessionHost("api.bilibili.com.attacker.net"))
    }

    @Test
    fun rejectsPrefixLookalike() {
        assertFalse(isBiliSessionHost("xbilibili.com"))
        assertFalse(isBiliSessionHost("notbilibili.com"))
        assertFalse(isBiliSessionHost("evil-hdslb.com"))
    }

    @Test
    fun rejectsEmptyAndMalformedHost() {
        assertFalse(isBiliSessionHost(null))
        assertFalse(isBiliSessionHost(""))
        assertFalse(isBiliSessionHost("   "))
        assertFalse(isBiliSessionHost("api.bilibili.com:443"))
        assertFalse(isBiliSessionHost("api.bilibili.com/x"))
        assertFalse(isBiliSessionHost("evil.com@api.bilibili.com"))
    }

    // ---------- Cookie 头合并 / 剥离 ----------

    @Test
    fun attachesSessionCookieOnBiliHost() {
        assertEquals("SESSDATA=abc", sessionCookieHeader("api.bilibili.com", null, "SESSDATA=abc"))
        assertEquals("buvid3=x; SESSDATA=abc", sessionCookieHeader("api.bilibili.com", "buvid3=x", "SESSDATA=abc"))
        assertEquals("SESSDATA=abc", sessionCookieHeader("api.bilibili.com", "SESSDATA=abc", "SESSDATA=abc"))
    }

    @Test
    fun keepsExistingHeaderOnBiliHostWithoutExtra() {
        assertEquals("SESSDATA=abc", sessionCookieHeader("api.bilibili.com", "SESSDATA=abc", null))
        assertEquals("buvid3=x", sessionCookieHeader("api.bilibili.com", "buvid3=x", null))
        assertNull(sessionCookieHeader("api.bilibili.com", null, null))
    }

    @Test
    fun neverAttachesSessionCookieOnForeignHost() {
        assertNull(sessionCookieHeader("evil.com", null, "SESSDATA=abc"))
        assertNull(sessionCookieHeader("bilibili.com.evil.com", null, "SESSDATA=abc"))
        assertNull(sessionCookieHeader("xbilibili.com", null, "SESSDATA=abc"))
    }

    @Test
    fun stripsSessionCookieFromHeaderOnForeignHost() {
        // 重定向落到其它 host：请求头里自带的 SESSDATA 也要摘掉，其余 Cookie 保留
        assertEquals("buvid3=x", sessionCookieHeader("evil.com", "buvid3=x; SESSDATA=abc", null))
        assertEquals("buvid3=x", sessionCookieHeader("evil.com", "SESSDATA=abc; buvid3=x", "SESSDATA=abc"))
        assertNull(sessionCookieHeader("evil.com", "SESSDATA=abc", "SESSDATA=abc"))
    }

    @Test
    fun stripSessionCookieHelper() {
        assertNull(stripSessionCookie(null))
        assertNull(stripSessionCookie(""))
        assertNull(stripSessionCookie("SESSDATA=abc"))
        assertEquals("buvid3=x", stripSessionCookie("buvid3=x; SESSDATA=abc"))
        assertEquals("buvid3=x", stripSessionCookie("buvid3=x"))
    }
}
