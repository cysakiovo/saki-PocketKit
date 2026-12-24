package com.saki.videocut.kernel.impl.extract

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
import java.net.URLEncoder
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Locale
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException

/**
 * 微博图文微博解析器。
 *
 * 使用 m.weibo.cn 的公开 status 接口（无需登录）：
 * - `https://m.weibo.cn/statuses/show?id=<mid 或 bid>` 取正文、作者与 `pics[]`；
 * - 长文（`isLongText=true`）再取 `https://m.weibo.cn/statuses/extend?id=<mid>` 的 `longTextContent`；
 * - `pics[]` 每项的 `large.url`（或 `largest.url` / `url`）即大图，`large.geo` 给宽高；
 * - 有视频的 `page_info` 但 `pics` 非空（图 + 视频混合）仍按图文返回；没有图片时抛
 *   [ImageTextError.NOT_IMAGE_TEXT]。
 *
 * `t.cn` 短链先用 [ExtractHttp.expand] 展开（必要时从 passport 访客页的 `url` 参数还原），
 * 展开后不是微博内容或不是正文页就抛 NOT_IMAGE_TEXT；`weibo.com/tv/show`、`video.weibo.com/show?fid=` 是视频页，
 * 直接抛 NOT_IMAGE_TEXT 交回视频解析。仅使用公开接口，不绕过登录/验证码。
 * 限制：只取当前微博自身的 `pics` / `pic_infos`，不展开 `retweeted_status` 的图片；
 * 纯文字、纯视频和只有转发的微博都会抛 NOT_IMAGE_TEXT；只用 m.weibo.cn 接口，未接 PC
 * ajax / 访客 Cookie 兜底。
 */
object WeiboImageTextExtractor : ImageTextExtractor {

    override val platform: Platform = Platform.WEIBO

    private const val MOBILE_STATUS_API = "https://m.weibo.cn/statuses/show?id="
    private const val EXTEND_API = "https://m.weibo.cn/statuses/extend?id="
    private const val MOBILE_DETAIL = "https://m.weibo.cn/detail/"
    private const val MAX_IMAGES = 18

