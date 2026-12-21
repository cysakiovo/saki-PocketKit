package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonElement
import com.google.gson.JsonObject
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
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 优酷解析器。
 *
 * 本机 curl 实测（2026-12-05，样例 https://v.youku.com/v_show/id_XNTE1MzczOTg4MA==.html 国产超A特工片，362.97s）：
 * 1. utid：HEAD https://log.mmstat.com/eg.js 取响应头 ETag，去掉引号（实测 iZuaI2TW3x8CAQiJuKBazIOq）。
 *    ExtractHttp 不暴露响应头，所以这里自己用 ExtractHttp.client 发 HEAD。
 * 2. 播放信息：https://ups.youku.com/ups/get.json?vid=&ccode=0564&client_ip=192.168.1.1&utid=&client_ts={秒}&ckey=
 *    带 Referer=视频页、Cookie: __ysuid={utid}; xreferrer=http://www.youku.com，实测 200。
 *    utid 无论原样还是 URL 编码都可用，这里统一编码。
 * 3. data.video{title, seconds(浮点秒), logo, username, stream_ext.default.<stream_type>{quality, vip, size}}；
 *    data.stream[]{stream_type, width, height, size, m3u8_url, segs[{cdn_url,size}]}。
 * 4. m3u8_url 实测可用（连跑多次、带/不带 Cookie、桌面/移动 UA 都成功）：媒体播放列表（无 STREAM-INF、
 *    无 EXT-X-KEY），分段是绝对 URL（http://vali-ugc.cp31.ott.cibntv.net/….mp4?…，实际是 MPEG-TS），
 *    4 档分段时长合计都是 363.0s = 全片，带不带 Referer 都 200。
 *    偶发会拿到 74 字节的空列表（#EXT-X-TARGETDURATION:-403002），所以选中档要校验分段数，
 *    空了就换新 utid 再请求一次 ups；仍空且该档只有 1 段时退到 segs[0].cdn_url 的单文件 mp4（实测 206、ftypisom）。
 * 5. 各档 segs 段数 1~3 不等（360p 1 段、720p 2 段、1080p 3 段），多段无法拼接，所以统一优先给 m3u8。
 * 6. data.error.note 是中文提示（版权 / 私密 / 下架），直接翻成给用户看的话。
 */
object YoukuExtractor : Extractor {

    override val platform = Platform.YOUKU

    private val Q = 34.toChar().toString()

