package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 抖音图文解析器的离线夹具测试：链接识别、分享页结构、图片过滤/去重/上限与视频回退。 */
class DouyinImageTextExtractorTest {

    private val id = "7525082444551310602"

    private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

    private fun baseItem(): JsonObject = JsonObject().apply {
        addProperty("desc", "第一行\n第二行 #话题")
        addProperty("create_time", 1700000000L)
        add("author", JsonObject().apply {
            addProperty("nickname", "合成作者")
            add("avatar_thumb", JsonObject().apply {
                add("url_list", JsonArray().apply { add("https://example.invalid/avatar.jpg") })
            })
        })
    }

    private fun image(
        url: String,
        width: Int = 1080,
        height: Int = 1440,
        uri: String = "",
        downloadUrl: String? = null
    ): JsonObject = JsonObject().apply {
        if (downloadUrl != null) {
            add("download_url_list", JsonArray().apply { add(downloadUrl) })
        }
        add("url_list", JsonArray().apply { add(url) })
        addProperty("width", width)
        addProperty("height", height)
        if (uri.isNotBlank()) addProperty("uri", uri)
    }

    private fun JsonObject.withImages(vararg images: JsonObject): JsonObject = apply {
        add("images", JsonArray().apply { images.forEach { add(it) } })
    }

    @Test
    fun matchesNoteVideoSlidesAndShortLinks() {
        assertTrue(DouyinImageTextExtractor.matches("https://www.douyin.com/note/$id"))
        assertTrue(DouyinImageTextExtractor.matches("https://www.iesdouyin.com/share/note/$id/"))
        assertTrue(DouyinImageTextExtractor.matches("https://www.iesdouyin.com/share/slides/7635876375336879226/"))
        assertTrue(DouyinImageTextExtractor.matches("https://www.douyin.com/video/7300000000000000001"))
        assertTrue(DouyinImageTextExtractor.matches("https://v.douyin.com/YCL6_W0Dpk8/"))
        assertTrue(DouyinImageTextExtractor.matches("复制打开抖音 https://v.douyin.com/abc123/ 看看"))
        assertTrue(DouyinImageTextExtractor.matches("v.douyin.com/abc123"))
        assertTrue(DouyinImageTextExtractor.matches("https://www.douyin.com/jingxuan?modal_id=$id"))
    }

    @Test
    fun matchesRejectsProfilesLiveAndOtherSites() {
        assertFalse(DouyinImageTextExtractor.matches("https://www.douyin.com/user/MS4wLjABAAAA"))
        assertFalse(DouyinImageTextExtractor.matches("https://live.douyin.com/123456"))
        assertFalse(DouyinImageTextExtractor.matches("https://www.douyin.com/"))
        assertFalse(DouyinImageTextExtractor.matches("https://example.invalid/note/$id"))
        assertFalse(DouyinImageTextExtractor.matches("https://notdouyin.com/video/7300000000000000001"))
        assertFalse(DouyinImageTextExtractor.matches("https://v.douyin.com/"))
        assertFalse(DouyinImageTextExtractor.matches("没有链接的普通文字"))
    }

