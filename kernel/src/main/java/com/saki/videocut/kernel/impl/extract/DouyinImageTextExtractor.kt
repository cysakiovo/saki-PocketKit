package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.extract.ImageTextExtractor
import com.saki.videocut.model.ImageTextImage
import com.saki.videocut.model.ImageTextPost
import com.saki.videocut.model.Platform
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * 抖音图文作品（图文 / 图集）解析器。
 *
 * 分享页流程参考本仓库 [DouyinExtractor]：短链先用手机 UA 手动跟随 302，拿作品 ID；
 * 再对 `https://www.iesdouyin.com/share/video/<id>` 做两步请求（第一次只收 Cookie，
 * 第二次带 Cookie），从 `window._ROUTER_DATA` 的
 * `loaderData[*].videoInfoRes.item_list[0]` 取作品。
 *
 * 实测（2026-12-24）：`/share/slides/<id>` 是空壳 SSR fallback，短链落到 slides 时也必须改抓
 * `/share/video/<id>`，同一个作品 ID 能拿到图文作品。`/note/` 链接优先试 `/share/note/<id>`，
 * 再回退 `/share/video/<id>`。
 *
 * 图文作品的 `images[]` 每项含 `url_list` / `download_url_list`、`width`、`height`、`uri`；
 * 取 `url_list[0]` 原图（带签名），没有时才退 `download_url_list`。视频作品只有 `video`
 * 而没有 `images`，此时抛 [ImageTextError.NOT_IMAGE_TEXT] 交回视频解析；图文作品同时带
 * `video` 对象时仍按图文返回。仅使用公开分享页，不需要登录；分享页被风控拦截时抛普通
 * [ExtractException]。限制：仅使用公开分享页，不处理登录/私密/付费作品；分享页风控时无法取数。
 */
object DouyinImageTextExtractor : ImageTextExtractor {

    override val platform: Platform = Platform.DOUYIN

    private const val SHARE_VIDEO = "https://www.iesdouyin.com/share/video/"
    private const val SHARE_NOTE = "https://www.iesdouyin.com/share/note/"
    private const val CANONICAL_VIDEO = "https://www.douyin.com/video/"
    private const val HOME = "https://www.douyin.com/"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val MAX_IMAGES = 100

