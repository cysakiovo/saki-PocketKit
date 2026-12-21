package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * Facebook 解析器（尽力而为，笔记结论是「不建议做」）。
 *
 * 【未实测（沙箱无出口）】本机 curl 访问 www.facebook.com 全部超时 / TLS 握手失败，
 * 下面的配方照 作者调研笔记与 yt-dlp
 * （commit 6f132dc1cedc22e6349cfb42442b727f3f9a3148）的 facebook.py 移植，字段路径没有任何实测验证。
 *
 * 请求配方：
 *   1. 链接形态：watch/?v=<id>、/videos/<id>、/reel/<id>、/share/v/<id>、
 *      video/embed/?video_id=<id>、plugins/video.php?href=<视频页>；短链 fb.watch 先 expand()
 *   2. GET 页面 HTML（浏览器 UA），在 bigPipe.onPageletArrive(...) / relay prefetched data 的 JSON 里
 *      手工扫描这些键的字符串值（处理 \" \/ \uXXXX 转义与 &quot; HTML 实体）：
 *        HD：playable_url_quality_hd → browser_native_hd_url
 *        SD：playable_url → browser_native_sd_url
 *        DASH：playable_url_dash（App 不支持 DASH，只用来判断「只有 DASH」）
 *      三个候选页面依次尝试：原页面 → /video/embed/?video_id= → /plugins/video.php?href=
 *   3. 标题 / 封面用 og:title / og:image 与 <title> 兜底；时长尝试 playable_duration_in_ms /
 *      duration_in_ms / video_duration（字段名与单位都未验证，拿不到就填 0）
 *
 * 已知限制：Facebook 对未登录用户有强登录墙，页面结构变动频繁；本实现拿不到流时
 * 一律抛中文提示「Facebook 视频需要登录才能观看，或页面结构已变化」，不会把英文异常甩给用户。
 */
object FacebookExtractor : Extractor {

    override val platform = Platform.FACEBOOK

    private const val WATCH_PREFIX = "https://www.facebook.com/watch/?v="
    private const val REFERER = "https://www.facebook.com/"
    private const val BLOCKED = "Facebook 视频需要登录才能观看，或页面结构已变化，App 暂不支持解析"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val pageHeaders: Map<String, String> =
        ExtractHttp.headers(referer = REFERER, ua = ExtractHttp.BROWSER_UA)

