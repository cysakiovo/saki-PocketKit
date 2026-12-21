package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import android.util.Base64
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import java.net.URLEncoder
import java.util.UUID

/**
 * 芒果 TV 解析器。
 *
 * 本机 curl 实测（2026-12-05，样例 https://w.mgtv.com/b/427837/15588271.html 春日迟迟再出发 4026s、
 * https://w.mgtv.com/b/333652/7329822.html 拜托请你爱我 2656s）：
 * 1. video_id = URL 里最后一段数字（/b/427837/15588271.html → 15588271；/v/1/290525/f/3116640.html → 3116640）。
 * 2. tk2 = base64url("did={uuid4}|pno=1030|ver=0.3.0301|clit={秒}") 去掉填充后整体反转。
 * 3. https://pcweb.api.mgtv.com/player/video?tk2=&video_id=&type=pch5 → 200，top{code:200,msg,data}；
 *    data.atc{pm2,tk2}、data.info{title,desc,duration(字符串秒),thumb}、data.drm{licenseUrl,drmFirm,drmType}。
 *    地域限制时 HTTP 401 且 body code=40005。
 * 4. https://tinker.glb.mgtv.com/player/getSource?_support=10000000&tk2=&pm2=&video_id=&type=pch5&auth_mode=1
 *    &cxid=&supportMse=1&src=intelmgtv&abroad=10&allowedRC=1 → 200，data.stream_domain[] + data.stream[]
 *    {name,standardName,barName,def,scale,filebitrate,videoFormat,audioFormat,url}。
 *    pm2 原样或 URL 编码都可用；VIP 档 url 可能是空字符串（1080P SDR 实测 url=""），空 url 直接跳过。
 * 5. GET {stream_domain[0]}{url} → {"ver":"4.8.9","info":"https://pcvideotx.titan.mgtv.com/…m3u8?…"}。
 * 6. m3u8 实测是媒体播放列表（无 STREAM-INF、无 EXT-X-KEY，带 #EXT-MGTV-X-* 私有头），
 *    分段是相对路径，HlsDownloader 用 URI(baseUrl).resolve(ref) 能解析；时长合计 4026.6s = 全片；
 *    m3u8 与 .ts 带不带 Referer 都 200，.ts 是 MPEG-TS（magic 47401110）。
 */
object MgtvExtractor : Extractor {

    override val platform = Platform.MGTV

    private const val TYPE = "pch5"

