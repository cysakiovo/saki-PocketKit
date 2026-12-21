package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.Platform
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * 皮皮虾解析器。
 *
 * 本机 curl 实测（2026-12-05，浏览器 UA，国内云主机）：
 * 1. 短链 https://h5.pipix.com/s/kLUS2a4iJ_M/ → 302 → https://h5.pipix.com/item/7440699212494280997?app_id=1319&app=super&…
 *    h5 页面本身是 SPA 空壳（35KB），HTML 里没有视频数据，必须走接口。
 * 2. 接口（无签名、无 Cookie、200）：
 *    https://h5.pipix.com/bds/cell/cell_h5_comment/?count=5&aid=1319&app_name=super&cell_id={item_id}
 *    同路径在 https://api.pipix.com/bds/cell/cell_h5_comment/ 也 200。
 *    结构：{status_code:0, message:"success", data:{cell_comments:[{comment_info:{item:{…}}}]}}，
 *    取 cell_comments[0].comment_info.item（[1] 内容一致）。
 * 3. 直链：item.video.video_high.url_list[0].url（v3-cdn-tos.ppxvod.com/…?mime_type=video_mp4&…）
 *    + Range: bytes=0-1023 → 206、1024B、video/mp4、头 ftypisom；带/不带 Referer 都 206；
 *    url_list[1] 是 v26-cdn-tos 备用域名；expires=604800（7 天）。
 * 4. 高清拿不到（已实测）：/bds/video/player/ 在 h5 与 api 两个 host 都 404；/bds/item/detail/ 200 但空 body；
 *    给 cell_h5_comment 追加 definition=4 / video_definition=4 / version_code=9.9.9 仍只给 540x960（definition=3）。
 *    video_download / video_fallback 的 url_list 实测为空。所以只提供接口给出的那一档（实测 540P）。
 * 5. 标题：item.content 与 video.text 实测都为空 → 用 author.name + "的皮皮虾视频" 兜底。
 */
object PipixiaExtractor : Extractor {

    override val platform: Platform = Platform.PIPIXIA

    private const val REFERER = "https://h5.pipix.com/"

    private val HOSTS = arrayOf("pipix.com", "pipixia.com")

    private val API_HOSTS = listOf("https://h5.pipix.com", "https://api.pipix.com")

    private val ITEM_ID_RE = Regex("""/item/(\d{10,25})""")
    private val CELL_ID_RE = Regex("""(?:item_id|cell_id)["'\s:=]+(\d{10,25})""")

    /** 接口里可能出现的真实体积字段（字节）。当前 cell_h5_comment 接口实测没有，保留给接口变更后自动生效。 */
    private val SIZE_KEYS = listOf(
        "video_size", "file_size", "size_bytes", "total_bytes", "data_size", "content_length", "bytes", "size"
    )
    private val BITRATE_KEYS = listOf("bit_rate", "bitrate", "video_bitrate")
    private const val MIN_API_SIZE = 4096L
    private const val MAX_API_SIZE = 8L * 1024 * 1024 * 1024

    private val cache = ConcurrentHashMap<String, JsonObject>()

    private data class PpxQ(
        val qn: Int,
        val label: String,
        val urls: List<String>,
        val width: Int,
        val height: Int,
        val apiSize: Long = 0L,
        val apiBitrate: Long = 0L
    )

