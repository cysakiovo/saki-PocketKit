package com.saki.videocut.kernel.impl.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * 抖音签名（SM3 / a_bogus / X-Bogus）纯函数测试，不打网络。
 *
 * 向量说明：
 *  - SM3：GB/T 32905 标准向量（"abc"、64 字节 "abcd"*16）。
 *  - a_bogus：本实现等价 Python 逻辑用固定 browserFp / 时间戳 / Java Random(42) 算出的值，
 *    同一 query 已实测发往 https://live.douyin.com/webcast/room/web/enter/ 返回 status_code=0。
 *    见 DouyinSign.kt 头部 (Ported from pure_live @ 21a333f, AGPL-3.0)。
 *  - X-Bogus：同一等价逻辑在 Random(1) / counter=7 下的输出（参考里只用于弹幕握手，本平台不调用）。
 */
class DouyinSignTest {

    private val fp = "1489|935|1503|1022|0|0|0|0|1600|900|1400|1000|1489|935|24|24|Win32"
    private val now = 1798031234567L
    private val query = "app_name=douyin_web&enter_from=web_live&live_id=1&web_rid=604512334242" +
        "&is_need_double_stream=false&aid=6383&compress=gzip&device_platform=web" +
        "&browser_language=zh-CN&browser_platform=Win32&browser_name=Edge&browser_version=125.0.0.0" +
        "&msToken=TESTMS%3DTOKEN"
    private val expectedAbogus =
        "QymhBmzppnxifE6u5VALfY3q63N3Ymhj0SVkMD2fqx3zYg39HMYZ9exo0hiv5mfjZsmfIFLjy4hbTpQQrQCr8Zwf9Wki/2CZmLh0t-P2so0j53inC6WmE0wN-hsAteaQsv1lEOfkqw/rzSRmA2ae-wHvPjojx2f39gao"

    private fun hex(bytes: IntArray): String =
        bytes.joinToString("") { String.format("%02x", it) }

    @Test
    fun sm3_matchesStandardVectors() {
        assertEquals(
            "66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0",
            hex(DouyinSign.sm3("abc".toByteArray(Charsets.UTF_8)))
        )
        assertEquals(
            "debe9ff92275b8a138604889c18e5a4d6fdb70e5387e5765293dcba39c0c5732",
            hex(DouyinSign.sm3("abcd".repeat(16).toByteArray(Charsets.UTF_8)))
        )
    }

    @Test
    fun abogusValue_matchesLiveVerifiedVector() {
        val options = DouyinSign.Options(browserFp = fp, nowMs = now, endMs = now, random = Random(42L))
        assertEquals(expectedAbogus, DouyinSign.abogusValue(query, DouyinSign.USER_AGENT, "", options))
    }

    @Test
    fun buildRequestUrl_appendsAbogusAfterCommonParams() {
        val options = DouyinSign.Options(browserFp = fp, nowMs = now, endMs = now, random = Random(42L))
        val url = DouyinSign.buildRequestUrl(
            "https://live.douyin.com/webcast/room/web/enter/",
            linkedMapOf(
                "app_name" to "douyin_web",
                "enter_from" to "web_live",
                "live_id" to "1",
                "web_rid" to "604512334242",
                "is_need_double_stream" to "false"
            ),
            msToken = "TESTMS=TOKEN",
            options = options
        )
        assertEquals(
            "https://live.douyin.com/webcast/room/web/enter/?" + query + "&a_bogus=" + expectedAbogus,
            url
        )
    }

    @Test
    fun xbogus_matchesReferencePortVector() {
        assertEquals(
            "Ic8yJFH7rdvJT6Gg",
            DouyinSign.generateXBogus("0123456789abcdef0123456789abcdef", 7, Random(1L))
        )
    }

    @Test
    fun msToken_hasExpectedLengthAndAlphabet() {
        val token = DouyinSign.newMsToken(Random(5L))
        assertEquals(184, token.length)
        assertTrue(token.all { it.isLetterOrDigit() || it == '=' })
    }
}
