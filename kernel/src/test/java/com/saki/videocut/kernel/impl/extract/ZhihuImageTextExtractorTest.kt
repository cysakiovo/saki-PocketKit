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

/** 知乎回答/文章图文解析的离线夹具测试：initialData、Tardis 回退、图片过滤与纯文字/视频回退。 */
class ZhihuImageTextExtractorTest {

    private fun answerHtml(content: String, extra: String = ""): String =
        """<html><body><script id="js-initialData" type="text/json">{"initialState":{"entities":{"answers":{"123":{"content":$content,"createdTime":1700000000,"author":{"name":"答主","avatarUrl":"https://pic2.zhimg.com/avatar.jpg"},"question":{"title":"问题标题"}$extra}}}}}</script></body></html>"""

    private fun articleHtml(content: String): String =
        """<html><body><script id="js-initialData" type="text/json">{"initialState":{"entities":{"articles":{"456":{"title":"文章标题","content":$content,"created":1700000000,"author":{"name":"专栏作者","avatarUrl":"https://pic2.zhimg.com/avatar.jpg"}}}}}}</script></body></html>"""

    @Test
    fun matchesAnswersAndArticlesOnly() {
        assertTrue(ZhihuImageTextExtractor.matches("https://www.zhihu.com/question/19879002/answer/13715583"))
        assertTrue(ZhihuImageTextExtractor.matches("https://zhuanlan.zhihu.com/p/20622296"))
        assertTrue(ZhihuImageTextExtractor.matches("www.zhihu.com/question/19879002/answer/13715583"))
        assertTrue(ZhihuImageTextExtractor.matches("分享回答 https://zhuanlan.zhihu.com/p/20622296 看看"))
        assertFalse(ZhihuImageTextExtractor.matches("https://www.zhihu.com/zvideo/1342930761977176064"))
        assertFalse(ZhihuImageTextExtractor.matches("https://www.zhihu.com/video/1342930761977176064"))
        assertFalse(ZhihuImageTextExtractor.matches("https://www.zhihu.com/question/19879002"))
        assertFalse(ZhihuImageTextExtractor.matches("https://example.com/p/1"))
        assertFalse(ZhihuImageTextExtractor.matches("没有链接的文字"))
    }

    @Test
    fun parsesAnswerEntityAndFiltersFormulaImages() {
        val content = "\"<p>回答正文</p><img data-original=\\\"https://pic1.zhimg.com/a.jpg\\\" data-rawwidth=\\\"800\\\" data-rawheight=\\\"600\\\"><img class=\\\"ztext-math\\\" src=\\\"https://www.zhihu.com/equation?tex=x\\\">\""
        val html = answerHtml(content)
        val post = ZhihuImageTextExtractor.parseAnswerPage(
            html,
            "19879002",
            "123",
            "https://www.zhihu.com/question/19879002/answer/123"
        )
        assertNotNull(post)
        val parsed = post ?: return
        assertEquals(Platform.ZHIHU, parsed.platform)
        assertEquals("answer_123", parsed.sourceId)
        assertEquals("https://www.zhihu.com/question/19879002/answer/123", parsed.sourceUrl)
        assertEquals("问题标题", parsed.title)
        assertEquals("回答正文", parsed.content)
        assertEquals("答主", parsed.author)
        assertEquals("https://pic2.zhimg.com/avatar.jpg", parsed.avatarUrl)
        assertEquals(1700000000L, parsed.publishedAt)
        assertEquals(listOf("https://pic1.zhimg.com/a.jpg"), parsed.images.map { it.url })
        assertEquals(800, parsed.images[0].width)
        assertEquals(600, parsed.images[0].height)
        assertFalse(parsed.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
        assertFalse(parsed.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
    }

    @Test
    fun parsesArticleEntity() {
        val content = "\"<p>文章正文</p><img src=\\\"https://pic1.zhimg.com/b.jpg\\\">\""
        val post = ZhihuImageTextExtractor.parseArticlePage(
            articleHtml(content),
            "456",
            "https://zhuanlan.zhihu.com/p/456"
        )
        assertNotNull(post)
        val parsed = post ?: return
        assertEquals("article_456", parsed.sourceId)
        assertEquals("https://zhuanlan.zhihu.com/p/456", parsed.sourceUrl)
        assertEquals("文章标题", parsed.title)
        assertEquals("文章正文", parsed.content)
        assertEquals("专栏作者", parsed.author)
        assertEquals(1700000000L, parsed.publishedAt)
        assertEquals(listOf("https://pic1.zhimg.com/b.jpg"), parsed.images.map { it.url })
    }

    @Test
    fun tardisAnswerFallbackParsesProps() {
        val html = """
            <html><body><script>
            window.g_initialProps = {"renderHtml":{"type":"ans","title":"Tardis 标题","content":"<p>缓存正文</p><img src=\"https://pic1.zhimg.com/t.jpg\">","author":{"name":"Tardis 答主","logo":"https://pic2.zhimg.com/logo.jpg"},"created":1700000001,"question_token":"19879002"}}
            </script></body></html>
        """.trimIndent()
        val post = ZhihuImageTextExtractor.parseTardisAnswer(
            html,
            "19879002",
            "123",
            "https://www.zhihu.com/question/19879002/answer/123"
        )
        assertNotNull(post)
        val parsed = post ?: return
        assertEquals("Tardis 标题", parsed.title)
        assertEquals("缓存正文", parsed.content)
        assertEquals("Tardis 答主", parsed.author)
        assertEquals("https://pic2.zhimg.com/logo.jpg", parsed.avatarUrl)
        assertEquals(listOf("https://pic1.zhimg.com/t.jpg"), parsed.images.map { it.url })
    }

    @Test
    fun textOnlyAnswerThrowsNotImageText() {
        val html = answerHtml("\"<p>只有文字，没有图片的回答。</p>\"")
        val error = runCatching {
            ZhihuImageTextExtractor.parseAnswerPage(
                html,
                "19879002",
                "123",
                "https://www.zhihu.com/question/19879002/answer/123"
            )
        }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun videoAnswerWithoutImagesThrowsNotImageText() {
        val html = answerHtml("\"\"", ",\"video\":{\"videoId\":\"v1\"}")
        val error = runCatching {
            ZhihuImageTextExtractor.parseAnswerPage(
                html,
                "19879002",
                "123",
                "https://www.zhihu.com/question/19879002/answer/123"
            )
        }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun blockedOrMissingPageReturnsNullForFallback() {
        val blocked = "<html><head><meta id=\"zh-zse-ck\" content=\"x\"></head><body>403</body></html>"
        assertNull(ZhihuImageTextExtractor.parseAnswerPage(blocked, "1", "2", "https://www.zhihu.com/question/1/answer/2"))
        assertNull(ZhihuImageTextExtractor.parseArticlePage(blocked, "2", "https://zhuanlan.zhihu.com/p/2"))
    }

    @Test
    fun linkOfIsStrict() {
        val answer = ZhihuImageTextExtractor.linkOf("https://www.zhihu.com/question/19879002/answer/13715583")
        assertNotNull(answer)
        assertEquals(ZhihuImageTextExtractor.ZhihuKind.ANSWER, answer?.kind)
        assertEquals("19879002", answer?.questionId)
        assertEquals("13715583", answer?.id)
        val article = ZhihuImageTextExtractor.linkOf("https://zhuanlan.zhihu.com/p/20622296")
        assertEquals(ZhihuImageTextExtractor.ZhihuKind.ARTICLE, article?.kind)
        assertNull(ZhihuImageTextExtractor.linkOf("https://www.zhihu.com/zvideo/1"))
    }
}
