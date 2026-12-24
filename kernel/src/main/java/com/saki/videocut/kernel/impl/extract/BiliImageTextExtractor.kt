package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonArray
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
 * B 站图文：动态 opus（/opus/<id>、t.bilibili.com/<id>）与专栏（/read/cv<id>）。
 *
 * 公开链路：
 * - opus / 动态：GET https://www.bilibili.com/opus/<id> 的 SSR `window.__INITIAL_STATE__.detail`
 *   （modules 里的 MODULE_TYPE_CONTENT 段落、作者、标题、pub_ts）；页面没有 SSR 时用
 *   GET https://api.bilibili.com/x/polymer/web-dynamic/v1/detail?id=<id> 判断视频/专栏；
 * - 专栏：GET https://api.bilibili.com/x/article/view?id=<cvId>（移动 UA，公开接口），
 *   解析 content（type=0 HTML 或 type=3 JSON ops）/ origin_image_urls / author / publish_time；
 * - b23.tv 短链先 30x 展开；落到 /video、/tv、/bangumi、/live 等直接抛 NOT_IMAGE_TEXT。
 *
 * 只读公开接口，不登录、不绕过验证码；接口风控（-352/-509 等）抛普通 [ExtractException]。
 */
object BiliImageTextExtractor : ImageTextExtractor {

    override val platform: Platform = Platform.BILI

    private const val ORIGIN = "https://www.bilibili.com"
    private const val DYNAMIC_DETAIL_API = "https://api.bilibili.com/x/polymer/web-dynamic/v1/detail"
    private const val ARTICLE_VIEW_API = "https://api.bilibili.com/x/article/view"
    private const val UA = ExtractHttp.BROWSER_UA
    private const val MOBILE_UA = ExtractHttp.MOBILE_UA
    private const val MAX_IMAGES = 100

    private val OPUS_PATH_RE = Regex("""(?i)^/opus/(\d+)(?:/.*)?$""")
    private val READ_PATH_RE = Regex("""(?i)^/read/cv(\d+)(?:/.*)?$""")
    private val T_PATH_RE = Regex("""^/(\d+)(?:/.*)?$""")
    private val SHORT_PATH_RE = Regex("""^/[A-Za-z0-9_-]+/?$""")
    private val VIDEO_PATH_RE = Regex("""(?i)^/(?:video|tv|bangumi|cheese|live|medialist|audio)(?:/.*)?$""")
    private val READ_URL_RE = Regex("""read/cv(\d+)""")

    internal enum class LinkKind { OPUS, READ, VIDEO, SHORT, OTHER }

    override fun matches(text: String): Boolean {
        val raw = GenericImageTextWeb.firstUrl(text) ?: return false
        val url = GenericImageTextWeb.normalizePageUrl(raw) ?: return false
        return linkKindOf(url).let { it == LinkKind.OPUS || it == LinkKind.READ || it == LinkKind.SHORT }
    }

