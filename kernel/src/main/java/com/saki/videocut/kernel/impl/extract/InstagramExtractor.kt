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
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Instagram 解析器（未登录路径）。
 *
 * 【未实测（沙箱无出口）】本机 curl 访问 www.instagram.com 全部超时 / TLS 握手失败，
 * 下面的配方照 作者调研笔记与 yt-dlp
 * （commit 6f132dc1cedc22e6349cfb42442b727f3f9a3148）的 instagram.py 移植，字段路径没有任何实测验证。
 *
 * 重要限制：yt-dlp 对这个请求强制 impersonate=True（curl-cffi 的 TLS 指纹），
 * 纯 OkHttp 很可能被 TLS 指纹 / 登录墙拒绝。所以本实现「照写配方 + 失败优雅提示」：
 * 任何一步拿不到数据都抛「Instagram 需要登录或被风控拦截」，绝不把英文异常甩给用户。
 *
 * 请求配方：
 *   1. shortcode → pk：decode_base_n(shortcode, table="ABC...xyz0123456789-_")；
 *      len>28 时先砍掉末尾 28 个字符（源码注释：长 shortcode = 私密帖）
 *   2. GET https://www.instagram.com/ 拿 lsd 令牌（<script id="__eqmc"> 的 l 字段，
 *      或正则 ["LSD",[],{"token":"..."}）与 csrftoken cookie
 *   3. 尽力而为：GET https://www.instagram.com/api/v1/web/get_ruling_for_content/?content_type=MEDIA&target_id=<pk>
 *      响应 status=="ok" 时用它返回的 csrftoken；失败不影响主流程
 *   4. POST https://www.instagram.com/api/graphql（表单）：
 *      lsd / fb_api_caller_class=RelayModern / fb_api_req_friendly_name=PolarisLoggedOutDesktopWWWPostRootContentQuery /
 *      server_timestamps=true / variables={"media_id":"<pk>"} / doc_id=27130156389949648
 *      头：X-FB-Friendly-Name / X-CSRFToken / X-FB-LSD / X-Requested-With: XMLHttpRequest / Referer: 帖子地址
 *   5. 响应：data.xig_polaris_media.if_not_gated_logged_out（可能是数组，取 [0]）
 *      字段：video_versions[]{url,id,type,width,height} / video_duration（秒，浮点）/
 *           image_versions2.candidates[]{url,width,height} / pk / title / caption.text /
 *           user.username / user.full_name / carousel_media[]
 *      video_dash_manifest 是 MPD，App 不支持 DASH，这里不用。
 *   播放头：Referer: https://www.instagram.com/ + 浏览器 UA。
 */
object InstagramExtractor : Extractor {

    override val platform = Platform.INSTAGRAM

    private const val BASE = "https://www.instagram.com"
    private const val API_BASE = "$BASE/api/v1"
    private const val GRAPHQL_URL = "$BASE/api/graphql"
    private const val DOC_ID = "27130156389949648"
    private const val FRIENDLY_NAME = "PolarisLoggedOutDesktopWWWPostRootContentQuery"
    private const val WEB_APP_ID = "936619743392459"
    private const val BLOCKED = "Instagram 需要登录或被风控拦截，暂时无法解析"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val SESSION_TTL_MS = 10 * 60 * 1000L

    private const val B64_TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val SHORTCODE_RE =
        Regex("instagram\\.com(?:/(?!share/)[^/?#]+)?/(?:p|tv|reels?(?!/audio/))/([^/?#&]+)")
    private val LSD_RE = Regex("""\["LSD",\[\],\{"token":"([^"]+)""")
    private val EQMC_RE = Regex(
        """<script[^>]+\bid="__eqmc"[^>]*>(.*?)</script>""",
        RegexOption.DOT_MATCHES_ALL
    )

    private val apiHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Accept" to "*/*",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "X-IG-App-ID" to WEB_APP_ID,
        "X-ASBD-ID" to "359341",
        "X-IG-WWW-Claim" to "0",
        "Origin" to BASE
    )

    /** 拉封面与视频直链要带的请求头 */
    private val mediaHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Referer" to "$BASE/"
    )

    private val productCache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    @Volatile
    private var sessionCache: Pair<Long, Session>? = null

    private class Session(val lsd: String, val cookies: Map<String, String>)

    private class HttpResult(val code: Int, val body: String, val cookies: Map<String, String>)

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (!ExtractHttp.hostMatches(url, "instagram.com", "instagr.am")) return false
        return SHORTCODE_RE.containsMatchIn(url)
    }

    override suspend fun resolve(text: String): SourceRef = guard {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没有找到 Instagram 链接")
        var match = SHORTCODE_RE.find(url)
        if (match == null) {
            url = runCatching { ExtractHttp.expand(url, apiHeaders) }.getOrDefault(url)
            match = SHORTCODE_RE.find(url)
        }
        val shortcode = match?.groupValues?.getOrNull(1)
            ?: throw ExtractException("没有从链接里识别出 Instagram 帖子，请粘贴具体的帖子 / Reels 链接")
        val pk = shortcodeToPk(shortcode)
        SourceRef(
            platform = platform,
            id = shortcode,
            rawInput = text,
            url = "$BASE/p/$shortcode/",
            extra = mapOf("shortcode" to shortcode, "pk" to pk)
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = guard {
        val product = product(ref)
        val media = mainMedia(product)
        val user = product.obj("user")
        val duration = media?.num("video_duration")?.toInt() ?: 0
        val title = cleanTitle(product.obj("caption")?.str("text") ?: product.str("title"))
        VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = title,
            coverUrl = coverOf(media),
            durationSec = duration,
            ownerName = user.str("full_name") ?: user.str("username").orEmpty(),
            pages = listOf(VideoPage(cid = 0L, page = 1, part = "正片", durationSec = duration, key = ref.id)),
            platform = platform,
            sourceId = ref.id,
            sourceUrl = ref.url.ifBlank { "$BASE/p/${ref.id}/" },
            headers = mediaHeaders
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult = guard {
        val product = product(ref)
        val media = mainMedia(product)
            ?: throw ExtractException("这个 Instagram 帖子没有视频可下载（可能是图片）")
        val versions = media.arr("video_versions").objects().filter { it.str("url") != null }
        if (versions.isEmpty()) {
            if (media.str("video_dash_manifest") != null) {
                throw ExtractException("这个 Instagram 视频只提供 DASH 分离流，App 暂不支持")
            }
            throw ExtractException("Instagram 没有返回可用的视频流，可能需要登录或被风控拦截")
        }

        val sorted = versions.sortedByDescending { (it.int("width") ?: 0) * (it.int("height") ?: 0) }
        val picked = LinkedHashMap<Int, JsonObject>()
        var fallback = 0
        for (v in sorted) {
            val h = v.int("height") ?: 0
            val qn = if (h > 0) h else ++fallback
            if (!picked.containsKey(qn)) picked[qn] = v
        }
        val streams = picked.entries
            .sortedByDescending { it.key }
            .map { (qn, v) ->
                MediaStream(
                    qualityId = qn,
                    label = if ((v.int("height") ?: 0) > 0) "${v.int("height")}p" else "默认",
                    directUrl = v.str("url"),
                    container = "mp4",
                    headers = mediaHeaders
                )
            }
        val options = streams.map { QualityOption(qn = it.qualityId, label = it.label, needLogin = false) }
        PlayResult(
            currentQuality = if (quality > 0 && streams.any { it.qualityId == quality }) quality else (streams.firstOrNull()?.qualityId ?: 0),
            qualityOptions = options,
            streams = streams
        )
    }

    // ------------------------------------------------------------------ 内部

    /** shortcode → pk（base64 字符表解码；超过 28 位先砍掉末尾 28 位） */
    private fun shortcodeToPk(shortcode: String): String {
        var code = shortcode
        if (code.length > 28) code = code.substring(0, code.length - 28)
        var pk = BigInteger.ZERO
        val radix = BigInteger.valueOf(64L)
        for (ch in code) {
            val idx = B64_TABLE.indexOf(ch)
            if (idx < 0) throw ExtractException("Instagram 链接里的帖子编号不合法，请检查链接")
            pk = pk.multiply(radix).add(BigInteger.valueOf(idx.toLong()))
        }
        return pk.toString()
    }

    /** 取第一个带视频的媒体（单视频帖就是它本身，轮播帖取第一个视频） */
    private fun mainMedia(product: JsonObject): JsonObject? {
        if (product.arr("video_versions") != null || product.obj("image_versions2") != null) return product
        val carousel = product.arr("carousel_media").objects()
        return carousel.firstOrNull { it.arr("video_versions") != null } ?: carousel.firstOrNull()
    }

    private suspend fun product(ref: SourceRef): JsonObject {
        val hit = productCache[ref.id]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) return hit.second
        val pk = ref.extra["pk"] ?: shortcodeToPk(ref.id)
        val postUrl = ref.url.ifBlank { "$BASE/p/${ref.id}/" }
        val session = session()
        val cookies = LinkedHashMap(session.cookies)

        // 尽力而为：拿 csrftoken，失败不影响主流程
        val rulingUrl = "$API_BASE/web/get_ruling_for_content/?content_type=MEDIA&target_id=$pk"
        runCatching {
            val ruling = rawCall(get(rulingUrl, apiHeaders + cookieHeader(cookies)))
            val ok = runCatching { JsonParser.parseString(ruling.body).asJsonObject }
                .getOrNull()?.get("status")?.let { runCatching { it.asString }.getOrNull() } == "ok"
            if (ok && ruling.cookies["csrftoken"] != null) {
                cookies["csrftoken"] = ruling.cookies["csrftoken"]!!
            }
        }

        val variables = """{"media_id":"$pk"}"""
        val form = FormBody.Builder()
            .add("lsd", session.lsd)
            .add("fb_api_caller_class", "RelayModern")
            .add("fb_api_req_friendly_name", FRIENDLY_NAME)
            .add("server_timestamps", "true")
            .add("variables", variables)
            .add("doc_id", DOC_ID)
            .build()
        val headers = apiHeaders + mapOf(
            "X-FB-Friendly-Name" to FRIENDLY_NAME,
            "X-CSRFToken" to (cookies["csrftoken"] ?: ""),
            "X-FB-LSD" to session.lsd,
            "X-Requested-With" to "XMLHttpRequest",
            "Referer" to postUrl
        ) + cookieHeader(cookies)
        val request = Request.Builder().url(GRAPHQL_URL).apply { headers.forEach { (k, v) -> header(k, v) } }.post(form).build()
        val response = rawCall(request)
        if (response.code !in 200..299) throw ExtractException(BLOCKED)
        val root = runCatching { JsonParser.parseString(response.body).asJsonObject }.getOrNull()
            ?: throw ExtractException(BLOCKED)
        val media = root.obj("data")?.obj("xig_polaris_media")
        val raw = media?.get("if_not_gated_logged_out")
        val product = when {
            raw == null || raw.isJsonNull -> null
            raw.isJsonArray -> raw.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            raw.isJsonObject -> raw.asJsonObject
            else -> null
        }
        if (product == null) {
            val check = media?.obj("api_check") ?: root.obj("api_check")
            val title = check?.str("title").orEmpty()
            val desc = check?.str("description").orEmpty()
            if (title.contains("Restricted", true) || desc.contains("login", true)) {
                throw ExtractException("这个 Instagram 视频需要登录才能看，App 暂不支持登录")
            }
            if (ref.id.length > 28) throw ExtractException("这个 Instagram 帖子是私密帖，需要登录才能看")
            throw ExtractException(BLOCKED)
        }
        productCache[ref.id] = System.currentTimeMillis() to product
        return product
    }

    private suspend fun session(): Session {
        val cached = sessionCache
        if (cached != null && System.currentTimeMillis() - cached.first < SESSION_TTL_MS) return cached.second
        val home = rawCall(get("$BASE/", apiHeaders))
        if (home.code !in 200..299) throw ExtractException(BLOCKED)
        val lsd = LSD_RE.find(home.body)?.groupValues?.getOrNull(1)
            ?: EQMC_RE.find(home.body)?.groupValues?.getOrNull(1)
                ?.let { runCatching { JsonParser.parseString(it).asJsonObject.get("l")?.asString }.getOrNull() }
            ?: throw ExtractException(BLOCKED)
        val session = Session(lsd, home.cookies)
        sessionCache = System.currentTimeMillis() to session
        return session
    }

    private fun get(url: String, headers: Map<String, String>): Request =
        Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()

    private suspend fun rawCall(request: Request): HttpResult = suspendCancellableCoroutine { cont ->
        val call = ExtractHttp.client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        HttpResult(it.code, it.body?.string().orEmpty(), collectCookies(it))
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                    return
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }

    private fun collectCookies(response: Response): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val headers = response.headers
        for (i in 0 until headers.size) {
            if (headers.name(i).equals("Set-Cookie", ignoreCase = true)) {
                val first = headers.value(i).substringBefore(';')
                val idx = first.indexOf('=')
                if (idx > 0) map[first.substring(0, idx).trim()] = first.substring(idx + 1).trim()
            }
        }
        return map
    }

    private fun cookieHeader(cookies: Map<String, String>): Map<String, String> {
        if (cookies.isEmpty()) return emptyMap()
        return mapOf("Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
    }

    private fun coverOf(media: JsonObject?): String {
        val candidates = media?.obj("image_versions2")?.arr("candidates").objects()
        val best = candidates.maxByOrNull { (it.int("width") ?: 0) * (it.int("height") ?: 0) }
        return best?.str("url").orEmpty()
    }

    private fun cleanTitle(text: String?): String {
        val t = text?.replace('\n', ' ')?.trim().orEmpty()
        if (t.isEmpty()) return "Instagram 视频"
        return if (t.length <= 80) t else t.take(80) + "…"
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
        is java.net.SocketTimeoutException -> "连接 Instagram 超时，请检查网络后重试"
        is java.net.UnknownHostException -> "无法解析 Instagram 域名，请检查网络"
        is javax.net.ssl.SSLException -> "与 Instagram 建立安全连接失败（可能被风控拦截），请检查网络"
        is java.io.IOException -> "访问 Instagram 时网络出错，请稍后重试"
        else -> "Instagram 解析失败（${e.javaClass.simpleName}）"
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