    private data class ProbeResult(val ok: Boolean, val total: Long)

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, *HOSTS)
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        if (!ExtractHttp.hostMatches(url, *HOSTS)) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers(ua = ExtractHttp.MOBILE_UA)) }
                .getOrDefault(url)
        }
        if (!ExtractHttp.hostMatches(url, *HOSTS)) throw ExtractException("这不是皮皮虾的链接")

        var id = ITEM_ID_RE.find(url)?.groupValues?.getOrNull(1)
            ?: ExtractHttp.queryParam(url, "item_id")
            ?: ExtractHttp.queryParam(url, "cell_id")
        if (id.isNullOrBlank()) {
            val finalUrl = runCatching { ExtractHttp.expand(url, ExtractHttp.headers(ua = ExtractHttp.MOBILE_UA)) }
                .getOrDefault(url)
            val finalId = ITEM_ID_RE.find(finalUrl)?.groupValues?.getOrNull(1)
            if (!finalId.isNullOrBlank()) {
                id = finalId
                url = finalUrl
            }
        }
        if (id.isNullOrBlank()) {
            val html = runCatching {
                ExtractHttp.getText(url, ExtractHttp.headers(referer = REFERER, ua = ExtractHttp.MOBILE_UA))
            }.getOrNull().orEmpty()
            id = ITEM_ID_RE.find(html)?.groupValues?.getOrNull(1)
                ?: CELL_ID_RE.find(html)?.groupValues?.getOrNull(1)
        }
        if (id.isNullOrBlank()) throw ExtractException("没能从这个链接里找到皮皮虾视频 ID")
        return SourceRef(platform = platform, id = id, rawInput = text, url = url)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val item = loadItem(ref)
        val video = item.obj("video")
        val author = item.obj("author")
        val authorName = author?.str("name").orEmpty()
        val title = item.str("content").ifBlank { video?.str("text").orEmpty() }
            .ifBlank { if (authorName.isBlank()) "皮皮虾视频 " + ref.id else authorName + "的皮皮虾视频" }
        val cover = urlListOf(item.obj("cover")).firstOrNull()
            ?: urlListOf(video?.obj("cover_image")).firstOrNull()
            ?: urlListOf(video?.obj("video_high")?.obj("cover_image")).firstOrNull()
            ?: ""
        val duration = item.str("duration").toDoubleOrNull()?.toInt()
            ?: video?.str("duration")?.toDoubleOrNull()?.toInt()
            ?: 0
        val headers = ExtractHttp.headers(referer = REFERER)
        return VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = title,
            coverUrl = cover,
            durationSec = duration,
            ownerName = authorName.ifBlank { "皮皮虾用户" },
            pages = listOf(
                VideoPage(
                    cid = ref.id.toLongOrNull() ?: (ref.id.hashCode().toLong() and 0x7fffffffL),
                    page = 1,
                    part = title,
                    durationSec = duration,
                    key = ref.id
                )
            ),
            platform = platform,
            sourceId = ref.id,
            sourceUrl = ref.url,
            headers = headers
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val item = loadItem(ref)
        val video = item.obj("video") ?: throw ExtractException("这条皮皮虾内容不是视频，无法下载")
        val headers = ExtractHttp.headers(referer = REFERER)
        val durationSec = item.str("duration").toDoubleOrNull()
            ?: video.str("duration").toDoubleOrNull()
            ?: 0.0

        val candidates = mutableListOf<PpxQ>()
        fun add(src: JsonObject?, name: String) {
            val urls = urlListOf(src)
            if (urls.isEmpty()) return
            val w = src?.int("width") ?: 0
            val h = src?.int("height") ?: 0
            candidates += PpxQ(qnOf(h), labelOf(name, w, h), urls, w, h, apiSizeOf(src), apiBitrateOf(src))
        }
        add(video.obj("video_high"), "高清")
        add(video.obj("video_download"), "原画")
        add(video.obj("video_fallback"), "兜底")
        if (candidates.isEmpty()) {
            throw ExtractException("皮皮虾接口没有返回可下载的视频地址，可能该视频已被删除或需要登录")
        }

        val used = mutableSetOf<Int>()
        val list = candidates.sortedByDescending { it.height * 10000 + it.width }.map { q ->
            var qn = q.qn
            while (!used.add(qn)) qn++
            if (qn == q.qn) q else q.copy(qn = qn)
        }
        val pick = pickQuality(list, quality)
        val pickProbe = probeDirect(pick.urls.first(), headers)
        if (!pickProbe.ok) {
            throw ExtractException("皮皮虾视频直链已失效或被风控拦截，请稍后重试")
        }

        // 体积优先级：接口真实体积字段 > 直链 Content-Range / Content-Length（Range + HEAD 实测）> 码率 × 时长估算。
        val probed = mutableMapOf<Int, Long>()
        for (q in list) {
            probed[q.qn] = if (q.qn == pick.qn) pickProbe.total else probeDirect(q.urls.first(), headers).total
        }
        val pickTotal = probed[pick.qn] ?: 0L
        val knownBitrate = if (pickTotal > 0L && durationSec > 0.0) {
            (pickTotal * 8.0 / durationSec).toLong()
        } else {
            list.firstNotNullOfOrNull { q ->
                val total = probed[q.qn] ?: 0L
                if (total > 0L && durationSec > 0.0) (total * 8.0 / durationSec).toLong() else null
            } ?: 0L
        }
        fun sizeOf(q: PpxQ): Long {
            if (q.apiSize > 0L) return q.apiSize
            val total = probed[q.qn] ?: 0L
            if (total > 0L) return total
            val bitrate = if (q.apiBitrate > 0L) q.apiBitrate else knownBitrate
            if (bitrate > 0L && durationSec > 0.0) return (bitrate * durationSec / 8.0).toLong()
            return 0L
        }
        if (sizeOf(pick) <= 0L) {
            throw ExtractException(
                "皮皮虾视频体积获取失败：接口没有体积字段，直链也不返回 Content-Length / Content-Range，" +
                    "无法给出预计大小，请稍后重试"
            )
        }

        val options = list.map { QualityOption(it.qn, it.label) }
        val streams = list.map { q ->
            val size = sizeOf(q)
            MediaStream(
                qualityId = q.qn,
                label = q.label,
                videoBandwidth = if (size > 0L && durationSec > 0.0) (size * 8.0 / durationSec).toLong() else 0L,
                directUrl = q.urls.first(),
                directBackupUrls = q.urls.drop(1),
                sizeBytes = size,
                container = "mp4",
                headers = headers
            )
        }
        return PlayResult(pick.qn, options, streams)
    }

    private suspend fun loadItem(ref: SourceRef): JsonObject {
        cache[ref.id]?.let { return it }
        var lastError = "未知错误"
        for (host in API_HOSTS) {
            val api = host + "/bds/cell/cell_h5_comment/?count=5&aid=1319&app_name=super&cell_id=" + ref.id
            val json = runCatching {
                ExtractHttp.getJson(api, ExtractHttp.headers(referer = REFERER, ua = ExtractHttp.MOBILE_UA))
            }.getOrNull()
            if (json == null) {
                lastError = "接口请求失败"
                continue
            }
            val code = json.int("status_code")
            if (code != 0) {
                lastError = json.str("message").ifBlank { "接口返回状态 " + code }
                continue
            }
            val items = json.obj("data")?.arr("cell_comments")?.mapNotNull { el ->
                el.takeIf { it.isJsonObject }?.asJsonObject?.obj("comment_info")?.obj("item")
            } ?: emptyList()
            val item = items.firstOrNull { it.obj("video") != null } ?: items.firstOrNull()
            if (item == null) {
                lastError = "接口没有返回视频数据"
                continue
            }
            cache[ref.id] = item
            return item
        }
        throw ExtractException("皮皮虾接口解析失败：" + lastError)
    }

    private fun urlListOf(obj: JsonObject?): List<String> =
        obj?.arr("url_list")?.mapNotNull { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            o.str("url").takeIf { it.isNotBlank() }
        } ?: emptyList()

    private fun qnOf(height: Int): Int = when {
        height >= 1080 -> 80
        height >= 720 -> 64
        height >= 540 -> 32
        height >= 360 -> 16
        height > 0 -> 8
        else -> 20
    }

    private fun labelOf(name: String, width: Int, height: Int): String {
        val parts = mutableListOf(name)
        if (height > 0) parts += height.toString() + "P"
        if (width > 0 && height > 0) parts += width.toString() + "x" + height
        return parts.joinToString(" ")
    }

    private fun pickQuality(list: List<PpxQ>, quality: Int): PpxQ {
        if (quality <= 0) return list.first()
        list.firstOrNull { it.qn == quality }?.let { return it }
        return list.firstOrNull { it.qn <= quality } ?: list.last()
    }

    /**
     * Range 0-1023 验活（200/206 算通）并顺手取体积：
     * 206 读 Content-Range 的 "bytes 0-1023/总长"，200（服务器忽略 Range）读 Content-Length；
     * 活着但拿不到总长时再补一次 HEAD 取 Content-Length。
     */
    private suspend fun probeDirect(url: String, headers: Map<String, String>): ProbeResult {
        val ranged = requestOnce(url, headers, "bytes=0-1023", head = false)
        if (!ranged.ok || ranged.total > 0L) return ranged
        val headed = requestOnce(url, headers, null, head = true)
        return if (headed.total > 0L) headed else ranged
    }

    private suspend fun requestOnce(
        url: String,
        headers: Map<String, String>,
        range: String?,
        head: Boolean
    ): ProbeResult {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (range != null) builder.header("Range", range)
        if (head) builder.head()
        val request = builder.build()
        return runCatching {
            suspendCancellableCoroutine<ProbeResult> { cont ->
                val call = ExtractHttp.client.newCall(request)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resume(ProbeResult(false, 0L))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val result = response.use { resp ->
                            ProbeResult(resp.code == 200 || resp.code == 206, totalLengthOf(resp))
                        }
                        if (cont.isActive) cont.resume(result)
                    }
                })
            }
        }.getOrDefault(ProbeResult(false, 0L))
    }

    /** Content-Range 的 /总长 优先；只有 200（忽略 Range 或 HEAD）才用 Content-Length，206 的 Content-Length 是分片长度。 */
    private fun totalLengthOf(resp: Response): Long {
        val contentRange = resp.header("Content-Range").orEmpty()
        if (contentRange.isNotEmpty()) {
            val total = contentRange.substringAfterLast('/', "").trim().toLongOrNull() ?: 0L
            if (total > 0L) return total
        }
        if (resp.code == 200) {
            val len = resp.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
            if (len > 0L) return len
        }
        return 0L
    }

    /** 接口若给了真实体积字段（字节）就直接用；带下限避免误把别的小数值当体积。 */
    private fun apiSizeOf(src: JsonObject?): Long {
        if (src == null) return 0L
        for (key in SIZE_KEYS) {
            val v = src.long(key)
            if (v in MIN_API_SIZE..MAX_API_SIZE) return v
        }
        return 0L
    }

    /** 接口若只给码率（bps），交给上层按 时长 折算体积。 */
    private fun apiBitrateOf(src: JsonObject?): Long {
        if (src == null) return 0L
        for (key in BITRATE_KEYS) {
            val v = src.long(key)
            if (v > 0L) return v
        }
        return 0L
    }
}

private fun JsonElement.strOrEmpty(): String = runCatching { asString }.getOrDefault("")

private fun JsonObject.str(key: String): String =
    get(key)?.takeIf { !it.isJsonNull }?.runCatching { asString }?.getOrNull().orEmpty()

private fun JsonObject.obj(key: String): JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.arr(key: String): List<JsonElement> =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.toList() ?: emptyList()

private fun JsonObject.int(key: String): Int =
    str(key).toIntOrNull() ?: str(key).toDoubleOrNull()?.toInt() ?: 0

private fun JsonObject.long(key: String): Long =
    str(key).toLongOrNull() ?: str(key).toDoubleOrNull()?.toLong() ?: 0L

private fun JsonObject.flag(key: String): Boolean {
    val raw = get(key)?.takeIf { !it.isJsonNull }?.runCatching { asString }?.getOrNull()?.trim()?.lowercase()
        ?: return false
    return raw == "1" || raw == "true" || raw == "yes"
}
