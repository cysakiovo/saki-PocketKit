package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * 快手图集（ATLAS / 多图）解析器。
 *
 * 公开入口与 [KuaishouExtractor] 相同：`v.kuaishou.com` 短链先展开到
 * `www.kuaishou.com/short-video/<photoId>`（或移动网关 `v.m.chenzhongtech.com/fw/photo/<photoId>`）；
 * 先 GET 首页收 did 等 Cookie，再请求作品页解析 `window.__APOLLO_STATE__`，
 * 风控时退到 POST `https://www.kuaishou.com/graphql` 的 visionVideoDetail。
 *
 * 图集数据在 `photo.atlas { cdn, cdnList, list }`，或旧版 `photo.ext_params.atlas`：
 * `list` 是相对路径（或完整 URL），`cdn` / `cdnList[].cdn` 是图片域名前缀；
 * 优先选择 `.webp` 变体。视频作品只有 `photoUrl` / `mainMvUrls` / `manifest` 而没有 atlas，
 * 此时抛 [ImageTextError.NOT_IMAGE_TEXT] 交回视频解析。仅使用公开页面/接口，不需要登录。
 * 限制：作品页被风控时依赖 GraphQL 兜底；只有视频字段、没有 atlas 的作品一律按视频处理。
 */
object KuaishouImageTextExtractor : ImageTextExtractor {

    override val platform: Platform = Platform.KUAISHOU

    private const val PAGE = "https://www.kuaishou.com/short-video/"
    private const val HOME = "https://www.kuaishou.com/new-reco"
    private const val GRAPHQL = "https://www.kuaishou.com/graphql"
    private const val CANONICAL = "https://www.kuaishou.com/short-video/"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val ATTEMPTS = 2
    private const val MAX_IMAGES = 100

    private val URL_RE = Regex("""https?://[^\s"'<>]+""")
    private val BARE_RE = Regex(
        """(?<![\w./])(?:(?:www\.|m\.)?kuaishou\.com/(?:short-video|f)/|v\.kuaishou\.com/|v\.m\.chenzhongtech\.com/fw/photo/)[^\s"'<>]*"""
    )
    private val PHOTO_PATH = Regex("""/short-video/([A-Za-z0-9_-]{6,})""")
    private val MOBILE_PHOTO_PATH = Regex("""/fw/photo/([A-Za-z0-9_-]{6,})""")
    private val PHOTO_PARAM = Regex("""[?&]photoId=([A-Za-z0-9_-]{6,})""")
    private val APOLLO_MARK = Regex("""window\.__APOLLO_STATE__\s*=""")
    private val INIT_STATE_MARK = Regex("""window\.INIT_STATE\s*=?""")
    private val TRIM_CHARS = charArrayOf(
        '，', '。', ',', '.', ';', '；', '"', '\'', ')', '）', '】', ']', '!', '！', '?', '？', '、', '~', '…'
    )
    private val BR_RE = Regex("""(?i)<br\b[^>]*>|</p\s*>|</div\s*>""")
    private val TAG_RE = Regex("""<[^>]*>""")
    private val MULTI_NL_RE = Regex("""\n{3,}""")

    private val imageHeaders: Map<String, String> =
        ExtractHttp.headers(referer = "https://www.kuaishou.com/", ua = ExtractHttp.BROWSER_UA)

    private val cache = ConcurrentHashMap<String, Pair<Long, KsPost>>()

    private val DETAIL_QUERY = """
        query visionVideoDetail(${'$'}photoId: String, ${'$'}type: String, ${'$'}page: String, ${'$'}webPageArea: String) {
          visionVideoDetail(photoId: ${'$'}photoId, type: ${'$'}type, page: ${'$'}page, webPageArea: ${'$'}webPageArea) {
            status
            type
            author { id name headerUrl }
            photo {
              id caption coverUrl photoUrl timestamp viewCount realLikeCount
              mainMvUrls { url }
              manifest { adaptationSet { representation { url backupUrl width height avgBitrate qualityType qualityLabel } } }
              atlas { cdn cdnList list }
            }
          }
        }
    """.trimIndent()

