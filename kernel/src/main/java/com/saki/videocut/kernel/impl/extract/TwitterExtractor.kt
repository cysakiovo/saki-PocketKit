package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * X（Twitter）解析器，走 syndication 接口，不需要登录、不需要 JS 签名。
 *
 * 【未实测（沙箱无出口）】本机 curl 访问 cdn.syndication.twimg.com 全部超时 / TLS 握手失败，
 * 请求配方照 作者调研笔记与 yt-dlp
 * （commit 6f132dc1cedc22e6349cfb42442b727f3f9a3148）的 twitter.py 移植。
 * 唯一本地验证过的是 token 算法：jsNumberToString 移植后 4 组已知值全部命中
 * （1349129669258448897→39qeyy97t9x、20→6dq1a2xwd93、1234567890123456789→2zqic77uqyk、
 * 1750000000000000000→48psc4zagul）。
 *
 * 请求配方：
 *   GET https://cdn.syndication.twimg.com/tweet-result?id=<twid>&token=<token>
 *   头：只有 User-Agent: Googlebot
 *   token = ((twid / 1e15) * Math.PI).toString(36) 去掉所有 0 和小数点
 *   响应根对象就是 status 本身：mediaDetails[].video_info.variants[]（url / bitrate / content_type）、
 *   video_info.duration_millis、media_url_https（封面）、user.name / screen_name、text / full_text；
 *   引用推文的媒体在 quoted_tweet.mediaDetails[]。
 *
 * 流的取舍：优先 mp4 直链（按 URL 里的 /宽x高/ 分档，同档取 bitrate 最大）；没有 mp4 时用 m3u8。
 *
 * 已知限制：syndication 字段不全；私密 / 年龄限制 / 受保护账号需要登录（拿不到就抛中文提示）。
 *
 * 多视频：一条推文里每个带 video_info.variants 的 mediaDetails 条目各生成一个分P
 * （先本推文 mediaDetails，再 quoted_tweet.mediaDetails），part 为「视频 1」「视频 2」…，
 * key 为该条目在合并列表里的下标（十进制字符串），fetchPlay 按 key 取对应 media 的 variants；
 * key 为空 / 非法 / 越界时回落到第一个视频。
 */
object TwitterExtractor : Extractor {

    override val platform = Platform.TWITTER

    private const val SYNDICATION_API = "https://cdn.syndication.twimg.com/tweet-result"
    private const val GOOGLEBOT = "Googlebot"
    private const val PAGE_PREFIX = "https://x.com/i/status/"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz.-"
    private const val NO_VIDEO = "这条推文里没有视频（只有图片或纯文字），暂时没法下载"

    private val STATUS_RE = Regex("(?:(?:i/web|[^/]+)/status|statuses)/(\\d+)")
    private val CARD_RE = Regex("i/(?:cards/tfw/v1|videos(?:/tweet)?)/(\\d+)")
    private val RES_RE = Regex("/(\\d+)x(\\d+)/")
    private val URL_IN_TEXT_RE = Regex("https?://\\S+")
    private val WS_RE = Regex("\\s+")

    private val apiHeaders: Map<String, String> = mapOf("User-Agent" to GOOGLEBOT)