    /** 拉封面与视频直链要带的请求头 */
    private val mediaHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Referer" to REFERER
    )

    private val cache = ConcurrentHashMap<String, Pair<Long, PageData>>()

    private class PageData(val html: String, val hd: String?, val sd: String?, val dash: String?)

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (!ExtractHttp.hostMatches(url, "facebook.com", "fb.watch", "fb.com")) return false
        return parseId(url) != null || ExtractHttp.hostMatches(url, "fb.watch")
    }

    override suspend fun resolve(text: String): SourceRef = guard {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没有找到 Facebook 链接")
        var id = parseId(url)
        if (id == null) {
            val expanded = runCatching { ExtractHttp.expand(url, pageHeaders) }.getOrDefault(url)
            if (expanded != url) {
                url = expanded
                id = parseId(url)
            }
        }
        val videoId = id
            ?: throw ExtractException("没有从链接里识别出 Facebook 视频 ID，请粘贴具体的视频 / Reels 链接")
        SourceRef(
            platform = platform,
            id = videoId,
            rawInput = text,
            url = WATCH_PREFIX + videoId,
            extra = mapOf("videoId" to videoId, "pageUrl" to url)
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = guard {
        val data = pageData(ref)
        if (data.hd == null && data.sd == null) throw ExtractException(BLOCKED)
        val html = data.html
        val duration = durationOf(html)
        val title = metaContent(html, "og:title") ?: titleTag(html) ?: "Facebook 视频"
        VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = cleanTitle(title),
            coverUrl = metaContent(html, "og:image").orEmpty(),
            durationSec = duration,
            ownerName = findJsonString(html.replace("&quot;", "\""), "owner_name").orEmpty(),
            pages = listOf(VideoPage(cid = 0L, page = 1, part = "正片", durationSec = duration, key = ref.id)),
            platform = platform,
            sourceId = ref.id,
            sourceUrl = ref.url.ifBlank { WATCH_PREFIX + ref.id },
            headers = mediaHeaders
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult = guard {
        val data = pageData(ref)
        val streams = mutableListOf<MediaStream>()

        fun add(qn: Int, label: String, url: String?) {
            if (url.isNullOrBlank()) return
            streams += MediaStream(
                qualityId = qn,
                label = label,
                directUrl = url,
                container = if (url.contains(".m3u8")) "m3u8" else "mp4",
                headers = mediaHeaders
            )
        }

        add(2, "高清（HD）", data.hd)
        add(1, "标清（SD）", data.sd)
        if (streams.isEmpty()) {
            if (data.dash != null) throw ExtractException("这个 Facebook 视频只提供 DASH 分离流，App 暂不支持")
            throw ExtractException(BLOCKED)
        }
        val top = streams.maxOf { it.qualityId }
        PlayResult(
            currentQuality = if (quality > 0 && streams.any { it.qualityId == quality }) quality else top,
            qualityOptions = streams.map { QualityOption(qn = it.qualityId, label = it.label, needLogin = false) },
            streams = streams
        )
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun pageData(ref: SourceRef): PageData {
        val hit = cache[ref.id]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) return hit.second
        val pageUrl = ref.url.ifBlank { WATCH_PREFIX + ref.id }
        val candidates = listOf(
            pageUrl,
            "https://www.facebook.com/video/embed/?video_id=" + ref.id,
            "https://www.facebook.com/plugins/video.php?href=" + encode(pageUrl)
        )
        var lastHtml = ""
        var found: PageData? = null
        for (candidate in candidates) {
            val html = runCatching { ExtractHttp.getText(candidate, pageHeaders) }.getOrNull() ?: continue
            lastHtml = html
            val text = html.replace("&quot;", "\"")
            val hd = findJsonString(text, "playable_url_quality_hd") ?: findJsonString(text, "browser_native_hd_url")
            val sd = findJsonString(text, "playable_url") ?: findJsonString(text, "browser_native_sd_url")
            if (hd != null || sd != null) {
                found = PageData(html, hd, sd, findJsonString(text, "playable_url_dash"))
                break
            }
        }
        val result = found ?: PageData(lastHtml, null, null, null)
        cache[ref.id] = System.currentTimeMillis() to result
        return result
    }

    /**
     * 从 HTML 里嵌的 JSON 片段中取某个键的字符串值。
     * 要求键前是引号、键后紧跟「引号 + 冒号」，避免 playable_url 误匹配 playable_url_dash。
     */
    private fun findJsonString(text: String, key: String): String? {
        var idx = text.indexOf(key)
        while (idx >= 0) {
            val before = if (idx > 0) text[idx - 1] else ' '
            var i = idx + key.length
            if (before == '"' && i < text.length && text[i] == '"') {
                i++
                while (i < text.length && text[i].isWhitespace()) i++
                if (i < text.length && text[i] == ':') {
                    i++
                    while (i < text.length && text[i].isWhitespace()) i++
                    if (i < text.length && text[i] == '"') {
                        val value = readJsonString(text, i + 1)
                        if (!value.isNullOrBlank()) return unescapeHtml(value)
                    }
                }
            }
            idx = text.indexOf(key, idx + key.length)
        }
        return null
    }

    /** 从 start 起读一个 JSON 字符串，处理 \" \/ \\ \uXXXX 转义；没闭合返回 null */
    private fun readJsonString(text: String, start: Int): String? {
        val sb = StringBuilder()
        var i = start
        while (i < text.length) {
            val c = text[i]
            if (c == '"') return sb.toString()
            if (c == '\\' && i + 1 < text.length) {
                when (val next = text[i + 1]) {
                    'u' -> {
                        val hex = text.substring(i + 2, minOf(i + 6, text.length))
                        val code = if (hex.length == 4) hex.toIntOrNull(16) else null
                        if (code != null) {
                            sb.append(code.toChar())
                            i += 6
                        } else {
                            sb.append(next)
                            i += 2
                        }
                    }
                    else -> {
                        sb.append(next)
                        i += 2
                    }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return null
    }

    private fun findNumberAfter(text: String, key: String): Long? {
        var idx = text.indexOf(key)
        while (idx >= 0) {
            var i = idx + key.length
            var skipped = 0
            while (i < text.length && !text[i].isDigit() && skipped < 12) {
                i++
                skipped++
            }
            if (i < text.length && text[i].isDigit()) {
                var end = i
                while (end < text.length && text[end].isDigit()) end++
                return text.substring(i, end).toLongOrNull()
            }
            idx = text.indexOf(key, idx + key.length)
        }
        return null
    }

    private fun durationOf(html: String): Int {
        val ms = findNumberAfter(html, "playable_duration_in_ms") ?: findNumberAfter(html, "duration_in_ms")
        if (ms != null) return (ms / 1000L).toInt()
        val sec = findNumberAfter(html, "video_duration")
        return sec?.toInt() ?: 0
    }

    private fun metaContent(html: String, prop: String): String? {
        val idx = html.indexOf("property=\"$prop\"")
        if (idx < 0) return null
        val tagStart = html.lastIndexOf('<', idx)
        val tagEnd = html.indexOf('>', idx)
        if (tagEnd < 0) return null
        val tag = html.substring(maxOf(0, tagStart), tagEnd)
        val c = tag.indexOf("content=\"")
        if (c < 0) return null
        val start = c + 9
        val end = tag.indexOf('"', start)
        if (end < 0) return null
        return unescapeHtml(tag.substring(start, end)).trim().takeIf { it.isNotEmpty() }
    }

    private fun titleTag(html: String): String? {
        val start = html.indexOf("<title")
        if (start < 0) return null
        val open = html.indexOf('>', start)
        if (open < 0) return null
        val end = html.indexOf("</title>", open)
        if (end < 0) return null
        return unescapeHtml(html.substring(open + 1, end)).trim().takeIf { it.isNotEmpty() }
    }

    private fun unescapeHtml(text: String): String =
        text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private fun parseId(url: String): String? {
        val digits = { s: String? -> s?.takeIf { it.isNotBlank() && it.all { ch -> ch.isDigit() } } }
        digits(ExtractHttp.queryParam(url, "v"))?.let { return it }
        digits(ExtractHttp.queryParam(url, "video_id"))?.let { return it }
        val href = ExtractHttp.queryParam(url, "href")
        if (!href.isNullOrBlank()) {
            val decoded = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
            if (decoded != url) return parseId(decoded)
        }
        val path = runCatching { java.net.URI(url).path.orEmpty() }.getOrDefault("")
        val segments = path.split('/').filter { it.isNotBlank() }
        for (i in segments.indices) {
            val seg = segments[i]
            val isVideoSegment = seg == "videos" || seg == "reel" || seg == "video" ||
                seg == "watch" || seg == "v"
            if (!isVideoSegment) continue
            val next = segments.getOrNull(i + 1) ?: continue
            digits(next)?.let { return it }
        }
        return null
    }

    private fun encode(url: String): String =
        runCatching { URLEncoder.encode(url, "UTF-8") }.getOrDefault(url)

    private fun cleanTitle(title: String?): String {
        val text = title?.replace('\n', ' ')?.trim().orEmpty()
        if (text.isEmpty()) return "Facebook 视频"
        return if (text.length <= 100) text else text.take(100) + "…"
    }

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
        is java.net.SocketTimeoutException -> "连接 Facebook 超时，请检查网络后重试"
        is java.net.UnknownHostException -> "无法解析 Facebook 域名，请检查网络"
        is javax.net.ssl.SSLException -> "与 Facebook 建立安全连接失败，请检查网络"
        is java.io.IOException -> "访问 Facebook 时网络出错，请稍后重试"
        else -> "Facebook 解析失败（${e.javaClass.simpleName}）"
    }
}
