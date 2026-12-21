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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

// 知乎解析器。
//
// 本机 curl 实测（2026-12-05，浏览器 UA，国内云主机）：
// 1. 知乎视频（zvideo）接口可用、无需登录：
//    https://www.zhihu.com/api/v4/zvideos/{zid} → 200（带/不带 Referer 都行）；
//    镜像 https://api.zhihu.com/zvideos/{zid} 同样 200。样例 zid=1342930761977176064。
//    顶层键：id、content_id、title、image_url、image_cover、description、excerpt、
//    author{name,…}、published_at、play_count、url、type、zvideo_type、video{…}。
//    video 键：video_id、width、height、duration（秒，样例 146.333）、thumbnail、playlist、status、
//    is_paid、is_trial、play_auth_token。
//    video.playlist 有 fhd / hd / ld / sd 四档，每档字段 play_url、url、bitrate、duration、format、
//    fps、size、height、width、channels、sample_rate。
//    样例：fhd 1920x1080 bitrate 944383 size 17274307；hd 1280x720 bitrate 582593 size 10656588；
//    ld 与 sd 同为 848x478 bitrate 377763 size 6909915（所以按 play_url 去重）。
//    play_url 形如 https://vdn3.vzuu.com/FHD/….mp4?auth_key=…&bu=…&c=avc.0.0（限时签名）。
//    实测 Range: bytes=0-1023 → 206 video/mp4 1024（带/不带 Referer 都通）。
// 2. 视频回答 / 专栏视频的 video_id 走 lens 接口（无需登录）：
//    https://lens.zhihu.com/api/videos/{video_id} → 200（注意是 video_id，不是 zvideo id）。
//    顶层键：playlist、title、cover_info{width,thumbnail}、duration、id、misc_info。
//    playlist 只有 ld / hd / sd（没有 fhd），每档键 watermarked、maxbitrate、format、play_url、
//    height、channels、width、sample_rate、fps、duration、bitrate、size；Range 实测 206 video/mp4 1024。
// 3. 以下配方实测不可用，不要再试：
//    api.zhihu.com/video/{id}、api.zhihu.com/videos/{id} → 404 {"error":{"message":"URL 不存在","code":4040}}；
//    www.zhihu.com/api/v4/videos/{id} → 404 HTML；
//    www.zhihu.com/api/v4/zvideos/{video_id}（拿 video_id 当 zid）→ 404 {"error":{"code":4041,…}}；
//    lens.zhihu.com/api/videos/{zvideo_id}（拿 zid 当 video_id）→ 403 {"error":{"message":"视频不存在",…}}；
//    www.zhihu.com/api/v4/answers/{aid} → {"error":{"need_login":true,"redirect":"…/account/unhuman?…"}}；
//    www.zhihu.com/api/v4/articles/{pid} → 403 {"error":{"message":"请求参数异常，请升级客户端后重试。","code":10003}}；
//    所有 HTML 页面（www.zhihu.com/question/…、/zvideo/…、zhuanlan.zhihu.com/p/…）→ 403 反爬页
//    （约 584 字节，含 <meta id="zh-zse-ck" …>），没有 __INITIAL_STATE__；www.zhihu.com/ → 302 /signin。
// 4. 因此：zvideo（实测通）与 video_id 直连 lens（实测通）是主路径；
//    视频回答 / 专栏视频只能「抓页面找 video_id 再走 lens」，本机被反爬挡住，属于源码级实现、未实测，
//    页面被拦时抛中文异常并提示改用知乎视频页链接。
// 5. 知乎没有数字 qn，按 playlist 档位名给稳定编号：fhd=108、hd=72、ld=54、sd=36（与 AcFun 的
//    1080→108 / 720→72 / 540→54 / 360→36 保持一致），未知档位按 height 兜底。
//    直链是带音轨的单文件 mp4，container 填 "mp4"；auth_key 是限时签名，所以每次 fetchPlay 都重新拉接口，不缓存。
object ZhihuExtractor : Extractor {

