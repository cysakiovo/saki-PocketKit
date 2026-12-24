package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 微博图文解析器离线测试：链接识别、m.weibo.cn status 解析、图片去重/上限与视频回退。 */
class WeiboImageTextExtractorTest {

    private val id = "5120561132606436"

    private fun pic(
        url: String,
        largeUrl: String? = url,
        width: Int = 720,
        height: Int = 900,
        pid: String = "",
        type: String = "pic"
    ): JsonObject = JsonObject().apply {
        if (pid.isNotBlank()) addProperty("pid", pid)
        addProperty("url", url)
        addProperty("type", type)
        if (largeUrl != null) {
            add("large", JsonObject().apply {
                addProperty("url", largeUrl)
                add("geo", JsonObject().apply {
                    addProperty("width", width.toString())
                    addProperty("height", height.toString())
                })
            })
        }
    }

    private fun user(): JsonObject = JsonObject().apply {
        addProperty("screen_name", "合成作者")
        addProperty("avatar_hd", "https://wx1.sinaimg.cn/orj480/avatar.jpg")
        addProperty("profile_image_url", "https://tvax1.sinaimg.cn/avatar.jpg")
    }

    private fun status(
        pics: JsonArray? = null,
        text: String = "第一行<br /><br />第二段 &amp; 更多",
        pageInfo: Boolean = false,
        isLong: Boolean = false,
        longText: String? = null,
        statusId: String = id
    ): JsonObject = JsonObject().apply {
        addProperty("id", statusId)
        addProperty("mid", statusId)
        addProperty("bid", "N4xlMvjhI")
        addProperty("text", text)
        addProperty("created_at", "Wed Jan 08 15:12:52 +0800 2025")
        addProperty("isLongText", isLong)
        add("user", user())
        if (pics != null) add("pics", pics)
        if (pageInfo) {
            add("page_info", JsonObject().apply {
                addProperty("type", "video")
                addProperty("object_type", 11)
            })
        }
        if (longText != null) addProperty("longTextContent", longText)
    }

    @Test
    fun matchesPostVideoAndShortLinks() {
        assertTrue(WeiboImageTextExtractor.matches("https://weibo.com/7827771738/N4xlMvjhI"))
        assertTrue(WeiboImageTextExtractor.matches("https://weibo.com/status/4910815147462302"))
        assertTrue(WeiboImageTextExtractor.matches("https://m.weibo.cn/detail/$id"))
        assertTrue(WeiboImageTextExtractor.matches("https://weibo.com/tv/show/1034:4797699866951785"))
        assertTrue(WeiboImageTextExtractor.matches("https://video.weibo.com/show?fid=1034%3A4797699866951785"))
        assertTrue(WeiboImageTextExtractor.matches("http://t.cn/RHbmjzW"))
        assertTrue(WeiboImageTextExtractor.matches("m.weibo.cn/detail/$id"))
        assertTrue(WeiboImageTextExtractor.matches("t.cn/RHbmjzW"))
        assertTrue(WeiboImageTextExtractor.matches("看看这条微博 https://m.weibo.cn/detail/$id 哈哈"))
    }

    @Test
    fun matchesRejectsUserPagesHomeArticlesAndOtherSites() {
        assertFalse(WeiboImageTextExtractor.matches("https://weibo.com/u/7827771738"))
        assertFalse(WeiboImageTextExtractor.matches("https://weibo.com/7827771738"))
        assertFalse(WeiboImageTextExtractor.matches("https://weibo.com/7827771738/home"))
        assertFalse(WeiboImageTextExtractor.matches("https://weibo.com/"))
        assertFalse(WeiboImageTextExtractor.matches("https://weibo.com/ttarticle/p/show?id=1234567890"))
        assertFalse(WeiboImageTextExtractor.matches("https://example.invalid/detail/$id"))
        assertFalse(WeiboImageTextExtractor.matches("https://notweibo.com/7827771738/N4xlMvjhI"))
        assertFalse(WeiboImageTextExtractor.matches("https://t.cn/"))
    }

