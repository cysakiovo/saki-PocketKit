package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.extract.ImageTextExtractor
import com.saki.videocut.model.ImageTextImage
import com.saki.videocut.model.ImageTextPost
import com.saki.videocut.model.Platform
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * 知乎回答 / 专栏文章图文。
 *
 * 公开链路（不登录、不绕过验证码）：
 * - 回答：GET https://www.zhihu.com/question/<qid>/answer/<aid> 的 `js-initialData`（SSR）；
 *   页面没有结构化数据时回退到公开 Tardis SSR 阅读页
 *   https://www.zhihu.com/tardis/zm/ans/<aid>（window.g_initialProps.renderHtml）；
 * - 文章：GET https://zhuanlan.zhihu.com/p/<id> 的 `js-initialData`；
 *   失败时回退 https://www.zhihu.com/tardis/zm/art/<id>。
 *
 * 只统计正文 HTML 里的图片；正文没有图片（包括纯视频回答 / 纯文字回答）抛 NOT_IMAGE_TEXT。
 * 页面被 403 反爬、跳登录或 Tardis 也拿不到数据时抛普通 [ExtractException]。
 */
object ZhihuImageTextExtractor : ImageTextExtractor {

    override val platform: Platform = Platform.ZHIHU

    private const val ORIGIN = "https://www.zhihu.com"
    private const val ZHUANLAN = "https://zhuanlan.zhihu.com"
    private const val UA = ExtractHttp.BROWSER_UA
    private const val MAX_IMAGES = 100

    private val ANSWER_PATH_RE = Regex("""(?i)^/question/(\d+)/answer/(\d+)(?:/.*)?$""")
    private val ARTICLE_PATH_RE = Regex("""(?i)^/p/(\d+)(?:/.*)?$""")
    private val SCRIPT_RE = Regex(
        """(?is)<script[^>]*\bid\s*=\s*["']js-initialData["'][^>]*>(.*?)</script>"""
    )
    private val BAD_IMAGE_MARKERS = listOf(
        "avatar", "icon", "emoji", "formula", "ztext-math", "eeimg", "equation", "头像", "表情"
    )

    internal enum class ZhihuKind { ANSWER, ARTICLE, OTHER }

    internal data class ZhihuLink(
        val kind: ZhihuKind,
        val questionId: String = "",
        val id: String
    )

    override fun matches(text: String): Boolean {
        val raw = GenericImageTextWeb.firstUrl(text) ?: return false
        val url = GenericImageTextWeb.normalizePageUrl(raw) ?: return false
        val link = linkOf(url) ?: return false
        return link.kind == ZhihuKind.ANSWER || link.kind == ZhihuKind.ARTICLE
    }

    override suspend fun fetch(text: String): ImageTextPost {
        val raw = GenericImageTextWeb.firstUrl(text) ?: throw ExtractException("没有在输入里找到知乎链接")
        val url = GenericImageTextWeb.normalizePageUrl(raw) ?: throw ExtractException("知乎链接无效")
        val link = linkOf(url) ?: throw ExtractException("不是知乎回答或专栏文章链接")
        return when (link.kind) {
            ZhihuKind.ANSWER -> fetchAnswer(link, url)
            ZhihuKind.ARTICLE -> fetchArticle(link.id, url)
            ZhihuKind.OTHER -> throw ExtractException("不是知乎回答或专栏文章链接", ImageTextError.NOT_IMAGE_TEXT)
        }
    }

