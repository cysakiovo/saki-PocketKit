package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * 通用兜底解析器：主代理登记在 Registry.GENERIC（所有专用解析器之后），负责两类输入。
 *
 * 1) 直链模式：链接本身就是媒体（路径或 query 以 .m3u8/.mp4/.flv/.m4v/.webm/.ts 结尾）。
 *    不发网络请求，直接当一条流用。
 * 2) 网页嗅探模式：抓页面 HTML，按优先级找媒体地址：
 *    og:video 系列 meta → JSON-LD contentUrl → <video>/<source> 的 src 与 data-src/data-video-url
 *    → 内联 JSON 常见字段（playAddr / play_url / video_url / videoUrl / main_url / mp4 / m3u8 / url_list / masterUrl）
 *    → 全文正则扫 mp4/m3u8/flv。
 *    每一档内部优先 m3u8，其次 mp4，再其次 flv；相对地址按页面 URL 解析成绝对地址。
 *
 * 只用 okhttp / gson / kotlin stdlib / coroutines / java 标准库，不碰 android.*，可在纯 JVM 下编译。
 *
 * 实测记录（本机 curl -m 10 + 浏览器 UA，2026-12-05）见文件末尾「实测记录」注释。
 */
object GenericExtractor : Extractor {

    override val platform = Platform.GENERIC

    private const val MODE_DIRECT = "direct"
    private const val MODE_PAGE = "page"
    private const val DEFAULT_LABEL = "默认画质"
    private const val NOT_FOUND = "这个网页里没找到能直接下载的视频地址，可能需要登录或用了加密播放"

    /** 直链模式认的后缀 */
    private val MEDIA_EXT = listOf("m3u8", "mp4", "flv", "m4v", "webm", "ts")

    /** 文档 / 示例里的假地址，嗅探时跳过（否则会把 example.com/index.m3u8 当成真流） */
    private val PLACEHOLDER_HOSTS = setOf(
        "example.com", "example.org", "example.net", "localhost", "127.0.0.1", "0.0.0.0",
        "yourdomain.com", "mydomain.com", "domain.com", "sample.com", "test.com",
        "foo.com", "bar.com", "yoursite.com", "your-site.com", "mysite.com", "placeholder.com"
    )

    /** meta 里按这个顺序取视频地址 */
    private val META_VIDEO_KEYS = listOf(
        "og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream"
    )

    /** 内联 JSON 里常见的媒体字段 */
    private val INLINE_JSON_KEYS = listOf(
        "playAddr", "play_url", "video_url", "videoUrl", "main_url", "mp4", "m3u8", "url_list", "masterUrl"
    )

