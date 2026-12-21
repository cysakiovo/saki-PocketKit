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
import com.saki.videocut.model.VideoStats
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * 抖音（国内版）解析器。国际版 TikTok 走 TiktokExtractor：域名、正则、接口、字段全部不同，两者不互通。
 *
 * 【已实测 2026-12-05，本机直连】
 *  1. 短链：https://v.douyin.com/xxx/ 用 iPhone UA 手动跟随 302
 *     → https://www.iesdouyin.com/share/video/<aweme_id>/?region=CN&...&from_ssr=1
 *  2. 分享页必须两步请求（关键，单次请求永远拿不到视频数据）：
 *     a) GET 分享页，只为收 Set-Cookie（ttwid 等，HttpOnly）
 *     b) 带上一步的全部 Cookie 再 GET 一次
 *     → window._ROUTER_DATA.loaderData["video_(id)/page"].videoInfoRes.item_list[0]
 *  3. 无水印播放地址：
 *     https://aweme.snssdk.com/aweme/v1/play/?video_id=<video.play_addr.uri>&ratio=1080p|720p|540p&line=0|1
 *     302 跳到 douyinvod.com 的 mp4，Range 请求实测 206（ratio 取短边：竖屏 1080p=1080x1920，横屏 1080p=1920x1080）
 *     playwm 是带水印端点（实测与 play 返回同一个文件），只当备用。
 *  4. 已删除 / 私密作品：videoInfoRes.item_list 为空，filter_list[0].detail_msg 给出中文原因。
 *  5. 元数据兜底：主站 https://www.douyin.com/video/<id> 普通 UA 是 WAF 挑战页，
 *     Googlebot UA 才返回静态 SEO 页，取 <script type="application/ld+json"> 的 VideoObject。
 *
 * 风控与时效：整套流程不需要登录；ttwid 由分享页现发，play 地址是 302 跳 CDN，CDN 地址有时效，失败会抛中文异常。
 */
object DouyinExtractor : Extractor {

    override val platform = Platform.DOUYIN

    private const val SHARE_PAGE = "https://www.iesdouyin.com/share/video/"
    private const val SEO_PAGE = "https://www.douyin.com/video/"
    private const val PLAY_API = "https://aweme.snssdk.com/aweme/v1/play/"
    private const val PLAY_WM_API = "https://aweme.snssdk.com/aweme/v1/playwm/"
    private const val HOME = "https://www.douyin.com/"
    private const val GOOGLEBOT_UA =
        "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    /** 分享文案里的链接：带 scheme 的任意链接 + 没写 scheme 的抖音短链 */
    private val URL_RE = Regex("""https?://[^\s"'<>]+""")
    private val BARE_RE =
        Regex("""(?<![\w./])(?:v\.douyin\.com|m\.douyin\.com|www\.douyin\.com|www\.iesdouyin\.com)/[^\s"'<>]*""")

    /** /video/<id>、/share/video/<id>、/note/<id>、/light/<id>、/slides/<id> */
    private val PATH_ID_RE = Regex("""/(?:video|note|light|slides)/(\d{15,25})""")
    /** jingxuan?modal_id=<id> 之类把作品 ID 放在查询参数里的链接 */
    private val QUERY_ID_RE = Regex("""[?&](?:modal_id|item_ids|aweme_id|vid)=(\d{15,25})""")

