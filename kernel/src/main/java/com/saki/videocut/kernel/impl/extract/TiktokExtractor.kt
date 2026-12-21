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
 * TikTok 解析器：直接读视频页 HTML 里的 __UNIVERSAL_DATA_FOR_REHYDRATION__，不需要 msToken / X-Bogus。
 *
 * 【未实测（沙箱无出口）】本机 curl 访问 www.tiktok.com 全部超时 / TLS 握手失败，
 * 下面的配方照 作者调研笔记与 yt-dlp
 * （commit 6f132dc1cedc22e6349cfb42442b727f3f9a3148）的 tiktok.py 移植，字段路径没有任何实测验证。
 *
 * 请求配方：
 *   1. 短链（vm.tiktok.com / vt.tiktok.com / www.tiktok.com/t/xxx）先 ExtractHttp.expand() 展开
 *   2. GET https://www.tiktok.com/@<user 或 _>/video/<id>（普通浏览器 UA）
 *   3. 正则取 <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__"> 的 JSON
 *   4. 路径 __DEFAULT_SCOPE__.webapp["video-detail"]（statusCode + itemInfo.itemStruct）
 *      旧结构兜底：SIGI_STATE / sigi-persisted-data 里的 ItemModule.<id>.itemStruct 或 itemStruct
 *   字段：desc / author.nickname / author.uniqueId / video.cover / video.duration（秒）/
 *        video.playAddr / video.downloadAddr（或 download.download.url）/ video.is_bytevc1
 *
 * statusCode：10216 私密帖；10222 私密账号（需登录）；10204 IP 被封；其余非 0 一律给中文提示。
 *
 * 流的取舍：保守起见只给一条流 —— playAddr 作 directUrl、downloadAddr 作备用直链。
 * video.bitrate / bitrateInfo 的多码率变体字段名笔记里明确「未验证」，这里不猜，避免拿到错字段。
 * 下载头（未验证）：Referer: https://www.tiktok.com/ + 同一个浏览器 UA。
 */
object TiktokExtractor : Extractor {

    override val platform = Platform.TIKTOK

    private const val PAGE_PREFIX = "https://www.tiktok.com/@"
    private const val REFERER = "https://www.tiktok.com/"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val VIDEO_RE =
        Regex("https?://(?:www\\.)?tiktokv?\\.com/(?:embed|(?:share|@([\\w.-]+)?)/video)/(\\d+)")
    private val SCRIPT_RE = Regex(
        "<script[^>]+\\bid=\"__UNIVERSAL_DATA_FOR_REHYDRATION__\"[^>]*>(.*?)</script>",
        RegexOption.DOT_MATCHES_ALL
    )
    private val LEGACY_SCRIPT_RE = Regex(
        "<script[^>]+\\bid=\"(?:SIGI_STATE|sigi-persisted-data)\"[^>]*>(.*?)</script>",
        RegexOption.DOT_MATCHES_ALL
    )

    private val pageHeaders: Map<String, String> = ExtractHttp.headers(referer = REFERER, ua = ExtractHttp.BROWSER_UA)

