package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Vimeo 解析器：读播放器 config 接口，不需要登录，也不需要 JS 签名。
 *
 * 【未实测（沙箱无出口）】本机 curl 访问 player.vimeo.com 全部超时 / TLS 握手失败，
 * 下面的配方照 作者调研笔记与 yt-dlp
 * （commit 6f132dc1cedc22e6349cfb42442b727f3f9a3148）的 vimeo.py 移植，字段路径没有任何实测验证。
 *
 * 请求配方：
 *   1. 链接形态：vimeo.com/<id>、player.vimeo.com/video/<id>、/channels/<x>/<id>、
 *      /groups/<x>/videos/<id>、/showcase/<x>/video/<id>、/manage/videos/<id>
 *      —— 统一取「路径里最后一个纯数字段」
 *   2. GET https://player.vimeo.com/video/<id>/config，头 Referer: https://player.vimeo.com/ + 浏览器 UA
 *      （Referer 是否必需未验证；带上了没坏处）
 *   3. 字段：video.title / video.duration（秒）/ video.thumbs / video.owner.name /
 *      files.progressive[]{url,quality,width,height,fps,bitrate}（或 request.files.progressive[]）/
 *      files.hls.cdns.<cdn>.url / files.dash.cdns.<cdn>.url
 *
 * 流的取舍：
 *   - 有 progressive（单文件 mp4）就按高度分档给 directUrl，App 直接下载；
 *   - 没有 progressive 但有 HLS，就给一条 m3u8（headers 必填，下载合并交给 App 的 HlsDownloader）；
 *   - 只有 DASH 时 App 不支持 DASH 解析，抛中文提示。
 * 限制：密码保护 / 私有 / 域名限制（config 403 或没有 files）、直播。
 */
object VimeoExtractor : Extractor {

    override val platform = Platform.VIMEO