    private val URL_RE = Regex("""https?://[^\s"'<>]+""")
    private val BARE_RE = Regex(
        """(?<![\w./])(?:(?:www\.|m\.|video\.)?weibo\.com/|m\.weibo\.cn/|(?:www\.)?weibo\.cn/|t\.cn/)[^\s"'<>]*"""
    )
    private val FID_PATH_RE = Regex("""/tv/show/(\d+:[0-9a-f]+)""", RegexOption.IGNORE_CASE)
    private val TRIM_CHARS = charArrayOf(
        '，', '。', ',', '.', ';', '；', '"', '\'', ')', '）', '】', ']', '!', '！', '?', '？', '、', '~', '…'
    )
    private val BR_RE = Regex("""(?i)<br\b[^>]*>|</p\s*>|</div\s*>""")
    private val TAG_RE = Regex("""<[^>]*>""")
    private val MULTI_NL_RE = Regex("""\n{3,}""")
    private val ENTITY_RE = Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);""")

    private val RESERVED_SEGMENTS = setOf(
        "u", "p", "home", "tv", "status", "detail", "n", "i", "ttarticle", "video", "show",
        "login", "signup", "search", "hot", "weibo", "settings", "messages", "at", "comment",
        "like", "follow", "fans", "profile", "my", "fav", "setting", "message", "notifications"
    )

    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’", "hellip" to "…",
        "mdash" to "—", "ndash" to "–", "middot" to "·", "bull" to "•", "copy" to "©",
        "reg" to "®", "trade" to "™", "times" to "×", "divide" to "÷", "laquo" to "«",
        "raquo" to "»", "deg" to "°", "plusmn" to "±", "ensp" to " ", "emsp" to " ", "thinsp" to " "
    )

    private val imageHeaders: Map<String, String> =
        ExtractHttp.headers(referer = "https://m.weibo.cn/", ua = ExtractHttp.MOBILE_UA)

    private val shortHeaders: Map<String, String> =
        ExtractHttp.headers(ua = ExtractHttp.BROWSER_UA)

    internal data class Target(val id: String, val fid: String)

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean = urlsIn(text).any { isWeiboCandidate(it) }

    override suspend fun fetch(text: String): ImageTextPost = guard {
        val input = urlsIn(text).firstOrNull { isWeiboCandidate(it) }
            ?: throw ExtractException("没有找到微博链接")
        var url = input
        if (ExtractHttp.hostMatches(url, "t.cn")) {
            val expanded = runCatching { ExtractHttp.expand(url, shortHeaders, maxHops = 6) }
                .getOrDefault(url)
            if (expanded.isBlank() || ExtractHttp.hostMatches(expanded, "t.cn")) {
                throw ExtractException("微博短链展开失败，请检查网络后重试")
            }
            url = unwrapVisitorUrl(expanded)
        } else {
            url = unwrapVisitorUrl(url)
        }
        if (!isWeiboHost(url)) {
            throw ExtractException("微博短链没有指向微博内容", ImageTextError.NOT_IMAGE_TEXT)
        }
        val target = parseTarget(url)
            ?: throw ExtractException("微博短链没有指向微博正文", ImageTextError.NOT_IMAGE_TEXT)
        if (target.fid.isNotBlank()) {
            throw ExtractException("这是微博视频，不是图文", ImageTextError.NOT_IMAGE_TEXT)
        }
        val data = loadStatus(target.id)
        applyLongText(data, target.id)
        return parseStatus(data, target.id)
    }

    // ------------------------------------------------------------------ 取数

    private suspend fun loadStatus(id: String): JsonObject {
        val text = ExtractHttp.getText(
            MOBILE_STATUS_API + URLEncoder.encode(id, "UTF-8"),
            statusHeaders(id)
        )
        val json = runCatching { ExtractHttp.parseObject(text) }.getOrNull()
            ?: throw ExtractException("微博接口返回的不是 JSON，可能被风控拦截了")
        if (isFailed(json)) {
            val url = json.str("url").orEmpty()
            if (url.contains("login", ignoreCase = true)) {
                throw ExtractException("这条微博需要登录才能查看，暂不支持解析")
            }
            val msg = json.str("msg").orEmpty()
            throw ExtractException(
                if (msg.isBlank()) "微博没有返回内容，可能已被删除或需要登录" else msg
            )
        }
        return json.obj("data")
            ?: throw ExtractException("微博没有返回微博内容，可能被风控拦截了，请稍后重试")
    }

    private suspend fun applyLongText(data: JsonObject, fallbackId: String) {
        if (data.str("longTextContent").orEmpty().isNotBlank()) return
        val isLong = data.get("isLongText")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
            ?.asBoolean ?: false
        if (!isLong) return
        val id = data.str("id").orEmpty().ifBlank { fallbackId }
        val full = runCatching { fetchLongText(id) }.getOrNull() ?: return
        if (full.isNotBlank()) data.addProperty("longTextContent", full)
    }

    private suspend fun fetchLongText(id: String): String? {
        val text = ExtractHttp.getText(
            EXTEND_API + URLEncoder.encode(id, "UTF-8"),
            statusHeaders(id)
        )
        val json = runCatching { ExtractHttp.parseObject(text) }.getOrNull() ?: return null
        return json.obj("data")?.str("longTextContent").orEmpty().takeIf { it.isNotBlank() }
    }

    private fun statusHeaders(id: String): Map<String, String> =
        ExtractHttp.headers(
            referer = MOBILE_DETAIL + id,
            ua = ExtractHttp.MOBILE_UA,
            extra = mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "MWeibo-Pwa" to "1",
                "Accept" to "application/json, text/plain, */*"
            )
        )

    private fun isFailed(json: JsonObject): Boolean {
        val ok = json.get("ok") ?: return false
        if (!ok.isJsonPrimitive) return false
        return runCatching { ok.asInt }.getOrDefault(1) == 0
    }

    // ------------------------------------------------------------------ 解析

    /**
     * 把 statuses/show 的 `data` 转成图文帖。
     * `pics` 非空即按图文返回（即使同时带 page_info 视频）；没有图片时抛 NOT_IMAGE_TEXT。
     */
    internal fun parseStatus(data: JsonObject, fallbackId: String = ""): ImageTextPost {
        val images = imagesOf(data)
        if (images.isEmpty()) {
            throw ExtractException("这条微博没有图片，不是图文微博", ImageTextError.NOT_IMAGE_TEXT)
        }
        val id = data.str("id").orEmpty()
            .ifBlank { data.str("mid").orEmpty() }
            .ifBlank { fallbackId }
        val isLong = data.get("isLongText")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
            ?.asBoolean ?: false
        val rawText = data.str("longTextContent").orEmpty().ifBlank { data.str("text").orEmpty() }
        val content = cleanWeiboText(rawText, isLong)
        val user = data.obj("user")
        return ImageTextPost(
            platform = Platform.WEIBO,
            sourceId = id,
            sourceUrl = MOBILE_DETAIL + id,
            title = firstLine(content).ifBlank { "微博图文 $id" },
            content = content,
            author = user.str("screen_name").orEmpty().trim(),
            avatarUrl = user?.let { avatarOf(it) }.orEmpty(),
            images = images,
            publishedAt = parseWeiboTime(data.str("created_at")),
            headers = imageHeaders
        )
    }

    internal fun imagesOf(data: JsonObject): List<ImageTextImage> {
        val result = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        val pics = data.get("pics")?.takeIf { it.isJsonArray }?.asJsonArray
        if (pics != null) {
            for (element in pics) {
                if (result.size >= MAX_IMAGES) break
                val pic = element.asObj() ?: continue
                addPic(result, seen, pic, pic.str("pid").orEmpty())
            }
        }
        if (result.isEmpty()) {
            val infos = data.obj("pic_infos")
            if (infos != null) {
                val ids = data.get("pic_ids")?.takeIf { it.isJsonArray }?.asJsonArray
                if (ids != null && ids.size() > 0) {
                    for (element in ids) {
                        if (result.size >= MAX_IMAGES) break
                        val pid = element.asStringOrNull() ?: continue
                        val info = infos.obj(pid) ?: continue
                        addPicInfo(result, seen, info, pid)
                    }
                } else {
                    for ((pid, value) in infos.entrySet()) {
                        if (result.size >= MAX_IMAGES) break
                        val info = value.asObj() ?: continue
                        addPicInfo(result, seen, info, pid)
                    }
                }
            }
        }
        return result
    }

    private fun addPic(
        result: MutableList<ImageTextImage>,
        seen: MutableSet<String>,
        pic: JsonObject,
        pid: String
    ) {
        val largest = pic.obj("largest")
        val large = pic.obj("large")
        val url = normalizeImageUrl(largest?.str("url"))?.let { upgradeImageSize(it) }
            ?: normalizeImageUrl(large?.str("url"))?.let { upgradeImageSize(it) }
            ?: normalizeImageUrl(pic.str("url"))?.let { upgradeImageSize(it) }
            ?: pid.takeIf { it.isNotBlank() }?.let { "https://wx1.sinaimg.cn/large/$it.jpg" }
            ?: return
        if (!seen.add(pid.ifBlank { url })) return
        if (result.size >= MAX_IMAGES) return
        val size = sizeOf(largest) ?: sizeOf(large) ?: sizeOf(pic)
        result.add(ImageTextImage(url = url, width = size?.first ?: 0, height = size?.second ?: 0))
    }

    private fun addPicInfo(
        result: MutableList<ImageTextImage>,
        seen: MutableSet<String>,
        info: JsonObject,
        pid: String
    ) {
        var url: String? = null
        var size: Pair<Int, Int>? = null
        for (key in listOf("largest", "original", "large", "bmiddle", "thumbnail")) {
            val field = info.get(key) ?: continue
            val obj = field.asObj()
            val candidate = field.asStringOrNull() ?: obj?.str("url")
            val normalized = normalizeImageUrl(candidate) ?: continue
            url = normalized
            size = sizeOf(obj) ?: sizeOf(info)
            break
        }
        if (url == null) {
            url = normalizeImageUrl(info.str("url"))
                ?: pid.takeIf { it.isNotBlank() }?.let { "https://wx1.sinaimg.cn/large/$it.jpg" }
        }
        val finalUrl = url ?: return
        if (!seen.add(pid.ifBlank { finalUrl })) return
        if (result.size >= MAX_IMAGES) return
        result.add(ImageTextImage(url = finalUrl, width = size?.first ?: 0, height = size?.second ?: 0))
    }

    /** `orj360` / `orj480` 只是列表缩略图；同一张图换成 `large` 路径即大图。 */
    private fun upgradeImageSize(url: String): String =
        url.replace("/orj360/", "/large/").replace("/orj480/", "/large/")

    private fun avatarOf(user: JsonObject): String =
        normalizeImageUrl(user.str("avatar_hd"))
            ?: normalizeImageUrl(user.str("profile_image_url"))
            ?: ""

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

    private fun sizeOf(obj: JsonObject?): Pair<Int, Int>? {
        if (obj == null) return null
        val geo = obj.obj("geo")
        val width = geo?.int("width") ?: obj.int("width")
        val height = geo?.int("height") ?: obj.int("height")
        if (width == null || height == null || width <= 0 || height <= 0) return null
        return width.coerceIn(0, 20_000) to height.coerceIn(0, 20_000)
    }

    internal fun htmlToText(html: String): String {
        if (html.isBlank()) return ""
        var text = html.replace("\r\n", "\n").replace('\r', '\n')
        text = BR_RE.replace(text, "\n")
        text = TAG_RE.replace(text, "")
        text = decodeEntities(text)
        text = text.replace("\u200b", "").replace("\uFEFF", "")
        text = text.lines().joinToString("\n") { it.trim() }
        text = MULTI_NL_RE.replace(text, "\n\n")
        return text.trim()
    }

    private fun cleanWeiboText(raw: String, isLong: Boolean): String {
        var text = htmlToText(raw)
        if (isLong && text.endsWith("全文")) text = text.removeSuffix("全文").trimEnd()
        return text
    }

    internal fun decodeEntities(text: String): String =
        ENTITY_RE.replace(text) { match ->
            val body = match.groupValues[1]
            val decoded = when {
                body.startsWith("#x", ignoreCase = true) -> body.substring(2).toIntOrNull(16)?.let { codePoint(it) }
                body.startsWith("#") -> body.substring(1).toIntOrNull()?.let { codePoint(it) }
                else -> NAMED_ENTITIES[body.lowercase()]
            }
            decoded ?: match.value
        }

    private fun codePoint(value: Int): String? {
        if (value == 0 || !Character.isValidCodePoint(value)) return null
        return runCatching { String(Character.toChars(value)) }.getOrNull()
    }

    private fun parseWeiboTime(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return 0L
        return runCatching {
            val format = SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", Locale.US)
            format.parse(text)?.time?.div(1000L) ?: 0L
        }.getOrDefault(0L)
    }

    private fun firstLine(text: String): String =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    // ------------------------------------------------------------------ 链接识别

    private fun urlsIn(text: String): List<String> {
        val result = LinkedHashSet<String>()
        URL_RE.findAll(text).forEach { result.add(it.value.trimEnd(*TRIM_CHARS)) }
        BARE_RE.findAll(text).forEach { result.add("https://" + it.value.trimEnd(*TRIM_CHARS)) }
        return result.filter { it.isNotBlank() }
    }

    private fun isWeiboCandidate(url: String): Boolean {
        if (ExtractHttp.hostMatches(url, "t.cn")) {
            val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
            return path.trim('/').isNotEmpty()
        }
        return isWeiboHost(url) && parseTarget(url) != null
    }

    private fun isWeiboHost(url: String): Boolean =
        ExtractHttp.hostMatches(url, "weibo.com", "weibo.cn")

    internal fun parseTarget(url: String): Target? {
        FID_PATH_RE.find(url)?.let { return Target("", it.groupValues[1]) }
        val fid = ExtractHttp.queryParam(url, "fid")
        if (!fid.isNullOrBlank() && (url.contains("/show") || ExtractHttp.hostMatches(url, "video.weibo.com"))) {
            val decoded = runCatching { URLDecoder.decode(fid, "UTF-8") }.getOrDefault(fid)
            if (decoded.contains(':')) return Target("", decoded)
        }
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.size >= 2) {
            val head = segments[0]
            val tail = segments[1]
            if (head.equals("detail", ignoreCase = true) || head.equals("status", ignoreCase = true)) {
                if (isPostId(tail)) return Target(tail, "")
            }
            if (head.all { it.isDigit() } && isPostId(tail)) {
                return Target(tail, "")
            }
        }
        return null
    }

    private fun isPostId(value: String): Boolean =
        value.length >= 6 && value.all { it.isLetterOrDigit() } &&
            value.lowercase() !in RESERVED_SEGMENTS

    private fun unwrapVisitorUrl(url: String): String {
        if (!ExtractHttp.hostMatches(url, "passport.weibo.com")) return url
        val inner = ExtractHttp.queryParam(url, "url") ?: return url
        val decoded = runCatching { URLDecoder.decode(inner, "UTF-8") }.getOrDefault(inner)
        return if (decoded.startsWith("http://") || decoded.startsWith("https://")) decoded else url
    }

    // ------------------------------------------------------------------ 字段工具

    private fun JsonElement?.asObj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonElement?.asStringOrNull(): String? {
        val el = this ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return runCatching { el.asString }.getOrNull()
    }

    private fun JsonObject?.obj(name: String): JsonObject? = this?.get(name).asObj()

    private fun JsonObject?.str(name: String): String? =
        this?.get(name)?.takeIf { !it.isJsonNull }
            ?.let { runCatching { it.asString }.getOrNull() }
            ?.takeIf { it.isNotBlank() }

    private fun JsonObject?.int(name: String): Int? =
        this?.get(name)?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asString.trim().toDoubleOrNull() }.getOrNull() }
            ?.toInt()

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
        is SocketTimeoutException -> "连接微博超时，请检查网络后重试"
        is UnknownHostException -> "无法解析微博域名，请检查网络"
        is SSLException -> "与微博建立安全连接失败，请检查网络"
        is IOException -> "访问微博时网络出错，请稍后重试"
        else -> "微博图文解析失败（" + e.javaClass.simpleName + "）"
    }
}