    /** 拉 playAddr / downloadAddr / 封面要带的请求头（未验证是否必需） */
    private val mediaHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Referer" to REFERER
    )

    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (!ExtractHttp.hostMatches(url, "tiktok.com")) return false
        return VIDEO_RE.containsMatchIn(url) || isShortLink(url)
    }

    override suspend fun resolve(text: String): SourceRef = guard {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没有找到 TikTok 链接")
        var match = VIDEO_RE.find(url)
        if (match == null) {
            url = runCatching { ExtractHttp.expand(url, pageHeaders) }.getOrDefault(url)
            match = VIDEO_RE.find(url)
        }
        val found = match ?: throw ExtractException("没有从链接里识别出 TikTok 视频 ID，请粘贴具体的视频链接")
        val user = found.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "_"
        val videoId = found.groupValues[2]
        SourceRef(
            platform = platform,
            id = videoId,
            rawInput = text,
            url = PAGE_PREFIX + user + "/video/" + videoId,
            extra = mapOf("videoId" to videoId, "user" to user)
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = guard {
        val item = item(ref)
        val video = item.obj("video")
        val author = item.obj("author")
        val duration = video?.int("duration") ?: 0
        val cover = urlOf(video?.get("cover"))
            ?: urlOf(video?.get("originCover"))
            ?: urlOf(video?.get("dynamicCover"))
            ?: ""
        VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = cleanTitle(item.str("desc")),
            coverUrl = cover,
            durationSec = duration,
            ownerName = author.str("nickname") ?: author.str("uniqueId").orEmpty(),
            pages = listOf(VideoPage(cid = 0L, page = 1, part = "正片", durationSec = duration, key = ref.id)),
            platform = platform,
            sourceId = ref.id,
            sourceUrl = ref.url.ifBlank { PAGE_PREFIX + "_/video/" + ref.id },
            headers = mediaHeaders
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult = guard {
        val item = item(ref)
        val video = item.obj("video")
            ?: throw ExtractException("TikTok 没有返回视频信息，这个视频可能已被删除")

        val play = urlOf(video.get("playAddr"))
        val download = urlOf(video.get("downloadAddr"))
            ?: urlOf(item.obj("download")?.obj("download")?.get("url"))
        if (play == null && download == null) {
            throw ExtractException("TikTok 没有返回可用的视频流，这个视频可能需要登录或已被删除")
        }

        val height = video.int("height") ?: 0
        val qn = if (height > 0) height else 1
        val codec = if (video.bool("is_bytevc1") || video.bool("is_h265")) "（HEVC）" else ""
        val label = (if (height > 0) "${height}p" else "默认") + codec
        val stream = MediaStream(
            qualityId = qn,
            label = label,
            directUrl = play ?: download,
            directBackupUrls = listOfNotNull(if (play != null) download else null),
            container = "mp4",
            headers = mediaHeaders
        )
        val streams = listOf(stream)
        PlayResult(
            currentQuality = if (quality > 0 && quality == qn) quality else qn,
            qualityOptions = listOf(QualityOption(qn = qn, label = label, needLogin = false)),
            streams = streams
        )
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun item(ref: SourceRef): JsonObject {
        val hit = cache[ref.id]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) return hit.second
        val pageUrl = ref.url.ifBlank { PAGE_PREFIX + (ref.extra["user"] ?: "_") + "/video/" + ref.id }
        val html = ExtractHttp.getText(pageUrl, pageHeaders)
        val jsonText = SCRIPT_RE.find(html)?.groupValues?.getOrNull(1)
            ?: LEGACY_SCRIPT_RE.find(html)?.groupValues?.getOrNull(1)
            ?: throw ExtractException("TikTok 页面里没有找到视频数据，可能被风控拦截或需要登录")
        val struct = extractItemStruct(ExtractHttp.parseObject(jsonText), ref.id)
        cache[ref.id] = System.currentTimeMillis() to struct
        return struct
    }

    private fun extractItemStruct(root: JsonObject, videoId: String): JsonObject {
        val scope = root.obj("__DEFAULT_SCOPE__") ?: root
        val detail = scope.obj("webapp")?.obj("video-detail")
        if (detail != null) {
            when (val code = detail.int("statusCode") ?: 0) {
                0 -> Unit
                10216 -> throw ExtractException("这个 TikTok 视频是私密帖子，无法解析")
                10222 -> throw ExtractException("这个 TikTok 账号是私密账号，需要登录才能看")
                10204 -> throw ExtractException("TikTok 拒绝了当前网络（IP 被限制），请稍后再试或更换网络")
                else -> throw ExtractException("TikTok 返回了异常状态（$code），暂时无法解析")
            }
            return detail.obj("itemInfo")?.obj("itemStruct")
                ?: throw ExtractException("TikTok 没有返回视频信息，这个视频可能已被删除")
        }
        // 旧结构：SIGI_STATE / sigi-persisted-data
        return root.obj("ItemModule")?.obj(videoId)?.obj("itemStruct")
            ?: root.obj("itemStruct")
            ?: throw ExtractException("TikTok 页面里的数据结构变了，暂时无法解析")
    }

    private fun isShortLink(url: String): Boolean {
        val host = ExtractHttp.hostOf(url)
        if (host == "vm.tiktok.com" || host == "vt.tiktok.com") return true
        val path = runCatching { java.net.URI(url).path.orEmpty() }.getOrDefault("")
        return path.startsWith("/t/")
    }

    /** TikTok 的地址字段可能是字符串、字符串数组，或 {src/url/UrlList} 对象 */
    private fun urlOf(el: JsonElement?): String? {
        if (el == null || el.isJsonNull) return null
        if (el.isJsonPrimitive) return el.asString.takeIf { it.isNotBlank() }
        if (el.isJsonArray) return el.asJsonArray.mapNotNull { urlOf(it) }.firstOrNull()
        val o = el.asJsonObject
        val list = o.arr("UrlList") ?: o.arr("url_list")
        if (list != null) return list.mapNotNull { urlOf(it) }.firstOrNull()
        return o.str("src") ?: o.str("url") ?: o.str("Url")
    }

    private fun cleanTitle(desc: String?): String {
        val text = desc?.replace('\n', ' ')?.trim().orEmpty()
        if (text.isEmpty()) return "TikTok 视频"
        return if (text.length <= 80) text else text.take(80) + "…"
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
        is java.net.SocketTimeoutException -> "连接 TikTok 超时，请检查网络后重试"
        is java.net.UnknownHostException -> "无法解析 TikTok 域名，请检查网络"
        is javax.net.ssl.SSLException -> "与 TikTok 建立安全连接失败，请检查网络"
        is java.io.IOException -> "访问 TikTok 时网络出错，请稍后重试"
        else -> "TikTok 解析失败（${e.javaClass.simpleName}）"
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
    private fun JsonObject?.bool(name: String): Boolean =
        this?.get(name)?.takeIf { !it.isJsonNull }
            ?.let { runCatching { it.asBoolean }.getOrNull() } ?: false
}