    internal data class KsPost(
        val id: String,
        val caption: String,
        val authorName: String,
        val avatarUrl: String,
        val timestampMs: Long,
        val images: List<ImageTextImage>,
        val hasVideo: Boolean
    )

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean = urlsIn(text).any { isKuaishouPostUrl(it) }

    override suspend fun fetch(text: String): ImageTextPost = guard {
        val input = urlsIn(text).firstOrNull { isKuaishouPostUrl(it) }
            ?: throw ExtractException("没有找到快手链接")
        var url = input
        var id = photoIdOf(url)
        if (id.isBlank()) {
            url = expand(url)
            id = photoIdOf(url)
        }
        if (id.isBlank()) {
            throw ExtractException("没能从这个快手链接里找到作品 ID，请在快手 App 里点「复制链接」后重试")
        }
        return buildPost(loadDetail(id), id)
    }

    // ------------------------------------------------------------------ 取数

    private suspend fun expand(url: String): String {
        val referer = "https://www.kuaishou.com/"
        val mobile = runCatching {
            ExtractHttp.expand(url, ExtractHttp.headers(referer = referer, ua = ExtractHttp.MOBILE_UA))
        }.getOrDefault(url)
        if (photoIdOf(mobile).isNotBlank()) return mobile
        return runCatching {
            ExtractHttp.expand(url, ExtractHttp.headers(referer = referer, ua = ExtractHttp.BROWSER_UA))
        }.getOrDefault(mobile)
    }

    private suspend fun loadDetail(photoId: String): KsPost {
        val now = System.currentTimeMillis()
        cache[photoId]?.let { (at, value) ->
            if (now - at < CACHE_TTL_MS) return value
        }
        repeat(ATTEMPTS) { attempt ->
            val cookie = runCatching { warmUpCookie() }.getOrDefault("")
            val html = runCatching { ExtractHttp.getText(PAGE + photoId, pageHeaders(cookie)) }.getOrNull()
            if (!html.isNullOrBlank()) {
                val detail = runCatching { parseDetailHtml(html, photoId) }.getOrNull()
                if (detail != null) {
                    cache[photoId] = now to detail
                    return detail
                }
            }
            if (attempt < ATTEMPTS - 1) delay(800L)
        }
        runCatching { fetchByGraphql(photoId) }.getOrNull()?.let { detail ->
            cache[photoId] = now to detail
            return detail
        }
        throw ExtractException("快手没有返回图集数据（页面被风控拦截或作品已删除），请稍后重试")
    }