    @Test
    fun parseTargetHandlesPostAndVideoForms() {
        assertEquals(
            WeiboImageTextExtractor.Target("N4xlMvjhI", ""),
            WeiboImageTextExtractor.parseTarget("https://weibo.com/7827771738/N4xlMvjhI")
        )
        assertEquals(
            WeiboImageTextExtractor.Target(id, ""),
            WeiboImageTextExtractor.parseTarget("https://m.weibo.cn/detail/$id")
        )
        assertEquals(
            WeiboImageTextExtractor.Target("4910815147462302", ""),
            WeiboImageTextExtractor.parseTarget("https://weibo.com/status/4910815147462302")
        )
        assertEquals(
            WeiboImageTextExtractor.Target("", "1034:4797699866951785"),
            WeiboImageTextExtractor.parseTarget("https://weibo.com/tv/show/1034:4797699866951785")
        )
        assertEquals(
            WeiboImageTextExtractor.Target("", "1034:4797699866951785"),
            WeiboImageTextExtractor.parseTarget("https://video.weibo.com/show?fid=1034%3A4797699866951785")
        )
        assertNull(WeiboImageTextExtractor.parseTarget("https://weibo.com/u/7827771738"))
        assertNull(WeiboImageTextExtractor.parseTarget("https://weibo.com/7827771738/home"))
        assertNull(WeiboImageTextExtractor.parseTarget("https://weibo.com/7827771738"))
    }