    private val META_TAG = Regex("""(?i)<meta\b[^>]*>""")
    private val TITLE_TAG = Regex("""(?is)<title[^>]*>(.*?)</title>""")
    private val MEDIA_TAG = Regex("""(?is)<(?:video|source)\b[^>]*>""")
    private val LD_JSON_BLOCK = Regex("""(?is)<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script>""")
    private val CONTENT_URL_REGEX = Regex("""(?i)"contentUrl"\s*:\s*"([^"]+)"""")
    private val DATA_ATTR_REGEX = Regex(
        """(?i)(?:^|[\s<])data-(?:src|video-url|video|mp4|m3u8|stream|playurl|play-url)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))"""
    )
    /** 全文兜底：带协议或协议相对的媒体地址 */
    private val MEDIA_URL_REGEX = Regex("""(?i)(?:https?:)?//[^"'\s<>\\]+?\.(?:mp4|m3u8|flv)(?:\?[^"'\s<>\\]*)?""")
    /** 播放器地址里内嵌的真实媒体地址，如 /player?url=https://cdn/a.m3u8 */
    private val EMBEDDED_MEDIA_REGEX = Regex(
        """(?i)(?:^|[?&=])((?:https?:)?//[^"'\s<>\\&?=]+?\.(?:m3u8|mp4|flv)(?:\?[^"'\s<>\\&]*)?)"""
    )
    private val ENTITY_REGEX = Regex("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos|nbsp);")
    private val COMMENT_REGEX = Regex("(?s)<!--.*?-->")
    private val WS_REGEX = Regex("\\s+")

    /** 页面地址 -> 嗅探结果，fetchInfo 嗅探过一次后 fetchPlay 直接复用 */
    private val cache = ConcurrentHashMap<String, Sniffed>()

    private data class Sniffed(
        val pageUrl: String,
        val mediaUrl: String,
        val container: String,
        val title: String,
        val coverUrl: String,
        val durationSec: Int
    )

    // ------------------------------------------------------------------ 接口

    /** 兜底解析器：任何 http/https 链接都算，不发网络。 */
    override fun matches(text: String): Boolean = ExtractHttp.firstUrl(text) != null

    override suspend fun resolve(text: String): SourceRef {
        val raw = ExtractHttp.firstUrl(text)
            ?: throw ExtractException("没找到链接，请粘贴完整的 http/https 视频地址")
        val url = raw.trim()
        if (isDirectMedia(url)) return directRef(url, text)
        // 短链 / 跳转链：手动跟随 30x 拿到最终页面地址（失败就按原地址试）
        val expanded = runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }
            .getOrDefault(url)
            .ifBlank { url }
        return if (isDirectMedia(expanded)) {
            directRef(expanded, text)
        } else {
            SourceRef(
                platform = Platform.GENERIC,
                id = shortId(expanded),
                page = 1,
                rawInput = text,
                url = expanded,
                extra = mapOf("mode" to MODE_PAGE, "expanded" to "1")
            )
        }
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val input = ref.url.ifBlank { ExtractHttp.firstUrl(ref.rawInput).orEmpty() }
        if (input.isBlank()) throw ExtractException("链接是空的，无法解析")
        val direct = isDirectMedia(input)
        val base = if (direct) input else expandIfNeeded(ref, input)
        return if (isDirectMedia(base)) directInfo(ref, base) else pageInfo(ref, base)
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val input = ref.url.ifBlank { ExtractHttp.firstUrl(ref.rawInput).orEmpty() }
        if (input.isBlank()) throw ExtractException("链接是空的，无法解析")
        val direct = isDirectMedia(input)
        val base = if (direct) input else expandIfNeeded(ref, input)
        val stream = if (isDirectMedia(base)) {
            val media = unwrapEmbedded(base)
            MediaStream(
                qualityId = 0,
                label = DEFAULT_LABEL,
                directUrl = media,
                container = containerOf(media),
                // 直链不知道来源站点，Referer 填自己：实测 mux / w3schools 都返回 206，不影响正常拉流
                headers = mapOf("User-Agent" to ExtractHttp.BROWSER_UA, "Referer" to media)
            )
        } else {
            val (pageUrl, html) = loadPage(base)
            val sniffed = cache[pageUrl] ?: sniff(html, pageUrl) ?: throw ExtractException(NOT_FOUND)
            cache[pageUrl] = sniffed
            MediaStream(
                qualityId = 0,
                label = DEFAULT_LABEL,
                directUrl = sniffed.mediaUrl,
                container = sniffed.container,
                headers = pageHeaders(pageUrl)
            )
        }
        return PlayResult(
            currentQuality = 0,
            qualityOptions = listOf(QualityOption(qn = 0, label = DEFAULT_LABEL, needLogin = false)),
            streams = listOf(stream)
        )
    }

    // ------------------------------------------------------------------ 直链模式

    private fun directRef(url: String, rawInput: String) = SourceRef(
        platform = Platform.GENERIC,
        id = shortId(url),
        page = 1,
        rawInput = rawInput,
        url = url,
        extra = mapOf("mode" to MODE_DIRECT, "container" to containerOf(url))
    )