    private const val CONFIG_PREFIX = "https://player.vimeo.com/video/"
    private const val PLAYER_REFERER = "https://player.vimeo.com/"
    private const val PAGE_PREFIX = "https://vimeo.com/"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val configHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Accept" to "*/*",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "Referer" to PLAYER_REFERER
    )

    /** 拉封面与视频直链要带的请求头（Referer 必要性未验证） */
    private val mediaHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Referer" to PLAYER_REFERER
    )

    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    private class HttpResult(val code: Int, val body: String)

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (!ExtractHttp.hostMatches(url, "vimeo.com")) return false
        return parseId(url) != null
    }

    override suspend fun resolve(text: String): SourceRef = guard {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没有找到 Vimeo 链接")
        var id = parseId(url)
        if (id == null) {
            url = runCatching { ExtractHttp.expand(url, configHeaders) }.getOrDefault(url)
            id = parseId(url)
        }
        val videoId = id ?: throw ExtractException("没有从链接里识别出 Vimeo 视频 ID，请粘贴具体的视频链接")
        SourceRef(
            platform = platform,
            id = videoId,
            rawInput = text,
            url = PAGE_PREFIX + videoId,
            extra = mapOf("videoId" to videoId)
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = guard {
        val root = config(ref)
        val video = root.obj("video") ?: throw ExtractException("Vimeo 没有返回视频信息（可能受密码保护或限制了播放域名）")
        val duration = video.int("duration") ?: 0
        VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = cleanTitle(video.str("title")),
            coverUrl = coverOf(video),
            durationSec = duration,
            ownerName = video.obj("owner")?.str("name").orEmpty(),
            pages = listOf(VideoPage(cid = 0L, page = 1, part = "正片", durationSec = duration, key = ref.id)),
            platform = platform,
            sourceId = ref.id,
            sourceUrl = ref.url.ifBlank { PAGE_PREFIX + ref.id },
            headers = mediaHeaders
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult = guard {
        val root = config(ref)
        val video = root.obj("video") ?: throw ExtractException("Vimeo 没有返回视频信息（可能受密码保护或限制了播放域名）")
        val files = video.obj("files") ?: root.obj("request")?.obj("files")
            ?: throw ExtractException("这个 Vimeo 视频没有返回可用的流（可能受密码保护或限制了播放域名）")

        val streams = mutableListOf<MediaStream>()
        val progressive = files.arr("progressive").objects().filter { it.str("url") != null }
        if (progressive.isNotEmpty()) {
            val picked = LinkedHashMap<Int, JsonObject>()
            var fallback = 0
            for (v in progressive.sortedByDescending { it.int("height") ?: 0 }) {
                val h = v.int("height") ?: 0
                val qn = if (h > 0) h else ++fallback
                val current = picked[qn]
                if (current == null || (v.int("bitrate") ?: 0) > (current.int("bitrate") ?: 0)) picked[qn] = v
            }
            for ((qn, v) in picked.entries.sortedByDescending { it.key }) {
                val h = v.int("height") ?: 0
                streams += MediaStream(
                    qualityId = qn,
                    label = v.str("quality") ?: if (h > 0) "${h}p" else "默认",
                    directUrl = v.str("url"),
                    container = "mp4",
                    headers = mediaHeaders
                )
            }
        } else {
            val hls = hlsUrl(files)
            if (hls == null) {
                if (files.obj("dash") != null) {
                    throw ExtractException("这个 Vimeo 视频只提供 DASH 分离流，App 暂不支持")
                }
                throw ExtractException("这个 Vimeo 视频没有返回可用的流（可能受密码保护或限制了播放域名）")
            }
            streams += MediaStream(
                qualityId = 1,
                label = "HLS",
                directUrl = hls,
                container = "m3u8",
                headers = mediaHeaders
            )
        }

        val options = streams.map { QualityOption(qn = it.qualityId, label = it.label, needLogin = false) }
        val top = streams.maxOfOrNull { it.qualityId } ?: 0
        PlayResult(
            currentQuality = if (quality > 0 && streams.any { it.qualityId == quality }) quality else top,
            qualityOptions = options,
            streams = streams
        )
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun config(ref: SourceRef): JsonObject {
        val hit = cache[ref.id]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) return hit.second
        val url = CONFIG_PREFIX + ref.id + "/config"
        val response = rawCall(
            Request.Builder().url(url).apply { configHeaders.forEach { (k, v) -> header(k, v) } }.get().build()
        )
        when {
            response.code == 403 -> throw ExtractException("这个 Vimeo 视频是私有的或限制了播放域名，无法解析")
            response.code == 404 -> throw ExtractException("这个 Vimeo 视频不存在或已被删除")
            response.code !in 200..299 -> throw ExtractException("Vimeo 拒绝了请求（HTTP ${response.code}），暂时无法解析")
        }
        val root = runCatching { JsonParser.parseString(response.body).asJsonObject }.getOrNull()
            ?: throw ExtractException("Vimeo 返回的不是 JSON，可能被风控拦截或该视频需要密码")
        val video = root.obj("video")
            ?: throw ExtractException("Vimeo 没有返回视频信息（可能受密码保护或限制了播放域名）")
        // 直播状态取值未验证，只对明确表示「在播 / 预告」的值拒绝
        val live = video.obj("live_event")?.str("status")?.lowercase()
        if (live == "live" || live == "streaming" || live == "scheduled") {
            throw ExtractException("暂不支持 Vimeo 直播")
        }
        cache[ref.id] = System.currentTimeMillis() to root
        return root
    }

    /** 路径里最后一个纯数字段，且必须是末段或后面紧跟 video / videos */
    private fun parseId(url: String): String? {
        val path = runCatching { java.net.URI(url).path.orEmpty() }.getOrDefault("")
        val segments = path.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return null
        for (i in segments.indices) {
            val seg = segments[i]
            if (!seg.all { it.isDigit() } || seg.length < 5) continue
            val isLast = i == segments.lastIndex
            val next = segments.getOrNull(i + 1)
            if (isLast || next == "video" || next == "videos") return seg
        }
        return null
    }

    private fun coverOf(video: JsonObject?): String {
        val thumbs = video?.obj("thumbs") ?: return ""
        thumbs.str("base")?.takeIf { it.startsWith("http") }?.let { return it }
        var best = ""
        var bestSize = -1
        for ((key, value) in thumbs.entrySet()) {
            val url = runCatching { value.asString }.getOrNull() ?: continue
            if (!url.startsWith("http")) continue
            val size = key.toIntOrNull() ?: 0
            if (size > bestSize) {
                bestSize = size
                best = url
            }
        }
        return best
    }

    private fun hlsUrl(files: JsonObject): String? {
        val cdns = files.obj("hls")?.obj("cdns") ?: return null
        for ((_, value) in cdns.entrySet()) {
            val url = value.asObj()?.str("url")
            if (!url.isNullOrBlank()) return url
        }
        return null
    }

    private fun cleanTitle(title: String?): String {
        val text = title?.trim().orEmpty()
        if (text.isEmpty()) return "Vimeo 视频"
        return if (text.length <= 120) text else text.take(120) + "…"
    }

    private suspend fun rawCall(request: Request): HttpResult = suspendCancellableCoroutine { cont ->
        val call = ExtractHttp.client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { HttpResult(it.code, it.body?.string().orEmpty()) }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                    return
                }
                if (cont.isActive) cont.resume(result)
            }
        })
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
        is java.net.SocketTimeoutException -> "连接 Vimeo 超时，请检查网络后重试"
        is java.net.UnknownHostException -> "无法解析 Vimeo 域名，请检查网络"
        is javax.net.ssl.SSLException -> "与 Vimeo 建立安全连接失败，请检查网络"
        is java.io.IOException -> "访问 Vimeo 时网络出错，请稍后重试"
        else -> "Vimeo 解析失败（${e.javaClass.simpleName}）"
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
    private fun JsonArray?.objects(): List<JsonObject> =
        this?.mapNotNull { it.asObj() } ?: emptyList()
}
