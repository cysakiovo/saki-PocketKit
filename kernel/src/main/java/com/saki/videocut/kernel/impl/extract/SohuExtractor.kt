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
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * 搜狐视频解析器。
 *
 * 本机 curl 实测（2026-12-05，样例 https://tv.sohu.com/v/MjAxNjEwMjgvbjQ3MTY4MzQ0MC5zaHRtbA==.html 楚乔传第1集，
 * vid=3357350，total_duration=3100.49）：
 * 1. vid 必须取页面里的 var vid（实测页面有两种写法：var vid="3357350" 与 var vid = '78693464'），
 *    URL 里 base64 段解码出来的数字（471683440 / 232799889）不是 vid，用它查接口 status=6、data 为空。
 *    所以这里扫页面里所有 vid 候选，逐个用 v4 接口校验，取第一个能查到信息的。
 * 2. https://api.tv.sohu.com/v4/video/info/{vid}.json（不需要 Referer，实测 200）的 data 里直接带各档
 *    **整片 m3u8**：url_nor / url_high / url_super / url_original / url_blue / url_nor_265 / url_high_265 /
 *    url_super_265 / url_original_265 / url_original_hdr / url_original_hdr_265 / url_4K_NS / url_4K_265_NS，
 *    形如 http://hot.vrs.sohu.com/ipad{vid}_{x}_{y}.m3u8?plat=null&ssl=2。
 *    实测 nor/high/super/original/blue/nor_265 全部 200、88~93KB、媒体播放列表（无 STREAM-INF、无 EXT-X-KEY）、
 *    288~304 段、#EXTINF 合计 3100.5s = 全片；分段是绝对 URL http://data.vod.itc.cn/m3u8?k=…，
 *    GET 206（3 次重定向后），是 MPEG-TS；带不带 Referer 都 200。
 * 3. 同接口还带 video_name / video_sub_name / video_big_pic·hor_big_pic·tvPic·ver_big_pic / total_duration /
 *    publish_user_name / fee·video_is_fee·pay_type·trySeeTime / file_size_nor|high|super|original|blue|
 *    nor_265|high_265|super_265|original_265|4K_NS|4K_265_NS（字节，可直接当 sizeBytes）。
 *    不存在的 vid 返回 {"errorCode":"10501",…,"status":10001} 且没有 data。
 * 4. 旧版用户视频（vid=78693464）实测不可播：v4 info 报不存在，hot.vrs.sohu.com/vrs_flash.action 返回
 *    status=6、data={} —— 这种直接抛中文异常。
 * 5. 兜底（v4 没有 m3u8 时）：https://hot.vrs.sohu.com/vrs_flash.action?vid={vid}（要带 Referer=视频页）
 *    → data.clipsURL[] + data.su[]（本片 12 段，mp4PlayUrl 为空）。clipsURL 直连 403，必须走
 *    http://data.vod.itc.cn/?prot=9&file={clipsURL[i]}&new={su[i]}&prod=h5n&rb=1 → {"url":"http://…mp4?k=…"}
 *    （实测 206、ftypisom）。加 format=m3u8 / type=m3u8 / hls=1 无效（仍回 mp4）；prot=2 / prod=h5 → 403。
 *    多段无法拼接，App 暂不支持，所以只有单段时才给 mp4 直链，多段抛中文异常。
 * 6. 搜狐没有数字 qn，这里自定义稳定编号：nor=10、nor_265=15、high=20、high_265=25、super=30、
 *    super_265=35、original=40、original_265=45、original_hdr=46、original_hdr_265=47、blue=50、
 *    4K_NS=60、4K_265_NS=65。quality=0 时默认选最高 H264 档，避免默认给到 H265 预览不了。
 */
object SohuExtractor : Extractor {

    override val platform = Platform.SOHU

    internal data class SohuQ(val key: String, val qn: Int, val label: String, val h264: Boolean)

