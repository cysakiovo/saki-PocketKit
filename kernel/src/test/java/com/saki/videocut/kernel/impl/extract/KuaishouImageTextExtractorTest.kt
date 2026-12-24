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

/** 快手图集解析器离线测试：链接识别、Apollo/GraphQL atlas 解析、图片去重与视频回退。 */
class KuaishouImageTextExtractorTest {

    private val id = "3xbr5pi8hxi4e6s"

    private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

    private fun atlas(
        cdn: String? = "https://cdn.example.invalid",
        list: List<String> = listOf("p1.webp", "p2.webp"),
        cdnList: List<String> = emptyList()
    ): JsonObject = JsonObject().apply {
        if (cdn != null) add("cdn", JsonArray().apply { add(cdn) })
        if (cdnList.isNotEmpty()) {
            add("cdnList", JsonArray().apply {
                cdnList.forEach { value -> add(JsonObject().apply { addProperty("cdn", value) }) }
            })
        }
        add("list", JsonArray().apply { list.forEach { add(it) } })
    }

    private fun photo(
        atlas: JsonObject? = null,
        caption: String = "第一行\n第二行 #话题",
        photoUrl: String = "",
        mainMv: Boolean = false,
        timestamp: Long = 1700000000000L,
        configure: (JsonObject.() -> Unit)? = null
    ): JsonObject = JsonObject().apply {
        addProperty("id", id)
        addProperty("caption", caption)
        addProperty("timestamp", timestamp)
        if (atlas != null) add("atlas", atlas)
        if (photoUrl.isNotBlank()) addProperty("photoUrl", photoUrl)
        if (mainMv) {
            add("mainMvUrls", JsonArray().apply {
                add(JsonObject().apply { addProperty("url", "https://example.invalid/v.mp4") })
            })
        }
        configure?.invoke(this)
    }

    private fun author(): JsonObject = JsonObject().apply {
        addProperty("id", "1")
        addProperty("name", "合成作者")
        addProperty("headerUrl", "https://example.invalid/avatar.jpg")
    }

    private fun graphqlRoot(photo: JsonObject): JsonObject = JsonObject().apply {
        add("data", JsonObject().apply {
            add("visionVideoDetail", JsonObject().apply {
                add("author", author())
                add("photo", photo)
            })
        })
    }

    private fun apolloHtml(photo: JsonObject): String {
        val state = JsonObject().apply {
            add("VisionVideoDetailPhoto:$id", photo)
            add("VisionVideoDetailAuthor:1", author())
        }
        return "<html><script>window.__APOLLO_STATE__ = " + state.toString() + ";</script></html>"
    }

    @Test
    fun matchesShortVideoShortLinkAndMobileGateway() {
        assertTrue(KuaishouImageTextExtractor.matches("https://www.kuaishou.com/short-video/$id"))
        assertTrue(KuaishouImageTextExtractor.matches("https://www.kuaishou.com/f/Xabc123"))
        assertTrue(KuaishouImageTextExtractor.matches("https://v.kuaishou.com/abc123"))
        assertTrue(KuaishouImageTextExtractor.matches("https://v.m.chenzhongtech.com/fw/photo/$id"))
        assertTrue(KuaishouImageTextExtractor.matches("看看这个 https://v.kuaishou.com/abc123 图集"))
        assertTrue(KuaishouImageTextExtractor.matches("v.kuaishou.com/abc123"))
    }

    @Test
    fun matchesRejectsProfilesHomeAndOtherSites() {
        assertFalse(KuaishouImageTextExtractor.matches("https://www.kuaishou.com/profile/3xbr5pi8hxi4e6s"))
        assertFalse(KuaishouImageTextExtractor.matches("https://www.kuaishou.com/"))
        assertFalse(KuaishouImageTextExtractor.matches("https://www.kuaishou.com/search/video?searchKey=test"))
        assertFalse(KuaishouImageTextExtractor.matches("https://notkuaishou.com/short-video/$id"))
        assertFalse(KuaishouImageTextExtractor.matches("https://example.invalid/short-video/$id"))
    }

