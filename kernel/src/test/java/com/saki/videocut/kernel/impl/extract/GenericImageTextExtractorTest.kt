package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 通用网页图文兜底的离线夹具测试：meta/正文/作者/图片过滤去重上限与视频页回退。 */
class GenericImageTextExtractorTest {

    private val pageUrl = "https://example.com/p/1"

    private val articleHtml = """
        <!doctype html><html><head>
        <meta property="og:title" content="文章标题 &amp; 副题">
        <meta name="description" content="一段摘要">
        <meta property="og:image" content="http://img.example.com/cover.jpg">
        <meta name="author" content="作者甲">
        <meta property="article:published_time" content="2024-05-01T10:00:00+08:00">
        <title>页面标题</title></head><body>
        <header><img src="https://img.example.com/logo.png" class="logo" width="400" height="100"></header>
        <article>
          <h1>文章标题</h1>
          <p>第一段正文 &amp; 内容。</p>
          <p>第二段<br>换行内容。</p>
          <img data-src="http://img.example.com/a.jpg" width="1080" height="720">
          <img src="https://img.example.com/avatar.png" class="avatar" width="1080" height="720">
          <img src="https://img.example.com/small.jpg" width="80" height="80">
          <img src="//img.example.com/b.jpg" width="800" height="600">
          <img src="https://img.example.com/a.jpg" width="1080" height="720">
        </article></body></html>
    """.trimIndent()

    @Test
    fun matchesArticleUrlsButNotDirectMedia() {
        assertTrue(GenericImageTextExtractor.matches("https://mp.weixin.qq.com/s/abcdef"))
        assertTrue(GenericImageTextExtractor.matches("复制链接 https://example.com/p/1 查看"))
        assertTrue(GenericImageTextExtractor.matches("example.com/article/2"))
        assertFalse(GenericImageTextExtractor.matches("https://example.com/video.mp4"))
        assertFalse(GenericImageTextExtractor.matches("https://example.com/a.jpg"))
        assertFalse(GenericImageTextExtractor.matches("没有链接的文字"))
    }

    @Test
    fun parsesArticleMetaBodyAuthorAndImages() {
        val post = GenericImageTextExtractor.parsePage(articleHtml, pageUrl)
        assertEquals(Platform.GENERIC, post.platform)
        assertEquals(pageUrl, post.sourceUrl)
        assertTrue(post.sourceId.startsWith("web_"))
        assertEquals("文章标题 & 副题", post.title)
        assertTrue(post.content.contains("第一段正文 & 内容。"))
        assertTrue(post.content.contains("第二段\n换行内容。"))
        assertEquals("作者甲", post.author)
        assertEquals(1714528800L, post.publishedAt)
        assertEquals(
            listOf(
                "https://img.example.com/cover.jpg",
                "https://img.example.com/a.jpg",
                "https://img.example.com/b.jpg"
            ),
            post.images.map { it.url }
        )
        assertEquals(1080, post.images[1].width)
        assertEquals(720, post.images[1].height)
        assertTrue(post.headers.containsKey("User-Agent"))
        assertTrue(post.headers.containsKey("Referer"))
        assertFalse(post.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
        assertFalse(post.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
        // 同样的 URL 生成稳定 sourceId
        assertEquals(post.sourceId, GenericImageTextExtractor.parsePage(articleHtml, pageUrl).sourceId)
    }

    @Test
    fun videoPageWithoutArticleContainerThrowsNotImageText() {
        val html = """
            <html><head><meta property="og:video" content="https://cdn.example.com/v.mp4"></head>
            <body><div><p>视频简介</p><video src="https://cdn.example.com/v.mp4"></video>
            <img src="https://img.example.com/a.jpg" width="1080" height="720"></div></body></html>
        """.trimIndent()
        val error = runCatching { GenericImageTextExtractor.parsePage(html, pageUrl) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun textOnlyArticleThrowsNotImageText() {
        val html = "<html><body><article><p>只有文字，没有图片的文章。</p></article></body></html>"
        val error = runCatching { GenericImageTextExtractor.parsePage(html, pageUrl) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun antiBotPageThrowsNormalErrorNotNotImageText() {
        val html = """
            <html><head><title>验证</title></head><body>
            <div class="wappoc_appmsgcaptcha">请完成验证码验证</div></body></html>
        """.trimIndent()
        val error = runCatching { GenericImageTextExtractor.parsePage(html, pageUrl) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertTrue((error as ExtractException).code != ImageTextError.NOT_IMAGE_TEXT)
    }

    @Test
    fun ogDescriptionFallbacksWhenArticleTextIsEmpty() {
        val html = """
            <html><head><meta property="og:description" content="只有摘要的文章">
            <meta property="og:title" content="标题"></head>
            <body><article><img src="https://img.example.com/a.jpg" width="1080" height="720"></article></body></html>
        """.trimIndent()
        val post = GenericImageTextExtractor.parsePage(html, pageUrl)
        assertEquals("只有摘要的文章", post.content)
        assertEquals(1, post.images.size)
    }

    @Test
    fun capsContentImagesAtThirty() {
        val images = StringBuilder()
        repeat(36) { index ->
            images.append("""<img src="https://img.example.com/$index.jpg" width="1080" height="720">""")
        }
        val html = "<html><body><article><p>正文</p>$images</article></body></html>"
        val post = GenericImageTextExtractor.parsePage(html, pageUrl)
        assertEquals(30, post.images.size)
        assertEquals("https://img.example.com/0.jpg", post.images.first().url)
        assertEquals("https://img.example.com/29.jpg", post.images.last().url)
    }

    @Test
    fun wechatStyleContentContainerIsSupported() {
        val html = """
            <html><head><meta property="og:title" content="公众号文章">
            <meta name="author" content="公众号作者"></head><body>
            <div id="js_content" class="rich_media_content">
              <p>公众号正文内容。</p>
              <img data-src="https://img.example.com/wx.jpg" width="1080" height="720">
            </div></body></html>
        """.trimIndent()
        val post = GenericImageTextExtractor.parsePage(html, pageUrl)
        assertEquals("公众号文章", post.title)
        assertEquals("公众号作者", post.author)
        assertEquals("公众号正文内容。", post.content)
        assertEquals(listOf("https://img.example.com/wx.jpg"), post.images.map { it.url })
    }
}