    @Test
    fun parseItemBuildsPostFromImages() {
        val item = baseItem().withImages(
            image("https://example.invalid/a.jpg", width = 1080, height = 1440),
            image("https://example.invalid/b.jpg", width = 720, height = 1280)
        )
        val post = DouyinImageTextExtractor.parseItem(item, id)
        assertEquals(Platform.DOUYIN, post.platform)
        assertEquals(id, post.sourceId)
        assertEquals("https://www.douyin.com/video/$id", post.sourceUrl)
        assertEquals("第一行", post.title)
        assertEquals("第一行\n第二行 #话题", post.content)
        assertEquals("合成作者", post.author)
        assertEquals("https://example.invalid/avatar.jpg", post.avatarUrl)
        assertEquals(2, post.images.size)
        assertEquals("https://example.invalid/a.jpg", post.images[0].url)
        assertEquals(1080, post.images[0].width)
        assertEquals(1440, post.images[0].height)
        assertEquals(720, post.images[1].width)
        assertEquals(1700000000L, post.publishedAt)
        assertTrue(post.headers.containsKey("User-Agent"))
        assertTrue(post.headers.containsKey("Referer"))
        assertFalse(post.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
        assertFalse(post.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
    }

    @Test
    fun parseImagesPrefersUrlListAndUpgradesHttp() {
        val item = baseItem().withImages(
            image(
                url = "http://example.invalid/web.jpg",
                downloadUrl = "https://example.invalid/orig.jpg"
            )
        )
        val images = DouyinImageTextExtractor.parseImages(item)
        assertEquals(1, images.size)
        assertEquals("https://example.invalid/web.jpg", images[0].url)
    }

    @Test
    fun parseImagesDedupesByUriAndFiltersInvalidUrls() {
        val item = baseItem().withImages(
            image("https://example.invalid/a.jpg", uri = "same-uri"),
            image("https://example.invalid/b.jpg", uri = "same-uri"),
            image("ftp://example.invalid/bad.jpg"),
            image(""),
            image("https://example.invalid/c.jpg")
        )
        val images = DouyinImageTextExtractor.parseImages(item)
        assertEquals(listOf("https://example.invalid/a.jpg", "https://example.invalid/c.jpg"), images.map { it.url })
    }

    @Test
    fun parseImagesCapsAtMaxImages() {
        val array = JsonArray()
        repeat(105) { index -> array.add(image("https://example.invalid/$index.jpg")) }
        val item = baseItem().apply { add("images", array) }
        val images = DouyinImageTextExtractor.parseImages(item)
        assertEquals(100, images.size)
        assertEquals("https://example.invalid/0.jpg", images.first().url)
        assertEquals("https://example.invalid/99.jpg", images.last().url)
    }

    @Test
    fun videoOnlyItemThrowsNotImageText() {
        val item = baseItem().apply {
            add("video", JsonObject().apply {
                add("play_addr", JsonObject().apply { addProperty("uri", "v123") })
            })
        }
        val error = runCatching { DouyinImageTextExtractor.parseItem(item, id) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun imagePostWithVideoStillReturnsImages() {
        val item = baseItem().withImages(image("https://example.invalid/a.jpg")).apply {
            add("video", JsonObject().apply { addProperty("duration", 1000) })
        }
        val post = DouyinImageTextExtractor.parseItem(item, id)
        assertEquals(1, post.images.size)
    }

    @Test
    fun unusableImagesWithVideoFallsBackToVideo() {
        val item = baseItem().withImages(image("ftp://example.invalid/bad.jpg")).apply {
            add("video", JsonObject().apply { addProperty("duration", 1000) })
        }
        val error = runCatching { DouyinImageTextExtractor.parseItem(item, id) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun emptyImagesWithoutVideoThrowsOrdinaryError() {
        val item = baseItem().withImages()
        val error = runCatching { DouyinImageTextExtractor.parseItem(item, id) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertFalse((error as ExtractException).code == ImageTextError.NOT_IMAGE_TEXT)
    }

    @Test
    fun captionHtmlIsConvertedToPlainText() {
        val item = baseItem().apply {
            addProperty("desc", "<b>标题</b><br/>正文 &amp; 更多<br><br>第三段")
        }.withImages(image("https://example.invalid/a.jpg"))
        val post = DouyinImageTextExtractor.parseItem(item, id)
        assertEquals("标题", post.title)
        assertEquals("标题\n正文 & 更多\n\n第三段", post.content)
    }

    @Test
    fun slidesShareFixtureReturnsAllFourImages() {
        // 对应实测短链 https://v.douyin.com/QojdEo8UGV0/ -> /share/slides/7710900613072613093/
        // 真实签名 URL 不入库；这里只保留字段形状与 4 张图的解析结果。
        val slidesId = "7710900613072613093"
        val item = JsonObject().apply {
            addProperty("aweme_id", slidesId)
            addProperty("desc", "锁暝只是在穿袜子而已\n#鸣潮 #鸣潮锁暝 #绘画")
            addProperty("create_time", "1795333953")
            add("author", JsonObject().apply {
                addProperty("nickname", "东流c.Luna")
                add("avatar_thumb", JsonObject().apply {
                    add("url_list", JsonArray().apply { add("https://p3.douyinpic.com/aweme/100x100/avatar.jpeg?from=327834062") })
                })
            })
            add("images", JsonArray().apply {
                repeat(4) { index ->
                    add(
                        image(
                            "https://p11-sign.douyinpic.com/tos-cn-i-sample/image-$index.webp?x-expires=1&x-signature=sample",
                            width = 1440,
                            height = 1762,
                            uri = "tos-cn-i-sample/image-$index",
                            downloadUrl = "https://p11-sign.douyinpic.com/tos-cn-i-sample/download-$index.jpeg?x-signature=sample"
                        )
                    )
                }
            })
            // 图文作品也可能同时带 video 对象；images 非空时仍按图文处理。
            add("video", JsonObject().apply { addProperty("duration", 0) })
        }
        val post = DouyinImageTextExtractor.parseItem(item, slidesId)
        assertEquals(slidesId, post.sourceId)
        assertEquals("https://www.douyin.com/video/$slidesId", post.sourceUrl)
        assertEquals("锁暝只是在穿袜子而已", post.title)
        assertEquals("锁暝只是在穿袜子而已\n#鸣潮 #鸣潮锁暝 #绘画", post.content)
        assertEquals("东流c.Luna", post.author)
        assertEquals(4, post.images.size)
        assertEquals("https://p11-sign.douyinpic.com/tos-cn-i-sample/image-0.webp?x-expires=1&x-signature=sample", post.images[0].url)
        assertEquals(1440, post.images[0].width)
        assertEquals(1762, post.images[0].height)
        assertEquals(1795333953L, post.publishedAt)
    }

    @Test
    fun slidesSharePageUsesVideoPathNotEmptyShell() {
        val slidesId = "7710900613072613093"
        val paths = DouyinImageTextExtractor.sharePagePaths(
            slidesId,
            "https://www.iesdouyin.com/share/slides/$slidesId/"
        )
        assertEquals("https://www.iesdouyin.com/share/video/$slidesId", paths.first())
    }

    @Test
    fun noteSharePagePrefersNotePathThenVideoFallback() {
        val noteId = "7525082444551310602"
        val paths = DouyinImageTextExtractor.sharePagePaths(
            noteId,
            "https://www.iesdouyin.com/share/note/$noteId/"
        )
        assertEquals(
            listOf(
                "https://www.iesdouyin.com/share/note/$noteId",
                "https://www.iesdouyin.com/share/video/$noteId"
            ),
            paths
        )
    }

    @Test
    fun routerDataAndItemHolderParseSharePageStructure() {
        val item = baseItem().withImages(image("https://example.invalid/a.jpg"))
        val holder = JsonObject().apply {
            add("item_list", JsonArray().apply { add(item) })
        }
        val page = JsonObject().apply { add("videoInfoRes", holder) }
        val loader = JsonObject().apply { add("video_(id)/page", page) }
        val root = JsonObject().apply { add("loaderData", loader) }

        val html = "<html><script>window._ROUTER_DATA = " + root.toString() + "</script></html>"
        val parsed = DouyinImageTextExtractor.routerJson(html)
        assertNotNull(parsed)
        val found = DouyinImageTextExtractor.itemHolder(parsed!!)
        assertNotNull(found)
        val first = found!!.getAsJsonArray("item_list")[0].asJsonObject
        assertEquals("第一行", DouyinImageTextExtractor.parseItem(first, id).title)
    }

    @Test
    fun routerJsonReturnsNullWithoutRouterData() {
        assertNull(DouyinImageTextExtractor.routerJson("<html><body>没有数据</body></html>"))
    }
}