    override val platform = Platform.ZHIHU

    private const val HOME = "https://www.zhihu.com/"
    private const val ZVIDEO_API = "https://www.zhihu.com/api/v4/zvideos/"
    private const val ZVIDEO_API_ALT = "https://api.zhihu.com/zvideos/"
    private const val LENS_API = "https://lens.zhihu.com/api/videos/"

    private val ZVIDEO_REGEX = Regex("""zhihu\.com/zvideo/(\d+)""", RegexOption.IGNORE_CASE)
    private val VIDEO_REGEX = Regex("""zhihu\.com/video/(\d+)""", RegexOption.IGNORE_CASE)
    private val ANSWER_REGEX = Regex("""zhihu\.com/(?:question/\d+/)?answer/(\d+)""", RegexOption.IGNORE_CASE)
    private val ARTICLE_REGEX = Regex("""zhuanlan\.zhihu\.com/p/(\d+)""", RegexOption.IGNORE_CASE)

    // 页面里找 video_id 的几种写法（视频回答 / 专栏视频，未实测）。
    private val VIDEO_ID_REGEXES = listOf(
        Regex("\"video_id\"\\s*:\\s*\"(\\d+)\""),
        Regex("\"videoId\"\\s*:\\s*\"(\\d+)\""),
        Regex("data-video-id=\"(\\d+)\""),
        Regex("lens\\.zhihu\\.com/api/videos/(\\d+)")
    )

    private data class ZhData(
        val title: String,
        val cover: String,
        val durationSec: Int,
        val owner: String,
        val sourceUrl: String,
        val playlist: JsonObject?
    )

    private data class ZhRep(
        val qn: Int,
        val label: String,
        val url: String,
        val size: Long,
        val bitrate: Long
    )

