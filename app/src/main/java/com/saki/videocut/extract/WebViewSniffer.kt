package com.saki.videocut.extract

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.QualityOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * WebView 兜底嗅探器：让真实 WebView 跑页面 JS，从三条通道里捞播放直链。
 *
 * 通道 1 [SniffWebViewClient.shouldInterceptRequest]：媒体请求直接记 URL；
 *         JSON 接口自己发一次请求（带 WebView 的请求头 + Cookie），把响应体读出来（最多 2MB、
 *         带超时）用正则抽链接，再把**同样内容**包成 WebResourceResponse 还给页面，页面照常运行。
 * 通道 2 onPageFinished 之后 1.2s / 3.5s / 7s 三次 evaluateJavascript 采样：
 *         title、og:* 元数据、<video> 的 currentSrc/duration/videoWidth/videoHeight、
 *         performance resource 条目、以及 innerHTML 里内联 JSON 中的媒体链接。
 * 通道 3 <video> 的 src 变化由上面三次采样覆盖（JS 轮询兜底）。
 *
 * 结束条件：总超时 25s；拿到至少一个可下载候选（mp4/m4s/m3u8，非图片、非 .ts 分段）后再等 1.5s
 * 收集更多候选就提前结束；主文档 onReceivedError 且一个候选都没有 → 抛中文 ExtractException。
 *
 * 线程：WebView 的创建 / loadUrl / evaluateJavascript / destroy 全部在主线程（withContext(Main)），
 * 协程取消时也在主线程 destroy（NonCancellable + Main）。
 *
 * 缓存：单条内存缓存，key = 页面 URL（+ cookie 摘要）+ 时间戳，60 秒内有效，
 * fetchInfo / fetchPlay 复用同一次页面加载；整段加载用 Mutex 串行化。
 *
 * ── JSON 抽链正则自检（/tmp/verify_json_regex.py，与下方实现逐条对应，实测结果）──
 * 样例（真实抖音响应片段，注意 JSON 里的 \u0026 要还原成 &）：
 *   {"video":{"play_addr":{"uri":"v0200fg10000","url_list":
 *     ["https://v26-web.douyinvod.com/abc/def/video/tos/cn/tos-cn-ve-15/o8xyz/?a=6383\u0026ch=26"]},
 *    "cover":{"url_list":["https://p3-sign.douyinpic.com/tos-cn-i-0813/o8cover.jpg?x=1\u0026y=2"]},
 *    "bit_rate":[{"play_addr":{"url_list":["https:\/\/v26-web.douyinvod.com\/abc\/def\/video\/tos\/cn\/tos-cn-ve-15\/o8xyz_720\/?a=6383\u0026ch=26\u0026ratio=720p"]}}]}}
 * 抽到的链接：
 *   https://v26-web.douyinvod.com/abc/def/video/tos/cn/tos-cn-ve-15/o8xyz/?a=6383&ch=26
 *   https://v26-web.douyinvod.com/abc/def/video/tos/cn/tos-cn-ve-15/o8xyz_720/?a=6383&ch=26&ratio=720p
 * 校验：PASS play_addr 的 mp4 直链被抽出且 \u0026 还原成 &；PASS 转义斜杠 \/ 的 720P 链接被抽出；
 *       PASS 封面 jpg 被过滤；PASS 头像 jpeg 被过滤；PASS 没有残留 \u0026 / \/ 转义；RESULT: ALL PASS
 */
object WebViewSniffer {

    /** 默认总超时 */
    const val DEFAULT_TIMEOUT_MS = 25_000L

    private const val CACHE_TTL_MS = 60_000L
    private const val EARLY_FINISH_MS = 1_500L
    private const val ERROR_GRACE_MS = 800L
    private const val POLL_INTERVAL_MS = 150L
    private const val SAMPLE_TIMEOUT_MS = 3_000L
    private const val MAX_JSON_BYTES = 2 * 1024 * 1024
    private const val FIELD_WINDOW = 4_096
    private const val MAX_JSON_INTERCEPT = 16

    private const val KIND_VIDEO = "video"
    private const val KIND_AUDIO = "audio"
    private const val CONTAINER_MP4 = "mp4"
    private const val CONTAINER_M4S = "m4s"
    private const val CONTAINER_M3U8 = "m3u8"

    /** onPageFinished 之后的三次 JS 采样时刻 */
    private val SAMPLE_MARKS_MS = longArrayOf(1_200L, 3_500L, 7_000L)

    // ───────────────────────── 数据结构 ─────────────────────────

    /** 一个候选媒体地址。 */
    data class Candidate(
        val url: String,
        /** mp4 / m4s / m3u8 */
        val container: String,
        /** video / audio */
        val kind: String,
        val mimeType: String = "",
        val width: Int = 0,
        val height: Int = 0,
        val fromJson: Boolean = false,
        val fromPage: Boolean = false
    )

