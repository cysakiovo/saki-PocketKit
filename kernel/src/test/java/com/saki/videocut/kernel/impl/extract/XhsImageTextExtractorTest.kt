package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小红书图文解析器的离线夹具测试：链接识别、noteDetailMap 解析、图片选择/去重与视频回退。 */
class XhsImageTextExtractorTest {

    private val noteId = "6a9a1abb000000002b010837"

    private fun noteHtml(noteJson: String): String =
        """<html><head><title>笔记</title></head><body><script>window.__INITIAL_STATE__={"note":{"noteFeedback":{"pendingNoteIds":new Set([])},"noteDetailMap":{"$noteId":{"note":$noteJson}}},"rest":undefined};(function(){})()</script></body></html>"""

    private fun normalNote(): String = """
        {
          "noteId": "$noteId",
          "title": "环球影城攻略",
          "desc": "第一行\n第二行 &amp; 结尾",
          "type": "normal",
          "time": 1788484283000,
          "user": {"userId": "u1", "nickname": "合成作者", "avatar": "https://img.example.com/avatar.jpg"},
          "imageList": [
            {"urlDefault": "http://img.example.com/a.jpg", "width": 1080, "height": 1440, "url": "", "traceId": undefined},
            {"urlDefault": "https://img.example.com/a.jpg", "width": 1080, "height": 1440},
            {"urlPre": "http://img.example.com/pre.jpg", "urlPreDefault": "http://img.example.com/b.jpg", "width": 720, "height": 1280},
            {"infoList": [
              {"imageScene": "WB_PRV", "url": "https://img.example.com/prv.jpg"},
              {"imageScene": "WB_DFT", "url": "https://img.example.com/c.jpg"}
            ], "width": 800, "height": 600}
          ]
        }
    """.trimIndent()

    @Test
    fun matchesNotesAndShortLinksWithoutNetwork() {
        assertTrue(XhsImageTextExtractor.matches("https://www.xiaohongshu.com/explore/$noteId"))
        assertTrue(XhsImageTextExtractor.matches("https://www.xiaohongshu.com/discovery/item/$noteId?xsec_token=abc"))
        assertTrue(XhsImageTextExtractor.matches("http://www.xiaohongshu.com/note/$noteId"))
        assertTrue(XhsImageTextExtractor.matches("www.xiaohongshu.com/explore/$noteId"))
        assertTrue(XhsImageTextExtractor.matches("分享笔记 https://xhslink.com/a/abc123 快看"))
        assertTrue(XhsImageTextExtractor.matches("xhslink.com/a/abc123"))
    }

    @Test
    fun rejectsProfilesOtherSitesAndEmptyShortLinks() {
        assertFalse(XhsImageTextExtractor.matches("https://www.xiaohongshu.com/user/profile/abc"))
        assertFalse(XhsImageTextExtractor.matches("https://www.xiaohongshu.com/"))
        assertFalse(XhsImageTextExtractor.matches("https://xhslink.com/"))
        assertFalse(XhsImageTextExtractor.matches("https://example.com/explore/$noteId"))
        assertFalse(XhsImageTextExtractor.matches("没有链接的文字"))
    }

    @Test
    fun parsesNoteDetailMapAndImages() {
        val post = XhsImageTextExtractor.parseNotePage(noteHtml(normalNote()), noteId)
        assertEquals(Platform.XHS, post.platform)
        assertEquals(noteId, post.sourceId)
        assertEquals("https://www.xiaohongshu.com/explore/$noteId", post.sourceUrl)
        assertEquals("环球影城攻略", post.title)
        assertEquals("第一行\n第二行 & 结尾", post.content)
        assertEquals("合成作者", post.author)
        assertEquals("https://img.example.com/avatar.jpg", post.avatarUrl)
        assertEquals(1788484283L, post.publishedAt)
        assertEquals(
            listOf(
                "https://img.example.com/a.jpg",
                "https://img.example.com/b.jpg",
                "https://img.example.com/c.jpg"
            ),
            post.images.map { it.url }
        )
        assertEquals(1080, post.images[0].width)
        assertEquals(1440, post.images[0].height)
        assertEquals(720, post.images[1].width)
        assertTrue(post.headers.containsKey("User-Agent"))
        assertTrue(post.headers.containsKey("Referer"))
        assertFalse(post.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
        assertFalse(post.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
    }

    @Test
    fun videoNoteThrowsNotImageText() {
        val videoNote = normalNote().replace(
            "\"type\": \"normal\"",
            "\"type\": \"video\", \"video\": {\"media\": {\"stream\": {\"h264\": []}}}"
        )
        val error = runCatching {
            XhsImageTextExtractor.parseNotePage(noteHtml(videoNote), noteId)
        }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun textOnlyNoteThrowsNotImageText() {
        val note = normalNote().replace(
            Regex(""""imageList": \[.*?\]\s*\}""", RegexOption.DOT_MATCHES_ALL),
            """"imageList": []}"""
        )
        val error = runCatching {
            XhsImageTextExtractor.parseNotePage(noteHtml(note), noteId)
        }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun loginPageThrowsNormalErrorNotNotImageText() {
        val html = "<html><head><title>登录</title></head><body>请登录后查看，安全验证</body></html>"
        val error = runCatching { XhsImageTextExtractor.parseNotePage(html, noteId) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertTrue((error as ExtractException).code != ImageTextError.NOT_IMAGE_TEXT)
    }

    @Test
    fun noteIdFromUrlIsStableAndStrict() {
        assertNotNull(XhsImageTextExtractor.noteIdFromUrl("https://www.xiaohongshu.com/discovery/item/$noteId?a=1"))
        assertEquals(noteId, XhsImageTextExtractor.noteIdFromUrl("http://xiaohongshu.com/note/$noteId"))
        assertNull(XhsImageTextExtractor.noteIdFromUrl("https://www.xiaohongshu.com/user/profile/x"))
        assertNull(XhsImageTextExtractor.noteIdFromUrl("https://xhslink.com/a/abc123"))
    }
}
