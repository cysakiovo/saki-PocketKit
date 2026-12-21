package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 微博视频解析器（weibo.com / m.weibo.cn / video.weibo.com / t.cn）。
 *
 * 全部配方均为本机实测（2026-12-05，curl + python，UA = Chrome 126 桌面），实测样例：
 * - bid：https://weibo.com/7827771738/N4xlMvjhI → duration 918s，playback_list 3 条视频（1080P / 720P / 720P）+ 1 条 image/jpeg 预览图
 * - mid：https://m.weibo.cn/detail/4189191225395228 → duration 53s，playback_list 2 条（480P / 360P）
 * - 老视频（秒拍）：https://weibo.com/0/4224132150961381 → duration 275s，playback_list 为空，只有 media_info 兜底直链
 * - 非视频微博：https://m.weibo.cn/detail/5120561132606436 → 无 page_info
 * - tv 组件：https://weibo.com/tv/show/1034:4797699866951785 → component 接口换回 mid=4797700463137878
 * - 短链：http://t.cn/RHbmjzW → 302 Location: https://video.weibo.com/show?fid=1034:633c288cc043d0ca7808030f1157da64
 *
 * 流程：
 * 1. t.cn 短链用 ExtractHttp.expand() 手动跟随 302 展开（t.cn 用 HEAD 会返回 200 text/plain，必须 GET）。
 * 2. 访客凭证：POST https://passport.weibo.com/visitor/genvisitor（cb=gen_callback，JSONP）拿 tid，
 *    再 GET https://passport.weibo.com/visitor/visitor?a=incarnate&t=<tid>&w=2&c=100&cb=cross_domain 拿 data.sub / data.subp，
 *    拼成 Cookie: SUB=...; SUBP=...（缓存 10 分钟；只带 SUB 也实测 ok=1）。
 * 3. 详情：GET https://weibo.com/ajax/statuses/show?id=<mid 或 bid>（Referer: https://weibo.com/ + 访客 Cookie）。
 *    无 Cookie 时该接口返回 Sina Visitor System 的 HTML；失败时回落 m.weibo.cn/statuses/show?id=（无 Cookie 也可，
 *    但只有 stream_url / stream_url_hd，且 page_pic 是对象 {url}）。
 * 4. 清晰度：page_info.media_info.playback_list[].play_info.{quality_desc,label,mime,width,height,size,url}，
 *    必须按 mime 过滤掉 image/jpeg 的 scrubber_hd 占位；playback_list 为空时用
 *    stream_url_hd / mp4_hd_url / h265_mp4_hd / hevc_mp4_720p / stream_url / mp4_sd_url 兜底。
 * 5. 直链下载**必须**带 Referer: https://weibo.com/ + 浏览器 UA（实测 Range 请求：带 Referer 206 video/mp4，
 *    只带 UA 不带 Referer → 403 text/html）。
 *
 * 已知限制：
 * - 仅登录可见 / 仅好友可见的微博拿不到（接口返回 ok=0 且 url 含 login），会抛中文提示。
 * - t.cn 展开后若落到 video.weibo.com/show?fid=... 需要走 tv 组件接口换 mid；该接口同样需要访客 Cookie。
 */
object WeiboExtractor : Extractor {

    override val platform = Platform.WEIBO

    private const val PAGE_REFERER = "https://weibo.com/"
    private const val VISITOR_REFERER = "https://passport.weibo.com/visitor/visitor"
    private const val STATUS_API = "https://weibo.com/ajax/statuses/show?id="
    private const val MOBILE_STATUS_API = "https://m.weibo.cn/statuses/show?id="
    private const val COMPONENT_API = "https://weibo.com/tv/api/component?page="
    private const val GENVISITOR_API = "https://passport.weibo.com/visitor/genvisitor"
    private const val INCARNATE_API = "https://passport.weibo.com/visitor/visitor"
    private const val VISITOR_FP =
        """{"os":"1","browser":"Chrome126,0,0,0","fonts":"undefined","screenInfo":"1920*1080*24","plugins":""}"""
    private const val COOKIE_TTL_MS = 10 * 60 * 1000L

    /** 拉封面与媒体直链都要用的请求头：Referer 不能少，否则直链 403。 */
    private val STREAM_HEADERS: Map<String, String> = ExtractHttp.headers(referer = PAGE_REFERER)
    private val FORM_MEDIA = "application/x-www-form-urlencoded".toMediaType()