    override suspend fun fetch(text: String): ImageTextPost {
        val raw = GenericImageTextWeb.firstUrl(text) ?: throw ExtractException("没有在输入里找到 B 站链接")
        var url = GenericImageTextWeb.normalizePageUrl(raw) ?: throw ExtractException("B 站链接无效")
        var kind = linkKindOf(url)
        if (kind == LinkKind.SHORT) {
            val expanded = try {
                ExtractHttp.expand(url, pageHeaders(ORIGIN + "/"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExtractException) {
                throw e
            } catch (e: Exception) {
                throw ExtractException("B 站短链展开失败，请检查网络或换一条链接")
            }
            val expandedUrl = GenericImageTextWeb.normalizePageUrl(expanded)
                ?: throw ExtractException("B 站短链展开后没有得到有效链接")
            if (linkKindOf(expandedUrl) == LinkKind.SHORT) {
                throw ExtractException("B 站短链没有展开到目标页面，请换一条链接")
            }
            url = expandedUrl
            kind = linkKindOf(url)
        }
        return when (kind) {
            LinkKind.OPUS -> fetchOpus(opusIdFromUrl(url) ?: throw ExtractException("没能从链接里认出 B 站动态编号"))
            LinkKind.READ -> fetchRead(readIdFromUrl(url) ?: throw ExtractException("没能从链接里认出 B 站专栏编号"))
            LinkKind.VIDEO -> throw ExtractException("这是 B 站视频或直播链接，不是图文", ImageTextError.NOT_IMAGE_TEXT)
            LinkKind.OTHER, LinkKind.SHORT ->
                throw ExtractException("这个 B 站链接不是图文动态或专栏", ImageTextError.NOT_IMAGE_TEXT)
        }
    }

    private suspend fun fetchOpus(id: String): ImageTextPost {
        val pageUrl = "$ORIGIN/opus/$id"
        var html = ""
        try {
            html = ExtractHttp.getText(pageUrl, pageHeaders(pageUrl))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 页面失败时仍尝试公开动态接口判断是不是视频 / 专栏。
        }
        val detail = if (html.isNotBlank()) extractOpusDetail(html) else null
        if (detail != null) return parseOpusDetail(detail, id, pageUrl)
        return fetchDynamicFallback(id, pageUrl)
    }

    private suspend fun fetchDynamicFallback(id: String, sourceUrl: String): ImageTextPost {
        val root = try {
            ExtractHttp.getJson(
                "$DYNAMIC_DETAIL_API?id=$id",
                mapOf(
                    "User-Agent" to UA,
                    "Accept" to "application/json",
                    "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
                    "Referer" to "$ORIGIN/"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExtractException) {
            throw ExtractException("B 站动态接口暂时不可用，请稍后重试")
        } catch (e: Exception) {
            throw ExtractException("B 站动态页面没有找到正文，接口也暂时不可用，请稍后重试")
        }
        val code = root.imgInt("code") ?: -1
        if (code != 0) {
            if (code == -352 || code == -412 || code == -509) {
                throw ExtractException("B 站接口被风控（code=$code），请稍后重试")
            }
            throw ExtractException("B 站动态读取失败（code=$code）")
        }
        val item = root.imgObj("data")?.imgObj("item")
            ?: throw ExtractException("B 站动态页面没有找到正文，可能已删除或页面改版")
        val type = item.imgStr("type")
        val modules = item.imgObj("modules")
        val dynamicModule = modules?.imgObj("module_dynamic")
        val major = dynamicModule?.imgObj("major")
        val majorType = major?.imgStr("type").orEmpty()
        if (type == "DYNAMIC_TYPE_AV" || majorType in VIDEO_MAJOR_TYPES) {
            throw ExtractException("这是 B 站视频动态，不是图文", ImageTextError.NOT_IMAGE_TEXT)
        }
        if (majorType == "MAJOR_TYPE_ARTICLE") {
            val article = major?.imgObj("article")
            val cvId = article?.imgStr("id").orEmpty().trim().takeIf { it.all { ch -> ch.isDigit() } }
                ?: article?.imgStr("jump_url").orEmpty().let { READ_URL_RE.find(it)?.groupValues?.getOrNull(1) }
            if (!cvId.isNullOrBlank()) return fetchRead(cvId)
        }
        if (majorType == "MAJOR_TYPE_DRAW") {
            val draw = major?.imgObj("draw")
            val images = drawImages(draw)
            if (images.isEmpty()) {
                throw ExtractException("这条 B 站动态没有图片，不是图文", ImageTextError.NOT_IMAGE_TEXT)
            }
            val author = modules?.imgObj("module_author")
            val authorName = author?.imgStr("name").orEmpty().trim()
            val desc = dynamicModule?.imgObj("desc")?.imgStr("text").orEmpty().trim()
            val title = desc.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(80)
                ?: authorName.ifBlank { "哔哩哔哩图文动态" }
            return ImageTextPost(
                platform = platform,
                sourceId = "opus$id",
                sourceUrl = sourceUrl,
                title = title,
                content = desc,
                author = authorName,
                avatarUrl = GenericImageTextWeb.absoluteUrl(author?.imgStr("face").orEmpty(), ORIGIN, httpsOnly = true).orEmpty(),
                images = images,
                publishedAt = author?.imgLong("pub_ts")?.let { toSeconds(it) } ?: 0L,
                headers = imageHeaders(sourceUrl)
            )
        }
        throw ExtractException("B 站动态页面没有找到可直接解析的图文数据，请换一条动态链接")
    }

    private suspend fun fetchRead(cvId: String): ImageTextPost {
        val root = try {
            ExtractHttp.getJson(
                "$ARTICLE_VIEW_API?id=$cvId",
                mapOf(
                    "User-Agent" to MOBILE_UA,
                    "Accept" to "application/json",
                    "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
                    "Referer" to "$ORIGIN/read/mobile?id=$cvId"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExtractException) {
            throw ExtractException("B 站专栏接口暂时不可用，请稍后重试")
        } catch (e: Exception) {
            throw ExtractException("B 站专栏页面打开失败，请检查网络或稍后重试")
        }
        return parseArticleApi(root, cvId)
    }

    /* ------------------------------------------------------------ 纯解析 */

    /** 解析 opus 页 SSR 的 `window.__INITIAL_STATE__.detail`；没有 SSR 返回 null。 */
    internal fun extractOpusDetail(html: String): JsonObject? {
        val state = GenericImageTextWeb.jsonObjectAtMarker(html, "__INITIAL_STATE__") ?: return null
        return state.imgObj("detail")
    }

    internal fun parseOpusPage(html: String, id: String): ImageTextPost {
        val detail = extractOpusDetail(html)
            ?: throw ExtractException("B 站动态页面没有找到正文，可能已删除、被风控或页面改版")
        return parseOpusDetail(detail, id, "$ORIGIN/opus/$id")
    }

    /** 解析 opus / 新动态的 detail 对象（SSR 结构：modules 数组里的 MODULE_TYPE_CONTENT）。 */
    internal fun parseOpusDetail(detail: JsonObject, id: String, sourceUrl: String): ImageTextPost {
        val modules = detail.imgArr("modules")
            ?: throw ExtractException("B 站动态页面缺少正文模块，可能页面改版了")
        val moduleList = modules.objects()
        val contentModule = moduleList.firstOrNull { it.imgStr("module_type") == "MODULE_TYPE_CONTENT" }
            ?: throw ExtractException("B 站动态页面缺少正文模块，可能页面改版了")
        val paragraphs = contentModule.imgObj("module_content")?.imgArr("paragraphs")
        val content = StringBuilder()
        val images = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        if (paragraphs != null) {
            val textParts = ArrayList<String>()
            for (index in 0 until paragraphs.size()) {
                val paragraph = paragraphs.imgObjAt(index) ?: continue
                val paragraphText = paragraphText(paragraph)
                if (paragraphText.isNotEmpty()) textParts.add(paragraphText)
                val pics = paragraph.imgObj("pic")?.imgArr("pics")
                if (pics != null) {
                    for (picIndex in 0 until pics.size()) {
                        val pic = pics.imgObjAt(picIndex) ?: continue
                        val raw = pic.imgStr("url").trim()
                        if (raw.isEmpty()) continue
                        val url = GenericImageTextWeb.absoluteUrl(raw, ORIGIN, httpsOnly = true) ?: continue
                        if (!seen.add(url)) continue
                        images.add(
                            ImageTextImage(
                                url = url,
                                width = pic.imgInt("width") ?: 0,
                                height = pic.imgInt("height") ?: 0
                            )
                        )
                    }
                }
            }
            content.append(textParts.joinToString("\n\n"))
        }
        if (images.isEmpty()) {
            if (moduleList.any { it.imgObj("module_paywall") != null }) {
                throw ExtractException("这条 B 站动态需要充电或付费后才能查看")
            }
            throw ExtractException("这条 B 站动态没有图片，不是图文", ImageTextError.NOT_IMAGE_TEXT)
        }

        val contentText = content.toString().trim()
        val author = moduleList.firstOrNull { it.imgStr("module_type") == "MODULE_TYPE_AUTHOR" }?.imgObj("module_author")
        val authorName = author?.imgStr("name").orEmpty().trim()
        val face = GenericImageTextWeb.absoluteUrl(author?.imgStr("face").orEmpty(), ORIGIN, httpsOnly = true).orEmpty()
        val basic = detail.imgObj("basic")
        val basicTitle = basic?.imgStr("title").orEmpty().removeSuffix(" - 哔哩哔哩").trim()
        val moduleTitle = moduleList.firstOrNull { it.imgStr("module_type") == "MODULE_TYPE_TITLE" }
            ?.imgObj("module_title")?.imgStr("text").orEmpty().trim()
        val firstLine = contentText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(80).orEmpty()
        val title = when {
            moduleTitle.isNotEmpty() -> moduleTitle
            basicTitle.isNotEmpty() && !basicTitle.endsWith("的动态") -> basicTitle
            firstLine.isNotEmpty() -> firstLine
            basicTitle.isNotEmpty() -> basicTitle
            else -> "哔哩哔哩图文动态"
        }
        val isArticle = detail.imgInt("type") == 1
        val rid = basic?.imgStr("rid_str").orEmpty().trim()
        val sourceId = if (isArticle && rid.all { it.isDigit() } && rid.isNotEmpty()) "cv$rid" else "opus$id"
        return ImageTextPost(
            platform = platform,
            sourceId = sourceId,
            sourceUrl = sourceUrl,
            title = title,
            content = contentText,
            author = authorName,
            avatarUrl = face,
            images = images.take(MAX_IMAGES),
            publishedAt = author?.imgLong("pub_ts")?.let { toSeconds(it) } ?: 0L,
            headers = imageHeaders(sourceUrl)
        )
    }

    /** 解析 `/x/article/view` 的完整响应（含 code 错误）。 */
    internal fun parseArticleApi(root: JsonObject, cvId: String): ImageTextPost {
        val code = root.imgInt("code") ?: -1
        if (code != 0) {
            if (code == -404) throw ExtractException("B 站专栏不存在或已删除")
            if (code == -352 || code == -412 || code == -509) {
                throw ExtractException("B 站专栏接口被风控（code=$code），请稍后重试")
            }
            throw ExtractException("B 站专栏读取失败（code=$code）")
        }
        val data = root.imgObj("data") ?: throw ExtractException("B 站专栏接口没有返回正文数据")
        val sourceUrl = "$ORIGIN/read/cv$cvId"
        val contentRaw = data.imgStr("content")
        val contentType = data.imgInt("type") ?: 0
        val content = StringBuilder()
        val images = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()

        if (contentType == 3 || contentRaw.trimStart().startsWith("{")) {
            val opusParagraphs = data.imgObj("opus")?.imgObj("content")?.imgArr("paragraphs")
            if (opusParagraphs != null) {
                val textParts = ArrayList<String>()
                for (index in 0 until opusParagraphs.size()) {
                    val paragraph = opusParagraphs.imgObjAt(index) ?: continue
                    val text = paragraphText(paragraph)
                    if (text.isNotEmpty()) textParts.add(text)
                    val pics = paragraph.imgObj("pic")?.imgArr("pics")
                    if (pics != null) {
                        for (picIndex in 0 until pics.size()) {
                            val pic = pics.imgObjAt(picIndex) ?: continue
                            addImage(images, seen, pic.imgStr("url"), pic.imgInt("width"), pic.imgInt("height"))
                        }
                    }
                }
                content.append(textParts.joinToString("\n\n"))
            } else {
                val contentObj = runCatching { JsonParser.parseString(contentRaw).asJsonObject }.getOrNull()
                val ops = contentObj?.imgArr("ops")
                if (ops != null) {
                    val text = StringBuilder()
                    for (index in 0 until ops.size()) {
                        val op = ops.imgObjAt(index) ?: continue
                        val insert = op.get("insert") ?: continue
                        if (insert.isJsonPrimitive) {
                            text.append(runCatching { insert.asString }.getOrDefault(""))
                        } else if (insert.isJsonObject) {
                            val obj = insert.asJsonObject
                            val native = obj.imgObj("native-image")
                            if (native != null) {
                                addImage(images, seen, native.imgStr("url"), native.imgInt("width"), native.imgInt("height"))
                            }
                        }
                    }
                    content.append(text.toString())
                }
            }
        } else {
            content.append(GenericImageTextWeb.htmlToText(contentRaw))
            for (image in GenericImageTextWeb.imagesFromHtml(contentRaw, sourceUrl, filterTiny = false, max = MAX_IMAGES)) {
                if (seen.add(image.url)) images.add(image)
            }
        }

        for (name in listOf("origin_image_urls", "image_urls")) {
            for (raw in data.imgStrList(name)) {
                addImage(images, seen, raw, 0, 0)
            }
        }
        if (images.isEmpty()) {
            throw ExtractException("这篇 B 站专栏没有图片，不是图文", ImageTextError.NOT_IMAGE_TEXT)
        }
        val author = data.imgObj("author")
        val authorName = author?.imgStr("name").orEmpty().trim()
        val avatar = GenericImageTextWeb.absoluteUrl(author?.imgStr("face").orEmpty(), ORIGIN, httpsOnly = true).orEmpty()
        val title = data.imgStr("title").trim().ifBlank { "哔哩哔哩专栏" }
        val publishedAt = (data.imgLong("publish_time") ?: data.imgLong("ctime"))?.let { toSeconds(it) } ?: 0L
        return ImageTextPost(
            platform = platform,
            sourceId = "cv$cvId",
            sourceUrl = sourceUrl,
            title = title,
            content = content.toString().trim(),
            author = authorName,
            avatarUrl = avatar,
            images = images.take(MAX_IMAGES),
            publishedAt = publishedAt,
            headers = imageHeaders(sourceUrl)
        )
    }

    internal fun linkKindOf(url: String): LinkKind {
        val uri = runCatching { URI(url) }.getOrNull() ?: return LinkKind.OTHER
        val host = ExtractHttp.hostOf(url)
        val path = uri.path.orEmpty()
        if (host == "b23.tv") return if (SHORT_PATH_RE.matches(path)) LinkKind.SHORT else LinkKind.OTHER
        if (host == "t.bilibili.com") return if (T_PATH_RE.matches(path)) LinkKind.OPUS else LinkKind.OTHER
        if (host == "bilibili.com" || host.endsWith(".bilibili.com")) {
            if (OPUS_PATH_RE.matches(path)) return LinkKind.OPUS
            if (READ_PATH_RE.matches(path)) return LinkKind.READ
            if (VIDEO_PATH_RE.matches(path)) return LinkKind.VIDEO
        }
        return LinkKind.OTHER
    }

    internal fun opusIdFromUrl(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val path = uri.path.orEmpty()
        if (ExtractHttp.hostOf(url) == "t.bilibili.com") return T_PATH_RE.find(path)?.groupValues?.getOrNull(1)
        return OPUS_PATH_RE.find(path)?.groupValues?.getOrNull(1)
    }

    internal fun readIdFromUrl(url: String): String? =
        runCatching { URI(url).path.orEmpty() }.getOrNull()?.let { READ_PATH_RE.find(it)?.groupValues?.getOrNull(1) }

    private fun paragraphText(paragraph: JsonObject): String {
        val builder = StringBuilder()
        val text = paragraph.imgObj("text")
        val nodes = text?.imgArr("nodes")
        if (nodes != null) {
            for (index in 0 until nodes.size()) {
                val node = nodes.imgObjAt(index) ?: continue
                val word = node.imgObj("word")?.imgStr("words").orEmpty()
                val rich = node.imgObj("rich")?.let { it.imgStr("text").ifBlank { it.imgStr("orig_text") } }.orEmpty()
                val direct = node.imgStr("text")
                builder.append(word.ifEmpty { rich.ifEmpty { direct } })
            }
        }
        val code = paragraph.imgObj("code")?.imgStr("content").orEmpty()
        if (code.isNotEmpty()) {
            if (builder.isNotEmpty()) builder.append('\n')
            builder.append(code)
        }
        return builder.toString().trim()
    }

    private fun drawImages(draw: JsonObject?): List<ImageTextImage> {
        val items = draw?.imgArr("items") ?: return emptyList()
        val out = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        for (index in 0 until items.size()) {
            val item = items.imgObjAt(index) ?: continue
            val raw = item.imgStr("src").ifBlank { item.imgStr("url") }
            addImage(out, seen, raw, item.imgInt("width"), item.imgInt("height"))
            if (out.size >= MAX_IMAGES) break
        }
        return out
    }

    private fun addImage(
        images: MutableList<ImageTextImage>,
        seen: MutableSet<String>,
        raw: String,
        width: Int?,
        height: Int?
    ) {
        if (raw.isBlank()) return
        val url = GenericImageTextWeb.absoluteUrl(raw, ORIGIN, httpsOnly = true) ?: return
        if (!seen.add(url)) return
        images.add(ImageTextImage(url = url, width = width ?: 0, height = height ?: 0))
    }

    private fun toSeconds(value: Long): Long = if (value > 10_000_000_000L) value / 1000L else value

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

    private val VIDEO_MAJOR_TYPES = setOf(
        "MAJOR_TYPE_ARCHIVE", "MAJOR_TYPE_PGC", "MAJOR_TYPE_LIVE", "MAJOR_TYPE_LIVE_RCMD",
        "MAJOR_TYPE_UGC_SEASON", "MAJOR_TYPE_COURSES"
    )
}

private fun JsonArray.objects(): List<JsonObject> {
    val out = ArrayList<JsonObject>(size())
    for (index in 0 until size()) {
        val element = get(index) ?: continue
        if (element.isJsonObject) out.add(element.asJsonObject)
    }
    return out
}
