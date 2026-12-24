package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonParser
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B 站图文解析器的离线夹具测试：opus/专栏 JSON、图片去重与视频回退。 */
class BiliImageTextExtractorTest {

    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    private fun opusHtml(detailJson: String): String =
        """<html><body><script>window.__INITIAL_STATE__={"detail":$detailJson,"isClient":false};(function(){})()</script></body></html>"""

    private val drawDetail = """
        {
          "id_str": "1058598808714215429",
          "type": 0,
          "basic": {"rid_str": "1058598808714215429", "title": "明日方舟的动态 - 哔哩哔哩"},
          "modules": [
            {"module_type": "MODULE_TYPE_AUTHOR", "module_author": {
              "name": "合成UP", "face": "https://i0.hdslb.com/face.jpg", "pub_ts": 1745312642
            }},
            {"module_type": "MODULE_TYPE_CONTENT", "module_content": {"paragraphs": [
              {"para_type": 1, "text": {"nodes": [{"type": "TEXT_NODE_TYPE_RICH", "word": null, "rich": {"text": "第一段"}}]}},
              {"para_type": 2, "pic": {"pics": [
                {"url": "http://i0.hdslb.com/a.jpg", "width": 1080, "height": 720},
                {"url": "https://i0.hdslb.com/a.jpg", "width": 1080, "height": 720},
                {"url": "https://i0.hdslb.com/b.jpg", "width": 800, "height": 600}
              ]}},
              {"para_type": 1, "text": {"nodes": [{"word": {"words": "第二段"}}]}}
            ]}},
            {"module_type": "MODULE_TYPE_STAT"}
          ]
        }
    """.trimIndent()

    private val videoDetail = """
        {
          "id_str": "1248145074220433445",
          "type": 0,
          "basic": {"title": "视频动态"},
          "modules": [
            {"module_type": "MODULE_TYPE_AUTHOR", "module_author": {"name": "合成UP", "pub_ts": 1745312642}},
            {"module_type": "MODULE_TYPE_CONTENT", "module_content": {"paragraphs": [
              {"para_type": 5, "link_card": {"card": {"type": "LINK_CARD_TYPE_ARCHIVE"}}}
            ]}}
          ]
        }
    """.trimIndent()

    @Test
    fun matchesOpusDynamicColumnAndShortLinks() {
        assertTrue(BiliImageTextExtractor.matches("https://www.bilibili.com/opus/1058598808714215429"))
        assertTrue(BiliImageTextExtractor.matches("https://t.bilibili.com/1058598808714215429"))
        assertTrue(BiliImageTextExtractor.matches("https://www.bilibili.com/read/cv54067973?from=search"))
        assertTrue(BiliImageTextExtractor.matches("https://b23.tv/AbCd123"))
        assertTrue(BiliImageTextExtractor.matches("bilibili.com/opus/1058598808714215429"))
        assertTrue(BiliImageTextExtractor.matches("分享 https://b23.tv/AbCd123 看看"))
    }