    @Test
    fun photoIdComesFromPathGatewayOrQuery() {
        assertEquals(id, KuaishouImageTextExtractor.photoIdOf("https://www.kuaishou.com/short-video/$id"))
        assertEquals(id, KuaishouImageTextExtractor.photoIdOf("https://v.m.chenzhongtech.com/fw/photo/$id"))
        assertEquals(id, KuaishouImageTextExtractor.photoIdOf("https://www.kuaishou.com/f/x?photoId=$id"))
    }

    @Test
    fun graphqlAtlasBuildsPost() {
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(graphqlRoot(photo(atlas = atlas())), id)
        assertNotNull(detail)
        assertEquals(2, detail!!.images.size)
        assertEquals("https://cdn.example.invalid/p1.webp", detail.images[0].url)
        assertEquals("https://cdn.example.invalid/p2.webp", detail.images[1].url)
        assertEquals("合成作者", detail.authorName)
        assertEquals("https://example.invalid/avatar.jpg", detail.avatarUrl)

        val post = KuaishouImageTextExtractor.buildPost(detail, id)
        assertEquals(Platform.KUAISHOU, post.platform)
        assertEquals(id, post.sourceId)
        assertEquals("https://www.kuaishou.com/short-video/$id", post.sourceUrl)
        assertEquals("第一行", post.title)
        assertEquals("第一行\n第二行 #话题", post.content)
        assertEquals(1700000000L, post.publishedAt)
        assertTrue(post.headers.containsKey("User-Agent"))
        assertTrue(post.headers.containsKey("Referer"))
        assertFalse(post.headers.keys.any { it.equals("Cookie", ignoreCase = true) })
    }

    @Test
    fun apolloExtParamsAtlasIsParsed() {
        val html = apolloHtml(
            photo(
                configure = { add("ext_params", JsonObject().apply { add("atlas", atlas(list = listOf("apollo.webp"))) }) }
            )
        )
        val detail = KuaishouImageTextExtractor.parseDetailHtml(html, id)
        assertNotNull(detail)
        assertEquals("第一行", KuaishouImageTextExtractor.buildPost(detail!!, id).title)
        assertEquals("https://cdn.example.invalid/apollo.webp", detail.images[0].url)
        assertEquals("合成作者", detail.authorName)
    }

    @Test
    fun extParamsStringAtlasIsParsed() {
        val html = apolloHtml(
            photo(
                configure = {
                    addProperty(
                        "ext_params",
                        """{"atlas":{"cdn":["https://cdn.example.invalid"],"list":["from-string.webp"]}}"""
                    )
                }
            )
        )
        val detail = KuaishouImageTextExtractor.parseDetailHtml(html, id)
        assertNotNull(detail)
        assertEquals("https://cdn.example.invalid/from-string.webp", detail!!.images[0].url)
    }

    @Test
    fun webpVariantWinsOverJpegVariant() {
        val jpeg = atlas(list = listOf("cover.jpg"))
        val webp = atlas(list = listOf("cover.webp"))
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(
            graphqlRoot(
                photo(configure = {
                    add("atlas", jpeg)
                    add("ext_params", JsonObject().apply { add("atlas", webp) })
                })
            ),
            id
        )
        assertNotNull(detail)
        assertEquals("https://cdn.example.invalid/cover.webp", detail!!.images[0].url)
    }

    @Test
    fun cdnListIsUsedWhenCdnIsAbsent() {
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(
            graphqlRoot(photo(atlas = atlas(cdn = null, list = listOf("p1.jpg"), cdnList = listOf("https://cdn1.example.invalid", "https://cdn2.example.invalid")))),
            id
        )
        assertNotNull(detail)
        assertEquals("https://cdn1.example.invalid/p1.jpg", detail!!.images[0].url)
    }

    @Test
    fun atlasListDedupesAndCapsAtMaxImages() {
        val list = ArrayList<String>()
        repeat(105) { index -> list.add("img-$index.webp") }
        list.add("img-0.webp")
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(
            graphqlRoot(photo(atlas = atlas(list = list))),
            id
        )
        assertNotNull(detail)
        assertEquals(100, detail!!.images.size)
        assertEquals("https://cdn.example.invalid/img-0.webp", detail.images.first().url)
        assertEquals("https://cdn.example.invalid/img-99.webp", detail.images.last().url)
    }