    private suspend fun fetchAnswer(link: ZhihuLink, sourceUrl: String): ImageTextPost {
        val canonical = "$ORIGIN/question/${link.questionId}/answer/${link.id}"
        val pageHtml = try {
            ExtractHttp.getText(canonical, pageHeaders(canonical))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        if (pageHtml.isNotBlank()) {
            parseAnswerPage(pageHtml, link.questionId, link.id, canonical)?.let { return it }
        }
        val tardisUrl = "$ORIGIN/tardis/zm/ans/${link.id}"
        val tardisHtml = try {
            ExtractHttp.getText(tardisUrl, pageHeaders(canonical))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        if (tardisHtml.isNotBlank()) {
            parseTardisAnswer(tardisHtml, link.questionId, link.id, canonical)?.let { return it }
        }
        throw ExtractException("知乎回答页面读取失败，可能需要登录、触发安全验证或页面改版")
    }

    private suspend fun fetchArticle(articleId: String, sourceUrl: String): ImageTextPost {
        val canonical = "$ZHUANLAN/p/$articleId"
        val pageHtml = try {
            ExtractHttp.getText(canonical, pageHeaders(canonical))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        if (pageHtml.isNotBlank()) {
            parseArticlePage(pageHtml, articleId, canonical)?.let { return it }
        }
        val tardisUrl = "$ORIGIN/tardis/zm/art/$articleId"
        val tardisHtml = try {
            ExtractHttp.getText(tardisUrl, pageHeaders(canonical))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        if (tardisHtml.isNotBlank()) {
            parseTardisArticle(tardisHtml, articleId, canonical)?.let { return it }
        }
        throw ExtractException("知乎文章页面读取失败，可能需要登录、触发安全验证或页面改版")
    }

    /* ------------------------------------------------------------ 纯解析 */

    /** 解析回答主页面 `js-initialData`；没有 answer 实体返回 null（fetch 会尝试 Tardis）。 */
    internal fun parseAnswerPage(
        html: String,
        questionId: String,
        answerId: String,
        sourceUrl: String
    ): ImageTextPost? {
        val entities = initialEntities(html) ?: return null
        val answer = entities.imgObj("answers")?.imgObj(answerId) ?: return null
        val contentHtml = answer.imgStr("content")
        val text = GenericImageTextWeb.htmlToText(contentHtml)
        val images = imagesOf(contentHtml, sourceUrl)
        if (images.isEmpty()) {
            throw ExtractException("这个知乎回答没有正文图片，不是图文回答", ImageTextError.NOT_IMAGE_TEXT)
        }
        val question = answer.imgObj("question")
        val questionEntity = entities.imgObj("questions")?.imgObj(questionId)
        val title = question?.imgStr("title").orEmpty()
            .ifBlank { questionEntity?.imgStr("title").orEmpty() }
            .ifBlank { "知乎回答" }
            .trim()
        val author = authorOf(answer, entities)
        val created = answer.imgLong("createdTime") ?: answer.imgLong("created") ?: answer.imgLong("updatedTime")
        return ImageTextPost(
            platform = platform,
            sourceId = "answer_$answerId",
            sourceUrl = sourceUrl,
            title = title,
            content = text,
            author = author.first,
            avatarUrl = author.second,
            images = images,
            publishedAt = created?.let { toSeconds(it) } ?: 0L,
            headers = imageHeaders(sourceUrl)
        )
    }

    /** 解析文章主页面 `js-initialData`；没有 article 实体返回 null（fetch 会尝试 Tardis）。 */
    internal fun parseArticlePage(html: String, articleId: String, sourceUrl: String): ImageTextPost? {
        val entities = initialEntities(html) ?: return null
        val article = entities.imgObj("articles")?.imgObj(articleId) ?: return null
        val contentHtml = article.imgStr("content")
        val text = GenericImageTextWeb.htmlToText(contentHtml)
        val images = imagesOf(contentHtml, sourceUrl)
        if (images.isEmpty()) {
            throw ExtractException("这篇知乎文章没有正文图片，不是图文文章", ImageTextError.NOT_IMAGE_TEXT)
        }
        val author = authorOf(article, entities)
        val created = article.imgLong("created") ?: article.imgLong("createdTime") ?: article.imgLong("updated")
        return ImageTextPost(
            platform = platform,
            sourceId = "article_$articleId",
            sourceUrl = sourceUrl,
            title = article.imgStr("title").trim().ifBlank { "知乎文章" },
            content = text,
            author = author.first,
            avatarUrl = author.second,
            images = images,
            publishedAt = created?.let { toSeconds(it) } ?: 0L,
            headers = imageHeaders(sourceUrl)
        )
    }

    /** 解析 Tardis 回答 SSR（window.g_initialProps.renderHtml.type=ans）；没有数据返回 null。 */
    internal fun parseTardisAnswer(
        html: String,
        questionId: String,
        answerId: String,
        sourceUrl: String
    ): ImageTextPost? {
        val render = tardisRender(html, "ans") ?: return null
        val contentHtml = render.imgStr("content")
        val text = GenericImageTextWeb.htmlToText(contentHtml)
        val images = imagesOf(contentHtml, sourceUrl)
        if (images.isEmpty()) {
            throw ExtractException("这个知乎回答没有正文图片，不是图文回答", ImageTextError.NOT_IMAGE_TEXT)
        }
        val author = render.imgObj("author")
        val createdAt = render.imgLong("created")
        return ImageTextPost(
            platform = platform,
            sourceId = "answer_$answerId",
            sourceUrl = sourceUrl,
            title = render.imgStr("title").trim().ifBlank { "知乎回答" },
            content = text,
            author = author?.imgStr("name").orEmpty().trim(),
            avatarUrl = GenericImageTextWeb.absoluteUrl(author?.imgStr("logo").orEmpty(), ORIGIN, httpsOnly = true).orEmpty(),
            images = images,
            publishedAt = createdAt?.let { toSeconds(it) } ?: 0L,
            headers = imageHeaders(sourceUrl)
        )
    }

    /** 解析 Tardis 文章 SSR（renderHtml.type=art）；没有数据返回 null。 */
    internal fun parseTardisArticle(html: String, articleId: String, sourceUrl: String): ImageTextPost? {
        val render = tardisRender(html, "art") ?: return null
        val contentHtml = render.imgStr("content")
        val text = GenericImageTextWeb.htmlToText(contentHtml)
        val images = imagesOf(contentHtml, sourceUrl)
        if (images.isEmpty()) {
            throw ExtractException("这篇知乎文章没有正文图片，不是图文文章", ImageTextError.NOT_IMAGE_TEXT)
        }
        val author = render.imgObj("author")
        val createdAt = render.imgLong("created")
        return ImageTextPost(
            platform = platform,
            sourceId = "article_$articleId",
            sourceUrl = sourceUrl,
            title = render.imgStr("title").trim().ifBlank { "知乎文章" },
            content = text,
            author = author?.imgStr("name").orEmpty().trim(),
            avatarUrl = GenericImageTextWeb.absoluteUrl(author?.imgStr("logo").orEmpty(), ORIGIN, httpsOnly = true).orEmpty(),
            images = images,
            publishedAt = createdAt?.let { toSeconds(it) } ?: 0L,
            headers = imageHeaders(sourceUrl)
        )
    }

    internal fun linkOf(url: String): ZhihuLink? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = ExtractHttp.hostOf(url)
        val path = uri.path.orEmpty()
        if (host == "zhihu.com" || host == "m.zhihu.com") {
            val match = ANSWER_PATH_RE.find(path) ?: return null
            return ZhihuLink(
                kind = ZhihuKind.ANSWER,
                questionId = match.groupValues[1],
                id = match.groupValues[2]
            )
        }
        if (host == "zhuanlan.zhihu.com") {
            val match = ARTICLE_PATH_RE.find(path) ?: return null
            return ZhihuLink(kind = ZhihuKind.ARTICLE, id = match.groupValues[1])
        }
        return null
    }

    private fun initialEntities(html: String): JsonObject? {
        val script = SCRIPT_RE.find(html)?.groupValues?.getOrNull(1) ?: return null
        val raw = GenericImageTextWeb.unescapeHtml(script).trim()
        if (raw.isEmpty()) return null
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
        return root.imgObj("initialState")?.imgObj("entities")
    }

    private fun tardisRender(html: String, type: String): JsonObject? {
        val props = GenericImageTextWeb.jsonObjectAtMarker(html, "window.g_initialProps") ?: return null
        val render = props.imgObj("renderHtml") ?: return null
        if (!render.imgStr("type").equals(type, ignoreCase = true)) return null
        return render
    }

    private fun imagesOf(contentHtml: String, sourceUrl: String): List<ImageTextImage> =
        GenericImageTextWeb.imagesFromHtml(
            contentHtml,
            sourceUrl,
            filterTiny = false,
            max = MAX_IMAGES,
            badMarkers = BAD_IMAGE_MARKERS
        )

    private fun authorOf(entity: JsonObject, entities: JsonObject): Pair<String, String> {
        val author = entity.imgObj("author")
            ?: entity.imgStr("author").takeIf { it.isNotBlank() }?.let { entities.imgObj("users")?.imgObj(it) }
        val name = author?.imgStr("name").orEmpty().trim()
        val avatarRaw = author?.imgStr("avatarUrl").orEmpty()
            .ifBlank { author?.imgStr("avatarUrlTemplate").orEmpty() }
        val avatar = GenericImageTextWeb.absoluteUrl(avatarRaw, ORIGIN, httpsOnly = true).orEmpty()
        return name to avatar
    }

    private fun pageHeaders(referer: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "Referer" to referer
    )

    private fun imageHeaders(sourceUrl: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Referer" to sourceUrl,
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8"
    )

    private fun toSeconds(value: Long): Long = if (value > 10_000_000_000L) value / 1000L else value
}