    @Test
    fun rejectsVideoAndLiveUrls() {
        assertFalse(BiliImageTextExtractor.matches("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertFalse(BiliImageTextExtractor.matches("https://www.bilibili.com/tv/123"))
        assertFalse(BiliImageTextExtractor.matches("https://www.bilibili.com/bangumi/play/ep1"))
        assertFalse(BiliImageTextExtractor.matches("https://live.bilibili.com/123"))
        assertFalse(BiliImageTextExtractor.matches("https://www.bilibili.com/read/mobile?id=1"))
        assertFalse(BiliImageTextExtractor.matches("https://example.com/opus/1"))
        assertFalse(BiliImageTextExtractor.matches("没有链接的文字"))
        assertEquals(BiliImageTextExtractor.LinkKind.VIDEO, BiliImageTextExtractor.linkKindOf("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertEquals(BiliImageTextExtractor.LinkKind.SHORT, BiliImageTextExtractor.linkKindOf("https://b23.tv/x"))
        assertNull(BiliImageTextExtractor.opusIdFromUrl("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertEquals("54067973", BiliImageTextExtractor.readIdFromUrl("https://www.bilibili.com/read/cv54067973/"))
    }

    @Test
    fun parsesOpusPageSsrAndDeduplicatesImages() {
        val post = BiliImageTextExtractor.parseOpusPage(opusHtml(drawDetail), "1058598808714215429")
        assertEquals(Platform.BILI, post.platform)
        assertEquals("opus1058598808714215429", post.sourceId)
        assertEquals("https://www.bilibili.com/opus/1058598808714215429", post.sourceUrl)
        assertEquals("第一段", post.title)
        assertEquals("第一段\n\n第二段", post.content)
        assertEquals("合成UP", post.author)
        assertEquals("https://i0.hdslb.com/face.jpg", post.avatarUrl)
        assertEquals(1745312642L, post.publishedAt)
        assertEquals(
            listOf("https://i0.hdslb.com/a.jpg", "https://i0.hdslb.com/b.jpg"),
            post.images.map { it.url }
        )
        assertEquals(1080, post.images[0].width)
        assertEquals(720, post.images[0].height)
        assertFalse(post.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
        assertFalse(post.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
    }

    @Test
    fun videoDynamicDetailThrowsNotImageText() {
        val error = runCatching {
            BiliImageTextExtractor.parseOpusPage(opusHtml(videoDetail), "1248145074220433445")
        }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun parsesArticleApiWithOpusParagraphs() {
        val root = json(
            """
            {
              "code": 0,
              "data": {
                "id": 54067973,
                "title": "专栏标题",
                "author": {"name": "专栏作者", "face": "https://i0.hdslb.com/face.jpg"},
                "publish_time": 1700000000,
                "type": 3,
                "content": "{}",
                "opus": {"content": {"paragraphs": [
                  {"para_type": 1, "text": {"nodes": [{"word": {"words": "第一段"}}]}},
                  {"para_type": 2, "pic": {"pics": [{"url": "https://i0.hdslb.com/x.png", "width": 800, "height": 600}]}},
                  {"para_type": 1, "text": {"nodes": [{"word": {"words": "第二段"}}]}}
                ]}},
                "origin_image_urls": ["https://i0.hdslb.com/x.png", "https://i0.hdslb.com/y.jpg"],
                "image_urls": ["https://i0.hdslb.com/y.jpg"]
              }
            }
            """.trimIndent()
        )
        val post = BiliImageTextExtractor.parseArticleApi(root, "54067973")
        assertEquals("cv54067973", post.sourceId)
        assertEquals("https://www.bilibili.com/read/cv54067973", post.sourceUrl)
        assertEquals("专栏标题", post.title)
        assertEquals("第一段\n\n第二段", post.content)
        assertEquals("专栏作者", post.author)
        assertEquals(1700000000L, post.publishedAt)
        assertEquals(
            listOf("https://i0.hdslb.com/x.png", "https://i0.hdslb.com/y.jpg"),
            post.images.map { it.url }
        )
    }

    @Test
    fun parsesArticleApiHtmlContentAndRejectsRiskControl() {
        val root = json(
            """
            {
              "code": 0,
              "data": {
                "title": "HTML 专栏",
                "author": {"name": "作者"},
                "type": 0,
                "content": "<p>正文内容</p><img src=\"https://i0.hdslb.com/h.png\">",
                "image_urls": [],
                "origin_image_urls": []
              }
            }
            """.trimIndent()
        )
        val post = BiliImageTextExtractor.parseArticleApi(root, "1")
        assertEquals("正文内容", post.content)
        assertEquals(listOf("https://i0.hdslb.com/h.png"), post.images.map { it.url })

        val risky = json("""{"code":-509,"message":"请求过于频繁"}""")
        val error = runCatching { BiliImageTextExtractor.parseArticleApi(risky, "1") }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertTrue((error as ExtractException).code != ImageTextError.NOT_IMAGE_TEXT)
    }

    @Test
    fun articleWithoutImagesThrowsNotImageText() {
        val root = json(
            """
            {"code":0,"data":{"title":"纯文字专栏","type":0,"content":"<p>没有图片</p>","image_urls":[],"origin_image_urls":[]}}
            """.trimIndent()
        )
        val error = runCatching { BiliImageTextExtractor.parseArticleApi(root, "2") }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun articleTypeOpusUsesCvSourceId() {
        val detail = json(
            """
            {
              "id_str": "933099353259638816",
              "type": 1,
              "basic": {"rid_str": "34646640", "title": "文章标题 - 哔哩哔哩"},
              "modules": [
                {"module_type": "MODULE_TYPE_AUTHOR", "module_author": {"name": "作者", "pub_ts": 1700000000}},
                {"module_type": "MODULE_TYPE_CONTENT", "module_content": {"paragraphs": [
                  {"para_type": 1, "text": {"nodes": [{"word": {"words": "正文"}}]}},
                  {"para_type": 2, "pic": {"pics": [{"url": "https://i0.hdslb.com/a.png"}]}}
                ]}}
              ]
            }
            """.trimIndent()
        )
        val post = BiliImageTextExtractor.parseOpusDetail(detail, "933099353259638816", "https://www.bilibili.com/opus/933099353259638816")
        assertEquals("cv34646640", post.sourceId)
        assertEquals("文章标题", post.title)
        assertEquals("https://www.bilibili.com/opus/933099353259638816", post.sourceUrl)
    }
}