    @Test
    fun parseStatusBuildsPostFromPics() {
        val pics = JsonArray().apply {
            add(pic("https://wx1.sinaimg.cn/orj360/pid1.jpg", "https://wx1.sinaimg.cn/large/pid1.jpg", 720, 900, "pid1"))
            add(pic("https://wx2.sinaimg.cn/orj360/pid2.jpg", "https://wx2.sinaimg.cn/large/pid2.jpg", 480, 770, "pid2"))
        }
        val post = WeiboImageTextExtractor.parseStatus(status(pics = pics), id)
        assertEquals(Platform.WEIBO, post.platform)
        assertEquals(id, post.sourceId)
        assertEquals("https://m.weibo.cn/detail/$id", post.sourceUrl)
        assertEquals("第一行", post.title)
        assertEquals("第一行\n\n第二段 & 更多", post.content)
        assertEquals("合成作者", post.author)
        assertEquals("https://wx1.sinaimg.cn/orj480/avatar.jpg", post.avatarUrl)
        assertEquals(2, post.images.size)
        assertEquals("https://wx1.sinaimg.cn/large/pid1.jpg", post.images[0].url)
        assertEquals(720, post.images[0].width)
        assertEquals(900, post.images[0].height)
        assertEquals(1736320372L, post.publishedAt)
        assertTrue(post.headers.containsKey("User-Agent"))
        assertTrue(post.headers.containsKey("Referer"))
        assertFalse(post.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
        assertFalse(post.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
    }

    @Test
    fun videoOnlyStatusThrowsNotImageText() {
        val data = status(pics = JsonArray(), pageInfo = true)
        val error = runCatching { WeiboImageTextExtractor.parseStatus(data, id) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun textOnlyStatusThrowsNotImageText() {
        val data = status(pics = JsonArray())
        val error = runCatching { WeiboImageTextExtractor.parseStatus(data, id) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun mixedImageAndVideoStatusStillReturnsImages() {
        val pics = JsonArray().apply { add(pic("https://wx1.sinaimg.cn/orj360/pid.jpg", "https://wx1.sinaimg.cn/large/pid.jpg", 720, 900, "pid", type = "video")) }
        val post = WeiboImageTextExtractor.parseStatus(status(pics = pics, pageInfo = true), id)
        assertEquals(1, post.images.size)
    }

    @Test
    fun picInfosFallbackWorksWithoutPics() {
        val data = status(pics = null)
        data.add("pic_ids", JsonArray().apply { add("p1") })
        data.add("pic_infos", JsonObject().apply {
            add("p1", JsonObject().apply {
                add("largest", JsonObject().apply {
                    addProperty("url", "https://wx1.sinaimg.cn/large/p1.jpg")
                    addProperty("width", "1080")
                    addProperty("height", "1440")
                })
            })
        })
        val post = WeiboImageTextExtractor.parseStatus(data, id)
        assertEquals(1, post.images.size)
        assertEquals("https://wx1.sinaimg.cn/large/p1.jpg", post.images[0].url)
        assertEquals(1080, post.images[0].width)
        assertEquals(1440, post.images[0].height)
    }

    @Test
    fun imagesDedupesByPidAndCapsAtMaxImages() {
        val pics = JsonArray().apply {
            add(pic("https://wx1.sinaimg.cn/orj360/dup.jpg", "https://wx1.sinaimg.cn/large/dup.jpg", pid = "dup"))
            add(pic("https://wx1.sinaimg.cn/orj360/dup2.jpg", "https://wx1.sinaimg.cn/large/dup2.jpg", pid = "dup"))
            repeat(20) { index ->
                add(pic("https://wx1.sinaimg.cn/orj360/p$index.jpg", "https://wx1.sinaimg.cn/large/p$index.jpg", pid = "p$index"))
            }
        }
        val post = WeiboImageTextExtractor.parseStatus(status(pics = pics), id)
        assertEquals(18, post.images.size)
        assertEquals("https://wx1.sinaimg.cn/large/dup.jpg", post.images.first().url)
    }

    @Test
    fun imageUrlFallsBackToPidAndUpgradesOrj360() {
        val pics = JsonArray().apply {
            add(pic("https://wx1.sinaimg.cn/orj360/only.jpg", largeUrl = null, pid = "only"))
            add(pic("https://wx1.sinaimg.cn/orj360/other.jpg", largeUrl = null))
        }
        val post = WeiboImageTextExtractor.parseStatus(status(pics = pics), id)
        assertEquals("https://wx1.sinaimg.cn/large/only.jpg", post.images[0].url)
        assertEquals("https://wx1.sinaimg.cn/large/other.jpg", post.images[1].url)
    }

    @Test
    fun longTextContentOverridesTruncatedText() {
        val pics = JsonArray().apply { add(pic("https://wx1.sinaimg.cn/orj360/pid.jpg", "https://wx1.sinaimg.cn/large/pid.jpg", pid = "pid")) }
        val post = WeiboImageTextExtractor.parseStatus(
            status(pics = pics, text = "开头...<a href=\"https://m.weibo.cn/status/1\">全文</a>", isLong = true, longText = "完整正文<br />第二段"),
            id
        )
        assertEquals("完整正文", post.title)
        assertEquals("完整正文\n第二段", post.content)
    }

    @Test
    fun truncatedLongTextLosesTrailingFullTextLink() {
        val pics = JsonArray().apply { add(pic("https://wx1.sinaimg.cn/orj360/pid.jpg", "https://wx1.sinaimg.cn/large/pid.jpg", pid = "pid")) }
        val post = WeiboImageTextExtractor.parseStatus(
            status(pics = pics, text = "开头内容<a href=\"https://m.weibo.cn/status/1\">全文</a>", isLong = true),
            id
        )
        assertEquals("开头内容", post.content)
    }

    @Test
    fun emptyTextUsesFallbackTitle() {
        val pics = JsonArray().apply { add(pic("https://wx1.sinaimg.cn/orj360/pid.jpg", "https://wx1.sinaimg.cn/large/pid.jpg", pid = "pid")) }
        val post = WeiboImageTextExtractor.parseStatus(status(pics = pics, text = ""), id)
        assertEquals("微博图文 $id", post.title)
        assertEquals("", post.content)
    }

    @Test
    fun htmlToTextHandlesBreaksEntitiesAndTags() {
        val text = WeiboImageTextExtractor.htmlToText(
            "<a href=\"https://example.invalid\">话题</a>&nbsp;测试&hellip;<br/><br/>第二段"
        )
        assertEquals("话题 测试…\n\n第二段", text)
    }

    @Test
    fun decodeEntitiesHandlesNamedAndNumericOnce() {
        assertEquals("&lt; ' 中", WeiboImageTextExtractor.decodeEntities("&amp;lt; &#39; &#x4E2D;"))
        assertNotNull(WeiboImageTextExtractor.decodeEntities("&unknown;"))
    }
}
