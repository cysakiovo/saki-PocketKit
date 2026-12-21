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
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 爱奇艺解析器。
 *
 * 本机 curl 实测（2026-12-05，样例 https://m.iqiyi.com/v_nuub5xetn4.html 折金枝第1集，免费全片 411s）：
 * 1. 页面：www.iqiyi.com + 浏览器 UA 只回 45KB 的 SPA 空壳，HTML 里没有 data-player-tvid；
 *    改用 m.iqiyi.com/v_xxx.html + 手机 UA 拿到服务端渲染页，里面有
 *    "loadInfo":{"qipuId":2514489124181500,"vid":"9b2c…","duration":411,"imageUrl":"…","videoName":"…"}。
 *    tvid 可能是 16 位大数，全程按字符串处理；页面后面还有推荐位的 tvid/vid，所以优先取 loadInfo。
 * 2. 播放：GET http://cache.m.iqiyi.com/jp/tmts/{tvid}/{vid}/?tvid=&vid=&src=76f90cbd92f94a2e925d83e8ccd22cb7
 *    &sc=md5(tm + "d5fb4bd9d50c4be6948c97edd7254b0e" + tvid)&t={tm 毫秒}，实测 200，body 前缀 var tvInfoJs=。
 *    code=A00000 成功；A00111 地域限制；A00011 付费/下架（vidl 为空）。
 * 3. data.vidl[] 每档带 m3utx（http://mus.video.iqiyi.com/mus/text/…m3u8?…）。实测 m3u8 是媒体播放列表
 *    （无 EXT-X-KEY、无 STREAM-INF），分段是绝对 URL 的 .ts，请求会 302 到 bscloudcdnct.inter.iqiyi.com；
 *    HlsDownloader 用的 ExtractHttp.client 已 followRedirects(true)，能跟随。带不带 Referer 都 200。
 * 4. VIP 电影（data.bossStatus=2、m3utx 带 previewType=1&previewTime=6）拿到的只是约 6 分钟试看，
 *    这里给流打上「试看」标记并把 needLogin 置 true。
 * 5. vd → 清晰度实测：96=384x160、1=640x272、2=896x376、21=896x376(H265)、4=1280x544、17=1280x544(H265)、
 *    5=1920x816、18=1920x816(H265)。label 用 screenSize 的高度就近取整，同高度优先 H264。
 */
object IqiyiExtractor : Extractor {

    override val platform = Platform.IQIYI

    private const val SALT = "d5fb4bd9d50c4be6948c97edd7254b0e"
    private const val SRC = "76f90cbd92f94a2e925d83e8ccd22cb7"
    private const val HOME = "https://www.iqiyi.com/"
    private const val HEX = "0123456789abcdef"
    private val QUOTE = 34.toChar()
    private val BACKSLASH = 92.toChar()
    private val Q = QUOTE.toString()

    private val playHeaders = ExtractHttp.headers(referer = HOME)
    private val mobileHeaders = ExtractHttp.headers(referer = HOME, ua = ExtractHttp.MOBILE_UA)
    private val cache = ConcurrentHashMap<String, Meta>()

    internal data class Meta(
        val tvid: String,
        val vid: String,
        val title: String,
        val cover: String,
        val durationSec: Int
    )