    private val QUALITIES = listOf(
        SohuQ("nor", 10, "流畅", true),
        SohuQ("high", 20, "标清", true),
        SohuQ("super", 30, "高清", true),
        SohuQ("original", 40, "超清", true),
        SohuQ("blue", 50, "蓝光", true),
        SohuQ("4K_NS", 60, "4K", true),
        SohuQ("nor_265", 15, "流畅 H265", false),
        SohuQ("high_265", 25, "标清 H265", false),
        SohuQ("super_265", 35, "高清 H265", false),
        SohuQ("original_265", 45, "超清 H265", false),
        SohuQ("original_hdr", 46, "超清 HDR", false),
        SohuQ("original_hdr_265", 47, "超清 HDR H265", false),
        SohuQ("4K_265_NS", 65, "4K H265", false)
    )

    private val cache = ConcurrentHashMap<String, JsonObject>()

    /** www.sohu.com 文章内嵌视频的接口参数（data-bid 对应的 site=2）。 */
    private const val SITE_ARTICLE = "2"
    private const val EXTRA_SITE = "site"

    /** 内嵌视频标识：文章页 <div data-bid="762973697" data-vid="" data-site="2" class="place_video">、播放器地址里的 bid= / data-vid=。 */
    private val BID_REGEXES = listOf(
        Regex("""data-bid\s*=\s*["']?(\d{6,12})"""),
        Regex("""data-vid\s*=\s*["']?(\d{6,12})"""),
        Regex("""[?&]bid=(\d{6,12})""")
    )

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (ExtractHttp.hostMatches(url, "tv.sohu.com")) return true
        if (!ExtractHttp.hostMatches(url, "sohu.com")) return false
        return isSohuContentPath(url)
    }

    /** www/m/news.sohu.com 上可能带视频的形态：文章页 /a/{aid}_{uid}、视频页 /v/...、/video，以及带 vid=/bid= 的播放器页。 */
    private fun isSohuContentPath(url: String): Boolean {
        val noScheme = url.substringAfter("://", url)
        val path = "/" + noScheme.substringAfter('/', "").substringBefore('?').substringBefore('#')
        val query = url.substringAfter('?', "")
        return path.startsWith("/a/") || path.startsWith("/v/") || path.startsWith("/video") ||
            query.contains("vid=") || query.contains("bid=")
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        if (!ExtractHttp.hostMatches(url, "sohu.com")) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }.getOrDefault(url)
        }
        if (!ExtractHttp.hostMatches(url, "sohu.com")) {
            throw ExtractException("这不是搜狐视频的链接，请粘贴 tv.sohu.com 或 www.sohu.com 的视频页")
        }
        val html = runCatching { ExtractHttp.getText(url, ExtractHttp.headers()) }
            .getOrElse { throw ExtractException("搜狐页面加载失败，请稍后重试") }
        if (url.contains("/404.html")) {
            throw ExtractException("这个搜狐页面不存在或已被删除，请换一个链接")
        }
        // tv.sohu.com 先按原行为（vid 优先、接口不带 site）；www.sohu.com 文章内嵌视频靠 data-bid + site=2
        val isTv = ExtractHttp.hostMatches(url, "tv.sohu.com")
        val vids = vidCandidates(html, url)
        val bids = bidCandidates(html)
        val order = mutableListOf<Pair<String, String>>()
        if (!isTv) bids.forEach { order += it to SITE_ARTICLE }
        vids.forEach { id ->
            if (isTv) {
                order += id to ""
                // 实测 2026-12 起 v4 接口对 tv 视频页的新 vid 也要求 site=2（不带返回 10501），失败后兜底再试一次
                order += id to SITE_ARTICLE
            } else {
                order += id to SITE_ARTICLE
                order += id to ""
            }
        }
        if (isTv) bids.forEach { order += it to SITE_ARTICLE }
        for ((id, site) in order.take(10)) {
            val info = loadInfo(id, site) ?: continue
            if (info.str("video_name").isBlank() && info.str("total_duration").isBlank()) continue
            return SourceRef(
                platform = Platform.SOHU,
                id = id,
                page = 1,
                rawInput = text,
                url = url,
                extra = if (site.isBlank()) emptyMap() else mapOf(EXTRA_SITE to site)
            )
        }
        throw ExtractException(
            if (isTv) "没能从这个链接里找到可播放的搜狐视频（可能是旧版用户视频，或该视频已下架）"
            else "这个搜狐页面里没有找到可播放的视频（纯图文文章或视频已下架），请换一个带视频的搜狐文章链接"
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val info = loadInfo(ref.id, siteOf(ref))
            ?: throw ExtractException("搜狐视频信息获取失败，可能该视频已下架")
        return buildInfo(info, ref)
    }

    internal fun buildInfo(info: JsonObject, ref: SourceRef): VideoInfo {
        val title = info.str("video_name").ifBlank { info.str("video_sub_name") }.ifBlank { "搜狐视频" }
        val cover = listOf("video_big_pic", "cusCoverUrlNew", "bgCover169", "hor_big_pic", "tvPic", "ver_big_pic")
            .map { fixUrl(info.str(it)) }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        val duration = info.str("total_duration").toDoubleOrNull()?.toInt() ?: 0
        val owner = info.str("publish_user_name")
            .ifBlank { info.obj("user")?.str("nickname").orEmpty() }
            .ifBlank { "搜狐视频" }
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = title,
            coverUrl = cover,
            durationSec = duration,
            ownerName = owner,
            pages = listOf(VideoPage(0L, 1, "正片", duration, key = ref.id)),
            platform = Platform.SOHU,
            sourceId = ref.id,
            sourceUrl = ref.url,
            headers = ExtractHttp.headers(referer = ref.url)
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val info = loadInfo(ref.id, siteOf(ref))
            ?: throw ExtractException("搜狐视频信息获取失败，可能该视频已下架")
        val headers = ExtractHttp.headers(referer = ref.url)
        val cands = candidatesOf(info)
        if (cands.isEmpty()) return flashFallback(ref, headers)
        val ordered = if (quality != 0) {
            cands.sortedWith(
                compareBy<Pair<SohuQ, String>> { if (it.first.qn == quality) 0 else 1 }
                    .thenByDescending { it.first.qn }
            )
        } else {
            cands.sortedWith(
                compareBy<Pair<SohuQ, String>> { if (it.first.h264) 0 else 1 }
                    .thenByDescending { it.first.qn }
            )
        }
        var chosen: Pair<SohuQ, String>? = null
        for (c in ordered) {
            if (playlistHasSegments(c.second, headers)) {
                chosen = c
                break
            }
        }
        val pick = chosen ?: throw ExtractException("搜狐返回的播放地址不可用，请稍后重试")
        val fee = feeOf(info)
        val options = cands.map { QualityOption(it.first.qn, it.first.label, fee) }
        val streams = cands.map { (q, u) ->
            MediaStream(
                qualityId = q.qn,
                label = q.label,
                directUrl = u,
                container = "m3u8",
                headers = headers,
                sizeBytes = info.long("file_size_" + q.key).let { if (it > 0L) it else info.long("clips_bytes_" + q.key) }
            )
        }
        return PlayResult(pick.first.qn, options, streams)
    }

    internal fun candidatesOf(info: JsonObject): List<Pair<SohuQ, String>> =
        QUALITIES.mapNotNull { q ->
            val u = info.str("url_" + q.key)
            if (u.startsWith("http")) q to u else null
        }

    internal fun feeOf(info: JsonObject): Boolean =
        info.flag("fee") || info.flag("video_is_fee") || info.flag("isNonMemberTrySee") ||
            info.int("trySeeTime") > 0 || info.str("pay_type").let { it.isNotBlank() && it != "0" }

    /** v4 info 没有整片 m3u8 时的兜底：单段给 mp4 直链，多段直接报错（App 不支持分段拼接）。 */
    private suspend fun flashFallback(ref: SourceRef, headers: Map<String, String>): PlayResult {
        val api = "https://hot.vrs.sohu.com/vrs_flash.action?vid=" + ref.id
        val json = runCatching { ExtractHttp.getJson(api, headers) }
            .getOrElse { throw ExtractException("搜狐播放接口连接失败，请稍后重试") }
        val data = json.obj("data")
        if (json.str("status") != "1" || data == null) {
            throw ExtractException("搜狐视频不可播放（该视频可能已下架，或属于旧版用户视频）")
        }
        val mp4 = data.arr("mp4PlayUrl").mapNotNull { it.strOrEmpty().takeIf { u -> u.startsWith("http") } }
        val clips = data.arr("clipsURL").map { it.strOrEmpty() }
        val su = data.arr("su").map { it.strOrEmpty() }
        if (mp4.size > 1 || clips.size > 1) {
            throw ExtractException(
                "这个搜狐视频是 " + maxOf(mp4.size, clips.size) + " 段分段视频，App 暂不支持分段拼接，请换用其它视频"
            )
        }
        val direct = when {
            mp4.size == 1 -> mp4[0]
            clips.size == 1 -> resolveClip(clips[0], su.firstOrNull().orEmpty(), headers)
            else -> null
        } ?: throw ExtractException("搜狐没有返回可播放的地址，可能该视频需要会员或已下架")
        val stream = MediaStream(
            qualityId = 20,
            label = "标清",
            directUrl = direct,
            container = "mp4",
            headers = headers,
            sizeBytes = data.long("totalBytes")
        )
        return PlayResult(20, listOf(QualityOption(20, "标清", false)), listOf(stream))
    }

    private suspend fun resolveClip(file: String, new: String, headers: Map<String, String>): String? {
        val api = "http://data.vod.itc.cn/?prot=9&file=" + URLEncoder.encode(file, "UTF-8") +
            "&new=" + URLEncoder.encode(new, "UTF-8") + "&prod=h5n&rb=1"
        val json = runCatching { ExtractHttp.getJson(api, headers) }.getOrNull() ?: return null
        return json.str("url").takeIf { it.startsWith("http") }
    }

    /**
     * site 为空走 tv.sohu.com 视频页的老接口形态；
     * site=2 是 www.sohu.com 文章内嵌视频（data-bid）必须的参数——不带会返回 10501「视频不存在」。
     */
    private suspend fun loadInfo(vid: String, site: String = ""): JsonObject? {
        val key = vid + "|" + site
        cache[key]?.let { return it }
        val api = "https://api.tv.sohu.com/v4/video/info/" + vid + ".json" +
            if (site.isBlank()) "" else "?site=" + site
        val json = runCatching { ExtractHttp.getJson(api, ExtractHttp.headers()) }.getOrNull() ?: return null
        val data = json.obj("data") ?: return null
        cache[key] = data
        return data
    }

    internal fun siteOf(ref: SourceRef): String = ref.extra[EXTRA_SITE]?.trim().orEmpty()

    /** 扫页面里所有 bid / data-vid 候选（www.sohu.com 文章内嵌视频用）。 */
    internal fun bidCandidates(html: String): List<String> {
        val out = LinkedHashSet<String>()
        for (re in BID_REGEXES) {
            for (m in re.findAll(html)) out += m.groupValues[1]
        }
        return out.toList()
    }

    private suspend fun playlistHasSegments(url: String, headers: Map<String, String>): Boolean {
        val text = runCatching { ExtractHttp.getText(url, headers) }.getOrNull() ?: return false
        return text.lineSequence().any { it.isNotBlank() && !it.startsWith("#") }
    }

    /** 扫页面里所有 vid 候选：var vid="3357350" / var vid = '78693464' / "vid": 3357350 / vid: '78693464'。 */
    internal fun vidCandidates(html: String, url: String): List<String> {
        val out = LinkedHashSet<String>()
        var i = html.indexOf("vid")
        while (i >= 0) {
            var j = i + 3
            while (j < html.length && html[j].isWhitespace()) j++
            if (j < html.length && (html[j] == '=' || html[j] == ':')) {
                j++
                while (j < html.length && html[j].isWhitespace()) j++
                if (j < html.length && (html[j] == '"' || html[j] == 39.toChar())) j++
                val start = j
                while (j < html.length && html[j].isDigit()) j++
                val digits = html.substring(start, j)
                if (digits.length in 6..12) out += digits
            }
            i = html.indexOf("vid", i + 3)
        }
        val fromUrl = url.substringAfter("/v", "").substringBefore(".shtml")
        if (fromUrl.isNotEmpty() && fromUrl.length in 6..12 && fromUrl.all { it.isDigit() }) out += fromUrl
        return out.toList()
    }

    internal fun fixUrl(u: String): String = when {
        u.isBlank() -> ""
        u.startsWith("//") -> "https:" + u
        u.startsWith("http") -> u
        else -> "https://" + u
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
