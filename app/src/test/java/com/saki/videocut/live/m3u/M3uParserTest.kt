package com.saki.videocut.live.m3u

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** M3U / M3U8 订阅解析纯函数测试（不打网络）。 */
class M3uParserTest {

    @Test
    fun parsesGroupsLogosNamesAndPerEntryHeaders() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-logo="https://img.example.com/1.png" group-title="央视",CCTV-1
            #EXTVLCOPT:http-user-agent=Mozilla/5.0 Test
            #EXTVLCOPT:http-referrer=https://ref.example.com/
            https://cdn.example.com/cctv1.m3u8
            #EXTGRP:卫视
            #EXTINF:-1,湖南卫视
            https://cdn.example.com/hunan.m3u8
            #EXTINF:-1 tvg-name="NoName" group-title="卫视",卫视空白
            https://cdn.example.com/blank.m3u8
        """.trimIndent()
        val list = M3uParser.parse(text)
        assertEquals(3, list.size)
        val cctv = list[0]
        assertEquals("CCTV-1", cctv.name)
        assertEquals("央视", cctv.group)
        assertEquals("https://img.example.com/1.png", cctv.logo)
        assertEquals("Mozilla/5.0 Test", cctv.userAgent)
        assertEquals("https://ref.example.com/", cctv.referer)
        assertEquals("卫视", list[1].group)
        assertEquals("湖南卫视", list[1].name)
        assertEquals("卫视空白", list[2].name)
    }

    @Test
    fun parsesInlineUrlHeadersAndDefaults() {
        val text = """
            #EXTINF:-1,频道
            https://cdn.example.com/live.flv|User-Agent=UA/1.0&Referer=https://a.example.com/
        """.trimIndent()
        val channels = M3uParser.parse(text, defaultUserAgent = "DefaultUA", defaultReferer = "https://default/")
        assertEquals(1, channels.size)
        assertEquals("https://cdn.example.com/live.flv", channels[0].url)
        assertEquals("UA/1.0", channels[0].userAgent)
        assertEquals("https://a.example.com/", channels[0].referer)
        assertEquals("DefaultUA", M3uParser.parse("""#EXTINF:-1,X
            https://x.example.com/a.m3u8""".trimIndent(), defaultUserAgent = "DefaultUA")[0].userAgent)
    }

    @Test
    fun deduplicatesUrlsAndHandlesBomCrlf() {
        val text = "\uFEFF#EXTM3U\r\n#EXTINF:-1,A\r\nhttps://x.example.com/a.m3u8\r\n#EXTINF:-1,B\r\nhttps://x.example.com/a.m3u8\r\n"
        val list = M3uParser.parse(text)
        assertEquals(1, list.size)
        assertEquals("", list[0].group)
    }

    @Test
    fun rejectsHlsMediaPlaylist() {
        val text = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            https://cdn.example.com/seg1.ts
        """.trimIndent()
        try {
            M3uParser.parse(text)
            fail("expected M3uParseException")
        } catch (e: M3uParseException) {
            assertEquals(M3uParseException.Kind.HLS_MEDIA_PLAYLIST, e.reason)
        }
    }

    @Test
    fun throwsOnEmptyInput() {
        try {
            M3uParser.parse("  \n")
            fail("expected M3uParseException")
        } catch (e: M3uParseException) {
            assertEquals(M3uParseException.Kind.EMPTY, e.reason)
        }
    }

    @Test
    fun fallbackNameFromHostAndUnknownGroupEmpty() {
        val list = M3uParser.parse("#EXTM3U\nhttps://www.example.com/live.m3u8")
        assertEquals(1, list.size)
        assertTrue(list[0].name.startsWith("example.com"))
        assertEquals("", list[0].group)
        assertNotNull(list[0].url)
        assertNull(list[0].logo)
    }
}