    /** 拉 twimg 视频 / 图片直链用的请求头 */
    private val mediaHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Referer" to "https://x.com/"
    )

    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (!ExtractHttp.hostMatches(url, "x.com", "twitter.com", "t.co")) return false
        return ExtractHttp.hostMatches(url, "t.co") || parseId(url) != null
    }

    override suspend fun resolve(text: String): SourceRef = guard {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没有找到 X（Twitter）链接")
        if (ExtractHttp.hostMatches(url, "t.co") || parseId(url) == null) {
            url = runCatching { ExtractHttp.expand(url, mediaHeaders) }.getOrDefault(url)
        }
        val id = parseId(url)
            ?: throw ExtractException("没有从链接里识别出推文 ID，请粘贴具体的推文链接")
        SourceRef(
            platform = platform,
            id = id,
            rawInput = text,
            url = PAGE_PREFIX + id,
            extra = mapOf("twid" to id)
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = guard {
        buildInfo(ref, status(ref.id))
    }

    /**
     * 纯函数（不联网）：推文里每个带 video_info.variants 的 mediaDetails 条目各生成一个分P。
     * 顺序：先本推文 mediaDetails，再 quoted_tweet.mediaDetails。
     */
    internal fun buildInfo(ref: SourceRef, status: JsonObject): VideoInfo {
        val videos = videoEntries(status)
        if (videos.isEmpty()) throw ExtractException(NO_VIDEO)
        val user = status.obj("user")
        val pages = videos.mapIndexed { i, entry ->
            VideoPage(
                cid = 0L,
                page = i + 1,
                part = "视频 " + (i + 1),
                durationSec = durationSecOf(entry.second),
                key = entry.first.toString()
            )
        }
        val cover = videos.firstNotNullOfOrNull { it.second.str("media_url_https") }
            ?.let { "$it?name=orig" }.orEmpty()
        return VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = cleanTitle(status.str("full_text") ?: status.str("text").orEmpty()),
            coverUrl = cover,
            durationSec = pages.sumOf { it.durationSec },
            ownerName = user.str("name") ?: user.str("screen_name").orEmpty(),
            pages = pages,
            platform = platform,
            sourceId = ref.id,
            sourceUrl = PAGE_PREFIX + ref.id,
            headers = mediaHeaders
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult = guard {
        // status(twid) 自带 5 分钟缓存，同一条推文的多个分P不会重复请求接口
        buildPlay(status(ref.id), page.key, quality)
    }

    /**
     * 纯函数（不联网）：按分P key（在合并 mediaDetails 列表里的下标）挑视频并构造清晰度档位。
     * key 为空 / 非法 / 越界 / 指向非视频条目时回落到第一个视频。
     */
    internal fun buildPlay(status: JsonObject, key: String?, quality: Int): PlayResult {
        val video = pickVideo(status, key) ?: throw ExtractException(NO_VIDEO)
        val info = video.obj("video_info")
            ?: throw ExtractException("这条推文里的视频信息不完整，暂时没法下载")
        val variants = info.arr("variants").objects().mapNotNull { v -> v.str("url")?.let { v } }
        if (variants.isEmpty()) {
            throw ExtractException("X（Twitter）没有返回可用的视频流，这条推文可能需要登录才能看")
        }

        // 同分辨率只留 bitrate 最大的一条
        val byQn = linkedMapOf<Int, JsonObject>()
        for (v in variants) {
            val url = v.str("url") ?: continue
            if (url.contains(".m3u8") || v.str("content_type").orEmpty().contains("mpegURL")) continue
            val qn = RES_RE.find(url)?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
            val old = byQn[qn]
            if (old == null || (v.long("bitrate") ?: 0L) > (old.long("bitrate") ?: 0L)) byQn[qn] = v
        }

        val streams = mutableListOf<MediaStream>()
        for ((qn, v) in byQn.entries.sortedByDescending { it.key }) {
            val url = v.str("url") ?: continue
            streams += MediaStream(
                qualityId = qn,
                label = if (qn > 0) "${qn}p" else "默认",
                directUrl = url,
                container = "mp4",
                headers = mediaHeaders,
                videoBandwidth = v.long("bitrate") ?: 0L
            )
        }
        if (streams.isEmpty()) {
            val hls = variants.firstOrNull { it.str("url")?.contains(".m3u8") == true }
            if (hls != null) {
                streams += MediaStream(
                    qualityId = 0,
                    label = "HLS",
                    directUrl = hls.str("url"),
                    container = "m3u8",
                    headers = mediaHeaders
                )
            }
        }
        if (streams.isEmpty()) {
            throw ExtractException("X（Twitter）没有返回可用的视频流，这条推文可能需要登录才能看")
        }

        val current = if (quality > 0 && streams.any { it.qualityId == quality }) quality else streams.first().qualityId
        return PlayResult(
            currentQuality = current,
            qualityOptions = streams.map { QualityOption(qn = it.qualityId, label = it.label, needLogin = false) },
            streams = streams
        )
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun status(twid: String): JsonObject {
        val hit = cache[twid]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) return hit.second
        val url = "$SYNDICATION_API?id=$twid&token=${tokenFor(twid)}"
        val json = try {
            ExtractHttp.getJson(url, apiHeaders)
        } catch (e: ExtractException) {
            throw ExtractException("X（Twitter）接口没有返回 JSON，可能被风控拦截或这条推文不可见")
        }
        if (!json.has("text") && !json.has("full_text") && !json.has("mediaDetails")) {
            throw ExtractException("X（Twitter）没有返回这条推文的内容，可能是私密账号、已删除或需要登录")
        }
        cache[twid] = System.currentTimeMillis() to json
        return json
    }

    /** 合并列表：本推文 mediaDetails + quoted_tweet.mediaDetails（顺序即下标） */
    private fun mergedMedia(status: JsonObject): List<JsonObject> =
        status.arr("mediaDetails").objects() + status.obj("quoted_tweet").arr("mediaDetails").objects()

    private fun hasVariants(media: JsonObject): Boolean =
        (media.obj("video_info")?.arr("variants")?.size() ?: 0) > 0

    /** 所有带 variants 的条目：(在合并列表中的下标, media)，按顺序 */
    internal fun videoEntries(status: JsonObject): List<Pair<Int, JsonObject>> =
        mergedMedia(status).mapIndexedNotNull { index, media ->
            if (hasVariants(media)) index to media else null
        }

    /** key = 在合并列表中的下标；空 / 非法 / 越界 / 非视频条目 → 第一个视频 */
    private fun pickVideo(status: JsonObject, key: String?): JsonObject? {
        val videos = videoEntries(status)
        if (videos.isEmpty()) return null
        val index = key?.trim()?.toIntOrNull()
        val hit = if (index != null) videos.firstOrNull { it.first == index } else null
        return (hit ?: videos.first()).second
    }

    private fun durationSecOf(media: JsonObject): Int =
        media.obj("video_info")?.int("duration_millis")?.let { it / 1000 } ?: 0

    private fun cleanTitle(text: String): String {
        val cleaned = WS_RE.replace(URL_IN_TEXT_RE.replace(text, ""), " ").trim()
        if (cleaned.isEmpty()) return "X 视频"
        return if (cleaned.length <= 80) cleaned else cleaned.take(80) + "…"
    }

    private fun parseId(url: String): String? {
        STATUS_RE.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        CARD_RE.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        return null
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
        is java.net.SocketTimeoutException -> "连接 X（Twitter）超时，请检查网络（部分地区需要代理）"
        is java.net.UnknownHostException -> "无法解析 X（Twitter）域名，请检查网络（部分地区需要代理）"
        is javax.net.ssl.SSLException -> "与 X（Twitter）建立安全连接失败，请检查网络或代理"
        is java.io.IOException -> "访问 X（Twitter）时网络出错，请稍后重试"
        else -> "X（Twitter）解析失败（${e.javaClass.simpleName}）"
    }

    // ------------------------------------------------------------------ token 算法

    /** token = ((twid / 1e15) * Math.PI).toString(36) 去掉所有 0 和小数点 */
    private fun tokenFor(twid: String): String {
        val id = twid.toLongOrNull() ?: throw ExtractException("推文 ID 不合法：$twid")
        val value = id.toDouble() / 1e15 * Math.PI
        return jsNumberToString(value, 36).replace("0", "").replace(".", "")
    }

    /**
     * yt-dlp jsinterp.py js_number_to_string 的 Kotlin 移植（只用到 radix = 36）。
     * 4 组已知值已在本地编译验证通过。
     */
    private fun jsNumberToString(value: Double, radix: Int = 36): String {
        if (value.isNaN()) return "NaN"
        if (value == 0.0) return "0"
        if (value == Double.POSITIVE_INFINITY) return "Infinity"
        if (value == Double.NEGATIVE_INFINITY) return "-Infinity"

        val digits = ArrayDeque<Int>() // 0..35 数字；-1 负号；-2 小数点
        val negative = value < 0
        val abs = kotlin.math.abs(value)
        var fraction = abs - kotlin.math.floor(abs)
        var integer = kotlin.math.floor(abs)
        var delta = maxOf(Math.nextUp(0.0), Math.ulp(abs) / 2.0)

        if (fraction >= delta) {
            digits.addLast(-2)
            while (fraction >= delta) {
                delta *= radix
                val product = fraction * radix
                val digit = kotlin.math.floor(product)
                fraction = product - digit
                val d = digit.toInt()
                digits.addLast(d)
                val needsRounding = fraction > 0.5 || (fraction == 0.5 && (d and 1) == 1)
                if (needsRounding && fraction + delta > 1) {
                    var index = digits.size - 1
                    while (index >= 1) {
                        if (digits[index] + 1 < radix) {
                            digits[index] = digits[index] + 1
                            break
                        }
                        digits.removeAt(index)
                        index--
                    }
                    if (index < 1) integer += 1
                    break
                }
            }
        }

        var n = integer.toLong()
        digits.addFirst((n % radix).toInt())
        n /= radix
        while (n > 0) {
            digits.addFirst((n % radix).toInt())
            n /= radix
        }
        if (negative) digits.addFirst(-1)

        return digits.joinToString("") { ALPHABET[if (it < 0) it + 38 else it].toString() }
    }

    // ------------------------------------------------------------------ JSON 小工具（只在本文件用）

    private fun JsonElement?.asObj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject?.obj(name: String): JsonObject? = this?.get(name).asObj()
    private fun JsonObject?.arr(name: String): JsonArray? =
        this?.get(name)?.takeIf { it.isJsonArray }?.asJsonArray
    private fun JsonObject?.str(name: String): String? =
        this?.get(name)?.takeIf { !it.isJsonNull }
            ?.let { runCatching { it.asString }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
    private fun JsonObject?.num(name: String): Double? =
        this?.get(name)?.takeIf { !it.isJsonNull }
            ?.let { runCatching { it.asString.trim().toDoubleOrNull() }.getOrNull() }
    private fun JsonObject?.int(name: String): Int? = this.num(name)?.toInt()
    private fun JsonObject?.long(name: String): Long? = this.num(name)?.toLong()
    private fun JsonArray?.objects(): List<JsonObject> = this?.mapNotNull { it.asObj() }.orEmpty()
}