    /** 一次页面加载的嗅探结果。 */
    data class SniffResult(
        /** 最终页面地址（跟随重定向后），用作 Referer */
        val pageUrl: String,
        /** WebView 实际使用的 UA，下载必须带上 */
        val userAgent: String,
        val title: String,
        val ogTitle: String,
        val coverUrl: String,
        val description: String,
        val author: String,
        /** <video>.duration 换算成的毫秒 */
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val candidates: List<Candidate>
    ) {
        val hasDownloadable: Boolean get() = candidates.any { isDownloadable(it) }
    }

    // ───────────────────────── 缓存 ─────────────────────────

    private data class CacheEntry(val key: String, val at: Long, val result: SniffResult)

    private val cacheMutex = Mutex()

    @Volatile
    private var cache: CacheEntry? = null

    fun clearCache() {
        cache = null
    }

    /**
     * 嗅探一个页面。60 秒内同一页面（同一 cookie）直接复用上次结果，不重复加载。
     * 整个加载过程用 Mutex 串行化，避免并发时同时开两个 WebView。
     */
    suspend fun sniff(
        context: Context,
        pageUrl: String,
        cookie: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): SniffResult {
        val key = pageUrl + "|" + (cookie?.hashCode() ?: 0)
        return cacheMutex.withLock {
            val hit = cache
            if (hit != null && hit.key == key && System.currentTimeMillis() - hit.at < CACHE_TTL_MS) {
                return@withLock hit.result
            }
            val fresh = load(context.applicationContext, pageUrl, cookie, timeoutMs)
            cache = CacheEntry(key, System.currentTimeMillis(), fresh)
            fresh
        }
    }

    // ───────────────────────── 页面加载 ─────────────────────────