    private fun directInfo(ref: SourceRef, url: String): VideoInfo {
        val name = fileNameOf(url)
        val host = ExtractHttp.hostOf(url)
        val title = name.ifBlank { host.ifBlank { "视频" } }
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = title,
            coverUrl = "",
            durationSec = 0,
            ownerName = host,
            pages = listOf(VideoPage(cid = 0L, page = 1, part = "正片", durationSec = 0, key = ref.id)),
            platform = Platform.GENERIC,
            sourceId = ref.id,
            sourceUrl = url,
            headers = emptyMap()
        )
    }

    // ------------------------------------------------------------------ 网页嗅探模式

    private suspend fun pageInfo(ref: SourceRef, url: String): VideoInfo {
        val (pageUrl, html) = loadPage(url)
        val sniffed = cache[pageUrl] ?: sniff(html, pageUrl) ?: throw ExtractException(NOT_FOUND)
        cache[pageUrl] = sniffed
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = sniffed.title,
            coverUrl = sniffed.coverUrl,
            durationSec = sniffed.durationSec,
            ownerName = ExtractHttp.hostOf(pageUrl),
            pages = listOf(
                VideoPage(cid = 0L, page = 1, part = "正片", durationSec = sniffed.durationSec, key = ref.id)
            ),
            platform = Platform.GENERIC,
            sourceId = ref.id,
            sourceUrl = pageUrl,
            headers = pageHeaders(pageUrl)
        )
    }

    /** ref 是历史记录重建出来的、没经过 resolve 时，这里再展开一次短链。 */
    private suspend fun expandIfNeeded(ref: SourceRef, url: String): String {
        if (ref.extra["expanded"] == "1") return url
        return runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }
            .getOrDefault(url)
            .ifBlank { url }
    }

    private suspend fun loadPage(url: String): Pair<String, String> {
        val html = try {
            ExtractHttp.getText(url, ExtractHttp.headers())
        } catch (e: Exception) {
            throw ExtractException("网页打不开，可能是网络问题或者这个站点拒绝了访问")
        }
        if (html.isBlank()) throw ExtractException("网页内容是空的，可能需要登录才能看")
        return url to html
    }

    private fun pageHeaders(pageUrl: String): Map<String, String> =
        mapOf("Referer" to pageUrl, "User-Agent" to ExtractHttp.BROWSER_UA)

    private suspend fun sniff(html: String, pageUrl: String): Sniffed? {
        val text = preprocess(html)
        val metas = metaMap(text)
        val tiers = listOf(
            META_VIDEO_KEYS.mapNotNull { metas[it] },
            ldJsonCandidates(text),
            tagCandidates(text),
            inlineJsonCandidates(text),
            regexCandidates(text)
        ).map { tier ->
            tier.asSequence()
                .map { unwrapEmbedded(absolutize(it, pageUrl)) }
                .filter { it.isNotBlank() && !isPlaceholder(it) }
                .distinct()
                .toList()
        }
        // 先在「看起来像媒体」的候选里按档位优先级挑
        val mediaLike = tiers.firstNotNullOfOrNull { tier ->
            tier.filter { looksLikeMedia(it) }.sortedBy { rankOf(it) }.firstOrNull()
        }
        // 全都没有后缀特征时，用一次 Range 请求看 Content-Type / 文件头确认（最多 3 个候选）
        val picked = mediaLike?.let { it to containerOf(it) }
            ?: verifyCandidates(tiers.flatten().distinct().take(3), pageUrl)
        val mediaUrl = picked?.first ?: return null
        return Sniffed(
            pageUrl = pageUrl,
            mediaUrl = mediaUrl,
            container = picked.second,
            title = pickTitle(metas, text, pageUrl),
            coverUrl = pickCover(metas, pageUrl),
            durationSec = resolveDuration(pickDuration(text), picked.second, mediaUrl, pageUrl)
        )
    }

    // ------------------------------------------------------------------ 候选收集

    private fun metaCandidatesOf(metas: Map<String, String>): List<String> =
        META_VIDEO_KEYS.mapNotNull { metas[it] }

    private fun metaMap(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (m in META_TAG.findAll(text)) {
            val tag = m.value
            val key = (attr(tag, "property") ?: attr(tag, "name"))?.trim()?.lowercase() ?: continue
            val content = attr(tag, "content")?.trim() ?: continue
            if (content.isNotBlank() && !out.containsKey(key)) out[key] = content
        }
        return out
    }

    private fun attr(tag: String, name: String): String? {
        val re = Regex("(?i)(?:^|[\\s<])" + Regex.escape(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
        val m = re.find(tag) ?: return null
        return m.groupValues[1].ifBlank { m.groupValues[2].ifBlank { m.groupValues[3] } }
    }

    /** JSON-LD 里的 contentUrl（先按 JSON 走一遍，解析失败再用正则兜底） */
    private fun ldJsonCandidates(text: String): List<String> {
        val out = ArrayList<String>()
        for (m in LD_JSON_BLOCK.findAll(text)) {
            val block = m.groupValues[1]
            runCatching {
                val root = JsonParser.parseString(block)
                walkJson(root, out, setOf("contentUrl"))
            }
            CONTENT_URL_REGEX.findAll(block).forEach { out += it.groupValues[1] }
        }
        return out
    }

    private fun walkJson(el: JsonElement, out: MutableList<String>, keys: Set<String>) {
        when {
            el.isJsonObject -> {
                for ((k, v) in el.asJsonObject.entrySet()) {
                    if (k in keys) {
                        when {
                            v.isJsonPrimitive && v.asJsonPrimitive.isString -> out += v.asString
                            v.isJsonArray -> v.asJsonArray.forEach { item ->
                                if (item.isJsonPrimitive && item.asJsonPrimitive.isString) out += item.asString
                            }
                        }
                    }
                    walkJson(v, out, keys)
                }
            }
            el.isJsonArray -> el.asJsonArray.forEach { walkJson(it, out, keys) }
        }
    }

    /** <video src> / <source src> 以及 data-src / data-video-url 之类的懒加载属性 */
    private fun tagCandidates(text: String): List<String> {
        val out = ArrayList<String>()
        for (m in MEDIA_TAG.findAll(text)) {
            attr(m.value, "src")?.let { out += it }
            attr(m.value, "data-src")?.let { out += it }
            attr(m.value, "data-video-url")?.let { out += it }
        }
        for (m in DATA_ATTR_REGEX.findAll(text)) {
            out += m.groupValues[1].ifBlank { m.groupValues[2].ifBlank { m.groupValues[3] } }
        }
        return out
    }

    /** 内联 JSON 里的常见字段，值可能是字符串也可能是字符串数组 */
    private fun inlineJsonCandidates(text: String): List<String> {
        val out = ArrayList<String>()
        for (key in INLINE_JSON_KEYS) {
            val re = Regex("(?i)\"" + Regex.escape(key) + "\"\\s*:\\s*(?:\"([^\"]+)\"|\\[\\s*\"([^\"]+)\")")
            for (m in re.findAll(text)) {
                val v = m.groupValues[1].ifBlank { m.groupValues[2] }
                if (v.isNotBlank()) out += v
            }
        }
        return out
    }

    private fun regexCandidates(text: String): List<String> =
        MEDIA_URL_REGEX.findAll(text).map { trimUrl(it.value) }.toList()

    // ------------------------------------------------------------------ 地址清洗

    /** 去注释、把 JSON 里的 \/ 和 \" 还原、&amp; 还原成 &，方便后面的正则 */
    private fun preprocess(html: String): String {
        var t = COMMENT_REGEX.replace(html, " ")
        t = t.replace("\\/", "/")
        t = t.replace("\\\"", "\"")
        t = t.replace("\\u002F", "/").replace("\\u002f", "/")
        t = t.replace("\\u0026", "&")
        t = t.replace("\\u003D", "=").replace("\\u003F", "?")
        t = t.replace("&amp;", "&")
        return t
    }

    private fun trimUrl(raw: String): String =
        raw.trim().trimEnd(')', ']', '}', ',', ';', '.', '\'', '"', '>', '，', '。', '；')

    private fun absolutize(raw: String, pageUrl: String): String {
        val c = decodeEntities(raw).trim().trim('"', '\'', ' ')
        if (c.isBlank()) return ""
        if (c.startsWith("data:", true) || c.startsWith("blob:", true) || c.startsWith("javascript:", true)) return ""
        if (c.startsWith("//")) {
            val scheme = runCatching { URI(pageUrl).scheme }.getOrNull() ?: "https"
            return "$scheme:$c"
        }
        if (c.startsWith("http://", true) || c.startsWith("https://", true)) return c
        val safe = c.replace(" ", "%20")
        return runCatching { URI(pageUrl).resolve(safe).toString() }.getOrDefault(c)
    }

    /** 播放器地址里内嵌了真实媒体地址时，取里面那条 */
    private fun unwrapEmbedded(url: String): String {
        if (url.isBlank()) return url
        val path = runCatching { URI(url).rawPath.orEmpty().lowercase() }.getOrDefault("")
        if (MEDIA_EXT.any { path.endsWith(".$it") }) return url
        val decoded = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        for (candidate in listOf(url, decoded)) {
            val inner = EMBEDDED_MEDIA_REGEX.findAll(candidate).lastOrNull()?.groupValues?.getOrNull(1) ?: continue
            val fixed = if (inner.startsWith("//")) "https:$inner" else inner
            if (fixed.startsWith("http", true)) return trimUrl(fixed)
        }
        return url
    }

    private fun isPlaceholder(url: String): Boolean {
        val host = ExtractHttp.hostOf(url)
        return host.isBlank() || PLACEHOLDER_HOSTS.contains(host)
    }

    /** 路径以媒体后缀结尾，或 query 里带这些后缀 */
    private fun isDirectMedia(url: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val path = u.rawPath.orEmpty().lowercase()
        if (MEDIA_EXT.any { path.endsWith(".$it") }) return true
        val query = u.rawQuery.orEmpty().lowercase()
        if (query.isBlank()) return false
        if (MEDIA_EXT.any { query.endsWith(".$it") }) return true
        return query.split('&').any { part -> MEDIA_EXT.any { part.endsWith(".$it") } }
    }

    /** 嗅探候选是否像媒体：后缀出现在路径或 query 任意位置 */
    private fun looksLikeMedia(url: String): Boolean {
        if (isDirectMedia(url)) return true
        val lower = url.lowercase()
        return MEDIA_EXT.any { lower.contains(".$it") }
    }

    private fun containerOf(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains(".m3u8") || lower.contains("mpegurl") || lower.contains("format=m3u8") -> "m3u8"
            lower.contains(".flv") -> "flv"
            else -> "mp4"
        }
    }

    /** 同一档里 m3u8 优先，其次 mp4，再其次 flv */
    private fun rankOf(url: String): Int = when (containerOf(url)) {
        "m3u8" -> 0
        "mp4" -> 1
        "flv" -> 2
        else -> 3
    }

    private fun fileNameOf(url: String): String {
        val path = runCatching { URI(url).rawPath.orEmpty() }.getOrDefault("")
        val seg = path.trimEnd('/').substringAfterLast('/')
        val decoded = runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
        return decoded.trim()
    }

    private fun shortId(url: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(url.toByteArray(Charsets.UTF_8))
        return digest.take(5).joinToString("") { "%02x".format(it) }
    }

    private fun decodeEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        return ENTITY_REGEX.replace(raw) { m ->
            when (val body = m.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                else -> if (body.startsWith("#x")) {
                    body.drop(2).toIntOrNull(16)?.toChar()?.toString() ?: m.value
                } else {
                    body.drop(1).toIntOrNull()?.toChar()?.toString() ?: m.value
                }
            }
        }
    }

    private fun cleanText(raw: String): String {
        val t = WS_REGEX.replace(decodeEntities(raw), " ").trim()
        return if (t.length > 120) t.substring(0, 120) else t
    }

    // ------------------------------------------------------------------ 标题 / 封面 / 时长

    private fun pickTitle(metas: Map<String, String>, text: String, pageUrl: String): String {
        val raw = metas["og:title"]
            ?: metas["twitter:title"]
            ?: TITLE_TAG.find(text)?.groupValues?.getOrNull(1)
            ?: fileNameOf(pageUrl)
        val title = cleanText(raw.orEmpty())
        return title.ifBlank { ExtractHttp.hostOf(pageUrl).ifBlank { "网页视频" } }
    }

    private fun pickCover(metas: Map<String, String>, pageUrl: String): String {
        val raw = metas["og:image"]
            ?: metas["og:image:url"]
            ?: metas["og:image:secure_url"]
            ?: metas["twitter:image"]
            ?: return ""
        return absolutize(raw, pageUrl)
    }

    /** 时长字段名；带 Ms / Millis 后缀的按毫秒处理，其余走启发式 */
    private val DURATION_KEYS = listOf(
        "duration", "video_duration", "videoDuration", "durationSec", "playDuration",
        "durationMs", "durationMillis", "videoDurationMs", "playDurationMs"
    )

    private fun isMillisKey(key: String): Boolean =
        key.endsWith("Ms") || key.endsWith("Millis") || key.endsWith("_ms") || key.endsWith("_millis")

    internal fun pickDuration(text: String): Int {
        for (key in DURATION_KEYS) {
            val re = Regex("(?i)\"" + Regex.escape(key) + "\"\\s*:\\s*\"?([^\",}\\s]{1,24})")
            val m = re.find(text) ?: continue
            val v = parseDurationValue(m.groupValues[1], isMillisKey(key))
            if (v > 0) return v
        }
        val attrValue = Regex("(?i)duration\\s*=\\s*\"?(\\d{1,6}(?:\\.\\d+)?)").find(text)?.groupValues?.getOrNull(1)
        return parseDurationValue(attrValue.orEmpty())
    }

    /**
     * 页面里写的时长单位不可信（实测：快手 8 秒的短视频页面里写的是 8000，按秒显示就成了 2:13:20）。
     * 所以先用媒体本身探测，探测不出来再回退到字段启发式的结果。
     */
    private suspend fun resolveDuration(pageSec: Int, container: String, mediaUrl: String, pageUrl: String): Int {
        val probed = if (container == "m3u8") {
            hlsDurationSec(mediaUrl, pageUrl)
        } else {
            MediaProbe.durationSec(mediaUrl, pageHeaders(pageUrl))
        }
        return if (probed in 1..86400) probed else pageSec
    }

    /** 媒体播放列表把 #EXTINF 逐段加起来；master 播放列表（只有变体地址）算不出总时长，返回 0 */
    private suspend fun hlsDurationSec(mediaUrl: String, pageUrl: String): Int {
        val text = runCatching { ExtractHttp.getText(mediaUrl, pageHeaders(pageUrl)) }.getOrNull().orEmpty()
        if (text.isBlank() || text.contains("#EXT-X-STREAM-INF")) return 0
        var total = 0.0
        for (m in Regex("""#EXTINF:\s*(\d+(?:\.\d+)?)""").findAll(text)) {
            total += m.groupValues[1].toDoubleOrNull() ?: 0.0
        }
        val sec = total.toInt()
        return if (sec in 1..86400) sec else 0
    }

    /** 支持 ISO8601（PT1H2M3S）、mm:ss / hh:mm:ss、纯秒数、毫秒数 */
    internal fun parseDurationValue(raw: String, millisKey: Boolean = false): Int {
        val v = raw.trim()
        if (v.isBlank()) return 0
        if (v.startsWith("PT", true) || v.startsWith("P", true)) {
            val re = Regex("(?i)^P(?:T)?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+(?:\\.\\d+)?)S)?$")
            val m = re.find(v) ?: return 0
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val s = m.groupValues[3].toDoubleOrNull() ?: 0.0
            val total = (h * 3600 + min * 60 + s).toInt()
            return if (total in 1..86400) total else 0
        }
        if (v.contains(':')) {
            val parts = v.split(':').mapNotNull { it.trim().toDoubleOrNull() }
            if (parts.size !in 2..3) return 0
            val total = if (parts.size == 3) {
                (parts[0] * 3600 + parts[1] * 60 + parts[2]).toInt()
            } else {
                (parts[0] * 60 + parts[1]).toInt()
            }
            return if (total in 1..86400) total else 0
        }
        val num = v.toDoubleOrNull() ?: return 0
        val sec = when {
            // 字段名自带单位：Ms / Millis 一律毫秒
            millisKey -> (num / 1000.0).toInt()
            // 超过一天的「秒」只可能是毫秒
            num > 86400 -> (num / 1000.0).toInt()
            // 整千且 ≥ 1000：按毫秒（短视频页面里写 8000 表示 8 秒最常见；正好 1000/2000 秒的长视频极少见）
            num >= 1000 && num % 1000.0 == 0.0 -> (num / 1000.0).toInt()
            else -> num.toInt()
        }
        return if (sec in 1..86400) sec else 0
    }

    // ------------------------------------------------------------------ 无后缀候选的确认

    /** 发一次 Range 请求，按 Content-Type 和文件头判断是不是媒体，返回 m3u8 / mp4 / flv 或 null */
    private suspend fun probeContainer(url: String, referer: String): String? =
        suspendCancellableCoroutine { cont ->
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", ExtractHttp.BROWSER_UA)
                .header("Referer", referer)
                .header("Range", "bytes=0-31")
                .get()
                .build()
            val call = ExtractHttp.client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = response.use { r ->
                        if (r.code !in 200..299) {
                            null
                        } else {
                            val type = r.header("Content-Type").orEmpty().lowercase()
                            val head = runCatching {
                                val stream = r.body?.byteStream()
                                val buf = ByteArray(32)
                                val n = stream?.read(buf) ?: -1
                                if (n > 0) buf.copyOf(n) else ByteArray(0)
                            }.getOrDefault(ByteArray(0))
                            classify(type, head)
                        }
                    }
                    if (cont.isActive) cont.resume(result)
                }
            })
        }

    private fun classify(contentType: String, head: ByteArray): String? {
        val text = String(head, Charsets.US_ASCII)
        if (text.trimStart().startsWith("#EXTM3U") || contentType.contains("mpegurl")) return "m3u8"
        if (text.startsWith("FLV") || contentType.contains("flv")) return "flv"
        if (head.size >= 8 && text.substring(4, 8) == "ftyp") return "mp4"
        if (head.isNotEmpty() && head[0] == 0x47.toByte()) return "mp4"
        if (head.size >= 2 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte()) return "mp4"
        if (contentType.startsWith("video/")) return "mp4"
        return null
    }

    private suspend fun verifyCandidates(urls: List<String>, referer: String): Pair<String, String>? {
        for (u in urls) {
            val container = runCatching { probeContainer(u, referer) }.getOrNull() ?: continue
            if (container != null) return u to container
        }
        return null
    }
}