    internal data class Cand(
        val vd: Int,
        val height: Int,
        val h265: Boolean,
        val url: String,
        val size: Long,
        val preview: Boolean
    )

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, "iqiyi.com")
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        var id = videoIdOf(url)
        if (id == null) {
            url = runCatching { ExtractHttp.expand(url, playHeaders) }.getOrDefault(url)
            id = videoIdOf(url)
        }
        val vid = id ?: throw ExtractException(
            "没能从这个链接里认出爱奇艺视频，请粘贴具体某一集的播放页链接（形如 https://www.iqiyi.com/v_xxxx.html）"
        )
        return SourceRef(Platform.IQIYI, vid, 1, text, "https://www.iqiyi.com/v_" + vid + ".html")
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val meta = loadMeta(ref)
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = meta.title,
            coverUrl = meta.cover,
            durationSec = meta.durationSec,
            ownerName = "爱奇艺",
            pages = listOf(VideoPage(0L, 1, "正片", meta.durationSec, key = ref.id)),
            platform = Platform.IQIYI,
            sourceId = ref.id,
            sourceUrl = ref.url,
            headers = mobileHeaders
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val meta = loadMeta(ref)
        val tm = System.currentTimeMillis()
        val sc = md5("" + tm + SALT + meta.tvid)
        val api = "http://cache.m.iqiyi.com/jp/tmts/" + meta.tvid + "/" + meta.vid + "/?tvid=" + meta.tvid +
            "&vid=" + meta.vid + "&src=" + SRC + "&sc=" + sc + "&t=" + tm
        val raw = runCatching { ExtractHttp.getText(api, playHeaders) }
            .getOrElse { throw ExtractException("爱奇艺播放接口连接失败，请稍后重试") }
        return parsePlayJson(raw, quality)
    }

    internal fun parsePlayJson(raw: String, quality: Int): PlayResult {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) throw ExtractException("爱奇艺播放接口返回异常，请稍后重试")
        val json = runCatching { ExtractHttp.parseObject(raw.substring(start, end + 1)) }
            .getOrElse { throw ExtractException("爱奇艺播放接口返回异常，请稍后重试") }
        val code = json.str("code")
        if (code != "A00000") throw ExtractException(errorMessage(code))
        val data = json.obj("data") ?: throw ExtractException("爱奇艺没有返回播放信息，可能该视频已下架")
        val previewAll = data.int("bossStatus") == 2 || data.int("tipType") == 1
        val cands = data.arr("vidl").mapNotNull { el ->
            val o = el.asJsonObject
            val url = o.str("m3utx").ifBlank { o.str("m3u") }
            if (!url.startsWith("http")) return@mapNotNull null
            val vd = o.int("vd")
            val h265 = o.str("fileFormat").equals("H265", true) || o.int("code") == 1
            val height = o.str("screenSize").substringAfter('x', "").toIntOrNull() ?: 0
            val size = o.long("filesize").takeIf { it > 0 } ?: o.long("fileSize").takeIf { it > 0 } ?: 0L
            Cand(vd, height, h265, url, size, previewAll || url.contains("previewType=1"))
        }
        if (cands.isEmpty()) throw ExtractException("爱奇艺没有返回可播放的清晰度，可能该视频需要会员或已下架")
        val sorted = cands.sortedWith(compareByDescending<Cand> { it.height }.thenBy { it.h265 })
        val uniq = LinkedHashMap<String, Cand>()
        for (c in sorted) {
            val key = if (c.height > 0) "" + c.height + "_" + c.h265 else "vd_" + c.vd
            if (!uniq.containsKey(key)) uniq[key] = c
        }
        val list = uniq.values.toList()
        val options = list.map { QualityOption(it.vd, labelOf(it), it.preview) }
        val streams = list.map {
            MediaStream(
                qualityId = it.vd,
                label = labelOf(it),
                directUrl = it.url,
                container = "m3u8",
                headers = playHeaders,
                sizeBytes = it.size
            )
        }
        val current = if (quality != 0 && list.any { it.vd == quality }) quality else list.first().vd
        return PlayResult(current, options, streams)
    }

    private suspend fun loadMeta(ref: SourceRef): Meta {
        cache[ref.id]?.let { return it }
        val html = runCatching {
            ExtractHttp.getText("https://m.iqiyi.com/v_" + ref.id + ".html", mobileHeaders)
        }.getOrElse { throw ExtractException("爱奇艺页面加载失败，请稍后重试") }
        val ids = findIds(html)
            ?: throw ExtractException("没能从爱奇艺页面里拿到视频编号（页面可能已改版，或该视频已下架）")
        val region = loadInfoRegion(html)
        val title = jsonString(region, "videoName").ifBlank { "爱奇艺视频" }
        val cover = fixUrl(jsonString(region, "imageUrl"))
        val duration = jsonDigits(region, "duration").toIntOrNull() ?: 0
        val meta = Meta(ids.first, ids.second, title, cover, duration)
        cache[ref.id] = meta
        return meta
    }

    /** 页面里取 tvid + vid：优先 loadInfo.qipuId，其次第一处 tvid + vid（推荐位的会被后面忽略）。 */
    internal fun findIds(html: String): Pair<String, String>? {
        val markers = listOf(Q + "loadInfo" + Q + ":{" + Q + "qipuId" + Q + ":", Q + "tvid" + Q + ":")
        val tail = "," + Q + "vid" + Q + ":" + Q
        for (marker in markers) {
            var idx = html.indexOf(marker)
            while (idx >= 0) {
                val from = idx + marker.length
                var j = from
                while (j < html.length && html[j].isDigit()) j++
                val tvid = html.substring(from, j)
                if (tvid.isNotEmpty() && html.startsWith(tail, j)) {
                    val vs = j + tail.length
                    var k = vs
                    while (k < html.length && k - vs < 32 && isHex(html[k])) k++
                    if (k - vs == 32) return tvid to html.substring(vs, k)
                }
                idx = html.indexOf(marker, idx + marker.length)
            }
        }
        return null
    }

    internal fun loadInfoRegion(html: String): String {
        val idx = html.indexOf(Q + "loadInfo" + Q + ":")
        if (idx < 0) return html
        return html.substring(idx, minOf(html.length, idx + 4000))
    }

    private fun isHex(c: Char): Boolean = (c in '0'..'9') || (c in 'a'..'f')

    internal fun jsonString(html: String, key: String): String {
        val marker = Q + key + Q + ":" + Q
        val start = html.indexOf(marker)
        if (start < 0) return ""
        val from = start + marker.length
        val end = html.indexOf(QUOTE, from)
        if (end < 0) return ""
        return unescapeJson(html.substring(from, end))
    }

    internal fun jsonDigits(html: String, key: String): String {
        val marker = Q + key + Q + ":"
        val start = html.indexOf(marker)
        if (start < 0) return ""
        val from = start + marker.length
        var j = from
        while (j < html.length && html[j].isDigit()) j++
        return html.substring(from, j)
    }

    /** 页面里的 JSON 字符串带 / 之类的转义，还原一下。 */
    internal fun unescapeJson(raw: String): String {
        if (raw.indexOf(BACKSLASH) < 0) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c != BACKSLASH || i + 1 >= raw.length) {
                sb.append(c)
                i++
                continue
            }
            val n = raw[i + 1]
            if (n == 'u') {
                val hex = if (i + 5 < raw.length) raw.substring(i + 2, i + 6) else ""
                val code = hex.toIntOrNull(16)
                if (code != null) {
                    sb.append(code.toChar())
                    i += 6
                } else {
                    sb.append(n)
                    i += 2
                }
            } else {
                sb.append(n)
                i += 2
            }
        }
        return sb.toString()
    }

    internal fun fixUrl(u: String): String = when {
        u.isBlank() -> ""
        u.startsWith("//") -> "https:" + u
        u.startsWith("http") -> u
        else -> "https://" + u
    }

    internal fun md5(text: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v shr 4])
            sb.append(HEX[v and 0x0f])
        }
        return sb.toString()
    }

    internal fun nearest(h: Int): Int {
        val steps = intArrayOf(144, 216, 360, 480, 504, 540, 720, 1080, 1440, 2160)
        return steps.minByOrNull { abs(it - h) } ?: h
    }

    internal fun labelOf(c: Cand): String {
        val base = if (c.height > 0) {
            "" + nearest(c.height) + "P"
        } else {
            when (c.vd) {
                96 -> "216P"
                1 -> "360P"
                2 -> "480P"
                21 -> "504P"
                4, 17 -> "720P"
                5, 18 -> "1080P"
                else -> "" + c.vd + "P"
            }
        }
        val codec = if (c.h265) " H265" else ""
        val tail = if (c.preview) "（试看）" else ""
        return base + codec + tail
    }

    internal fun errorMessage(code: String): String = when (code) {
        "A00111" -> "该视频仅限中国大陆地区观看，暂无法解析"
        "A00011", "A00001", "A00002" -> "该视频需要爱奇艺会员或已下架，暂无法解析"
        else -> "爱奇艺接口返回异常（" + code + "），暂无法解析"
    }

    /** 从播放页地址里取 v_ 后面的 id。 */
    internal fun videoIdOf(url: String): String? {
        val marker = "iqiyi.com/v_"
        val i = url.indexOf(marker)
        if (i < 0) return null
        val from = i + marker.length
        var j = from
        while (j < url.length && url[j].isLetterOrDigit()) j++
        if (j == from) return null
        if (!url.startsWith(".html", j) && !url.startsWith("?", j)) return null
        return url.substring(from, j)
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