    private val URL_RE = Regex("""https?://[^\s"'<>]+""")
    private val BARE_RE = Regex(
        """(?<![\w./])(?:v\.douyin\.com|m\.douyin\.com|(?:www\.)?douyin\.com|(?:www\.)?iesdouyin\.com)/[^\s"'<>]*"""
    )
    private val PATH_ID_RE = Regex("""/(?:video|note|light|slides)/(\d{15,25})""")
    private val QUERY_ID_RE = Regex("""[?&](?:modal_id|aweme_id|item_ids)=(\d{15,25})""")
    private val ROUTER_RE = Regex(
        """window\._ROUTER_DATA\s*=\s*(\{.*?\})\s*;?\s*</script>""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val RENDER_RE = Regex(
        """<script[^>]*\bid="RENDER_DATA"[^>]*>(.*?)</script>""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val TRIM_CHARS = charArrayOf(
        '，', '。', ',', '.', ';', '；', '"', '\'', ')', '）', '】', ']', '!', '！', '?', '？', '、', '~', '…'
    )
    private val BR_RE = Regex("""(?i)<br\b[^>]*>|</p\s*>|</div\s*>""")
    private val TAG_RE = Regex("""<[^>]*>""")
    private val MULTI_NL_RE = Regex("""\n{3,}""")

    private val shareHeaders: Map<String, String> =
        ExtractHttp.headers(referer = HOME, ua = ExtractHttp.MOBILE_UA)

    private val imageHeaders: Map<String, String> =
        ExtractHttp.headers(referer = HOME, ua = ExtractHttp.MOBILE_UA)

    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean =
        urlsIn(text).any { url ->
            isDouyin(url) && (idOf(url) != null || isShortLink(url))
        }

    override suspend fun fetch(text: String): ImageTextPost = guard {
        val input = urlsIn(text).firstOrNull { isDouyin(it) }
            ?: throw ExtractException("没有找到抖音链接")
        var url = input
        var id = idOf(url)
        if (id == null && isShortLink(url)) {
            val expanded = runCatching { ExtractHttp.expand(url, shareHeaders) }.getOrDefault(url)
            url = expanded
            id = idOf(expanded)
        }
        if (id == null) {
            throw ExtractException(
                "没能从这个抖音链接里找到作品 ID（短链展开后仍没有作品号），请在抖音里点「复制链接」后重试"
            )
        }
        val item = item(id, url)
        return parseItem(item, id)
    }

    // ------------------------------------------------------------------ 取数

    private suspend fun item(id: String, inputUrl: String): JsonObject {
        val now = System.currentTimeMillis()
        cache[id]?.let { (at, value) ->
            if (now - at < CACHE_TTL_MS) return value
        }
        val fetched = fetchShareItem(id, inputUrl)
        if (fetched != null) cache[id] = now to fetched
        return fetched
            ?: throw ExtractException("抖音分享页没有返回作品数据，可能被风控拦截或作品已删除，请稍后重试")
    }

    private suspend fun fetchShareItem(id: String, inputUrl: String): JsonObject? {
        val paths = sharePagePaths(id, inputUrl)
        var emptyHolder: JsonObject? = null
        for (path in paths) {
            val html = shareHtml(path)
            val root = routerJson(html) ?: continue
            val holder = itemHolder(root) ?: continue
            val first = holder.arr("item_list")?.firstOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject
            if (first != null) return first
            if (emptyHolder == null) emptyHolder = holder
        }
        if (emptyHolder != null) throw ExtractException(deletedMessage(emptyHolder))
        return null
    }

    /**
     * 分享页候选顺序。`/share/slides/<id>` 是空壳页（SSR fallback），必须改用
     * `/share/video/<id>`；图文 `/note/` 先试 `/share/note/`，再回退 `/share/video/`。
     */
    internal fun sharePagePaths(id: String, inputUrl: String): List<String> =
        if (isNotePath(inputUrl)) {
            listOf(SHARE_NOTE + id, SHARE_VIDEO + id)
        } else {
            listOf(SHARE_VIDEO + id, SHARE_NOTE + id)
        }

    /** 两步请求：第一次只收 Cookie，第二次带 Cookie 才有 videoInfoRes。 */
    private suspend fun shareHtml(url: String): String = withContext(Dispatchers.IO) {
        val cookie = runCatching {
            ExtractHttp.client.newCall(newRequest(url, shareHeaders)).execute().use { r ->
                cookieHeaderOf(r.headers.values("Set-Cookie"))
            }
        }.getOrNull()
        val headers = if (cookie.isNullOrBlank()) shareHeaders else shareHeaders + ("Cookie" to cookie)
        ExtractHttp.client.newCall(newRequest(url, headers)).execute().use { r ->
            r.body?.string().orEmpty()
        }
    }

    private fun newRequest(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.get().build()
    }

    private fun cookieHeaderOf(setCookies: List<String>): String? =
        setCookies.map { it.substringBefore(';').trim() }
            .filter { it.contains('=') && !it.startsWith("=") }
            .distinct()
            .joinToString("; ")
            .takeIf { it.isNotBlank() }

    internal fun routerJson(html: String): JsonObject? {
        ROUTER_RE.find(html)?.groupValues?.getOrNull(1)?.let { text ->
            runCatching { ExtractHttp.parseObject(text) }.getOrNull()?.let { return it }
        }
        RENDER_RE.find(html)?.groupValues?.getOrNull(1)?.let { raw ->
            val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            runCatching { ExtractHttp.parseObject(decoded) }.getOrNull()?.let { return it }
        }
        return null
    }

    /** 先按实测路径找 videoInfoRes，再兜底深搜带 item_list 的对象。 */
    internal fun itemHolder(root: JsonObject): JsonObject? {
        root.obj("loaderData")?.let { loader ->
            for ((_, value) in loader.entrySet()) {
                val page = value.asObj() ?: continue
                page.obj("videoInfoRes")?.let { return it }
            }
        }
        root.obj("videoInfoRes")?.let { return it }
        root.obj("app")?.obj("videoInfoRes")?.let { return it }
        return deepItemHolder(root, 0)
    }

    private fun deepItemHolder(el: JsonElement?, depth: Int): JsonObject? {
        if (el == null || depth > 8) return null
        if (el.isJsonObject) {
            val obj = el.asJsonObject
            val list = obj.get("item_list")
            if (list != null && list.isJsonArray) return obj
            for ((_, value) in obj.entrySet()) {
                deepItemHolder(value, depth + 1)?.let { return it }
            }
        } else if (el.isJsonArray) {
            for (value in el.asJsonArray) {
                deepItemHolder(value, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun deletedMessage(res: JsonObject): String {
        val filter = res.arr("filter_list")?.firstOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject
        val detail = filter?.str("detail_msg") ?: filter?.str("notice")
        return if (detail.isNullOrBlank()) "这个抖音作品已被删除或设为私密，无法解析" else detail
    }

    // ------------------------------------------------------------------ 解析

    /**
     * 把分享页里的一个作品对象转成图文帖。
     * `images` 非空即按图文返回；没有图片但有 `video` 时抛 NOT_IMAGE_TEXT。
     */
    internal fun parseItem(item: JsonObject, id: String): ImageTextPost {
        val imagesArray = item.arr("images")
        if (imagesArray != null && imagesArray.size() > 0) {
            val images = parseImages(item)
            if (images.isEmpty()) {
                if (item.obj("video") != null) {
                    throw ExtractException("这是抖音视频作品，不是图文", ImageTextError.NOT_IMAGE_TEXT)
                }
                throw ExtractException("抖音图文作品没有返回可用的图片地址，请稍后重试")
            }
            val desc = cleanCaption(item.str("desc").orEmpty())
            val author = item.obj("author")
            val sourceId = item.str("aweme_id").orEmpty().trim().ifBlank { id }
            return ImageTextPost(
                platform = Platform.DOUYIN,
                sourceId = sourceId,
                sourceUrl = CANONICAL_VIDEO + sourceId,
                title = firstLine(desc).ifBlank { "抖音图文 $sourceId" },
                content = desc,
                author = author.str("nickname").orEmpty().trim(),
                avatarUrl = author?.let { avatarOf(it) }.orEmpty(),
                images = images,
                publishedAt = toSeconds(item.long("create_time") ?: 0L),
                headers = imageHeaders
            )
        }
        if (item.obj("video") != null) {
            throw ExtractException("这是抖音视频作品，不是图文", ImageTextError.NOT_IMAGE_TEXT)
        }
        throw ExtractException("抖音没有返回图文图片，作品可能已被删除或设为私密")
    }

    internal fun parseImages(item: JsonObject): List<ImageTextImage> {
        val array = item.arr("images") ?: return emptyList()
        val result = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        for (element in array) {
            if (result.size >= MAX_IMAGES) break
            val image = element.asObj() ?: continue
            val url = firstImageUrl(image) ?: continue
            val key = image.str("uri")?.trim().orEmpty().ifEmpty { url }
            if (!seen.add(key)) continue
            result.add(
                ImageTextImage(
                    url = url,
                    width = image.dimension("width"),
                    height = image.dimension("height")
                )
            )
        }
        return result
    }

    private fun firstImageUrl(image: JsonObject): String? {
        for (key in listOf("url_list", "download_url_list", "url_list_webp", "url_list_jpeg")) {
            val list = image.arr(key) ?: continue
            for (element in list) {
                val value = element.asStringOrNull() ?: continue
                normalizeImageUrl(value)?.let { return it }
            }
        }
        for (key in listOf("download_url", "url")) {
            normalizeImageUrl(image.str(key))?.let { return it }
        }
        return null
    }

    private fun avatarOf(author: JsonObject): String {
        for (key in listOf("avatar_thumb", "avatar_medium", "avatar_larger")) {
            val list = author.obj(key)?.arr("url_list") ?: continue
            for (element in list) {
                val value = element.asStringOrNull() ?: continue
                normalizeImageUrl(value)?.let { return it }
            }
        }
        return ""
    }

    private fun normalizeImageUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http://", ignoreCase = true) -> "https://" + value.substring("http://".length)
            value.startsWith("https://", ignoreCase = true) -> value
            else -> null
        }
    }

    private fun cleanCaption(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw.replace("\r\n", "\n").replace('\r', '\n')
        text = BR_RE.replace(text, "\n")
        text = TAG_RE.replace(text, "")
        text = text
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
        text = text.lines().joinToString("\n") { it.trim() }
        text = MULTI_NL_RE.replace(text, "\n\n")
        return text.trim()
    }

    private fun firstLine(text: String): String =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    private fun toSeconds(value: Long): Long =
        if (value <= 0L) 0L else if (value > 100_000_000_000L) value / 1000L else value

    // ------------------------------------------------------------------ 链接识别

    private fun urlsIn(text: String): List<String> {
        val result = LinkedHashSet<String>()
        URL_RE.findAll(text).forEach { result.add(it.value.trimEnd(*TRIM_CHARS)) }
        BARE_RE.findAll(text).forEach { result.add("https://" + it.value.trimEnd(*TRIM_CHARS)) }
        return result.filter { it.isNotBlank() }
    }

    private fun isDouyin(url: String): Boolean =
        ExtractHttp.hostMatches(url, "douyin.com", "iesdouyin.com")

    private fun isShortLink(url: String): Boolean {
        if (ExtractHttp.hostOf(url) != "v.douyin.com") return false
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        return path.trim('/').isNotEmpty()
    }

    private fun idOf(url: String): String? {
        PATH_ID_RE.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        QUERY_ID_RE.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    private fun isNotePath(url: String): Boolean {
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        return path.contains("/note/", ignoreCase = true)
    }

    // ------------------------------------------------------------------ 字段工具

    private fun JsonElement?.asObj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonElement?.asStringOrNull(): String? {
        val el = this ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return runCatching { el.asString }.getOrNull()
    }

    private fun JsonObject?.obj(name: String): JsonObject? = this?.get(name).asObj()

    private fun JsonObject?.arr(name: String): JsonArray? =
        this?.get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject?.str(name: String): String? =
        this?.get(name)?.takeIf { !it.isJsonNull }
            ?.let { runCatching { it.asString }.getOrNull() }
            ?.takeIf { it.isNotBlank() }

    private fun JsonObject?.long(name: String): Long? =
        this?.get(name)?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asString.trim().toDoubleOrNull() }.getOrNull() }
            ?.toLong()

    private fun JsonObject?.int(name: String): Int? = long(name)?.toInt()

    private fun JsonObject.dimension(name: String): Int =
        int(name)?.coerceIn(0, 20_000) ?: 0

    // ------------------------------------------------------------------ 异常

    private inline fun <T> guard(block: () -> T): T =
        try {
            block()
        } catch (e: ExtractException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ExtractException(networkMessage(e))
        }

    private fun networkMessage(e: Exception): String = when (e) {
        is SocketTimeoutException -> "连接抖音超时，请检查网络后重试"
        is UnknownHostException -> "无法解析抖音域名，请检查网络"
        is SSLException -> "与抖音建立安全连接失败，请检查网络"
        is IOException -> "访问抖音时网络出错，请稍后重试"
        else -> "抖音图文解析失败（" + e.javaClass.simpleName + "）"
    }
}
