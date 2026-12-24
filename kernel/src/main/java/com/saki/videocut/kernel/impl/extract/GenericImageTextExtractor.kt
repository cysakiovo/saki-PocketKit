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
import java.net.URI
import java.security.MessageDigest
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException

/**
 * 通用网页图文兜底（微信公众号、今日头条等普通文章页）。
 *
 * 只在视频解析失败后使用：抓 https 页面，要求同时存在文章正文与内容图片；
 * 明显是视频页（og:video / <video> 且没有 article/main 或常见文章容器）或找不到内容图片时抛
 * [ImageTextError.NOT_IMAGE_TEXT]，让 App 继续按非图文处理。网络、风控、验证码与登录墙抛普通
 * [ExtractException]，不伪装成“不是图文”。
 *
 * 只解析公开 HTML，不执行脚本、不绕过验证码/登录/付费；[ImageTextPost.headers] 只带
 * User-Agent / Referer / Accept-Language。
 */
object GenericImageTextExtractor : ImageTextExtractor {

    override val platform: Platform = Platform.GENERIC

    private const val UA = ExtractHttp.BROWSER_UA
    private const val MAX_IMAGES = 30

    override fun matches(text: String): Boolean {
        val raw = GenericImageTextWeb.firstUrl(text) ?: return false
        val url = GenericImageTextWeb.normalizePageUrl(raw) ?: return false
        return !GenericImageTextWeb.isDirectMediaUrl(url)
    }

    override suspend fun fetch(text: String): ImageTextPost {
        val raw = GenericImageTextWeb.firstUrl(text) ?: throw ExtractException("没有在输入里找到网页链接")
        val url = GenericImageTextWeb.normalizePageUrl(raw) ?: throw ExtractException("网页链接无效")
        if (GenericImageTextWeb.isDirectMediaUrl(url)) {
            throw ExtractException("这是媒体直链，不是图文文章", ImageTextError.NOT_IMAGE_TEXT)
        }
        val html = try {
            ExtractHttp.getText(url, pageHeaders(url))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExtractException) {
            throw e
        } catch (e: Exception) {
            throw ExtractException("网页打开失败，请检查网络或链接是否可访问")
        }
        return parsePage(html, url)
    }

    /** 纯函数解析入口（供单测与 fetch 共用）。 */
    internal fun parsePage(html: String, url: String): ImageTextPost {
        val article = GenericImageTextWeb.extractArticle(html)
        val hasVideo = GenericImageTextWeb.hasOgVideo(html) || GenericImageTextWeb.hasVideoTag(html)
        if (hasVideo && !article.container) {
            throw ExtractException("这是视频页面，不是图文文章", ImageTextError.NOT_IMAGE_TEXT)
        }

        val articleText = GenericImageTextWeb.htmlToText(article.html)
        val description = GenericImageTextWeb.metaContent(
            html,
            "og:description",
            "description",
            "twitter:description"
        )
        val content = articleText.ifBlank { description }
        if (content.isBlank()) {
            if (GenericImageTextWeb.isAntiBotPage(html)) {
                throw ExtractException("网页需要登录或验证，暂时读不到正文")
            }
            throw ExtractException("网页里没有找到文章正文，不是图文文章", ImageTextError.NOT_IMAGE_TEXT)
        }

        val images = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        for (raw in GenericImageTextWeb.metaContents(
            html,
            "og:image",
            "og:image:url",
            "og:image:secure_url",
            "twitter:image",
            "twitter:image:src"
        )) {
            val imageUrl = GenericImageTextWeb.absoluteUrl(raw, url, httpsOnly = true) ?: continue
            if (GenericImageTextWeb.looksLikeIconUrl(imageUrl)) continue
            if (seen.add(imageUrl)) images.add(ImageTextImage(imageUrl))
        }
        for (image in GenericImageTextWeb.imagesFromHtml(
            article.html,
            url,
            filterTiny = true,
            max = MAX_IMAGES
        )) {
            if (images.size >= MAX_IMAGES) break
            if (seen.add(image.url)) images.add(image)
        }
        if (images.isEmpty()) {
            if (GenericImageTextWeb.isAntiBotPage(html)) {
                throw ExtractException("网页需要登录或验证，暂时读不到内容图片")
            }
            throw ExtractException("网页里没有找到内容图片，不是图文文章", ImageTextError.NOT_IMAGE_TEXT)
        }

        val title = GenericImageTextWeb.extractTitle(html).ifBlank {
            GenericImageTextWeb.hostOf(url).ifBlank { "网页图文" }
        }
        val sourceId = "web_" + GenericImageTextWeb.sha256Hex(url).take(24)
        return ImageTextPost(
            platform = platform,
            sourceId = sourceId,
            sourceUrl = url,
            title = title,
            content = content,
            author = GenericImageTextWeb.extractAuthor(html),
            avatarUrl = "",
            images = images.take(MAX_IMAGES),
            publishedAt = GenericImageTextWeb.extractPublishedAt(html),
            headers = imageHeaders(url)
        )
    }