    private val ROUTER_RE = Regex(
        """window\._ROUTER_DATA\s*=\s*(\{.*?\})\s*</script>""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val RENDER_RE = Regex(
        """<script[^>]*\bid="RENDER_DATA"[^>]*>(.*?)</script>""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val LD_JSON_RE = Regex(
        """<script[^>]*application/ld\+json[^>]*>(.*?)</script>""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val ISO_DURATION_RE = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""")
    private val DATE_TIME_RE = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})""")

    private val TRIM_CHARS = charArrayOf(
        '，', '。', ',', '.', ';', '；', '"', '\'', ')', '）', '】', ']', '!', '！', '?', '？', '、', '~', '…'
    )

    private val pageHeaders: Map<String, String> =
        ExtractHttp.headers(referer = HOME, ua = ExtractHttp.MOBILE_UA)
    private val seoHeaders: Map<String, String> =
        ExtractHttp.headers(referer = HOME, ua = GOOGLEBOT_UA)

    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean =
        urlsIn(text).any { url ->
            isDouyin(url) && (idOf(url) != null || isShortLink(url))
        }

    override suspend fun resolve(text: String): SourceRef = guard {
        val input = urlsIn(text).firstOrNull { isDouyin(it) }
            ?: throw ExtractException("没有找到抖音链接")
        var id = idOf(input)
        if (id == null) {
            val expanded = runCatching { ExtractHttp.expand(input, pageHeaders) }.getOrDefault(input)
            id = idOf(expanded)
        }
        if (id == null) {
            throw ExtractException(
                "没能从这个抖音链接里找到作品 ID（短链展开到 " + ExtractHttp.hostOf(input) +
                    " 就没有下文了），请在抖音 App 里点「复制链接」后重试"
            )
        }
        SourceRef(Platform.DOUYIN, id, 1, text, SHARE_PAGE + id)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = guard {
        val item = item(ref)
        if (item != null) return@guard buildInfo(item, ref.id)
        seoInfo(ref.id)
            ?: throw ExtractException("抖音没有返回视频信息，可能被风控拦截或需要登录，请稍后重试")
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult = guard {
        val item = item(ref)
            ?: throw ExtractException("抖音分享页没有返回视频数据，可能被风控拦截，请稍后重试")
        val video = item.obj("video")
            ?: throw ExtractException("抖音没有返回视频信息，这个视频可能已被删除")
        val playAddr = video.obj("play_addr")
        val uri = playAddr.str("uri")
        val rawUrls = urlListOf(playAddr)
        if (uri.isNullOrBlank() && rawUrls.isEmpty()) {
            if (hasImages(item)) throw ExtractException("这是抖音图文作品，暂不支持解析")
            throw ExtractException("抖音没有返回可播放地址，这个视频可能需要登录或已被删除")
        }

        val width = video.int("width") ?: 0
        val height = video.int("height") ?: 0
        val shortSide = if (width > 0 && height > 0) min(width, height) else 1080
        val tiers = tiersFor(shortSide)
        val current = tiers.firstOrNull { it.first == quality }?.first ?: tiers.first().first
        val headers = pageHeadersOf(ref.id)

        val playUri = uri.orEmpty()
        val streams = tiers.map { (qn, ratio) ->
            val api = if (playUri.isBlank()) null else playUrl(playUri, ratio, 0, false)
            // 分享页原始地址带 ratio 参数，只放进同档位，避免高清晰度档位里混进低清晰度地址
            val rawForTier = rawUrls.filter { ratioOf(it) == ratio }
            val backups = ArrayList<String>()
            if (api != null) {
                // CDN 终态地址：下载器不跟随 302 时用它兜底
                runCatching { ExtractHttp.expand(api, headers) }.getOrNull()
                    ?.takeIf { it != api }
                    ?.let { backups.add(it) }
                backups.add(playUrl(playUri, ratio, 1, false))
                backups.add(playUrl(playUri, ratio, 0, true))
            }
            backups.addAll(rawForTier)
            val direct = api ?: rawForTier.firstOrNull() ?: rawUrls.firstOrNull()
            MediaStream(
                qualityId = qn,
                label = ratio,
                directUrl = direct,
                directBackupUrls = backups.distinct().filter { it != direct },
                headers = headers,
                container = "mp4"
            )
        }
        PlayResult(
            currentQuality = current,
            qualityOptions = tiers.map { QualityOption(it.first, it.second, false) },
            streams = streams
        )
    }

    // ------------------------------------------------------------------ 组装

    internal fun buildInfo(item: JsonObject, id: String): VideoInfo {
        val video = item.obj("video")
        val durationSec = ((video.num("duration") ?: 0.0) / 1000.0).roundToInt().coerceAtLeast(0)
        val desc = item.str("desc")?.trim().orEmpty()
        val title = desc.ifBlank { "抖音视频 $id" }
        val author = item.obj("author")
        val stats = item.obj("statistics")
        return VideoInfo(
            bvid = id,
            aid = 0L,
            title = title,
            coverUrl = coverOf(video).orEmpty(),
            durationSec = durationSec,
            ownerName = author.str("nickname").orEmpty(),
            pages = listOf(VideoPage(0L, 1, "正片", durationSec, key = id)),
            platform = Platform.DOUYIN,
            sourceId = id,
            sourceUrl = SHARE_PAGE + id,
            headers = pageHeadersOf(id),
            desc = desc,
            pubTime = item.num("create_time")?.toLong() ?: 0L,
            stats = VideoStats(
                views = stats.num("play_count")?.toLong() ?: 0L,
                likes = stats.num("digg_count")?.toLong() ?: 0L,
                favorites = stats.num("collect_count")?.toLong() ?: 0L,
                replies = stats.num("comment_count")?.toLong() ?: 0L,
                shares = stats.num("share_count")?.toLong() ?: 0L
            )
        )
    }

    /** 短边决定能要哪些档位：ratio 参数就是短边像素 */
    internal fun tiersFor(shortSide: Int): List<Pair<Int, String>> = when {
        shortSide >= 1080 -> listOf(1080 to "1080p", 720 to "720p", 540 to "540p")
        shortSide >= 720 -> listOf(720 to "720p", 540 to "540p")
        else -> listOf(540 to "540p")
    }

    internal fun playUrl(uri: String, ratio: String, line: Int, watermark: Boolean): String =
        (if (watermark) PLAY_WM_API else PLAY_API) +
            "?video_id=" + uri + "&ratio=" + ratio + "&line=" + line

    /** 从地址里读出 ratio=720p 这类参数，读不到返回空串 */
    internal fun ratioOf(url: String): String =
        Regex("[?&]ratio=(\\d{3,4})p").find(url)?.groupValues?.getOrNull(1)?.let { it + "p" }.orEmpty()

    private fun pageHeadersOf(id: String): Map<String, String> =
        ExtractHttp.headers(referer = SHARE_PAGE + id, ua = ExtractHttp.MOBILE_UA)

    // ------------------------------------------------------------------ 取数

    /** null 表示分享页里没有视频数据（风控 / 结构变化），已删除私密会直接抛中文异常 */
    private suspend fun item(ref: SourceRef): JsonObject? {
        val id = ref.id
        val hit = cache[id]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) return hit.second
        val fetched = fetchShareItem(id)
        if (fetched != null) cache[id] = System.currentTimeMillis() to fetched
        return fetched
    }

    private suspend fun fetchShareItem(id: String): JsonObject? {
        val url = SHARE_PAGE + id
        var holder = routerJson(shareHtml(url))?.let { itemHolder(it) }
        if (holder == null) {
            // ttwid 偶尔会被判无效，换一组 Cookie 再试一次
            holder = routerJson(shareHtml(url))?.let { itemHolder(it) }
        }
        val res = holder ?: return null
        val first = res.arr("item_list")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw ExtractException(deletedMessage(res))
        return first
    }

    /** 两步请求：第一次只收 Cookie，第二次带 Cookie 才有 videoInfoRes */
    private suspend fun shareHtml(url: String): String = withContext(Dispatchers.IO) {
        val client = ExtractHttp.client
        val cookie = runCatching {
            client.newCall(newRequest(url, pageHeaders)).execute().use { r ->
                cookieHeaderOf(r.headers("Set-Cookie"))
            }
        }.getOrNull()
        val headers = if (cookie.isNullOrBlank()) pageHeaders else pageHeaders + ("Cookie" to cookie)
        client.newCall(newRequest(url, headers)).execute().use { r -> r.body?.string().orEmpty() }
    }

    private fun newRequest(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.get().build()
    }

    private fun cookieHeaderOf(setCookies: List<String>): String? =
        setCookies.map { it.substringBefore(';').trim() }
            .filter { it.contains('=') }
            .distinct()
            .joinToString("; ")
            .takeIf { it.isNotBlank() }

    internal fun routerJson(html: String): JsonObject? {
        ROUTER_RE.find(html)?.groupValues?.getOrNull(1)?.let { text ->
            runCatching { ExtractHttp.parseObject(text) }.getOrNull()?.let { return it }
        }
        RENDER_RE.find(html)?.groupValues?.getOrNull(1)?.let { raw ->
            val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            runCatching { ExtractHttp.parseObject(decoded) }.getOrNull()?.let { return it }
        }
        return null
    }

    /** 先按实测路径找 videoInfoRes，再兜底深搜带 item_list 的对象 */
    internal fun itemHolder(root: JsonObject): JsonObject? {
        root.obj("loaderData")?.let { loader ->
            for ((_, value) in loader.entrySet()) {
                val page = value.asObj() ?: continue
                page.obj("videoInfoRes")?.let { return it }
            }
        }
        root.obj("videoInfoRes")?.let { return it }
        root.obj("app")?.obj("videoInfoRes")?.let { return it }
        return deepItemHolder(root, 0)
    }

    private fun deepItemHolder(el: JsonElement?, depth: Int): JsonObject? {
        if (el == null || depth > 8) return null
        if (el.isJsonObject) {
            val obj = el.asJsonObject
            val list = obj.get("item_list")
            if (list != null && list.isJsonArray) return obj
            for ((_, value) in obj.entrySet()) {
                deepItemHolder(value, depth + 1)?.let { return it }
            }
        } else if (el.isJsonArray) {
            for (value in el.asJsonArray) {
                deepItemHolder(value, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun deletedMessage(res: JsonObject): String {
        val filter = res.arr("filter_list")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
        val detail = filter?.str("detail_msg") ?: filter?.str("notice")
        return if (detail.isNullOrBlank()) "这个抖音视频已被删除或设为私密，无法解析" else detail
    }

    private fun hasImages(item: JsonObject): Boolean = (item.arr("images")?.size() ?: 0) > 0

    /** 主站 SEO 页兜底：只取元数据，拿不到播放地址 */
    private suspend fun seoInfo(id: String): VideoInfo? {
        val html = runCatching { ExtractHttp.getText(SEO_PAGE + id, seoHeaders) }.getOrNull() ?: return null
        val video = LD_JSON_RE.findAll(html)
            .mapNotNull { runCatching { ExtractHttp.parseObject(it.groupValues[1]) }.getOrNull() }
            .firstNotNullOfOrNull { findVideoObject(it, 0) }
            ?: return null
        val name = video.str("name")?.removeSuffix(" - 抖音")?.trim().orEmpty()
        val cover = urlOf(video.get("thumbnailUrl")).orEmpty()
        if (name.isBlank() && cover.isBlank()) return null
        val duration = isoSeconds(video.str("duration"))
        return VideoInfo(
            bvid = id,
            aid = 0L,
            title = name.ifBlank { "抖音视频 $id" },
            coverUrl = cover,
            durationSec = duration,
            ownerName = video.obj("creator").str("name").orEmpty(),
            pages = listOf(VideoPage(0L, 1, "正片", duration, key = id)),
            platform = Platform.DOUYIN,
            sourceId = id,
            sourceUrl = SHARE_PAGE + id,
            headers = pageHeadersOf(id),
            desc = video.str("description").orEmpty(),
            pubTime = parseTime(video.str("uploadDate")),
            stats = VideoStats(
                likes = interactionCount(video, "LikeAction"),
                replies = video.num("commentCount")?.toLong() ?: 0L
            )
        )
    }

    private fun findVideoObject(el: JsonElement?, depth: Int): JsonObject? {
        if (el == null || depth > 6) return null
        if (el.isJsonObject) {
            val obj = el.asJsonObject
            val type = obj.get("@type")
            val typeName = when {
                type == null || type.isJsonNull -> ""
                type.isJsonPrimitive -> runCatching { type.asString }.getOrDefault("")
                type.isJsonArray -> type.asJsonArray.firstOrNull()
                    ?.let { runCatching { it.asString }.getOrNull() }.orEmpty()
                else -> ""
            }
            if (typeName == "VideoObject") return obj
            for ((_, value) in obj.entrySet()) {
                findVideoObject(value, depth + 1)?.let { return it }
            }
        } else if (el.isJsonArray) {
            for (value in el.asJsonArray) {
                findVideoObject(value, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun interactionCount(video: JsonObject, action: String): Long {
        val list = video.arr("interactionStatistic") ?: return 0L
        for (element in list) {
            val stat = element.asObj() ?: continue
            val type = stat.get("interactionType")
            val name = when {
                type == null || type.isJsonNull -> ""
                type.isJsonPrimitive -> runCatching { type.asString }.getOrDefault("")
                else -> type.asObj().str("@type").orEmpty()
            }
            if (name.endsWith(action)) return stat.num("userInteractionCount")?.toLong() ?: 0L
        }
        return 0L
    }

    private fun isoSeconds(text: String?): Int {
        if (text.isNullOrBlank()) return 0
        val m = ISO_DURATION_RE.find(text) ?: return 0
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val mm = m.groupValues[2].toIntOrNull() ?: 0
        val s = m.groupValues[3].toIntOrNull() ?: 0
        return h * 3600 + mm * 60 + s
    }

    private fun parseTime(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val m = DATE_TIME_RE.find(text) ?: return 0L
        val raw = m.groupValues[1] + "-" + m.groupValues[2] + "-" + m.groupValues[3] +
            "T" + m.groupValues[4] + ":" + m.groupValues[5] + ":" + m.groupValues[6]
        return runCatching {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            format.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            format.parse(raw)?.time?.div(1000L) ?: 0L
        }.getOrDefault(0L)
    }

    // ------------------------------------------------------------------ 链接识别

    private fun urlsIn(text: String): List<String> {
        val result = LinkedHashSet<String>()
        URL_RE.findAll(text).forEach { result.add(it.value.trimEnd(*TRIM_CHARS)) }
        BARE_RE.findAll(text).forEach { result.add("https://" + it.value.trimEnd(*TRIM_CHARS)) }
        return result.filter { it.isNotBlank() }
    }

    private fun isDouyin(url: String): Boolean =
        ExtractHttp.hostMatches(url, "douyin.com", "iesdouyin.com")

    private fun idOf(url: String): String? {
        PATH_ID_RE.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        QUERY_ID_RE.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    private fun isShortLink(url: String): Boolean = ExtractHttp.hostOf(url) == "v.douyin.com"

    // ------------------------------------------------------------------ 字段工具

    private fun coverOf(video: JsonObject?): String? =
        urlOf(video?.get("cover"))
            ?: urlOf(video?.get("origin_cover"))
            ?: urlOf(video?.get("dynamic_cover"))

    private fun urlListOf(obj: JsonObject?): List<String> {
        val list = obj?.get("url_list") ?: return emptyList()
        if (!list.isJsonArray) return emptyList()
        return list.asJsonArray.mapNotNull { urlOf(it) }
    }

    /** 地址字段可能是字符串、字符串数组，或 {url_list / urlList / src / url} 对象 */
    private fun urlOf(el: JsonElement?): String? {
        if (el == null || el.isJsonNull) return null
        if (el.isJsonPrimitive) return runCatching { el.asString }.getOrNull()?.takeIf { it.isNotBlank() }
        if (el.isJsonArray) return el.asJsonArray.firstNotNullOfOrNull { urlOf(it) }
        val obj = el.asObj() ?: return null
        for (key in listOf("url_list", "urlList", "src", "url")) {
            val value = obj.get(key) ?: continue
            urlOf(value)?.let { return it }
        }
        return null
    }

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

    // ------------------------------------------------------------------ 异常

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
        is SocketTimeoutException -> "连接抖音超时，请检查网络后重试"
        is UnknownHostException -> "无法解析抖音域名，请检查网络"
        is SSLException -> "与抖音建立安全连接失败，请检查网络"
        is IOException -> "访问抖音时网络出错，请稍后重试"
        else -> "抖音解析失败（" + e.javaClass.simpleName + "）"
    }
}