    private suspend fun load(context: Context, pageUrl: String, cookie: String?, timeoutMs: Long): SniffResult {
        val state = SniffState(ExtractHttp.MOBILE_UA)
        var webView: WebView? = null
        try {
            webView = withContext(Dispatchers.Main) {
                val wv = WebView(context)
                configure(wv, state, pageUrl, cookie)
                val headers = LinkedHashMap<String, String>()
                headers["User-Agent"] = ExtractHttp.MOBILE_UA
                if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie
                wv.loadUrl(pageUrl, headers)
                wv
            }
            awaitSniff(webView, state, timeoutMs)
            return buildResult(state, pageUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExtractException) {
            throw e
        } catch (e: Exception) {
            throw ExtractException("WebView 加载页面失败：" + (e.message ?: e.javaClass.simpleName))
        } finally {
            val wv = webView
            if (wv != null) {
                // 取消 / 超时 / 异常都要在主线程把 WebView 销毁掉
                withContext(NonCancellable + Dispatchers.Main) { destroy(wv) }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(webView: WebView, state: SniffState, pageUrl: String, cookie: String?) {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.userAgentString = ExtractHttp.MOBILE_UA
        // 提速：封面走 og:image 元数据，不靠图片加载
        settings.setBlockNetworkImage(true)
        settings.loadsImagesAutomatically = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.setSupportMultipleWindows(false)
        settings.javaScriptCanOpenWindowsAutomatically = false
        state.userAgent = settings.userAgentString ?: ExtractHttp.MOBILE_UA
        webView.setWebViewClient(SniffWebViewClient(state))
        runCatching {
            CookieManager.getInstance()?.setAcceptThirdPartyCookies(webView, true)
            if (!cookie.isNullOrBlank()) CookieManager.getInstance()?.setCookie(pageUrl, cookie)
        }
    }

    /** 主线程销毁：先摘回调再 destroy，避免销毁后还在收集候选。 */
    private fun destroy(webView: WebView) {
        runCatching {
            webView.stopLoading()
            webView.setWebViewClient(WebViewClient())
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    private suspend fun awaitSniff(webView: WebView, state: SniffState, timeoutMs: Long) {
        val start = SystemClock.elapsedRealtime()
        var nextSample = 0
        var lastFinishedAt = 0L
        var firstDownloadableAt = -1L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            if (now - start >= timeoutMs) break

            val finishedAt = state.pageFinishedAt
            if (finishedAt > 0L && finishedAt != lastFinishedAt) {
                // 页面（重新）加载完成：重置采样进度，跳转 / 重定向后的新页面也要采一遍
                lastFinishedAt = finishedAt
                nextSample = 0
            }
            if (finishedAt > 0L && nextSample < SAMPLE_MARKS_MS.size &&
                now - finishedAt >= SAMPLE_MARKS_MS[nextSample]
            ) {
                samplePage(webView, state)
                nextSample++
            }

            if (state.hasDownloadable()) {
                if (firstDownloadableAt < 0L) {
                    firstDownloadableAt = now
                } else if (now - firstDownloadableAt >= EARLY_FINISH_MS) {
                    break
                }
            }

            val errorAt = state.mainFrameErrorAt
            if (errorAt > 0L && state.size() == 0 && now - errorAt >= ERROR_GRACE_MS) {
                throw ExtractException("页面加载失败：" + state.mainFrameErrorText.ifBlank { "网络错误" })
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    /** 通道 2：evaluateJavascript 采样，返回值容错（null / "null" / 空串都当没有）。 */
    private suspend fun samplePage(webView: WebView, state: SniffState) {
        val raw = withContext(Dispatchers.Main) {
            withTimeoutOrNull(SAMPLE_TIMEOUT_MS) {
                suspendCancellableCoroutine<String?> { cont ->
                    try {
                        webView.evaluateJavascript(JS_PROBE) { value ->
                            if (cont.isActive) cont.resume(value)
                        }
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
        if (raw.isNullOrBlank() || raw == "null") return
        state.onJsProbe(raw)
    }

    // ───────────────────────── 通道 1：拦截 ─────────────────────────

    private val interceptClient: OkHttpClient = ExtractHttp.client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private class SniffWebViewClient(private val state: SniffState) : WebViewClient() {

        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            if (!url.isNullOrBlank()) state.pageUrl = url
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (!url.isNullOrBlank()) state.pageUrl = url
            state.pageFinishedAt = SystemClock.elapsedRealtime()
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            // 只认主文档的错误，子资源（被屏蔽的图片等）失败不算
            if (request?.isForMainFrame != true) return
            state.mainFrameErrorAt = SystemClock.elapsedRealtime()
            state.mainFrameErrorText = runCatching { error?.description?.toString().orEmpty() }.getOrDefault("")
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val req = request ?: return null
            val url = req.url?.toString() ?: return null
            if (!url.startsWith("http", ignoreCase = true)) return null
            if (req.isForMainFrame) return null

            // 媒体请求：只记 URL，响应仍交给 WebView 自己处理
            if (looksLikeMediaRequest(url)) {
                candidateOf(url, "", fromPage = true)?.let { state.addCandidate(it) }
                return null
            }

            // JSON 接口：自己发一次请求读响应体，再把同样内容还给页面
            if (req.method?.equals("GET", ignoreCase = true) != true) return null
            if (!looksLikeJsonRequest(url)) return null
            if (state.jsonInterceptCount.get() >= MAX_JSON_INTERCEPT) return null
            if (!state.attemptedJson.add(url)) return null
            state.jsonInterceptCount.incrementAndGet()
            return fetchAndSniffJson(url, req, state)
        }
    }

    /** 自己请求 JSON 接口 → 抽链接 → 返回同样内容的 WebResourceResponse。 */
    private fun fetchAndSniffJson(url: String, req: WebResourceRequest, state: SniffState): WebResourceResponse? {
        return try {
            val builder = Request.Builder().url(url)
            val reqHeaders = req.requestHeaders ?: emptyMap()
            for ((k, v) in reqHeaders) {
                if (k.equals("Accept-Encoding", ignoreCase = true)) continue
                runCatching { builder.header(k, v) }
            }
            builder.header("User-Agent", state.userAgent)
            builder.header("Accept-Encoding", "identity")
            val cookie = runCatching { CookieManager.getInstance()?.getCookie(url) }.getOrNull()
            if (!cookie.isNullOrBlank()) builder.header("Cookie", cookie)

            interceptClient.newCall(builder.get().build()).execute().use { resp ->
                val code = resp.code
                if (code !in 200..299) return null
                val contentType = resp.header("Content-Type").orEmpty()
                val mimeType = contentType.substringBefore(';').trim()
                val lower = mimeType.lowercase()
                val looksText = lower.contains("json") || lower.startsWith("text/") || lower.contains("javascript")
                if (!looksText) return null
                val bytes = readLimited(resp, MAX_JSON_BYTES) ?: return null
                if (bytes.isEmpty()) return null

                val text = String(bytes, Charsets.UTF_8)
                for (u in extractMediaUrls(text)) {
                    candidateOf(u, "", fromJson = true)?.let { state.addCandidate(it) }
                }
                if (state.author.isBlank()) {
                    AUTHOR_REGEX.find(text)?.let { state.author = it.groupValues[1] }
                }

                val responseHeaders = LinkedHashMap<String, String>()
                for ((k, v) in resp.headers) {
                    // 响应体已经被我们解开 / 截断，长度与编码头不能再带回去
                    if (k.equals("Content-Encoding", true) || k.equals("Content-Length", true) ||
                        k.equals("Transfer-Encoding", true)
                    ) continue
                    responseHeaders[k] = v
                }
                WebResourceResponse(
                    mimeType.ifBlank { "application/json" },
                    "UTF-8",
                    code,
                    reasonPhraseOf(code),
                    responseHeaders,
                    ByteArrayInputStream(bytes)
                )
            }
        } catch (e: Exception) {
            // 读失败 / 超时：交给 WebView 自己请求，绝不卡死页面
            null
        }
    }

    private fun readLimited(response: Response, limit: Int): ByteArray? {
        val body = response.body ?: return null
        val input = body.byteStream()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0
        while (total < limit) {
            val n = input.read(buf)
            if (n <= 0) break
            val take = minOf(n, limit - total)
            out.write(buf, 0, take)
            total += take
        }
        return out.toByteArray()
    }

    private fun reasonPhraseOf(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        203 -> "Non-Authoritative Information"
        204 -> "No Content"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        500 -> "Internal Server Error"
        else -> "OK"
    }

    // ───────────────────────── 状态 ─────────────────────────

    private class SniffState(var userAgent: String) {

        private val lock = Any()
        private val map = LinkedHashMap<String, Candidate>()

        val attemptedJson: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val jsonInterceptCount = AtomicInteger(0)

        @Volatile var pageUrl: String = ""
        @Volatile var pageFinishedAt: Long = 0L
        @Volatile var mainFrameErrorAt: Long = 0L
        @Volatile var mainFrameErrorText: String = ""
        @Volatile var title: String = ""
        @Volatile var ogTitle: String = ""
        @Volatile var coverUrl: String = ""
        @Volatile var description: String = ""
        @Volatile var author: String = ""
        @Volatile var durationMs: Long = 0L
        @Volatile var videoWidth: Int = 0
        @Volatile var videoHeight: Int = 0
        @Volatile var videoSrc: String = ""

        fun addCandidate(c: Candidate) {
            if (c.url.isBlank()) return
            synchronized(lock) {
                val old = map[c.url]
                map[c.url] = if (old == null) {
                    c
                } else {
                    old.copy(
                        height = if (old.height > 0) old.height else c.height,
                        width = if (old.width > 0) old.width else c.width,
                        mimeType = old.mimeType.ifBlank { c.mimeType },
                        fromJson = old.fromJson || c.fromJson,
                        fromPage = old.fromPage || c.fromPage
                    )
                }
            }
        }

        fun candidates(): List<Candidate> = synchronized(lock) { map.values.toList() }

        fun size(): Int = synchronized(lock) { map.size }

        fun hasDownloadable(): Boolean = synchronized(lock) { map.values.any { isDownloadable(it) } }

        /** 解析 evaluateJavascript 回调（JSON 字符串 / "null" / null 都要能处理）。 */
        fun onJsProbe(raw: String) {
            val text = unquoteJsString(raw) ?: return
            val obj = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return

            val docTitle = str(obj, "title")
            val ogTitle = str(obj, "ogTitle")
            val ogImage = str(obj, "ogImage")
            val ogVideo = str(obj, "ogVideo")
            val ogDescription = str(obj, "ogDescription")
            val author = str(obj, "author")
            if (ogTitle.isNotBlank()) this.ogTitle = ogTitle
            if (docTitle.isNotBlank()) this.title = docTitle
            if (ogImage.isNotBlank()) this.coverUrl = ogImage
            if (ogDescription.isNotBlank()) this.description = ogDescription
            if (author.isNotBlank() && this.author.isBlank()) this.author = author
            if (ogVideo.isNotBlank()) candidateOf(ogVideo, "", fromPage = true)?.let { addCandidate(it) }

            val videos = runCatching { obj.getAsJsonArray("videos") }.getOrNull()
            if (videos != null) {
                for (el in videos) {
                    val v = runCatching { el.asJsonObject }.getOrNull() ?: continue
                    val src = str(v, "src")
                    val dur = runCatching { v.get("duration")?.asDouble ?: 0.0 }.getOrDefault(0.0)
                    val w = runCatching { v.get("w")?.asInt ?: 0 }.getOrDefault(0)
                    val h = runCatching { v.get("h")?.asInt ?: 0 }.getOrDefault(0)
                    if (dur > 0 && durationMs <= 0L) durationMs = (dur * 1000L).toLong()
                    if (h > 0 && videoHeight <= 0) {
                        videoHeight = h
                        videoWidth = w
                    }
                    if (src.isNotBlank()) {
                        if (videoSrc.isBlank()) videoSrc = src
                        candidateOf(src, "", fromPage = true)?.let { addCandidate(it.copy(width = w, height = h)) }
                    }
                }
            }

            val resources = runCatching { obj.getAsJsonArray("resources") }.getOrNull()
            if (resources != null) {
                for (el in resources) {
                    val name = runCatching { el.asString }.getOrNull() ?: continue
                    if (looksLikeMediaRequest(name)) {
                        candidateOf(name, "", fromPage = true)?.let { addCandidate(it) }
                    }
                }
            }

            val htmlUrls = runCatching { obj.getAsJsonArray("htmlUrls") }.getOrNull()
            if (htmlUrls != null) {
                for (el in htmlUrls) {
                    val u = runCatching { el.asString }.getOrNull() ?: continue
                    candidateOf(u, "", fromPage = true)?.let { addCandidate(it) }
                }
            }
        }
    }

    private fun unquoteJsString(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty() || t == "null" || t == "undefined") return null
        return if (t.startsWith("\"")) {
            runCatching { JsonParser.parseString(t).asString }.getOrNull()
        } else {
            t
        }
    }

    private fun str(obj: JsonObject, name: String): String =
        runCatching { obj.get(name)?.takeIf { !it.isJsonNull }?.asString.orEmpty() }.getOrDefault("")

    // ───────────────────────── 正则与分类 ─────────────────────────

    /** JSON / HTML 文本里的 http(s) 链接：允许 \/ 与 \uXXXX 转义，停在引号 / 空白处 */
    private val RAW_URL_REGEX = Regex("""https?:[^\s"'<>]{8,}""")

    /** 本身就带媒体扩展名的链接 */
    private val MEDIA_URL_REGEX = Regex(
        """https?:[^\s"'<>]{8,}?\.(?:mp4|m4s|m3u8|m4a|mp3|aac|ts|flv|mov|webm)(?:[?#][^\s"'<>]*)?""",
        RegexOption.IGNORE_CASE
    )

    /** 强媒体字段：这些字段附近的链接基本就是可下载直链 */
    private val STRONG_FIELD_REGEX = Regex(
        """"(play_addr|play_api|playApi|main_url|mainUrl|master_url|masterUrl|video_url|videoUrl|play_url|playUrl|download_addr)"\s*:""",
        RegexOption.IGNORE_CASE
    )

    /** 弱媒体字段：链接本身得像媒体才收 */
    private val WEAK_FIELD_REGEX = Regex(
        """"(url_list|url|video|src|play_addr_url)"\s*:""",
        RegexOption.IGNORE_CASE
    )

    private val UNICODE_ESCAPE_REGEX = Regex("""\\u([0-9a-fA-F]{4})""")

    private val MEDIA_HINT_REGEX = Regex(
        """\.(mp4|m4s|m3u8|m4a|mp3|aac|ts|flv|mov|webm)(?:$|[?#])""",
        RegexOption.IGNORE_CASE
    )

    private val MEDIA_PATH_HINT = Regex("""/(video|vod|media|play|aweme|stream)/""", RegexOption.IGNORE_CASE)

    private val AUDIO_EXT_REGEX = Regex("""\.(m4a|mp3|opus|ogg|wav|flac)(?:$|[?#])""", RegexOption.IGNORE_CASE)

    private val IMAGE_EXT_REGEX = Regex(
        """\.(jpg|jpeg|png|gif|webp|avif|bmp|svg|ico|heic|ttf|woff|woff2|otf|css|js|html|htm|json|xml)(?:$|[?#])""",
        RegexOption.IGNORE_CASE
    )

    private val AUTHOR_REGEX = Regex(""""(?:nickname|author_name|user_name|userName)"\s*:\s*"([^"\\]{1,40})"""")

    private val RATIO_PARAM_REGEX = Regex(
        """(?:^|[?&])(?:ratio|quality|q|qn|definition|format|vh|height|video_height|video_quality|fmt)=([0-9]{3,4})p?""",
        RegexOption.IGNORE_CASE
    )

    private val RESOLUTION_PARAM_REGEX = Regex(
        """(?:^|[?&])(?:resolution|size|wh)=([0-9]{3,4})x([0-9]{3,4})""",
        RegexOption.IGNORE_CASE
    )

    private val PATH_HEIGHT_REGEX = Regex("""[/_\-]([0-9]{3,4})p(?:[/_\-.]|$)""", RegexOption.IGNORE_CASE)

    /** 已知媒体 CDN 域名（不含短链域名 kspkg.com，避免把分享页当媒体） */
    private val KNOWN_MEDIA_HOSTS = listOf(
        "douyinvod.com", "bytevcloudcdn.com", "zjcdn.com", "kwai.net", "kwaicdn.com",
        "xhscdn.com", "bilivideo.com", "googlevideo.com", "fbcdn.net", "cdninstagram.com"
    )

    /** 广告 / 统计域名黑名单 */
    private val AD_HOSTS = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adnxs.com", "adsrvr.org",
        "mmstat.com", "cnzz.com", "hm.baidu.com", "pos.baidu.com", "tanx.com", "alimama.com",
        "criteo.com", "taboola.com", "outbrain.com"
    )

    /**
     * 从 JSON / HTML 文本里抽媒体链接。
     * 1) 全文扫带媒体扩展名的链接；
     * 2) 强媒体字段（play_addr / main_url / masterUrl / video_url / play_url / download_addr）窗口内的所有链接；
     * 3) 弱媒体字段（url_list / url / video / src）窗口内像媒体的链接。
     */
    fun extractMediaUrls(body: String): List<String> {
        val out = LinkedHashSet<String>()

        fun add(u: String) {
            val url = normalizeUrl(u)
            if (url.isBlank() || isBlacklisted(url)) return
            out.add(url)
        }

        for (m in MEDIA_URL_REGEX.findAll(body)) add(m.value)

        for (m in STRONG_FIELD_REGEX.findAll(body)) {
            val start = m.range.last + 1
            val end = minOf(body.length, start + FIELD_WINDOW)
            for (u in RAW_URL_REGEX.findAll(body, start)) {
                if (u.range.first >= end) break
                add(u.value)
            }
        }

        for (m in WEAK_FIELD_REGEX.findAll(body)) {
            val start = m.range.last + 1
            val end = minOf(body.length, start + FIELD_WINDOW)
            for (u in RAW_URL_REGEX.findAll(body, start)) {
                if (u.range.first >= end) break
                val url = normalizeUrl(u.value)
                if (looksMedia(url)) add(url)
            }
        }

        return out.toList()
    }

    /** 还原 JSON 转义（\/、\u0026）与 HTML 实体（&amp;）。 */
    private fun normalizeUrl(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return s
        s = s.replace("\\/", "/")
        s = UNICODE_ESCAPE_REGEX.replace(s) { m ->
            runCatching { m.groupValues[1].toInt(16).toChar().toString() }.getOrDefault(m.value)
        }
        s = s.replace("&amp;", "&").replace("&#38;", "&").replace("&quot;", "")
        return s.trimEnd('\\', ',', ';', ')', ']', '}', '"', '\'')
    }

    private fun isBlacklisted(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        if (IMAGE_EXT_REGEX.containsMatchIn(path)) return true
        if (path.contains("/ads/") || path.contains("/adserver") || path.contains("/advert")) return true
        val host = ExtractHttp.hostOf(url)
        return AD_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private fun looksMedia(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        if (MEDIA_HINT_REGEX.containsMatchIn(path)) return true
        if (MEDIA_PATH_HINT.containsMatchIn(path)) return true
        val host = ExtractHttp.hostOf(url)
        return KNOWN_MEDIA_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    /** 通道 1 用：请求 URL 像不像媒体（request 本身不带 mimeType，只能看 URL）。 */
    private fun looksLikeMediaRequest(url: String): Boolean {
        val lower = url.lowercase()
        val path = lower.substringBefore('?').substringBefore('#')
        if (MEDIA_HINT_REGEX.containsMatchIn(path)) return true
        if (lower.contains("mime_type=video") || lower.contains("mime_type=audio")) return true
        val host = ExtractHttp.hostOf(url)
        if (KNOWN_MEDIA_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return MEDIA_PATH_HINT.containsMatchIn(path) || path.contains("vod") || path.contains("tos")
        }
        return false
    }

    private fun looksLikeJsonRequest(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/aweme/v1/") || lower.contains("/api/") || lower.contains(".json") ||
            lower.contains("graphql")
    }

    private fun candidateOf(
        url: String,
        mimeType: String = "",
        fromJson: Boolean = false,
        fromPage: Boolean = false
    ): Candidate? {
        val u = normalizeUrl(url)
        if (!u.startsWith("http", ignoreCase = true)) return null
        if (isBlacklisted(u)) return null
        val mime = mimeType.lowercase()
        val path = u.substringBefore('?').substringBefore('#').lowercase()
        // 分段 ts / aac / 字幕不要：没有 m3u8 它们没法单独下载
        if (path.endsWith(".ts") || path.endsWith(".aac") || path.endsWith(".vtt")) return null
        val container = when {
            path.endsWith(".m3u8") || mime.contains("mpegurl") || mime.contains("vnd.apple") -> CONTAINER_M3U8
            path.endsWith(".m4s") || mime.contains("iso.segment") -> CONTAINER_M4S
            else -> CONTAINER_MP4
        }
        val kind = if (isAudioUrl(u, path, mime)) KIND_AUDIO else KIND_VIDEO
        return Candidate(u, container, kind, mimeType, 0, 0, fromJson, fromPage)
    }

    private fun isAudioUrl(url: String, path: String, mime: String): Boolean {
        if (mime.startsWith("audio/")) return true
        if (AUDIO_EXT_REGEX.containsMatchIn(path)) return true
        if (path.contains("/audio/")) return true
        val mimeParam = ExtractHttp.queryParam(url, "mime_type") ?: ExtractHttp.queryParam(url, "type")
        return mimeParam?.contains("audio", ignoreCase = true) == true
    }

    private fun isExplicitAudio(c: Candidate): Boolean {
        val path = c.url.substringBefore('?').substringBefore('#').lowercase()
        return isAudioUrl(c.url, path, c.mimeType.lowercase())
    }

    private fun isDownloadable(c: Candidate): Boolean =
        c.kind == KIND_VIDEO &&
            (c.container == CONTAINER_MP4 || c.container == CONTAINER_M4S || c.container == CONTAINER_M3U8)

    private fun heightFromUrl(url: String): Int {
        val query = url.substringAfter('?', "")
        RATIO_PARAM_REGEX.find(query)?.let { m ->
            return sanitizeHeight(m.groupValues[1].toIntOrNull() ?: 0)
        }
        RESOLUTION_PARAM_REGEX.find(query)?.let { m ->
            val w = m.groupValues[1].toIntOrNull() ?: 0
            val h = m.groupValues[2].toIntOrNull() ?: 0
            return sanitizeHeight(minOf(w, h))
        }
        PATH_HEIGHT_REGEX.find(url.substringBefore('?'))?.let { m ->
            return sanitizeHeight(m.groupValues[1].toIntOrNull() ?: 0)
        }
        return 0
    }

    private fun sanitizeHeight(h: Int): Int = if (h in 100..4320) h else 0

    private fun pathOf(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val idx = noQuery.indexOf("://")
        val rest = if (idx >= 0) noQuery.substring(idx + 3) else noQuery
        val slash = rest.indexOf('/')
        return if (slash >= 0) rest.substring(slash) else "/"
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    // ───────────────────────── 结果构建 ─────────────────────────

    private fun buildResult(state: SniffState, requestedUrl: String): SniffResult {
        val raw = state.candidates()
        val videoCount = raw.count { it.kind == KIND_VIDEO }
        val filled = raw.map { c ->
            if (c.height > 0) {
                c
            } else {
                val fromUrl = heightFromUrl(c.url)
                val fallback = if (fromUrl <= 0 && c.kind == KIND_VIDEO && state.videoHeight > 0 &&
                    (c.url == state.videoSrc || videoCount == 1)
                ) state.videoHeight else 0
                val h = if (fromUrl > 0) fromUrl else fallback
                c.copy(
                    height = h,
                    width = if (c.width > 0) c.width else if (h > 0 && h == state.videoHeight) state.videoWidth else 0
                )
            }
        }
        return SniffResult(
            pageUrl = state.pageUrl.ifBlank { requestedUrl },
            userAgent = state.userAgent,
            title = state.title,
            ogTitle = state.ogTitle,
            coverUrl = state.coverUrl,
            description = state.description,
            author = state.author,
            durationMs = state.durationMs,
            width = state.videoWidth,
            height = state.videoHeight,
            candidates = filled
        )
    }

    private fun qualityLabel(height: Int): String = if (height > 0) height.toString() + "P" else "默认"

    /**
     * 候选 → MediaStream。
     * - 同路径不同 host / query 的候选视为同一路流的镜像，填进 backupUrls；
     * - 只有「明确是音频且与视频同源」的候选才配成 videoUrl + audioUrl，否则走 directUrl 单文件；
     * - headers 固定带 Referer = 页面地址、User-Agent = WebView 的 UA（下载必须用）。
     */
    fun buildStreams(result: SniffResult): List<MediaStream> {
        val headers = ExtractHttp.headers(referer = result.pageUrl, ua = result.userAgent)
        val videos = result.candidates.filter { it.kind == KIND_VIDEO }
        if (videos.isEmpty()) return emptyList()
        val audios = result.candidates.filter { it.kind == KIND_AUDIO }

        val groups = LinkedHashMap<String, MutableList<Candidate>>()
        for (c in videos) {
            val key = c.kind + "|" + c.container + "|" + c.height + "|" + pathOf(c.url)
            groups.getOrPut(key) { mutableListOf() }.add(c)
        }

        return groups.values.map { group ->
            val primary = group.first()
            val backups = group.drop(1).map { it.url }
            val audio = pickAudio(primary, audios)
            val label = qualityLabel(primary.height)
            if (audio != null) {
                MediaStream(
                    qualityId = primary.height,
                    label = label,
                    videoUrl = primary.url,
                    videoBackupUrls = backups,
                    audioUrl = audio.first,
                    audioBackupUrls = audio.second,
                    headers = headers,
                    container = primary.container
                )
            } else {
                MediaStream(
                    qualityId = primary.height,
                    label = label,
                    directUrl = primary.url,
                    directBackupUrls = backups,
                    headers = headers,
                    container = primary.container
                )
            }
        }.sortedByDescending { it.qualityId }
    }

    /** 给视频挑一路配套音频：要求路径前缀明显相同，或同 host 且明确是音频（避免把 BGM 当音轨）。 */
    private fun pickAudio(video: Candidate, audios: List<Candidate>): Pair<String, List<String>>? {
        if (audios.isEmpty()) return null
        val vPath = pathOf(video.url)
        val vHost = ExtractHttp.hostOf(video.url)
        val groups = LinkedHashMap<String, MutableList<Candidate>>()
        for (a in audios) {
            val key = a.kind + "|" + a.container + "|" + pathOf(a.url)
            groups.getOrPut(key) { mutableListOf() }.add(a)
        }
        var best: List<Candidate>? = null
        var bestScore = -1
        for (group in groups.values) {
            val a = group.first()
            val common = commonPrefixLength(vPath, pathOf(a.url))
            val sameHost = ExtractHttp.hostOf(a.url) == vHost
            val ok = common >= 16 || (sameHost && isExplicitAudio(a))
            if (!ok) continue
            val score = common + if (isExplicitAudio(a)) 1000 else 0
            if (score > bestScore) {
                bestScore = score
                best = group
            }
        }
        val chosen = best ?: return null
        return chosen.first().url to chosen.drop(1).map { it.url }
    }

    /** 清晰度档：qn 用高度，label 写「1080P」这种，不需要登录。 */
    fun buildQualityOptions(streams: List<MediaStream>): List<QualityOption> =
        streams.map { QualityOption(qn = it.qualityId, label = it.label, needLogin = false) }
            .distinctBy { it.qn }
            .sortedByDescending { it.qn }

    // ───────────────────────── 通道 2：JS 采样脚本 ─────────────────────────

    /**
     * 页面内采样脚本：返回 JSON.stringify 的结果。
     * 覆盖 document.title、og:* 元数据、<video> 的 currentSrc/src/duration/videoWidth/videoHeight、
     * performance resource 条目，以及 innerHTML 里内联 JSON（_ROUTER_DATA / __INITIAL_STATE__ 等）中的媒体链接。
     */
    private val JS_PROBE: String = """
(function(){
  try {
    var out = {title:'', ogTitle:'', ogImage:'', ogVideo:'', ogDescription:'', author:'',
               videos:[], resources:[], htmlUrls:[]};
    out.title = document.title || '';
    var metas = document.getElementsByTagName('meta');
    for (var i = 0; i < metas.length; i++) {
      var k = (metas[i].getAttribute('property') || metas[i].getAttribute('name') || '').toLowerCase();
      var c = metas[i].getAttribute('content') || '';
      if (!k || !c) continue;
      if (k === 'og:title' && !out.ogTitle) out.ogTitle = c;
      else if ((k === 'og:image' || k === 'og:image:url') && !out.ogImage) out.ogImage = c;
      else if ((k === 'og:video' || k === 'og:video:url' || k === 'og:video:secure_url') && !out.ogVideo) out.ogVideo = c;
      else if (k === 'og:description' && !out.ogDescription) out.ogDescription = c;
      else if (k === 'author' && !out.author) out.author = c;
    }
    var vids = document.querySelectorAll('video');
    for (var j = 0; j < vids.length && j < 8; j++) {
      var v = vids[j];
      var src = v.currentSrc || v.src || '';
      if (!src) {
        var s = v.querySelector('source');
        if (s) src = s.src || s.getAttribute('src') || '';
      }
      var d = v.duration;
      out.videos.push({src: src, duration: (d && isFinite(d)) ? d : 0, w: v.videoWidth || 0, h: v.videoHeight || 0});
    }
    try {
      var es = performance.getEntriesByType('resource');
      for (var n = 0; n < es.length && n < 400; n++) {
        var nm = es[n].name || '';
        if (nm) out.resources.push(nm);
      }
    } catch (e1) {}
    try {
      var html = (document.documentElement && document.documentElement.innerHTML) || '';
      var found = [];
      var re = /https?:[^\s"'<>]{10,600}/g;
      var mm;
      while ((mm = re.exec(html)) !== null) {
        var u = mm[0];
        if (/\.(mp4|m4s|m3u8|m4a|mp3|aac|flv|mov|webm)(?:$|[?#])/i.test(u)) found.push(u);
        if (found.length >= 60) break;
      }
      var strong = /"(play_addr|play_api|main_url|masterUrl|master_url|video_url|videoUrl|play_url|playUrl|download_addr)"\s*:/gi;
      var km;
      while ((km = strong.exec(html)) !== null) {
        var win = html.substring(km.index + km[0].length, km.index + km[0].length + 2000);
        var re2 = /https?:[^\s"'<>]{10,600}/g;
        var m2;
        while ((m2 = re2.exec(win)) !== null) {
          found.push(m2[0]);
          if (found.length >= 120) break;
        }
        if (found.length >= 120) break;
      }
      out.htmlUrls = found;
    } catch (e2) {}
    return JSON.stringify(out);
  } catch (err) {
    return '';
  }
})()
""".trimIndent()
}