    /** playback_list 为空时的兜底直链字段（按优先级），第二项是展示名，第三项是 qn。 */
    private val FALLBACK_FIELDS = listOf(
        Triple("stream_url_hd", "高清", 720),
        Triple("mp4_hd_url", "高清", 720),
        Triple("h265_mp4_hd", "高清 H265", 720),
        Triple("hevc_mp4_720p", "720P H265", 720),
        Triple("stream_url", "标清", 480),
        Triple("mp4_sd_url", "标清", 480)
    )

    private val FID_PATH_REGEX = Regex("""/tv/show/(\d+:[0-9a-f]+)""", RegexOption.IGNORE_CASE)
    private val TAG_REGEX = Regex("<[^>]*>")
    private val SPACE_REGEX = Regex("\\s+")

    @Volatile
    private var cachedCookie: String? = null

    @Volatile
    private var cachedCookieAt = 0L

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, "weibo.com", "weibo.cn", "t.cn")
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从文案里找到微博链接")
        if (ExtractHttp.hostMatches(url, "t.cn")) {
            // t.cn → video.weibo.com/show?fid=... → passport 访客页：必须逐跳跟并在离开 t.cn 时停下
            val expanded = runCatching { expandShortLink(url) }.getOrNull()
            if (expanded.isNullOrBlank() || ExtractHttp.hostMatches(expanded, "t.cn")) {
                throw ExtractException("微博短链展开失败，请换一条链接再试")
            }
            url = unwrapVisitorUrl(expanded)
        } else {
            url = unwrapVisitorUrl(url)
        }
        val parsed = parseId(url) ?: throw ExtractException("没能从链接里认出微博视频，请粘贴微博视频页面的链接")
        val fid = parsed.fid
        if (fid != null) {
            val mid = resolveFid(fid)
            return SourceRef(
                platform = platform,
                id = mid,
                rawInput = text,
                url = url,
                extra = mapOf("fid" to fid, "idType" to "mid")
            )
        }
        return SourceRef(
            platform = platform,
            id = parsed.id,
            rawInput = text,
            url = url,
            extra = mapOf("idType" to parsed.type)
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        return buildInfo(showStatus(ref.id), ref)
    }

    internal fun buildInfo(status: JsonObject, ref: SourceRef): VideoInfo {
        val pageInfo = status.obj("page_info") ?: throw ExtractException("这条微博没有视频")
        val mediaInfo = pageInfo.obj("media_info") ?: throw ExtractException("这条微博没有视频")
        if (!hasVideo(mediaInfo)) throw ExtractException("这条微博没有视频")
        val duration = mediaInfo.int("duration")
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = titleOf(status, pageInfo),
            coverUrl = coverOf(pageInfo),
            durationSec = duration,
            ownerName = status.obj("user")?.str("screen_name").orEmpty(),
            pages = listOf(VideoPage(cid = 0L, page = 1, part = "正片", durationSec = duration, key = ref.id)),
            platform = platform,
            sourceId = status.str("idstr") ?: status.str("mid") ?: ref.id,
            sourceUrl = ref.url.ifBlank { "https://weibo.com/detail/" + ref.id },
            headers = STREAM_HEADERS
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val status = showStatus(ref.id)
        val pageInfo = status.obj("page_info") ?: throw ExtractException("这条微博没有视频")
        val mediaInfo = pageInfo.obj("media_info") ?: throw ExtractException("这条微博没有视频")
        val streams = buildStreams(mediaInfo)
        if (streams.isEmpty()) throw ExtractException("这条微博的视频地址拿不到，可能需要登录才能观看")
        val options = streams.map { QualityOption(qn = it.qualityId, label = it.label, needLogin = false) }
        val current = if (quality != 0 && streams.any { it.qualityId == quality }) quality else streams.first().qualityId
        return PlayResult(currentQuality = current, qualityOptions = options, streams = streams)
    }

    // ---------------------------------------------------------------- 详情

    private suspend fun showStatus(id: String): JsonObject {
        showViaWeb(id)?.let { return it }
        showViaMobile(id)?.let { return it }
        throw ExtractException("没能拿到这条微博的内容，可能需要登录、已被删除或网络不通")
    }

    /** PC 端 ajax 接口：需要访客 Cookie；返回 HTML（访客系统页）时刷新 Cookie 再试一次。 */
    private suspend fun showViaWeb(id: String): JsonObject? {
        var cookie = visitorCookie()
        repeat(2) { attempt ->
            val text = runCatching {
                ExtractHttp.getText(STATUS_API + id, ExtractHttp.headers(referer = PAGE_REFERER, cookie = cookie))
            }.getOrNull()
            val json = text?.let { parseJsonOrNull(it) }
            if (json != null) {
                if (isFailed(json)) {
                    if (json.str("url").orEmpty().contains("login", ignoreCase = true)) {
                        throw ExtractException("这条微博需要登录才能查看，暂不支持解析")
                    }
                    return null
                }
                return json
            }
            if (attempt == 0) cookie = visitorCookie(force = true)
        }
        return null
    }

    /** m 站兜底：不需要 Cookie，但 media_info 里只有 stream_url / stream_url_hd。 */
    private suspend fun showViaMobile(id: String): JsonObject? {
        val text = runCatching {
            ExtractHttp.getText(
                MOBILE_STATUS_API + id,
                ExtractHttp.headers(
                    referer = "https://m.weibo.cn/detail/" + id,
                    extra = mapOf("X-Requested-With" to "XMLHttpRequest", "MWeibo-Pwa" to "1")
                )
            )
        }.getOrNull() ?: return null
        val json = parseJsonOrNull(text) ?: return null
        if (isFailed(json)) return null
        return json.obj("data") ?: json
    }

    private fun isFailed(json: JsonObject): Boolean {
        val ok = json.get("ok") ?: return false
        if (!ok.isJsonPrimitive) return false
        return runCatching { ok.asInt }.getOrDefault(1) == 0
    }

    // ---------------------------------------------------------------- 访客 Cookie

    private suspend fun visitorCookie(force: Boolean = false): String {
        val now = System.currentTimeMillis()
        val cached = cachedCookie
        if (!force && cached != null && now - cachedCookieAt < COOKIE_TTL_MS) return cached
        val fresh = fetchVisitorCookie()
        cachedCookie = fresh
        cachedCookieAt = now
        return fresh
    }

    private suspend fun fetchVisitorCookie(): String {
        val tid = try {
            val body = "cb=gen_callback&fp=" + URLEncoder.encode(VISITOR_FP, "UTF-8")
            val text = postForm(
                GENVISITOR_API,
                body,
                ExtractHttp.headers(
                    referer = VISITOR_REFERER,
                    extra = mapOf("Content-Type" to "application/x-www-form-urlencoded")
                )
            )
            val json = extractJsonp(text, "gen_callback")
            json?.obj("data")?.str("tid") ?: throw ExtractException("微博访客凭证获取失败")
        } catch (e: ExtractException) {
            throw e
        } catch (e: Exception) {
            throw ExtractException("微博访客凭证获取失败，请检查网络后重试")
        }
        val incarnate = try {
            val url = INCARNATE_API + "?a=incarnate&t=" + URLEncoder.encode(tid, "UTF-8") +
                "&w=2&c=100&gc=&cb=cross_domain&from=weibo&_rand=0." + (System.currentTimeMillis() % 1000000L)
            ExtractHttp.getText(url, ExtractHttp.headers(referer = VISITOR_REFERER))
        } catch (e: Exception) {
            throw ExtractException("微博访客凭证获取失败，请检查网络后重试")
        }
        val data = extractJsonp(incarnate, "cross_domain")?.obj("data")
            ?: throw ExtractException("微博访客凭证获取失败，请稍后重试")
        val sub = data.str("sub")
        if (sub.isNullOrBlank()) throw ExtractException("微博访客凭证获取失败，请稍后重试")
        val subp = data.str("subp")
        return if (subp.isNullOrBlank()) "SUB=" + sub else "SUB=" + sub + "; SUBP=" + subp
    }

    // ---------------------------------------------------------------- tv 组件（fid → mid）

    private suspend fun resolveFid(fid: String): String {
        val page = "/tv/show/" + fid
        val body = """data={"Component_Play_Playinfo":{"oid":"""" + fid + """"}}"""
        var cookie = visitorCookie()
        repeat(2) { attempt ->
            val text = runCatching {
                postForm(
                    COMPONENT_API + URLEncoder.encode(page, "UTF-8"),
                    body,
                    ExtractHttp.headers(
                        referer = PAGE_REFERER.trimEnd('/') + page,
                        cookie = cookie,
                        extra = mapOf(
                            "Content-Type" to "application/x-www-form-urlencoded",
                            "X-Requested-With" to "XMLHttpRequest"
                        )
                    )
                )
            }.getOrNull()
            val mid = text?.let { parseJsonOrNull(it) }
                ?.obj("data")?.obj("Component_Play_Playinfo")?.str("mid")
            if (!mid.isNullOrBlank()) return mid
            if (attempt == 0) cookie = visitorCookie(force = true)
        }
        throw ExtractException("这个微博视频链接需要登录才能解析，请换一条试试")
    }

    // ---------------------------------------------------------------- 流

    internal data class Candidate(val url: String, val height: Int, val size: Long, val label: String, val qn: Int)

    internal fun isVideoMime(mime: String): Boolean =
        mime.isEmpty() || mime.startsWith("video") || mime.contains("mpegurl")

    /** 老视频的 H265 兜底地址是 .m3u8，交给 App 自带的 HlsDownloader。 */
    internal fun containerOf(url: String): String =
        if (url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) "m3u8" else "mp4"

    internal fun hasVideo(mediaInfo: JsonObject): Boolean {
        val list = mediaInfo.get("playback_list")?.takeIf { it.isJsonArray }?.asJsonArray
        if (list != null) {
            for (element in list) {
                val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val info = item.obj("play_info") ?: item
                val mime = info.str("mime").orEmpty().lowercase()
                if (info.str("url") != null && isVideoMime(mime)) return true
            }
        }
        return FALLBACK_FIELDS.any { mediaInfo.str(it.first) != null }
    }

    internal fun buildStreams(mediaInfo: JsonObject): List<MediaStream> {
        val candidates = LinkedHashMap<String, Candidate>()
        val list = mediaInfo.get("playback_list")?.takeIf { it.isJsonArray }?.asJsonArray
        list?.forEach { element ->
            val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val info = item.obj("play_info") ?: item
            val url = info.str("url") ?: return@forEach
            val mime = info.str("mime").orEmpty().lowercase()
            // scrubber_hd 之类的预览图（image/jpeg）没有可用地址，必须跳过
            if (!isVideoMime(mime)) return@forEach
            val height = info.int("height")
            val size = info.long("size")
            val label = when {
                height >= 2160 -> "4K"
                height >= 1440 -> "2K"
                height > 0 -> height.toString() + "P"
                !info.str("quality_desc").isNullOrBlank() -> info.str("quality_desc")!!
                !info.str("label").isNullOrBlank() -> info.str("label")!!
                else -> "默认"
            }
            val previous = candidates[url]
            if (previous == null || previous.size < size) {
                candidates[url] = Candidate(url, height, size, label, if (height > 0) height else 0)
            }
        }
        if (candidates.isEmpty()) {
            // 秒拍等老视频：playback_list 为空，只有 media_info 里的直链字段
            FALLBACK_FIELDS.forEach { (field, label, qn) ->
                val url = mediaInfo.str(field) ?: return@forEach
                if (!candidates.containsKey(url)) {
                    candidates[url] = Candidate(url, qn, 0L, label, qn)
                }
            }
        }
        if (candidates.isEmpty()) return emptyList()
        val ordered = candidates.values.sortedWith(
            compareByDescending<Candidate> { it.height }.thenByDescending { it.size }
        )
        val used = HashSet<Int>()
        return ordered.mapIndexed { index, candidate ->
            var qn = candidate.qn
            if (qn <= 0) qn = 900 + index
            while (!used.add(qn)) qn++
            MediaStream(
                qualityId = qn,
                label = candidate.label,
                directUrl = candidate.url,
                sizeBytes = candidate.size,
                headers = STREAM_HEADERS,
                container = containerOf(candidate.url)
            )
        }
    }

    // ---------------------------------------------------------------- 字段工具

    internal fun titleOf(status: JsonObject, pageInfo: JsonObject): String {
        val text = status.str("text")?.let { stripHtml(it) }
        val raw = text?.takeIf { it.isNotBlank() }
            ?: pageInfo.str("page_title")?.takeIf { it.isNotBlank() }
            ?: "微博视频"
        return if (raw.length > 80) raw.take(80) + "…" else raw
    }

    internal fun stripHtml(html: String): String = TAG_REGEX.replace(html, "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .let { SPACE_REGEX.replace(it, " ") }
        .trim()

    /** PC 接口的 page_pic 是字符串，m 站是对象 {url}。 */
    internal fun coverOf(pageInfo: JsonObject): String {
        val pic = pageInfo.get("page_pic") ?: return ""
        return when {
            pic.isJsonPrimitive -> runCatching { pic.asString }.getOrDefault("")
            pic.isJsonObject -> pic.asJsonObject.str("url").orEmpty()
            else -> ""
        }
    }

    internal data class ParsedId(val id: String, val type: String, val fid: String? = null)

    internal fun parseId(url: String): ParsedId? {
        FID_PATH_REGEX.find(url)?.let { return ParsedId("", "fid", it.groupValues[1]) }
        ExtractHttp.queryParam(url, "fid")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.takeIf { it.contains(':') }
            ?.let { return ParsedId("", "fid", it) }
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.size >= 2) {
            val head = segments[0]
            val tail = segments[1]
            if (head.equals("detail", ignoreCase = true) || head.equals("status", ignoreCase = true)) {
                return ParsedId(tail, if (tail.all { it.isDigit() }) "mid" else "bid")
            }
            if (head.all { it.isDigit() }) {
                // https://weibo.com/{uid}/{bid} 或 https://weibo.com/0/{mid}
                return ParsedId(tail, if (tail.all { it.isDigit() }) "mid" else "bid")
            }
        }
        val queryId = ExtractHttp.queryParam(url, "id") ?: ExtractHttp.queryParam(url, "mid")
        if (!queryId.isNullOrBlank()) {
            return ParsedId(queryId, if (queryId.all { it.isDigit() }) "mid" else "bid")
        }
        return null
    }

    private fun parseJsonOrNull(text: String): JsonObject? =
        runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()

    /** 取出 window.xxx && xxx({...}); 里的 JSON；不是 JSONP 时按纯 JSON 试一次。 */
    internal fun extractJsonp(text: String, callback: String): JsonObject? {
        val start = text.indexOf(callback + "(")
        if (start < 0) return parseJsonOrNull(text)
        val from = start + callback.length + 1
        val end = text.lastIndexOf(')')
        if (end <= from) return null
        return parseJsonOrNull(text.substring(from, end))
    }

    private fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.str(name: String): String? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive) return null
        val value = runCatching { element.asString }.getOrNull()?.trim()
        return value?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.int(name: String): Int {
        val element = get(name) ?: return 0
        if (!element.isJsonPrimitive) return 0
        return runCatching { element.asInt }.getOrDefault(0)
    }

    private fun JsonObject.long(name: String): Long {
        val element = get(name) ?: return 0L
        if (!element.isJsonPrimitive) return 0L
        return runCatching { element.asLong }.getOrDefault(0L)
    }

    // ---------------------------------------------------------------- 短链

    /** 逐跳跟随 t.cn 的 302，一旦跳到非 t.cn 域名就停（继续跟会落到 passport 访客页）。 */
    private suspend fun expandShortLink(url: String): String {
        var current = url
        repeat(5) {
            val next = redirectLocation(current) ?: return current
            if (!ExtractHttp.hostMatches(next, "t.cn")) return next
            current = next
        }
        return current
    }

    private suspend fun redirectLocation(url: String): String? = suspendCancellableCoroutine { cont ->
        val builder = Request.Builder().url(url)
        ExtractHttp.headers().forEach { (key, value) -> builder.header(key, value) }
        val call = ExtractHttp.noRedirectClient.newCall(builder.get().build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ExtractException("微博短链展开失败，请检查网络后重试"))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val location = if (r.code in 300..399) r.header("Location") else null
                    val resolved = location?.let { resolveUrl(url, it) }
                    if (cont.isActive) cont.resume(resolved)
                }
            }
        })
    }

    private fun resolveUrl(base: String, location: String): String =
        runCatching { URI(base).resolve(location).toString() }.getOrDefault(location)

    /** passport 访客页把真实地址放在 url 参数里（URL 编码）。 */
    private fun unwrapVisitorUrl(url: String): String {
        if (!ExtractHttp.hostMatches(url, "passport.weibo.com")) return url
        val inner = ExtractHttp.queryParam(url, "url") ?: return url
        val decoded = runCatching { URLDecoder.decode(inner, "UTF-8") }.getOrDefault(inner)
        return if (decoded.startsWith("http")) decoded else url
    }

    // ---------------------------------------------------------------- HTTP

    /** 表单 POST，返回原始文本（访客凭证接口是 JSONP，ExtractHttp.postJson 用不了）。 */
    private suspend fun postForm(url: String, body: String, headers: Map<String, String>): String =
        suspendCancellableCoroutine { cont ->
            val builder = Request.Builder().url(url)
            headers.forEach { (key, value) -> builder.header(key, value) }
            val call = ExtractHttp.client.newCall(builder.post(body.toRequestBody(FORM_MEDIA)).build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(ExtractException("微博接口连不上，请检查网络后重试"))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        val text = r.body?.string().orEmpty()
                        if (cont.isActive) cont.resume(text)
                    }
                }
            })
        }
}