    internal data class Cand(
        val qn: Int,
        val label: String,
        val vip: Boolean,
        val size: Long,
        val m3u8: String,
        val segs: List<String>,
        val headers: Map<String, String>
    )

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, "youku.com")
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        var id = videoIdOf(url)
        if (id == null) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }.getOrDefault(url)
            id = videoIdOf(url)
        }
        val raw = id ?: throw ExtractException(
            "没能从这个链接里认出优酷视频，请粘贴形如 https://v.youku.com/v_show/id_XXXX.html 的播放页链接"
        )
        val vid = if (raw.indexOf('%') >= 0) {
            runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        } else {
            raw
        }
        return SourceRef(Platform.YOUKU, vid, 1, text, "https://v.youku.com/v_show/id_" + vid + ".html")
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        return buildInfo(ups(ref), ref)
    }

    internal fun buildInfo(data: JsonObject, ref: SourceRef): VideoInfo {
        val video = data.obj("video") ?: throw ExtractException("优酷没有返回视频信息，可能该视频已下架")
        val title = video.str("title").ifBlank { "优酷视频" }
        val duration = video.str("seconds").toDoubleOrNull()?.toInt() ?: 0
        val cover = fixUrl(video.str("logo"))
        val owner = video.str("username").ifBlank { "优酷" }
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = title,
            coverUrl = cover,
            durationSec = duration,
            ownerName = owner,
            pages = listOf(VideoPage(0L, 1, "正片", duration, key = ref.id)),
            platform = Platform.YOUKU,
            sourceId = ref.id,
            sourceUrl = ref.url,
            headers = ExtractHttp.headers(referer = ref.url)
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        var list = usable(build(ups(ref), ref))
        if (list.isEmpty()) throw ExtractException("优酷没有返回可播放的清晰度，可能该视频需要会员或已下架")
        var sel = pick(list, quality) ?: throw ExtractException("优酷没有返回可播放的清晰度，可能该视频需要会员或已下架")
        var retried = false
        while (sel.m3u8.isNotBlank() && !playlistHasSegments(sel.m3u8, sel.headers)) {
            if (!retried) {
                retried = true
                list = usable(build(ups(ref), ref))
                if (list.isEmpty()) throw ExtractException("优酷没有返回可播放的清晰度，可能该视频需要会员或已下架")
                sel = pick(list, quality) ?: throw ExtractException("优酷没有返回可播放的清晰度，可能该视频需要会员或已下架")
                continue
            }
            val fallback = sel.copy(m3u8 = "")
            if (fallback.segs.size == 1) {
                list = list.map { if (it == sel) fallback else it }
                sel = fallback
            } else {
                list = list.filter { it != sel }
                if (list.isEmpty()) throw ExtractException("优酷返回的播放地址不可用，请稍后重试")
                sel = pick(list, quality) ?: throw ExtractException("优酷返回的播放地址不可用，请稍后重试")
            }
        }
        val streams = list.mapNotNull { it.toStream() }
        if (streams.isEmpty()) throw ExtractException("优酷没有返回可播放的清晰度，可能该视频需要会员或已下架")
        val options = list.map { QualityOption(it.qn, it.label, it.vip) }
        return PlayResult(sel.qn, options, streams)
    }

    internal fun Cand.toStream(): MediaStream? = when {
        m3u8.isNotBlank() -> MediaStream(
            qualityId = qn,
            label = label,
            directUrl = m3u8,
            container = "m3u8",
            headers = headers,
            sizeBytes = size
        )
        segs.size == 1 -> MediaStream(
            qualityId = qn,
            label = label,
            directUrl = segs[0],
            container = "mp4",
            headers = headers,
            sizeBytes = size
        )
        else -> null
    }

    internal fun usable(list: List<Cand>): List<Cand> =
        list.filter { it.m3u8.isNotBlank() || it.segs.size == 1 }

    internal fun pick(list: List<Cand>, quality: Int): Cand? =
        if (quality != 0) list.firstOrNull { it.qn == quality } ?: list.firstOrNull() else list.firstOrNull()

    private suspend fun ups(ref: SourceRef): JsonObject {
        val utid = fetchUtid()
        val ts = System.currentTimeMillis() / 1000
        val api = "https://ups.youku.com/ups/get.json?vid=" + ref.id +
            "&ccode=0564&client_ip=192.168.1.1&utid=" + URLEncoder.encode(utid, "UTF-8") +
            "&client_ts=" + ts + "&ckey="
        val headers = ExtractHttp.headers(
            referer = ref.url,
            cookie = "__ysuid=" + utid + "; xreferrer=http://www.youku.com"
        )
        val json = runCatching { ExtractHttp.getJson(api, headers) }
            .getOrElse { throw ExtractException("优酷播放接口连接失败，请稍后重试") }
        val data = json.obj("data")
            ?: throw ExtractException("优酷接口没有返回播放信息（可能被风控拦截），请稍后重试")
        val note = data.obj("error")?.str("note").orEmpty()
        if (note.isNotBlank()) throw ExtractException(youkuError(note))
        return data
    }

    internal fun build(data: JsonObject, ref: SourceRef): List<Cand> {
        val defaults = data.obj("video")?.obj("stream_ext")?.obj("default")
        val headers = ExtractHttp.headers(referer = ref.url)
        val out = mutableListOf<Cand>()
        for (el in data.arr("stream")) {
            val o = el.asJsonObject
            if (o.str("channel_type") == "tail") continue
            val type = o.str("stream_type")
            val def = defaults?.obj(type)
            val height = o.int("height")
            val qn = def?.int("quality")?.takeIf { it > 0 } ?: qnOf(height, type)
            val h265 = o.int("h265") == 1
            val label = if (height > 0) "" + height + "P" + (if (h265) " H265" else "") else type
            val size = o.long("size").takeIf { it > 0 } ?: (o.obj("stream_ext")?.long("hls_size") ?: 0L)
            val segs = o.arr("segs").mapNotNull { seg ->
                seg.asJsonObject.str("cdn_url").takeIf { it.startsWith("http") }
            }
            out += Cand(qn, label, (def?.int("vip") ?: 0) != 0, size, o.str("m3u8_url"), segs, headers)
        }
        return out.sortedWith(compareByDescending<Cand> { it.qn }.thenBy { it.label.contains("H265") })
    }

    internal fun qnOf(height: Int, type: String): Int = when {
        height >= 2160 -> 6
        height >= 1080 -> 5
        height >= 720 -> 4
        height >= 540 -> 3
        height >= 360 -> 2
        height > 0 -> 1
        type.contains("3v2") || type.contains("hd3") -> 5
        type.contains("2v2") || type.contains("hd2") -> 4
        type.contains("hd") -> 3
        else -> 2
    }

    private suspend fun fetchUtid(): String {
        val etag = runCatching { headHeader("https://log.mmstat.com/eg.js", "ETag") }.getOrNull()
        val utid = etag?.trim()?.removeSurrounding(Q)?.trim()?.takeIf { it.isNotEmpty() }
        return utid ?: throw ExtractException("优酷初始化失败（拿不到 utid），请稍后重试")
    }

    private suspend fun headHeader(url: String, name: String): String? =
        suspendCancellableCoroutine { cont ->
            val call = ExtractHttp.client.newCall(Request.Builder().url(url).head().build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val value = response.use { it.header(name) }
                    if (cont.isActive) cont.resume(value)
                }
            })
        }

    private suspend fun playlistHasSegments(url: String, headers: Map<String, String>): Boolean {
        val text = runCatching { ExtractHttp.getText(url, headers) }.getOrNull() ?: return false
        return text.lineSequence().any { it.isNotBlank() && !it.startsWith("#") }
    }

    private fun fixUrl(u: String): String = when {
        u.isBlank() -> ""
        u.startsWith("//") -> "https:" + u
        u.startsWith("http") -> u
        else -> "https://" + u
    }

    private fun youkuError(note: String): String = when {
        note.contains("版权") -> "该视频因版权原因无法观看（可能仅限特定地区），暂无法解析"
        note.contains("私密") -> "该视频被设为私密，暂无法解析"
        note.contains("下架") || note.contains("删除") || note.contains("审核") -> "该视频已下架或被删除，暂无法解析"
        note.contains("会员") || note.contains("付费") -> "该视频需要优酷会员，暂无法解析"
        else -> "优酷提示：" + note
    }

    private fun videoIdOf(url: String): String? {
        val markers = listOf("youku.com/v_show/id_", "youku.com/video/id_", "youku.com/player.php/sid/")
        for (marker in markers) {
            val i = url.indexOf(marker)
            if (i < 0) continue
            val from = i + marker.length
            var j = from
            while (j < url.length && (url[j].isLetterOrDigit() || url[j] == '=' || url[j] == '_' || url[j] == '-')) j++
            if (j > from) return url.substring(from, j)
        }
        return null
    }
}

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