    private fun pageHeaders(url: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "Referer" to GenericImageTextWeb.originOf(url)
    )

    private fun imageHeaders(url: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Referer" to url,
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8"
    )
}

/** 图文提取器共用的纯 HTML / URL 小工具（不依赖 Android、不联网）。 */
internal object GenericImageTextWeb {

    data class ArticleBlock(val html: String, val container: Boolean)

    private const val MIN_CONTENT_SIDE = 120
    private val URL_RE = Regex("""(?i)https?://[^\s"'<>]+""")
    private val BARE_RE = Regex("""(?i)(?<![\w./@-])(?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?(?:/[^\s"'<>]*)?""")
    private val TRIM_CHARS = charArrayOf(
        '，', '。', '、', '；', '：', '！', '？', ',', '.', ';', ':', '!', '?',
        '"', '\'', '”', '’', '）', ')', '】', ']', '}', '》', '〉', '」', '』', '…'
    )
    private val SCRIPT_RE = Regex("""(?is)<script\b[^>]*>.*?</script>""")
    private val STYLE_RE = Regex("""(?is)<style\b[^>]*>.*?</style>""")
    private val NOSCRIPT_RE = Regex("""(?is)<noscript\b[^>]*>.*?</noscript>""")
    private val COMMENT_RE = Regex("""(?s)<!--.*?-->""")
    private val TAG_RE = Regex("""(?s)<[^>]+>""")
    private val BR_RE = Regex("""(?i)<br\s*/?>""")
    private val BLOCK_START_RE = Regex("""(?i)<(?:p|div|section|article|h[1-6]|blockquote|pre|tr|table|ul|ol|li)\b[^>]*>""")
    private val BLOCK_END_RE = Regex("""(?i)</(?:p|div|section|article|h[1-6]|blockquote|pre|tr|table)>""")
    private val LI_END_RE = Regex("""(?i)</li>""")
    private val META_RE = Regex("""(?is)<meta\b[^>]*>""")
    private val IMG_RE = Regex("""(?is)<img\b[^>]*>""")
    private val VIDEO_RE = Regex("""(?is)<video\b[^>]*>""")
    private val TITLE_RE = Regex("""(?is)<title[^>]*>(.*?)</title>""")
    private val H1_RE = Regex("""(?is)<h1[^>]*>(.*?)</h1>""")
    private val ARTICLE_TAG_RE = Regex("""(?is)<(article|main)\b[^>]*>""")
    private val CONTAINER_OPEN_RE = Regex("""(?is)<(div|section)\b[^>]*>""")
    private val ARTICLE_MARKER = Regex(
        """(?i)(js_content|rich_media_content|article[-_]?(?:content|body|detail)|post[-_]?(?:content|body)""" +
            """|entry[-_]?content|content[-_]?body|main[-_]?content|story[-_]?content|news[-_]?content|tt[-_]?article)"""
    )
    private val AUTHOR_TAG_RE = Regex(
        """(?is)<(?:a|span|div|p)\b[^>]*(?:id|class)\s*=\s*["'][^"']*(?:author|byline|js_name|writer)[^"']*["'][^>]*>""" +
            """(.*?)</(?:a|span|div|p)>"""
    )
    private val ENTITY_RE = Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]+);""")
    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ensp" to " ", "emsp" to " ", "thinsp" to " ",
        "ndash" to "–", "mdash" to "—", "hellip" to "…", "middot" to "·",
        "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’",
        "laquo" to "«", "raquo" to "»", "bull" to "•", "copy" to "©", "reg" to "®",
        "trade" to "™", "times" to "×", "divide" to "÷", "deg" to "°", "plusmn" to "±",
        "yen" to "¥", "euro" to "€", "pound" to "£", "cent" to "¢", "sect" to "§",
        "para" to "¶", "shy" to "", "zwnj" to "", "zwj" to ""
    )
    private val BAD_IMAGE_MARKERS = listOf(
        "avatar", "icon", "emoji", "logo", "qrcode", "qr-code", "qr_code", "sprite",
        "badge", "favicon", "头像", "表情"
    )
    private val BAD_IMAGE_URL_MARKERS = listOf(
        "/avatar", "avatar_", "/icon", "icon_", "/emoji", "emoji_", "/logo", "logo_",
        "qrcode", "qr_code", "qr-code", "sprite", "favicon", "blank.gif", "spacer.gif", "pixel.gif"
    )
    private val DIRECT_MEDIA_EXTS = listOf(
        "mp4", "m3u8", "flv", "webm", "mov", "m4v", "mkv", "avi", "wmv", "mp3", "m4a",
        "aac", "ogg", "wav", "flac", "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg"
    )

    fun urlsIn(text: String): List<String> {
        val out = LinkedHashSet<String>()
        URL_RE.findAll(text).forEach { out.add(it.value.trimEnd(*TRIM_CHARS)) }
        BARE_RE.findAll(text).forEach { out.add("https://" + it.value.trimEnd(*TRIM_CHARS)) }
        return out.filter { it.length > 8 }
    }

    fun firstUrl(text: String): String? = urlsIn(text).firstOrNull()

    fun hostOf(url: String): String = ExtractHttp.hostOf(url)

    fun originOf(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return ""
        val host = uri.host ?: return ""
        return "https://$host/"
    }

    fun normalizePageUrl(raw: String, base: String? = null): String? =
        absoluteUrl(raw, base, httpsOnly = true)?.substringBefore('#')

    fun absoluteUrl(raw: String, base: String? = null, httpsOnly: Boolean = false): String? {
        val value = unescapeHtml(raw.trim())
        if (value.isEmpty()) return null
        val lower = value.lowercase(Locale.ROOT)
        if (lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:")) return null
        val normalized = if (value.startsWith("//")) "https:$value" else value
        val parsed = runCatching { URI(normalized.replace(" ", "%20")) }.getOrNull()
        val resolved = if (parsed?.scheme.isNullOrBlank() && base != null) {
            runCatching { URI(base).resolve(normalized.replace(" ", "%20")) }.getOrNull()
        } else {
            parsed
        }
        val uri = resolved ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host.isEmpty() || !uri.rawUserInfo.isNullOrEmpty()) return null
        var out = uri.toString()
        if (httpsOnly && scheme == "http") out = "https://" + out.substringAfter("://")
        return out
    }

    fun isDirectMediaUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        return DIRECT_MEDIA_EXTS.any { path.endsWith(".$it") }
    }

    fun unescapeHtml(text: String): String = ENTITY_RE.replace(text) { match ->
        val body = match.groupValues[1]
        val decoded = when {
            body.startsWith("#x", ignoreCase = true) -> codePoint(body.substring(2).toIntOrNull(16))
            body.startsWith("#") -> codePoint(body.substring(1).toIntOrNull(10))
            else -> NAMED_ENTITIES[body.lowercase(Locale.ROOT)]
        }
        decoded ?: match.value
    }

    private fun codePoint(value: Int?): String? {
        if (value == null || value <= 0 || value > 0x10FFFF || value in 0xD800..0xDFFF) return null
        return runCatching { String(Character.toChars(value)) }.getOrNull()
    }

    fun htmlToText(html: String): String {
        var t = SCRIPT_RE.replace(html, " ")
        t = STYLE_RE.replace(t, " ")
        t = NOSCRIPT_RE.replace(t, " ")
        t = COMMENT_RE.replace(t, " ")
        t = BR_RE.replace(t, "\n")
        t = BLOCK_START_RE.replace(t, "\n")
        t = BLOCK_END_RE.replace(t, "\n\n")
        t = LI_END_RE.replace(t, "\n")
        t = TAG_RE.replace(t, " ")
        t = unescapeHtml(t).replace('\u00A0', ' ')
        t = t.replace("\r\n", "\n").replace('\r', '\n')
        val lines = t.split('\n').map { line ->
            line.replace(Regex("[ \\t\\u3000]+"), " ").trim()
        }
        val out = ArrayList<String>()
        var blank = false
        for (line in lines) {
            if (line.isEmpty()) {
                if (out.isNotEmpty() && !blank) out.add("")
                blank = true
            } else {
                out.add(line)
                blank = false
            }
        }
        return out.joinToString("\n").trim()
    }

    fun htmlAttr(tag: String, name: String): String {
        val regex = Regex("""(?i)(?:^|\s)${Regex.escape(name)}\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+))""")
        val match = regex.find(tag) ?: return ""
        val raw = match.groupValues[1].ifEmpty { match.groupValues[2].ifEmpty { match.groupValues[3] } }
        return unescapeHtml(raw).trim()
    }

    fun metaContents(html: String, vararg names: String): List<String> {
        val wanted = names.map { it.lowercase(Locale.ROOT) }.toSet()
        val out = ArrayList<String>()
        for (match in META_RE.findAll(html)) {
            val tag = match.value
            val keys = listOf("property", "name", "itemprop", "http-equiv")
                .map { htmlAttr(tag, it).lowercase(Locale.ROOT) }
            if (keys.none { it in wanted }) continue
            val content = htmlAttr(tag, "content")
            if (content.isNotBlank()) out.add(content)
        }
        return out
    }

    fun metaContent(html: String, vararg names: String): String =
        metaContents(html, *names).firstOrNull { it.isNotBlank() }.orEmpty().trim()

    fun extractTitle(html: String): String {
        metaContent(html, "og:title", "twitter:title").trim().takeIf { it.isNotEmpty() }?.let { return it }
        TITLE_RE.find(html)?.groupValues?.getOrNull(1)?.let { raw ->
            val title = htmlToText(raw)
            if (title.isNotEmpty()) return title
        }
        H1_RE.find(html)?.groupValues?.getOrNull(1)?.let { raw ->
            val title = htmlToText(raw)
            if (title.isNotEmpty()) return title
        }
        return ""
    }

    fun extractAuthor(html: String): String {
        val metaNames = listOf(
            "author", "article:author", "og:article:author", "parsely-author", "byline", "twitter:creator"
        )
        for (raw in metaContents(html, *metaNames.toTypedArray())) {
            val value = cleanAuthor(unescapeHtml(raw))
            if (value.isNotEmpty()) return value
        }
        for (match in AUTHOR_TAG_RE.findAll(html)) {
            val value = cleanAuthor(htmlToText(match.groupValues[1]))
            if (value.isNotEmpty()) return value
        }
        return ""
    }

    private fun cleanAuthor(raw: String): String {
        var value = raw.trim()
        if (value.length > 80) return ""
        if (value.contains("://") || value.startsWith("//")) return ""
        value = value.removePrefix("作者：").removePrefix("作者:").trim()
        value = value.removePrefix("文/").removePrefix("文 /").trim()
        value = value.removePrefix("By ").removePrefix("by ").trim()
        value = value.trim('@', ' ', '\u3000')
        if (value.isEmpty()) return ""
        if (value in setOf("作者", "作者：", "作者:", "编辑", "责任编辑", "小编", "未知", "匿名用户")) return ""
        return value
    }

    fun extractPublishedAt(html: String): Long {
        for (raw in metaContents(
            html,
            "article:published_time",
            "og:published_time",
            "datePublished",
            "pubdate",
            "publishdate",
            "date"
        )) {
            val time = parsePublishedAt(raw)
            if (time > 0) return time
        }
        val timeTag = Regex("""(?is)<time\b[^>]*datetime\s*=\s*["']([^"']+)["']""")
            .find(html)?.groupValues?.getOrNull(1) ?: return 0L
        return parsePublishedAt(timeTag)
    }

    fun parsePublishedAt(raw: String): Long {
        val text = raw.trim()
        if (text.isEmpty()) return 0L
        if (Regex("""^\d{9,13}$""").matches(text)) {
            val value = text.toLongOrNull() ?: return 0L
            return if (text.length >= 12) value / 1000L else value
        }
        val match = Regex(
            """^(\d{4})-(\d{1,2})-(\d{1,2})(?:[T ](\d{1,2}):(\d{2})(?::(\d{2}))?)?(?:\.\d+)?(Z|[+-]\d{2}:?\d{2})?$"""
        ).find(text) ?: return 0L
        val year = match.groupValues[1].toIntOrNull() ?: return 0L
        val month = match.groupValues[2].toIntOrNull() ?: return 0L
        val day = match.groupValues[3].toIntOrNull() ?: return 0L
        val hour = match.groupValues[4].toIntOrNull() ?: 0
        val minute = match.groupValues[5].toIntOrNull() ?: 0
        val second = match.groupValues[6].toIntOrNull() ?: 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return 0L
        val calendar = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, hour, minute, second)
        }
        var seconds = calendar.timeInMillis / 1000L
        val offset = match.groupValues[7]
        if (offset.isNotEmpty() && !offset.equals("Z", ignoreCase = true)) {
            val sign = if (offset.startsWith("-")) -1 else 1
            val digits = offset.substring(1).replace(":", "")
            val hours = digits.take(2).toIntOrNull() ?: 0
            val minutes = digits.drop(2).take(2).toIntOrNull() ?: 0
            seconds -= sign * (hours * 3600L + minutes * 60L)
        }
        return if (seconds > 0L) seconds else 0L
    }

    fun extractArticle(rawHtml: String): ArticleBlock {
        val html = SCRIPT_RE.replace(STYLE_RE.replace(NOSCRIPT_RE.replace(COMMENT_RE.replace(rawHtml, " "), " "), " "), " ")
        val candidates = ArrayList<String>()
        for (match in ARTICLE_TAG_RE.findAll(html)) {
            val tag = match.groupValues[1].lowercase(Locale.ROOT)
            val close = matchingClose(html, tag, match.range.last + 1)
            if (close > match.range.last) candidates.add(html.substring(match.range.last + 1, close))
        }
        var checked = 0
        for (match in CONTAINER_OPEN_RE.findAll(html)) {
            if (checked >= 20) break
            val tag = match.groupValues[1].lowercase(Locale.ROOT)
            val marker = (htmlAttr(match.value, "id") + " " + htmlAttr(match.value, "class")).lowercase(Locale.ROOT)
            if (!ARTICLE_MARKER.containsMatchIn(marker)) continue
            checked += 1
            val close = matchingClose(html, tag, match.range.last + 1)
            if (close > match.range.last) candidates.add(html.substring(match.range.last + 1, close))
        }
        if (candidates.isNotEmpty()) {
            return ArticleBlock(candidates.maxByOrNull { it.length }.orEmpty(), true)
        }
        val body = extractTagInner(html, "body")
        return ArticleBlock(body ?: html, false)
    }

    private fun extractTagInner(html: String, tag: String): String? {
        val open = Regex("""(?is)<$tag\b[^>]*>""").find(html) ?: return null
        val close = matchingClose(html, tag, open.range.last + 1)
        return if (close > open.range.last) html.substring(open.range.last + 1, close) else null
    }

    private fun matchingClose(html: String, tag: String, start: Int): Int {
        val token = Regex("""(?is)</?$tag\b[^>]*>""")
        var depth = 1
        var position = start
        while (true) {
            val match = token.find(html, position) ?: return -1
            val raw = match.value
            if (raw.startsWith("</")) {
                depth -= 1
                if (depth == 0) return match.range.first
            } else if (!raw.trimEnd().endsWith("/>")) {
                depth += 1
            }
            position = match.range.last + 1
        }
    }

    fun hasOgVideo(html: String): Boolean = metaContent(
        html,
        "og:video",
        "og:video:url",
        "og:video:secure_url",
        "twitter:player:stream"
    ).isNotBlank()

    fun hasVideoTag(html: String): Boolean = VIDEO_RE.containsMatchIn(html)

    fun isAntiBotPage(html: String): Boolean {
        val lower = html.lowercase(Locale.ROOT)
        return ANTIBOT_MARKERS.any { lower.contains(it) }
    }

    private val ANTIBOT_MARKERS = listOf(
        "zh-zse-ck", "wappoc_appmsgcaptcha", "jsvmprt", "captcha", "安全验证", "验证码",
        "访问过于频繁", "请求过于频繁", "just a moment", "attention required",
        "challenge-platform", "cf-chl", "环境异常", "unhuman", "访问受限",
        "请启用javascript", "请开启javascript", "enable javascript"
    )

    fun imagesFromHtml(
        html: String,
        baseUrl: String,
        filterTiny: Boolean,
        max: Int,
        badMarkers: List<String> = BAD_IMAGE_MARKERS
    ): List<ImageTextImage> {
        val out = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        for (match in IMG_RE.findAll(html)) {
            val tag = match.value
            var raw = listOf(
                "data-src", "data-original", "data-actualsrc", "data-lazy-src", "data-url", "src"
            ).map { htmlAttr(tag, it) }.firstOrNull { it.isNotBlank() }.orEmpty()
            if (raw.isBlank()) {
                val srcset = htmlAttr(tag, "srcset").ifBlank { htmlAttr(tag, "data-srcset") }
                raw = srcset.substringBefore(',').trim().substringBefore(' ')
            }
            if (raw.isBlank()) continue
            val url = absoluteUrl(raw, baseUrl, httpsOnly = true) ?: continue
            val marker = (htmlAttr(tag, "class") + " " + htmlAttr(tag, "id") + " " + htmlAttr(tag, "alt"))
                .lowercase(Locale.ROOT)
            if (badMarkers.any { marker.contains(it) }) continue
            if (looksLikeIconUrl(url)) continue
            val width = pixelAttr(tag, listOf("width", "data-w", "data-rawwidth"))
            val height = pixelAttr(tag, listOf("height", "data-h", "data-rawheight"))
            if (filterTiny && ((width in 1 until MIN_CONTENT_SIDE) || (height in 1 until MIN_CONTENT_SIDE))) continue
            if (!seen.add(url)) continue
            out.add(ImageTextImage(url = url, width = width, height = height))
            if (out.size >= max.coerceAtLeast(1)) break
        }
        return out
    }

    fun looksLikeIconUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains(".svg")) return true
        return BAD_IMAGE_URL_MARKERS.any { lower.contains(it) }
    }

    private fun pixelAttr(tag: String, names: List<String>): Int {
        for (name in names) {
            val raw = htmlAttr(tag, name).trim()
            if (raw.isEmpty() || !Regex("""^\d{1,5}$""").matches(raw)) continue
            val value = raw.toIntOrNull() ?: continue
            if (value > 0) return value
        }
        return 0
    }

    fun sha256Hex(text: String): String {
        val digest = runCatching {
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        }.getOrNull() ?: return text.length.toString()
        val builder = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            builder.append("0123456789abcdef"[value ushr 4])
            builder.append("0123456789abcdef"[value and 0x0f])
        }
        return builder.toString()
    }

    /** 从 [marker] 之后第一个 `{` 抠一个括号平衡的 JSON 对象；JS 的裸 undefined/NaN 换成 null。 */
    fun jsonObjectAtMarker(text: String, marker: String): JsonObject? {
        val markerIndex = text.indexOf(marker)
        if (markerIndex < 0) return null
        val start = text.indexOf('{', markerIndex + marker.length)
        if (start < 0) return null
        return jsonObjectAt(text, start)
    }

    /** 从 `"key": { ... }` 抠对象；用于页面 state 某字段（如 noteDetailMap）。 */
    fun jsonObjectField(text: String, key: String): JsonObject? {
        val quoted = "\"$key\""
        val keyIndex = text.indexOf(quoted)
        if (keyIndex < 0) return null
        val colon = text.indexOf(':', keyIndex + quoted.length)
        if (colon < 0) return null
        val start = text.indexOf('{', colon + 1)
        if (start < 0) return null
        return jsonObjectAt(text, start)
    }

    private fun jsonObjectAt(text: String, start: Int): JsonObject? {
        val end = balancedObjectEnd(text, start) ?: return null
        val raw = sanitizeJsJson(text.substring(start, end))
        return runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
    }

    private fun balancedObjectEnd(text: String, start: Int): Int? {
        if (start < 0 || start >= text.length || text[start] != '{') return null
        var depth = 0
        var quoted = false
        var escaped = false
        var quote = '"'
        for (index in start until text.length) {
            val ch = text[index]
            if (quoted) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quote) {
                    quoted = false
                }
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    quoted = true
                    quote = ch
                }
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return index + 1
                }
            }
        }
        return null
    }

    private fun sanitizeJsJson(raw: String): String {
        val out = StringBuilder(raw.length + 16)
        var index = 0
        var quoted = false
        var escaped = false
        var quote = '"'
        while (index < raw.length) {
            val ch = raw[index]
            if (quoted) {
                out.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quote) {
                    quoted = false
                }
                index += 1
                continue
            }
            if (ch == '"' || ch == '\'') {
                quoted = true
                quote = ch
                out.append(ch)
                index += 1
                continue
            }
            val replacement = JS_NULL_TOKENS.firstOrNull { token -> startsToken(raw, index, token) }
            if (replacement != null) {
                out.append("null")
                index += replacement.length
                continue
            }
            out.append(ch)
            index += 1
        }
        return out.toString()
    }

    private val JS_NULL_TOKENS = listOf("undefined", "NaN", "Infinity")

    private fun startsToken(text: String, index: Int, token: String): Boolean {
        if (!text.startsWith(token, index)) return false
        val before = if (index == 0) ' ' else text[index - 1]
        val afterIndex = index + token.length
        val after = if (afterIndex >= text.length) ' ' else text[afterIndex]
        fun ident(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_' || ch == '$'
        return !ident(before) && !ident(after)
    }
}

internal fun JsonObject.imgObj(name: String): JsonObject? =
    get(name)?.takeIf { it.isJsonObject }?.asJsonObject

internal fun JsonObject.imgArr(name: String): JsonArray? =
    get(name)?.takeIf { it.isJsonArray }?.asJsonArray

internal fun JsonObject.imgStr(name: String): String {
    val element = get(name) ?: return ""
    if (element.isJsonNull || !element.isJsonPrimitive) return ""
    return runCatching { element.asString }.getOrDefault("")
}

internal fun JsonObject.imgLong(name: String): Long? {
    val element = get(name) ?: return null
    if (element.isJsonNull || !element.isJsonPrimitive) return null
    return runCatching { element.asLong }.getOrNull()
        ?: runCatching { element.asString.trim().toLongOrNull() }.getOrNull()
}

internal fun JsonObject.imgInt(name: String): Int? {
    val element = get(name) ?: return null
    if (element.isJsonNull || !element.isJsonPrimitive) return null
    return runCatching { element.asInt }.getOrNull()
        ?: runCatching { element.asString.trim().toIntOrNull() }.getOrNull()
}

internal fun JsonObject.imgBool(name: String): Boolean {
    val element = get(name) ?: return false
    if (element.isJsonNull || !element.isJsonPrimitive) return false
    if (element.asJsonPrimitive.isBoolean) return runCatching { element.asBoolean }.getOrDefault(false)
    val text = runCatching { element.asString }.getOrDefault("").trim().lowercase(Locale.ROOT)
    return text == "true" || text == "1"
}

internal fun JsonArray?.imgObjAt(index: Int): JsonObject? {
    val array = this ?: return null
    if (index < 0 || index >= array.size()) return null
    val element = array[index] ?: return null
    return if (element.isJsonObject) element.asJsonObject else null
}

internal fun JsonObject.imgStrList(name: String): List<String> {
    val array = imgArr(name) ?: return emptyList()
    val out = ArrayList<String>(array.size())
    for (index in 0 until array.size()) {
        val element = array[index] ?: continue
        if (element.isJsonNull || !element.isJsonPrimitive) continue
        val value = runCatching { element.asString }.getOrDefault("").trim()
        if (value.isNotEmpty()) out.add(value)
    }
    return out
}