    // matches 不发网络请求：只看域名 + 链接形态。
    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (!isZhihuHost(url)) return false
        return kindOf(url) != null
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没有找到知乎链接")
        if (ExtractHttp.hostOf(url).lowercase() == "link.zhihu.com") {
            val target = ExtractHttp.queryParam(url, "target")
            if (!target.isNullOrBlank()) url = target
        }
        if (kindOf(url) == null) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers(referer = HOME)) }.getOrDefault(url)
        }
        val kind = kindOf(url)
            ?: throw ExtractException("不是知乎视频链接，目前只支持知乎视频、视频回答和专栏视频")
        return SourceRef(Platform.ZHIHU, kind.first + "_" + kind.second, 1, text, url)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val kind = ref.id.substringBefore("_")
        val numId = ref.id.substringAfter("_")
        val pageUrl = ref.url.ifBlank { fallbackUrl(kind, numId) }
        val headers = ExtractHttp.headers(referer = pageUrl)
        val data = loadData(kind, numId, pageUrl, headers)
        val duration = if (data.durationSec > 0) data.durationSec else 0
        return VideoInfo(
            bvid = ref.id,
            aid = numId.toLongOrNull() ?: 0L,
            title = data.title.ifBlank { "知乎视频" },
            coverUrl = data.cover,
            durationSec = duration,
            ownerName = data.owner.ifBlank { "知乎用户" },
            pages = listOf(VideoPage(0L, 1, "正片", duration, key = ref.id)),
            platform = Platform.ZHIHU,
            sourceId = numId,
            sourceUrl = data.sourceUrl.ifBlank { pageUrl },
            headers = headers
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val kind = ref.id.substringBefore("_")
        val numId = ref.id.substringAfter("_")
        val pageUrl = ref.url.ifBlank { fallbackUrl(kind, numId) }
        val headers = ExtractHttp.headers(referer = pageUrl)
        val data = loadData(kind, numId, pageUrl, headers)
        val playlist = data.playlist ?: throw ExtractException("知乎视频没有播放信息")
        val reps = parsePlaylist(playlist)
        if (reps.isEmpty()) throw ExtractException("知乎视频没有可用的播放地址")
        val ordered = if (quality > 0) {
            reps.filter { it.qn == quality } + reps.filter { it.qn != quality }
        } else {
            reps
        }
        val pick = ordered.firstOrNull { rangeOk(it.url, headers) }
            ?: throw ExtractException("知乎视频地址已失效，请重新解析")
        val options = reps.map { QualityOption(it.qn, it.label, false) }
        val streams = reps.map {
            MediaStream(
                qualityId = it.qn,
                label = it.label,
                codecId = 7,
                directUrl = it.url,
                sizeBytes = it.size,
                videoBandwidth = it.bitrate,
                headers = headers,
                container = "mp4"
            )
        }
        return PlayResult(pick.qn, options, streams)
    }

    private fun isZhihuHost(url: String): Boolean {
        val host = ExtractHttp.hostOf(url).lowercase()
        return host == "zhihu.com" || host.endsWith(".zhihu.com")
    }

    // 链接形态 → 种类：z=知乎视频、v=video_id 直连、a=视频回答、p=专栏视频。
    private fun kindOf(url: String): Pair<String, String>? {
        ZVIDEO_REGEX.find(url)?.let { return "z" to it.groupValues[1] }
        VIDEO_REGEX.find(url)?.let { return "v" to it.groupValues[1] }
        ANSWER_REGEX.find(url)?.let { return "a" to it.groupValues[1] }
        ARTICLE_REGEX.find(url)?.let { return "p" to it.groupValues[1] }
        return null
    }

    private fun fallbackUrl(kind: String, numId: String): String = when (kind) {
        "z" -> HOME + "zvideo/" + numId
        "v" -> HOME + "video/" + numId
        "a" -> HOME + "answer/" + numId
        "p" -> "https://zhuanlan.zhihu.com/p/" + numId
        else -> HOME
    }

    private suspend fun loadData(
        kind: String,
        numId: String,
        pageUrl: String,
        headers: Map<String, String>
    ): ZhData = when (kind) {
        "z" -> fromZvideo(numId, headers)
        "v" -> fromLens(numId, pageUrl, headers)
        else -> {
            val videoId = scrapeVideoId(pageUrl, headers)
            fromLens(videoId, pageUrl, headers)
        }
    }

    private suspend fun fromZvideo(zid: String, headers: Map<String, String>): ZhData {
        val json = fetchJson(ZVIDEO_API + zid, headers) ?: fetchJson(ZVIDEO_API_ALT + zid, headers)
            ?: throw ExtractException("知乎视频接口不可用，请稍后重试")
        checkError(json)
        val video = json.zhObj("video") ?: throw ExtractException("知乎视频没有播放信息")
        val cover = json.zhStr("image_url")
            .ifBlank { json.zhStr("image_cover") }
            .ifBlank { video.zhStr("thumbnail") }
        return ZhData(
            title = json.zhStr("title"),
            cover = cover,
            durationSec = video.zhDbl("duration").toInt(),
            owner = json.zhObj("author")?.zhStr("name") ?: "",
            sourceUrl = HOME + "zvideo/" + zid,
            playlist = video.zhObj("playlist")
        )
    }

    private suspend fun fromLens(videoId: String, sourceUrl: String, headers: Map<String, String>): ZhData {
        val json = fetchJson(LENS_API + videoId, headers)
            ?: throw ExtractException("知乎视频接口不可用，请稍后重试")
        checkError(json)
        return ZhData(
            title = json.zhStr("title"),
            cover = json.zhObj("cover_info")?.zhStr("thumbnail") ?: "",
            durationSec = json.zhDbl("duration").toInt(),
            owner = "",
            sourceUrl = sourceUrl,
            playlist = json.zhObj("playlist")
        )
    }

    // 视频回答 / 专栏视频：页面里找 video_id（本机被反爬挡住，未实测）。
    private suspend fun scrapeVideoId(pageUrl: String, headers: Map<String, String>): String {
        val html = runCatching { ExtractHttp.getText(pageUrl, headers) }.getOrNull()
            ?: throw ExtractException("知乎页面加载失败，请稍后重试")
        if (html.length < 2048 || html.contains("zh-zse-ck") || html.contains("account/unhuman")) {
            throw ExtractException("知乎页面被反爬拦截（需要登录或验证），暂时无法解析视频回答/专栏视频，请改用知乎视频页链接")
        }
        for (re in VIDEO_ID_REGEXES) {
            val m = re.find(html)
            if (m != null) return m.groupValues[1]
        }
        throw ExtractException("这个知乎页面里没有找到视频，可能不是视频回答或专栏视频")
    }

    private suspend fun fetchJson(url: String, headers: Map<String, String>): JsonObject? =
        runCatching { ExtractHttp.getJson(url, headers) }.getOrNull()

    private fun checkError(json: JsonObject) {
        val err = json.zhObj("error") ?: return
        val msg = err.zhStr("message")
        if (json.zhStr("redirect").isNotBlank() || err.zhFlag("need_login")) {
            throw ExtractException("知乎接口需要登录，暂时无法解析")
        }
        throw ExtractException(if (msg.isBlank()) "知乎接口返回错误" else "知乎接口返回错误：" + msg)
    }

    private fun parsePlaylist(playlist: JsonObject): List<ZhRep> {
        val out = ArrayList<ZhRep>()
        val seen = HashSet<String>()
        for ((key, value) in playlist.entrySet()) {
            val obj = value as? JsonObject ?: continue
            val url = obj.zhStr("play_url").ifBlank { obj.zhStr("url") }
            if (url.isBlank() || !seen.add(url)) continue
            val height = obj.zhInt("height")
            val base = if (height > 0) height.toString() + "P" else key.uppercase()
            out.add(
                ZhRep(
                    qn = qnOf(key, height),
                    label = base + " · " + key.uppercase(),
                    url = url,
                    size = obj.zhLong("size"),
                    bitrate = obj.zhLong("bitrate")
                )
            )
        }
        return out.groupBy { it.qn }
            .map { (_, list) -> list.maxByOrNull { it.bitrate } ?: list.first() }
            .sortedByDescending { it.qn }
    }

    private fun qnOf(key: String, height: Int): Int = when (key.lowercase()) {
        "fhd" -> 108
        "hd" -> 72
        "ld" -> 54
        "sd" -> 36
        else -> when {
            height >= 1080 -> 108
            height >= 720 -> 72
            height >= 540 -> 54
            height > 0 -> 36
            else -> 24
        }
    }

    // 直链验活：Range: bytes=0-1023，200/206 算通。
    private suspend fun rangeOk(url: String, headers: Map<String, String>): Boolean {
        val builder = Request.Builder().url(url).header("Range", "bytes=0-1023")
        for ((k, v) in headers) builder.header(k, v)
        val code = runCatching {
            withContext(Dispatchers.IO) {
                ExtractHttp.client.newCall(builder.build()).execute().use { it.code }
            }
        }.getOrNull()
        return code == 200 || code == 206
    }
}

private fun JsonElement?.zhOrEmpty(): String {
    if (this == null || isJsonNull) return ""
    return runCatching { asString }.getOrDefault("")
}

private fun JsonObject.zhStr(name: String): String = get(name).zhOrEmpty()

private fun JsonObject.zhObj(name: String): JsonObject? = get(name) as? JsonObject

private fun JsonObject.zhInt(name: String): Int =
    get(name)?.takeIf { !it.isJsonNull }?.runCatching { asInt }?.getOrNull() ?: 0

private fun JsonObject.zhLong(name: String): Long =
    get(name)?.takeIf { !it.isJsonNull }?.runCatching { asLong }?.getOrNull() ?: 0L

private fun JsonObject.zhDbl(name: String): Double =
    get(name)?.takeIf { !it.isJsonNull }?.runCatching { asDouble }?.getOrNull() ?: 0.0

private fun JsonObject.zhFlag(name: String): Boolean {
    val el = get(name) ?: return false
    if (el.isJsonNull) return false
    return runCatching { el.asBoolean }.getOrDefault(false)
}