/*
 * ================= 实测记录（2026-12-05，本机 curl -m 10 + 浏览器 UA，并用 JVM 测试 main 跑通 resolve/fetchInfo/fetchPlay） =================
 *
 * 直链模式
 * 1. https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
 *    -> id=26d0eea341 mode=direct container=m3u8 title=[x36xhzz.m3u8] owner=test-streams.mux.dev
 *    -> 带 Referer=自身 + 浏览器 UA 请求：HTTP 206 audio/mpegurl（master playlist，752B）
 * 2. https://www.w3schools.com/html/mov_bbb.mp4
 *    -> mode=direct container=mp4 title=[mov_bbb.mp4]；请求结果 HTTP 206 video/mp4，content-range 0-31/788493
 *
 * 网页嗅探模式（页面地址 -> 嗅探出的媒体地址）
 * 3. https://www.nasa.gov/（og:video + JSON-LD contentUrl）
 *    -> title=[NASA] cover=https://www.nasa.gov/wp-content/uploads/2018/07/174116main_2006_01777_highres.jpg
 *    -> media=https://www.nasa.gov/wp-content/uploads/2026/12/space-beauty-shot-2-16-9-4k.mp4 container=mp4
 *    -> 带 Referer=页面地址请求：HTTP 206 application/octet-stream，0-31/51178727
 * 4. https://videojs.github.io/videojs-contrib-hls/（协议相对 <source src="//...">）
 *    -> title=[VideoJS HLS] media=https://d2zihajmogu5jn.cloudfront.net/bipbop-advanced/bipbop_16x9_variant.m3u8 container=m3u8
 *    -> HTTP 206 audio/mpegurl 3295B；页内 https://example.com/index.m3u8 文档示例被占位域名黑名单跳过
 * 5. https://www.w3schools.com/html/html5_video.asp（相对路径 <source src="mov_bbb.mp4">）
 *    -> title=[HTML Video]（meta 写成 <meta name="title" property="og:title">，property / name 都读）
 *    -> media 解析成绝对地址 https://www.w3schools.com/html/mov_bbb.mp4 container=mp4，HTTP 206 video/mp4
 * 6. https://www.runoob.com/try/try.php?filename=tryhtml5_video（内联 JSON 转义 src=\"https:\/\/...\"）
 *    -> title=[菜鸟教程在线编辑器] media=https://static2.char123.com/videos/movie.mp4 container=mp4，HTTP 206 video/mp4 318465B
 * 7. https://tv.cctv.com/ -> 页面 200 但没有可下载的媒体地址，抛
 *    ExtractException("这个网页里没找到能直接下载的视频地址，可能需要登录或用了加密播放")（预期行为）
 *
 * 本机起 python HTTP 服务（http://<本机IP>:18773）补测的两条边界路径
 * 8. /noext.html：<source src="/media/noext"> 无后缀 -> 没有「看起来像媒体」的候选 -> 对候选发 Range: bytes=0-31，
 *    按 Content-Type + 文件头（ftyp）判定 -> container=mp4，direct=http://<IP>:18773/media/noext
 * 9. /embed.html：<source src="/player?url=http://<IP>:18773/real.m3u8"> -> unwrapEmbedded 取出内嵌的真实地址，
 *    container=m3u8，direct=http://<IP>:18773/real.m3u8
 *
 * 已知限制
 * - 只解析页面 HTML 里直接出现的地址：加密播放、需要登录、DRM、地址靠接口下发且不带后缀又非媒体响应的站点解析不出来，
 *   会抛上面那句中文提示。
 * - 嗅探命中的是按优先级排序后的第一条（档位优先，档内 m3u8 > mp4 > flv），可能是页面里的预览或广告片段。
 * - 占位域名（example.com / localhost / 127.0.0.1 等）会被跳过，本机 127.0.0.1 的网页嗅探不生效；直链模式不受影响。
 * - 时长只在 JSON-LD / 内联 JSON 的 duration 字段或 duration= 属性里能解析出来时才填，否则填 0；直链模式恒为 0。
 * - 直链模式不知道来源页面，Referer 填媒体地址自身（实测 mux / w3schools 均 206）；站点若强制要求来源页面 Referer，
 *   需要改用网页嗅探模式粘贴页面地址。
 */