    @Test
    fun atlasListObjectsCarryDimensions() {
        val list = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("url", "https://cdn.example.invalid/object.jpg")
                addProperty("width", 720)
                addProperty("height", 1280)
            })
        }
        val atlas = JsonObject().apply {
            add("cdn", JsonArray().apply { add("https://cdn.example.invalid") })
            add("list", list)
        }
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(graphqlRoot(photo(atlas = atlas)), id)
        assertNotNull(detail)
        assertEquals(1, detail!!.images.size)
        assertEquals("https://cdn.example.invalid/object.jpg", detail.images[0].url)
        assertEquals(720, detail.images[0].width)
        assertEquals(1280, detail.images[0].height)
    }

    @Test
    fun videoOnlyPostThrowsNotImageText() {
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(
            graphqlRoot(photo(photoUrl = "https://example.invalid/v.mp4")),
            id
        )
        assertNotNull(detail)
        assertTrue(detail!!.images.isEmpty())
        assertTrue(detail.hasVideo)
        val error = runCatching { KuaishouImageTextExtractor.buildPost(detail, id) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertEquals(ImageTextError.NOT_IMAGE_TEXT, (error as ExtractException).code)
    }

    @Test
    fun atlasWithVideoStillReturnsImages() {
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(
            graphqlRoot(photo(atlas = atlas(), photoUrl = "https://example.invalid/v.mp4", mainMv = true)),
            id
        )
        assertNotNull(detail)
        assertEquals(2, detail!!.images.size)
        assertEquals(2, KuaishouImageTextExtractor.buildPost(detail, id).images.size)
    }

    @Test
    fun noAtlasNoVideoThrowsOrdinaryError() {
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(graphqlRoot(photo()), id)
        assertNotNull(detail)
        val error = runCatching { KuaishouImageTextExtractor.buildPost(detail!!, id) }.exceptionOrNull()
        assertTrue(error is ExtractException)
        assertFalse((error as ExtractException).code == ImageTextError.NOT_IMAGE_TEXT)
    }

    @Test
    fun graphqlErrorReturnsNull() {
        assertNull(
            KuaishouImageTextExtractor.parseGraphqlDetail(
                json("""{"data":{"visionVideoDetail":{"status":2}}}"""),
                id
            )
        )
    }

    @Test
    fun initStateAtlasIsParsedWithNestedAuthor() {
        val state = JsonObject().apply {
            add("photo", JsonObject().apply {
                addProperty("id", id)
                addProperty("caption", "INIT 标题")
                add("atlas", atlas(list = listOf("init.webp")))
                add("author", author())
            })
        }
        val html = "<html><script>window.INIT_STATE = " + state.toString() + ";</script></html>"
        val detail = KuaishouImageTextExtractor.parseDetailHtml(html, id)
        assertNotNull(detail)
        assertEquals("https://cdn.example.invalid/init.webp", detail!!.images[0].url)
        assertEquals("合成作者", detail.authorName)
        assertEquals("INIT 标题", KuaishouImageTextExtractor.buildPost(detail, id).title)
    }

    @Test
    fun detailHtmlWithoutApolloReturnsNull() {
        assertNull(KuaishouImageTextExtractor.parseDetailHtml("<html><body>没有数据</body></html>", id))
    }

    @Test
    fun captionHtmlIsConvertedToPlainText() {
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(
            graphqlRoot(photo(atlas = atlas(), caption = "<b>标题</b><br/>正文 &amp; 更多")),
            id
        )
        assertNotNull(detail)
        val post = KuaishouImageTextExtractor.buildPost(detail!!, id)
        assertEquals("标题", post.title)
        assertEquals("标题\n正文 & 更多", post.content)
    }

    @Test
    fun atlasListDedupesRepeatedPaths() {
        val detail = KuaishouImageTextExtractor.parseGraphqlDetail(
            graphqlRoot(photo(atlas = atlas(list = listOf("same.webp", "same.webp", "other.webp")))),
            id
        )
        assertNotNull(detail)
        assertEquals(
            listOf(
                "https://cdn.example.invalid/same.webp",
                "https://cdn.example.invalid/other.webp"
            ),
            detail!!.images.map { it.url }
        )
    }
}