    internal data class Cand(val def: Int, val label: String, val m3u8: String)

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, "mgtv.com")
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        var id = videoIdOf(url)
        if (id == null) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }.getOrDefault(url)
            id = videoIdOf(url)
        }
        val vid = id ?: throw ExtractException(
            "没能从这个链接里认出芒果TV视频，请粘贴形如 https://www.mgtv.com/b/xxx/yyy.html 的播放页链接"
        )
        return SourceRef(Platform.MGTV, vid, 1, text, url)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        return buildInfo(playerVideo(ref), ref)
    }

    internal fun buildInfo(data: JsonObject, ref: SourceRef): VideoInfo {
        val info = data.obj("info") ?: throw ExtractException("芒果TV没有返回视频信息，可能该视频已下架")
        val title = info.str("title").ifBlank { "芒果TV视频" }
        val duration = info.str("duration").toDoubleOrNull()?.toInt() ?: 0
        val cover = fixUrl(info.str("thumb"))
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = title,
            coverUrl = cover,
            durationSec = duration,
            ownerName = "芒果TV",
            pages = listOf(VideoPage(0L, 1, "正片", duration, key = ref.id)),
            platform = Platform.MGTV,
            sourceId = ref.id,
            sourceUrl = ref.url,
            headers = ExtractHttp.headers(referer = ref.url)
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val data = playerVideo(ref)
        val drm = data.obj("drm")
        if (drm != null && (drm.str("drmType").isNotBlank() || drm.str("licenseUrl").isNotBlank())) {
            throw ExtractException("该视频受 DRM 保护，暂无法解析")
        }
        val atc = data.obj("atc")
        val pm2 = atc?.str("pm2").orEmpty()
        val tk = atc?.str("tk2")?.takeIf { it.isNotBlank() } ?: tk2()
        if (pm2.isBlank()) throw ExtractException("芒果TV没有返回播放凭证（pm2），请稍后重试")
        val api = "https://tinker.glb.mgtv.com/player/getSource?_support=10000000&tk2=" + tk +
            "&pm2=" + URLEncoder.encode(pm2, "UTF-8") + "&video_id=" + ref.id + "&type=" + TYPE +
            "&auth_mode=1&cxid=&supportMse=1&src=intelmgtv&abroad=10&allowedRC=1"
        val headers = ExtractHttp.headers(referer = ref.url)
        val json = runCatching { ExtractHttp.getJson(api, headers) }
            .getOrElse { throw ExtractException("芒果TV播放接口连接失败，请稍后重试") }
        val src = json.obj("data")
            ?: throw ExtractException("芒果TV没有返回播放地址，可能该视频需要会员或已下架")
        val all = candidatesOf(src)
        var vipOnly = src.arr("stream").isNotEmpty() && all.isEmpty()
        val cands = mutableListOf<Cand>()
        for (c in all) {
            val m3u8 = resolveAtcl(c.m3u8, headers) ?: continue
            vipOnly = false
            cands += c.copy(m3u8 = m3u8)
        }
        if (cands.isEmpty()) {
            throw ExtractException(
                if (vipOnly) "该视频需要芒果TV会员，暂无法解析" else "芒果TV没有返回可播放的清晰度，暂无法解析"
            )
        }
        val sorted = cands.sortedByDescending { it.def }
        val options = sorted.map { QualityOption(it.def, it.label, false) }
        val streams = sorted.map {
            MediaStream(
                qualityId = it.def,
                label = it.label,
                directUrl = it.m3u8,
                container = "m3u8",
                headers = headers
            )
        }
        val current = if (quality != 0 && sorted.any { it.def == quality }) quality else sorted.first().def
        return PlayResult(current, options, streams)
    }

    internal fun candidatesOf(src: JsonObject): List<Cand> {
        val domain = src.arr("stream_domain")
            .mapNotNull { it.strOrEmpty().takeIf { d -> d.startsWith("http") } }
            .firstOrNull() ?: throw ExtractException("芒果TV没有返回 CDN 域名，请稍后重试")
        return src.arr("stream").mapNotNull { el ->
            val o = el.asJsonObject
            val path = o.str("url")
            if (path.isBlank()) return@mapNotNull null
            val full = if (path.startsWith("http")) path else domain + path
            val def = o.int("def")
            val label = o.str("barName").ifBlank { o.str("standardName") }.ifBlank { o.str("name") }
                .ifBlank { "" + def + "P" }
            Cand(def, label, full)
        }
    }

    private suspend fun playerVideo(ref: SourceRef): JsonObject {
        val tk = tk2()
        val api = "https://pcweb.api.mgtv.com/player/video?tk2=" + tk + "&video_id=" + ref.id + "&type=" + TYPE
        val text = runCatching { ExtractHttp.getText(api, ExtractHttp.headers(referer = ref.url)) }
            .getOrElse { throw ExtractException("芒果TV接口连接失败，请稍后重试") }
        val json = runCatching { ExtractHttp.parseObject(text) }
            .getOrElse { throw ExtractException("芒果TV接口返回异常，请稍后重试") }
        val code = json.str("code")
        if (code == "40005") throw ExtractException("该视频仅限中国大陆地区观看，暂无法解析")
        if (code != "200") {
            val msg = json.str("msg")
            throw ExtractException(
                if (msg.isNotBlank()) "芒果TV提示：" + msg else "芒果TV接口返回异常（" + code + "），暂无法解析"
            )
        }
        return json.obj("data") ?: throw ExtractException("芒果TV没有返回视频信息，可能该视频已下架")
    }

    private suspend fun resolveAtcl(url: String, headers: Map<String, String>): String? {
        val json = runCatching { ExtractHttp.getJson(url, headers) }.getOrNull() ?: return null
        return json.str("info").takeIf { it.startsWith("http") }
    }

    internal fun tk2(): String {
        val raw = "did=" + UUID.randomUUID() + "|pno=1030|ver=0.3.0301|clit=" + (System.currentTimeMillis() / 1000)
        val b64 = Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        return b64.reversed()
    }

    internal fun fixUrl(u: String): String = when {
        u.isBlank() -> ""
        u.startsWith("//") -> "https:" + u
        u.startsWith("http") -> u
        else -> "https://" + u
    }

    internal fun videoIdOf(url: String): String? {
        val marker = "mgtv.com/"
        val i = url.indexOf(marker)
        if (i < 0) return null
        val path = url.substring(i + marker.length).substringBefore('?').substringBefore('#')
        val segs = path.split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return null
        val first = segs.first()
        if (first != "b" && first != "v") return null
        val last = segs.last().removeSuffix(".html")
        if (last.isEmpty() || !last.all { it.isDigit() }) return null
        return last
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