    private fun pageHeaders(cookie: String): Map<String, String> =
        ExtractHttp.headers(
            referer = HOME,
            ua = ExtractHttp.BROWSER_UA,
            cookie = cookie.ifBlank { null },
            extra = mapOf("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        )

    /** GET 首页拿 did 等 Cookie，拼成请求头用的 Cookie 串。 */
    private suspend fun warmUpCookie(): String = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(HOME)
                .header("User-Agent", ExtractHttp.BROWSER_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build()
            ExtractHttp.client.newCall(request).execute().use { response ->
                response.headers.values("Set-Cookie")
                    .mapNotNull { raw ->
                        val pair = raw.substringBefore(';').trim()
                        pair.takeIf { it.isNotEmpty() && it.contains('=') && !it.startsWith("=") }
                    }
                    .distinct()
                    .joinToString("; ")
            }
        }.getOrDefault("")
    }

    private suspend fun fetchByGraphql(photoId: String): KsPost? {
        val variables = JsonObject().apply {
            addProperty("photoId", photoId)
            addProperty("page", "detail")
            addProperty("type", "PHOTO")
            addProperty("webPageArea", "pc")
        }
        val body = JsonObject().apply {
            addProperty("operationName", "visionVideoDetail")
            add("variables", variables)
            addProperty("query", DETAIL_QUERY)
        }.toString()
        val headers = ExtractHttp.headers(
            referer = PAGE + photoId,
            ua = ExtractHttp.BROWSER_UA,
            extra = mapOf(
                "Content-Type" to "application/json",
                "Origin" to "https://www.kuaishou.com",
                "Accept" to "application/json, text/plain, */*"
            )
        )
        return parseGraphqlDetail(ExtractHttp.postJson(GRAPHQL, body, headers), photoId)
    }

    // ------------------------------------------------------------------ 解析

    /**
     * 从详情页 HTML 的 `window.__APOLLO_STATE__` 或 `window.INIT_STATE` 取作品。
     * 没有 photo 实体（风控退化页 / 假 photoId）时返回 null，交给上层重试或 GraphQL。
     */
    internal fun parseDetailHtml(html: String, photoId: String): KsPost? {
        // 桌面页用 __APOLLO_STATE__，部分移动/图文适配页用 window.INIT_STATE。
        for (jsonText in listOfNotNull(extractState(html, APOLLO_MARK), extractState(html, INIT_STATE_MARK))) {
            val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: continue
            val store = root.ksObj("defaultClient") ?: root
            val entity = store.photoEntity(photoId)
            val preferred = entity?.takeIf { pickAtlas(it) != null } ?: findAtlasPhoto(store, 0)
            val photo: JsonObject = preferred ?: entity ?: continue
            val author = store.authorEntity() ?: photo.ksObj("author")
            return buildKsPost(photo, author, photoId)
        }
        return null
    }

    /** graphql visionVideoDetail 的响应（data.visionVideoDetail.photo）。 */
    internal fun parseGraphqlDetail(json: JsonObject, photoId: String): KsPost? {
        val detail = json.ksObj("data")?.ksObj("visionVideoDetail") ?: return null
        val photo = detail.ksObj("photo") ?: return null
        return buildKsPost(photo, detail.ksObj("author"), photoId)
    }

    private fun buildKsPost(photo: JsonObject, author: JsonObject?, photoId: String): KsPost {
        val atlas = pickAtlas(photo)
        val images = atlas?.let { atlasImages(it) }.orEmpty()
        val caption = cleanCaption(photo.ksStr("caption").ifBlank { photo.ksStr("desc") })
        return KsPost(
            id = photo.ksStr("id").ifBlank { photoId },
            caption = caption,
            authorName = author?.ksStr("name").orEmpty().ifBlank { photo.ksStr("authorName") },
            avatarUrl = author?.ksStr("headerUrl").orEmpty().ifBlank { author?.ksStr("avatarUrl").orEmpty() },
            timestampMs = photo.ksLong("timestamp"),
            images = images,
            hasVideo = hasVideoField(photo)
        )
    }

    internal fun buildPost(detail: KsPost, photoId: String): ImageTextPost {
        if (detail.images.isEmpty()) {
            if (detail.hasVideo) {
                throw ExtractException("这是快手视频作品，不是图集", ImageTextError.NOT_IMAGE_TEXT)
            }
            throw ExtractException("快手作品没有返回图集图片，可能已被删除或设为私密")
        }
        val id = detail.id.ifBlank { photoId }
        val content = cleanCaption(detail.caption)
        return ImageTextPost(
            platform = Platform.KUAISHOU,
            sourceId = id,
            sourceUrl = CANONICAL + id,
            title = firstLine(content).ifBlank { "快手图集 $id" },
            content = content,
            author = detail.authorName.trim(),
            avatarUrl = detail.avatarUrl.trim(),
            images = detail.images,
            publishedAt = toSeconds(detail.timestampMs),
            headers = imageHeaders
        )
    }

    private fun hasVideoField(photo: JsonObject): Boolean {
        if (photo.ksStr("photoUrl").startsWith("http")) return true
        val mainMv = photo.get("mainMvUrls")
        if (mainMv != null && mainMv.isJsonArray && mainMv.asJsonArray.size() > 0) return true
        val manifest = photo.get("manifest")
        if (manifest != null && !manifest.isJsonNull && !(manifest.isJsonObject && manifest.asJsonObject.size() == 0)) {
            return true
        }
        val resource = photo.get("videoResource")
        if (resource != null && !resource.isJsonNull && !(resource.isJsonObject && resource.asJsonObject.size() == 0)) {
            return true
        }
        return false
    }

    // ------------------------------------------------------------------ 图集

    private fun pickAtlas(photo: JsonObject): JsonObject? {
        val candidates = ArrayList<JsonObject>()
        addAtlas(candidates, photo.get("atlas"))
        for (key in listOf("ext_params", "extParams")) {
            val ext = parseObjectOrNull(photo.get(key))
            addAtlas(candidates, ext?.get("atlas"))
        }
        val usable = candidates.filter { it.ksArr("list").size() > 0 }
        return usable.firstOrNull { hasWebp(it) } ?: usable.firstOrNull()
    }

    private fun addAtlas(out: MutableList<JsonObject>, element: JsonElement?) {
        val obj = parseObjectOrNull(element) ?: return
        val nested = obj.ksObj("atlas")
        out.add(nested ?: obj)
    }

    private fun hasWebp(atlas: JsonObject): Boolean {
        for (element in atlas.ksArr("list")) {
            val path = if (element.isJsonPrimitive) {
                runCatching { element.asString }.getOrDefault("")
            } else {
                parseObjectOrNull(element)?.ksStr("url").orEmpty().ifBlank {
                    parseObjectOrNull(element)?.ksStr("path").orEmpty()
                }
            }
            if (path.endsWith(".webp", ignoreCase = true)) return true
        }
        return false
    }

    private fun atlasImages(atlas: JsonObject): List<ImageTextImage> {
        val cdn = firstCdn(atlas)
        val result = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        for (element in atlas.ksArr("list")) {
            if (result.size >= MAX_IMAGES) break
            val item = parseObjectOrNull(element)
            val path = if (element.isJsonPrimitive) {
                runCatching { element.asString }.getOrDefault("")
            } else {
                item?.ksStr("url").orEmpty().ifBlank { item?.ksStr("path").orEmpty() }
                    .ifBlank { item?.ksStr("src").orEmpty() }
            }
            val url = buildAtlasUrl(cdn, path) ?: continue
            if (!seen.add(url)) continue
            result.add(
                ImageTextImage(
                    url = url,
                    width = item?.ksInt("width")?.coerceIn(0, 20_000) ?: 0,
                    height = item?.ksInt("height")?.coerceIn(0, 20_000) ?: 0
                )
            )
        }
        return result
    }

    private fun firstCdn(atlas: JsonObject): String {
        atlas.get("cdn")?.let { element ->
            if (element.isJsonPrimitive) {
                runCatching { element.asString }.getOrNull()
                    ?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
            } else if (element.isJsonArray) {
                for (item in element.asJsonArray) {
                    if (item.isJsonPrimitive) {
                        runCatching { item.asString }.getOrNull()
                            ?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
                    } else {
                        parseObjectOrNull(item)?.ksStr("cdn").orEmpty()
                            .trim().takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            }
        }
        for (item in atlas.ksArr("cdnList")) {
            parseObjectOrNull(item)?.ksStr("cdn").orEmpty()
                .trim().takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    private fun buildAtlasUrl(cdn: String, rawPath: String): String? {
        val path = rawPath.trim().replace("\\u002F", "/")
        if (path.isEmpty()) return null
        if (path.startsWith("//")) return "https:$path"
        if (path.startsWith("http://", ignoreCase = true)) return "https://" + path.substring("http://".length)
        if (path.startsWith("https://", ignoreCase = true)) return path
        if (cdn.isBlank()) return null
        val cleanCdn = cdn.trim().replace("\\u002F", "/")
        val base = when {
            cleanCdn.startsWith("//") -> "https:$cleanCdn"
            cleanCdn.startsWith("http://", ignoreCase = true) -> "https://" + cleanCdn.substring("http://".length)
            cleanCdn.startsWith("https://", ignoreCase = true) -> cleanCdn
            else -> "https://$cleanCdn"
        }
        return base.trimEnd('/') + "/" + path.trimStart('/')
    }

    // ------------------------------------------------------------------ Apollo / 字段工具

    private fun extractState(html: String, mark: Regex): String? {
        val found = mark.find(html) ?: return null
        val start = html.indexOf('{', found.range.last + 1)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        var i = start
        while (i < html.length) {
            val c = html[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return html.substring(start, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun JsonObject.photoEntity(photoId: String): JsonObject? {
        val exact = get("VisionVideoDetailPhoto:$photoId")
        if (exact != null && exact.isJsonObject) return exact.asJsonObject
        val all = entrySet()
            .filter { it.key.startsWith("VisionVideoDetailPhoto:") && it.value.isJsonObject }
            .map { it.value.asJsonObject }
        return all.firstOrNull { it.ksStr("id") == photoId } ?: all.firstOrNull()
    }

    private fun JsonObject.authorEntity(): JsonObject? =
        entrySet()
            .firstOrNull { it.key.startsWith("VisionVideoDetailAuthor:") && it.value.isJsonObject }
            ?.value?.asJsonObject

    /** 状态不是标准 Apollo 实体时，深搜带 atlas 且有 caption/id 的对象。 */
    private fun findAtlasPhoto(element: JsonElement?, depth: Int): JsonObject? {
        if (element == null || depth > 8) return null
        if (element.isJsonObject) {
            val obj = element.asJsonObject
            if (pickAtlas(obj) != null && (obj.ksStr("caption").isNotBlank() || obj.ksStr("id").isNotBlank())) {
                return obj
            }
            for ((_, value) in obj.entrySet()) {
                findAtlasPhoto(value, depth + 1)?.let { return it }
            }
        } else if (element.isJsonArray) {
            for (value in element.asJsonArray) {
                findAtlasPhoto(value, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun parseObjectOrNull(element: JsonElement?): JsonObject? {
        if (element == null || element.isJsonNull) return null
        if (element.isJsonObject) return element.asJsonObject
        if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
            val text = runCatching { element.asString }.getOrNull()?.trim().orEmpty()
            if (text.startsWith("{")) {
                return runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            }
        }
        return null
    }

    private fun JsonElement?.ksObj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject?.ksObj(name: String): JsonObject? = this?.get(name).ksObj()

    private fun JsonObject?.ksArr(name: String): JsonArray =
        this?.get(name)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()

    private fun JsonObject?.ksStr(name: String): String {
        val el = this?.get(name) ?: return ""
        if (el.isJsonNull || !el.isJsonPrimitive) return ""
        return runCatching { el.asString }.getOrDefault("")
    }

    private fun JsonObject?.ksLong(name: String): Long =
        ksStr(name).trim().toDoubleOrNull()?.toLong() ?: 0L

    private fun JsonObject?.ksInt(name: String): Int = ksLong(name).toInt()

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

    private fun isKuaishouPostUrl(url: String): Boolean {
        val host = ExtractHttp.hostOf(url)
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        if (host == "v.kuaishou.com") return path.trim('/').isNotEmpty()
        if (ExtractHttp.hostMatches(url, "chenzhongtech.com")) {
            return MOBILE_PHOTO_PATH.containsMatchIn(path)
        }
        if (ExtractHttp.hostMatches(url, "kuaishou.com")) {
            return PHOTO_PATH.containsMatchIn(path) ||
                (path.startsWith("/f/") && path.removePrefix("/f/").isNotBlank())
        }
        return false
    }

    internal fun photoIdOf(url: String): String {
        PHOTO_PATH.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        MOBILE_PHOTO_PATH.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        PHOTO_PARAM.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        return ""
    }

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
        is SocketTimeoutException -> "连接快手超时，请检查网络后重试"
        is UnknownHostException -> "无法解析快手域名，请检查网络"
        is SSLException -> "与快手建立安全连接失败，请检查网络"
        is IOException -> "访问快手时网络出错，请稍后重试"
        else -> "快手图集解析失败（" + e.javaClass.simpleName + "）"
    }
}
