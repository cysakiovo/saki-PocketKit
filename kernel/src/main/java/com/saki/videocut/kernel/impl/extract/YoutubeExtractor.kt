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
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * YouTube 解析器（只用 visionos client，不需要 JS 签名 / PO token）。
 *
 * 【未实测（沙箱无出口）】本机 curl 访问 www.youtube.com 全部超时 / TLS 握手失败，
 * 下面的请求配方是照 作者调研笔记与 yt-dlp
 * （commit 6f132dc1cedc22e6349cfb42442b727f3f9a3148）的 _DEFAULT_JSLESS_CLIENTS 移植，
 * 没有任何一条真实响应被验证过。字段名 / 头一旦对不上，这里会抛中文 ExtractException，
 * 不会把英文异常甩给用户。
 *
 * 请求配方：
 *   POST https://www.youtube.com/youtubei/v1/player?prettyPrint=false
 *   头：X-YouTube-Client-Name: 101 / X-YouTube-Client-Version: 1.02 /
 *       Origin: https://www.youtube.com / User-Agent: visionOS UA
 *   body：videoId + context.client{clientName=VISIONOS, clientVersion=1.02, deviceMake=Apple,
 *         deviceModel=RealityDevice17,1, osName=visionOS, osVersion=26.5.23O471, userAgent}
 *         + playbackContext.contentPlaybackContext.html5Preference=HTML5_PREF_WANTS
 *         + contentCheckOk / racyCheckOk
 *   读：videoDetails.* 与 streamingData.formats / adaptiveFormats / hlsManifestUrl
 *
 * 流的取舍：
 *   1. formats 里带 url 的 progressive（预合并 mp4）→ directUrl
 *   2. 只有 adaptive 时按高度配对 video + audio → videoUrl / audioUrl（App 自己合并）
 *   3. 都没有再用 hlsManifestUrl → container = "m3u8"
 *   dashManifestUrl 不处理（App 没有 DASH 解析器）。
 *
 * 已知限制：PO token 灰度、会员 / 付费、地区限制、年龄限制、Made for kids、直播（直接拒绝）。
 */
object YoutubeExtractor : Extractor {

    override val platform = Platform.YOUTUBE

    private const val VISIONOS_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    private const val CLIENT_NAME = "VISIONOS"
    private const val CLIENT_VERSION = "1.02"
    private const val CLIENT_NAME_HEADER = "101"
    private const val PLAYER_API = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val WATCH_URL = "https://www.youtube.com/watch?v="
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val ID_RE = Regex("^[0-9A-Za-z_-]{11}$")
    private val PATH_ID_RE = Regex("/(?:v|embed|e|shorts|live)/([0-9A-Za-z_-]{11})")

    private const val EMBED_URL = "https://www.youtube.com/embed/"
    private const val IFRAME_API = "https://www.youtube.com/iframe_api"
    private const val SOLVER_FAIL_TTL_MS = 60_000L

    /** base.js 地址在响应 / 页面里的几种写法 */
    private val JS_URL_RES = listOf(
        Regex("\"PLAYER_JS_URL\":\"(.+?)\""),
        Regex("\"jsUrl\":\"(.+?)\""),
        Regex("\\\\\"PLAYER_JS_URL\\\\\":\\\\\"(.+?)\\\\\"")
    )
    private val PLAYER_ID_RE = Regex("/s/player/([0-9a-fA-F]{8,})/")
    private val IFRAME_PLAYER_ID_RE = Regex("player\\\\?/([0-9a-fA-F]{8})\\\\?/")

    /** 历史上几种「把 s 交给某个函数」的调用点写法，第一条是最常见的 */
    private val SIG_CALL_RES = listOf(
        Regex("\\b[cs]\\s*&&\\s*[adf]\\.set\\(\\s*[\"']?[\\w.]+[\"']?\\s*,\\s*(?:encodeURIComponent\\s*\\(\\s*)?([A-Za-z0-9$]+)\\s*\\("),
        Regex("\\b[A-Za-z0-9$]+\\s*&&\\s*[A-Za-z0-9$]+\\.set\\(\\s*[\"']?[\\w.]+[\"']?\\s*,\\s*(?:encodeURIComponent\\s*\\(\\s*)?([A-Za-z0-9$]+)\\s*\\("),
        Regex("\\bm=([A-Za-z0-9$]{2,})\\(decodeURIComponent\\(h\\.s\\)\\)"),
        Regex("\\b[A-Za-z0-9$]+\\s*=\\s*([A-Za-z0-9$]{2,})\\(decodeURIComponent\\([A-Za-z0-9$]+\\.s\\)\\)")
    )

    /** 兜底扫描：所有 function NAME( / NAME=function( / NAME:function( 的定义 */
    private val FN_DECL_RE = Regex("(?:function\\s+([A-Za-z0-9$]+)|([A-Za-z0-9$]+)\\s*[:=]\\s*function)\\s*\\(")

    /** player 接口要带的请求头 */
    private val apiHeaders: Map<String, String> = linkedMapOf(
        "Content-Type" to "application/json",
        "X-YouTube-Client-Name" to CLIENT_NAME_HEADER,
        "X-YouTube-Client-Version" to CLIENT_VERSION,
        "Origin" to "https://www.youtube.com",
        "User-Agent" to VISIONOS_UA,
        "Accept" to "*/*",
        "Accept-Language" to "en-US,en;q=0.9"
    )

    /** 拉 googlevideo 直链 / m3u8 要带的请求头（UA 必须和 player 用的同一个） */
    private val mediaHeaders: Map<String, String> = mapOf("User-Agent" to VISIONOS_UA)

    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    /** 抓 watch / embed / iframe_api 页要带的请求头（CONSENT cookie 用来绕开欧盟同意墙） */
    private val pageHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Accept-Language" to "en-US,en;q=0.9",
        "Cookie" to "CONSENT=YES+cb"
    )

    /** 抓 base.js 要带的请求头 */
    private val jsHeaders: Map<String, String> = mapOf(
        "User-Agent" to ExtractHttp.BROWSER_UA,
        "Accept" to "*/*",
        "Referer" to "https://www.youtube.com/"
    )

    /** player 脚本地址 -> 解混淆器（同一份 base.js 只解析一次） */
    private val solverCache = ConcurrentHashMap<String, SigSolver>()
    @Volatile private var lastSolverUrl: String? = null
    @Volatile private var solverFailure: String? = null
    @Volatile private var solverFailureAt = 0L

    // ------------------------------------------------------------------ 入口

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, "youtube.com", "youtu.be", "youtube-nocookie.com")
    }

    override suspend fun resolve(text: String): SourceRef = guard {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没有找到 YouTube 链接")
        var id = parseId(url)
        if (id == null) {
            url = runCatching { ExtractHttp.expand(url, apiHeaders) }.getOrDefault(url)
            id = parseId(url)
        }
        val videoId = id ?: throw ExtractException("没有从链接里识别出 YouTube 视频 ID，请粘贴具体的视频链接")
        SourceRef(
            platform = platform,
            id = videoId,
            rawInput = text,
            url = WATCH_URL + videoId,
            extra = mapOf("videoId" to videoId)
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = guard {
        val json = player(ref.id)
        ensurePlayable(json)
        val details = json.obj("videoDetails")
            ?: throw ExtractException("YouTube 没有返回视频信息，可能被风控拦截了")
        if (details.bool("isLive") || details.bool("isLiveContent")) {
            throw ExtractException("暂不支持下载 YouTube 直播")
        }
        val duration = details.int("lengthSeconds") ?: 0
        val cover = pickThumb(details.obj("thumbnail"))
            ?: pickThumb(json.obj("microformat")?.obj("playerMicroformatRenderer")?.obj("thumbnail"))
            ?: ""
        VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = details.str("title") ?: "YouTube 视频",
            coverUrl = cover,
            durationSec = duration,
            ownerName = details.str("author") ?: "",
            pages = listOf(VideoPage(cid = 0L, page = 1, part = "正片", durationSec = duration, key = ref.id)),
            platform = platform,
            sourceId = ref.id,
            sourceUrl = WATCH_URL + ref.id,
            headers = mediaHeaders
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult = guard {
        val json = player(ref.id)
        ensurePlayable(json)
        val details = json.obj("videoDetails")
        if (details?.bool("isLive") == true || details?.bool("isLiveContent") == true) {
            throw ExtractException("暂不支持下载 YouTube 直播")
        }
        val streaming = json.obj("streamingData")
            ?: throw ExtractException("YouTube 没有返回可用的视频流（可能是会员、地区限制或需要登录）")

        var cipherOnly = false
        val cipherErrors = mutableListOf<String>()
        val collected = mutableListOf<Pair<Int, MediaStream>>() // 高度, 流
        val seenLabels = mutableSetOf<String>()

        // 1) progressive：formats 里带 url 的预合并流；只有 signatureCipher/cipher 的走解混淆
        for (f in streaming.arr("formats").objects()) {
            val plain = f.str("url")
            val url: String
            if (plain != null) {
                url = plain // 明文直链优先
            } else {
                if (f.str("signatureCipher") == null && f.str("cipher") == null) continue
                cipherOnly = true
                url = tryCipher(f, json, ref.id, cipherErrors) ?: continue
            }
            val mime = f.str("mimeType").orEmpty()
            val label = labelOf(f)
            if (!seenLabels.add(label)) continue
            collected += (f.int("height") ?: 0) to MediaStream(
                qualityId = f.int("itag") ?: 0,
                label = label,
                directUrl = url,
                container = if (mime.contains("flv", ignoreCase = true)) "flv" else "mp4",
                headers = mediaHeaders,
                sizeBytes = f.long("contentLength") ?: 0L,
                videoBandwidth = f.long("bitrate") ?: 0L
            )
        }

        // 2) adaptive：按高度配对 video + audio
        val adaptive = streaming.arr("adaptiveFormats").objects()
        if (adaptive.isNotEmpty()) {
            val withUrl = mutableListOf<Pair<JsonObject, String>>()
            for (f in adaptive) {
                val plain = f.str("url")
                if (plain != null) {
                    withUrl += f to plain
                } else if (f.str("signatureCipher") != null || f.str("cipher") != null) {
                    cipherOnly = true
                    val solved = tryCipher(f, json, ref.id, cipherErrors)
                    if (solved != null) withUrl += f to solved
                }
            }
            val videos = withUrl.filter { it.first.str("mimeType").orEmpty().startsWith("video") }
            val audios = withUrl.filter { it.first.str("mimeType").orEmpty().startsWith("audio") }
            val audio = audios.filter { it.first.str("mimeType").orEmpty().contains("mp4") }
                .maxByOrNull { it.first.long("bitrate") ?: 0L }
                ?: audios.maxByOrNull { it.first.long("bitrate") ?: 0L }
            if (audio != null) {
                for ((height, group) in videos.groupBy { it.first.int("height") ?: 0 }) {
                    val best = group.filter { it.first.str("mimeType").orEmpty().contains("mp4") }
                        .maxByOrNull { it.first.long("bitrate") ?: 0L }
                        ?: group.maxByOrNull { it.first.long("bitrate") ?: 0L }
                        ?: continue
                    val label = labelOf(best.first)
                    if (!seenLabels.add(label)) continue // 已有同清晰度的 progressive，优先用直链
                    collected += height to MediaStream(
                        qualityId = best.first.int("itag") ?: height,
                        label = label,
                        videoUrl = best.second,
                        audioUrl = audio.second,
                        container = "mp4",
                        headers = mediaHeaders,
                        sizeBytes = best.first.long("contentLength") ?: 0L,
                        videoBandwidth = best.first.long("bitrate") ?: 0L,
                        audioBandwidth = audio.first.long("bitrate") ?: 0L
                    )
                }
            }
        }

        // 3) m3u8 兜底
        if (collected.isEmpty()) {
            val hls = streaming.str("hlsManifestUrl")
            if (hls != null) {
                collected += 0 to MediaStream(
                    qualityId = 0,
                    label = "HLS",
                    directUrl = hls,
                    container = "m3u8",
                    headers = mediaHeaders
                )
            }
        }

        if (collected.isEmpty()) {
            val reason = when {
                !cipherOnly ->
                    "YouTube 没有返回可用的视频流（可能是会员、地区限制或需要登录）"
                cipherErrors.isNotEmpty() ->
                    "YouTube 只返回了需要 JS 签名的加密流（signatureCipher），自动解混淆失败：" +
                        cipherErrors.distinct().take(3).joinToString("；") + "。可以到 QQ 群反馈，我们再跟进"
                else ->
                    "YouTube 只返回了需要 JS 签名的加密流（signatureCipher），当前版本暂不支持"
            }
            throw ExtractException(reason)
        }

        val sorted = collected.sortedByDescending { it.first }
        val streams = sorted.map { it.second }
        val current = if (quality > 0 && streams.any { it.qualityId == quality }) quality else streams.first().qualityId
        PlayResult(
            currentQuality = current,
            qualityOptions = streams.map { QualityOption(qn = it.qualityId, label = it.label, needLogin = false) },
            streams = streams
        )
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun player(videoId: String): JsonObject {
        val hit = cache[videoId]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) return hit.second
        val json = ExtractHttp.postJson(PLAYER_API, playerBody(videoId), apiHeaders)
        if (!json.has("videoDetails") && !json.has("playabilityStatus")) {
            throw ExtractException("YouTube 接口返回的数据不完整，可能被风控拦截了")
        }
        cache[videoId] = System.currentTimeMillis() to json
        return json
    }

    private fun playerBody(videoId: String): String {
        val client = JsonObject().apply {
            addProperty("clientName", CLIENT_NAME)
            addProperty("clientVersion", CLIENT_VERSION)
            addProperty("hl", "en")
            addProperty("timeZone", "UTC")
            addProperty("utcOffsetMinutes", 0)
            addProperty("deviceMake", "Apple")
            addProperty("deviceModel", "RealityDevice17,1")
            addProperty("osName", "visionOS")
            addProperty("osVersion", "26.5.23O471")
            addProperty("userAgent", VISIONOS_UA)
        }
        val context = JsonObject().apply { add("client", client) }
        val playbackContext = JsonObject().apply {
            add(
                "contentPlaybackContext",
                JsonObject().apply { addProperty("html5Preference", "HTML5_PREF_WANTS") }
            )
        }
        return JsonObject().apply {
            addProperty("videoId", videoId)
            add("context", context)
            add("playbackContext", playbackContext)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
        }.toString()
    }

    private fun ensurePlayable(json: JsonObject) {
        val status = json.obj("playabilityStatus")
        val state = status.str("status").orEmpty()
        if (state.isEmpty() || state == "OK") return
        val reason = status.str("reason").orEmpty()
        val suffix = if (reason.isNotEmpty()) "（平台提示：$reason）" else ""
        throw ExtractException(
            when (state) {
                "LOGIN_REQUIRED" -> "这个 YouTube 视频需要登录才能观看（可能是年龄限制、会员或私密内容）$suffix"
                "UNPLAYABLE" -> "这个 YouTube 视频无法播放$suffix"
                "LIVE_STREAM_OFFLINE" -> "这场 YouTube 直播已经结束，无法下载"
                "ERROR" -> "YouTube 返回了错误$suffix"
                else -> "这个 YouTube 视频暂时无法解析（状态：$state）$suffix"
            }
        )
    }

    private fun parseId(url: String): String? {
        val host = ExtractHttp.hostOf(url)
        val path = runCatching { java.net.URI(url).path.orEmpty() }.getOrDefault("")
        if (host == "youtu.be") {
            return path.trim('/').substringBefore('/').takeIf { ID_RE.matches(it) }
        }
        ExtractHttp.queryParam(url, "v")?.takeIf { ID_RE.matches(it) }?.let { return it }
        PATH_ID_RE.find(path)?.groupValues?.getOrNull(1)?.let { return it }
        return path.split('/').firstOrNull { ID_RE.matches(it) }
    }

    private fun pickThumb(thumb: JsonObject?): String? =
        thumb?.arr("thumbnails").objects().mapNotNull { it.str("url") }.lastOrNull()

    private fun labelOf(f: JsonObject): String {
        f.str("qualityLabel")?.let { return it }
        val h = f.int("height") ?: 0
        return if (h > 0) "${h}p" else "未知清晰度"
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
        is java.net.SocketTimeoutException -> "连接 YouTube 超时，请检查网络（部分地区需要代理）"
        is java.net.UnknownHostException -> "无法解析 YouTube 域名，请检查网络（部分地区需要代理）"
        is javax.net.ssl.SSLException -> "与 YouTube 建立安全连接失败，请检查网络或代理"
        is java.io.IOException -> "访问 YouTube 时网络出错，请稍后重试"
        else -> "YouTube 解析失败（${e.javaClass.simpleName}）"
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
    private fun JsonObject?.long(name: String): Long? = this.num(name)?.toLong()
    private fun JsonObject?.bool(name: String): Boolean =
        this?.get(name)?.takeIf { !it.isJsonNull }
            ?.let { runCatching { it.asBoolean }.getOrNull() } ?: false
    private fun JsonArray?.objects(): List<JsonObject> = this?.mapNotNull { it.asObj() }.orEmpty()

    // ------------------------------------------------------------------ signatureCipher / cipher

    /** signatureCipher（或旧字段 cipher）查询串的解析结果 */
    /**
     * 取某个 format 的可用地址：明文 url 优先；
     * 只有 signatureCipher / cipher 时解析出 url，s 非空就用 base.js 解混淆后拼上签名。
     */
    private suspend fun streamUrl(f: JsonObject, json: JsonObject, videoId: String): String {
        val plain = f.str("url")
        if (plain != null) return plain
        val raw = f.str("signatureCipher") ?: f.str("cipher")
            ?: throw ExtractException("YouTube 流里既没有 url 也没有 signatureCipher")
        val parts = parseCipher(raw)
        val base = parts.url?.takeIf { it.isNotBlank() }
            ?: throw ExtractException("YouTube 的 signatureCipher 里没有 url 字段")
        val s = parts.s?.takeIf { it.isNotEmpty() } ?: return base
        val sig = solverFor(json, videoId).solve(s)
        return appendSignature(base, parts.sp, sig)
    }

    /** 单条流解混淆失败不中断整体解析，只把原因记下来，最后统一报错 */
    private suspend fun tryCipher(
        f: JsonObject,
        json: JsonObject,
        videoId: String,
        errors: MutableList<String>
    ): String? = try {
        streamUrl(f, json, videoId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val msg = e.message?.takeIf { it.isNotBlank() } ?: ("解混淆失败（" + e.javaClass.simpleName + "）")
        if (errors.none { it == msg }) errors += msg
        null
    }

    /** 取（并缓存）当前 player 脚本对应的解混淆器 */
    private suspend fun solverFor(json: JsonObject, videoId: String): SigSolver {
        val cached = lastSolverUrl?.let { solverCache[it] }
        if (cached != null) return cached
        val failure = solverFailure
        if (failure != null && System.currentTimeMillis() - solverFailureAt < SOLVER_FAIL_TTL_MS) {
            throw ExtractException(failure)
        }
        return try {
            buildSolver(json, videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() }
                ?: ("YouTube 签名解混淆失败（" + e.javaClass.simpleName + "）")
            solverFailure = msg
            solverFailureAt = System.currentTimeMillis()
            throw ExtractException(msg)
        }
    }

    /** 依次从 player 响应、watch 页、embed 页、iframe_api 里找 base.js 并解析出解混淆器 */
    private suspend fun buildSolver(json: JsonObject, videoId: String): SigSolver {
        val tried = LinkedHashSet<String>()
        val reasons = mutableListOf<String>()

        suspend fun attempt(rawUrl: String?): SigSolver? {
            val url = normalizeJsUrl(rawUrl) ?: return null
            if (!tried.add(url)) return null
            solverCache[url]?.let { return it }
            val js = try {
                ExtractHttp.getText(url, jsHeaders)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reasons += ("下载 " + url + " 失败（" + e.javaClass.simpleName + "）")
                return null
            }
            if (js.length < 2048) {
                reasons += (url + " 返回的内容太短（" + js.length + " 字节），不像 player 脚本")
                return null
            }
            return try {
                val solver = SigSolver(js)
                solverCache[url] = solver
                lastSolverUrl = url
                solverFailure = null
                solver
            } catch (e: Exception) {
                reasons += (e.message ?: "解析 player 脚本失败")
                null
            }
        }

        suspend fun attemptPage(pageUrl: String): SigSolver? {
            val html = try {
                ExtractHttp.getText(pageUrl, pageHeaders)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reasons += ("访问 " + pageUrl + " 失败（" + e.javaClass.simpleName + "）")
                return null
            }
            return attempt(jsUrlFromHtml(html))
        }

        attempt(playerJsUrlFromJson(json))?.let { return it }
        attemptPage(WATCH_URL + videoId)?.let { return it }
        attemptPage(EMBED_URL + videoId)?.let { return it }

        val api = try {
            ExtractHttp.getText(IFRAME_API, pageHeaders)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reasons += ("访问 " + IFRAME_API + " 失败（" + e.javaClass.simpleName + "）")
            null
        }
        if (api != null) {
            val id = IFRAME_PLAYER_ID_RE.find(api)?.groupValues?.getOrNull(1)
            attempt(mainPlayerUrl(id))?.let { return it }
        }
        attempt(lastSolverUrl)?.let { return it }

        val detail = reasons.distinct().take(3).joinToString("；").ifBlank { "没有找到 base.js 地址" }
        throw ExtractException("拿不到可用的 YouTube player 脚本（base.js），无法解混淆签名：" + detail)
    }

    /** 把页面里出现的各种 base.js 写法整理成可下载的绝对地址；只认 YouTube 自己的域名 */
    private fun normalizeJsUrl(raw: String?): String? {
        var u = cleanJsUrl(raw ?: return null) ?: return null
        when {
            u.startsWith("//") -> u = "https:" + u
            u.startsWith("/") -> u = "https://www.youtube.com" + u
            u.startsWith("http://") || u.startsWith("https://") -> Unit
            u.contains("base.js") -> u = "https://www.youtube.com/" + u.trimStart('/')
            else -> return null
        }
        if (!ExtractHttp.hostMatches(u, "youtube.com", "youtu.be", "ytimg.com")) return null
        return u
    }

    private fun cleanJsUrl(raw: String): String? {
        var u = raw.trim()
        u = u.replace("\\/", "/").replace("\\u0026", "&")
        u = u.trim('\\', '"', '\'', ' ')
        return u.takeIf { it.isNotEmpty() }
    }

    private fun mainPlayerUrl(playerId: String?): String? =
        playerId?.takeIf { it.isNotBlank() }
            ?.let { "https://www.youtube.com/s/player/" + it + "/player_ias.vflset/en_US/base.js" }

    /** player 响应里自带的 base.js 地址（assets.js / PLAYER_JS_URL / jsUrl / player id） */
    private fun playerJsUrlFromJson(json: JsonObject): String? {
        val direct = json.obj("assets")?.str("js")
        if (!direct.isNullOrBlank()) return direct
        val text = json.toString()
        for (re in JS_URL_RES) {
            val hit = re.find(text)?.groupValues?.getOrNull(1)
            if (!hit.isNullOrBlank()) return hit
        }
        return mainPlayerUrl(PLAYER_ID_RE.find(text)?.groupValues?.getOrNull(1))
    }

    /** watch / embed 页 HTML 里的 base.js 地址 */
    private fun jsUrlFromHtml(html: String): String? {
        for (re in JS_URL_RES) {
            val hit = re.find(html)?.groupValues?.getOrNull(1)
            if (!hit.isNullOrBlank()) return hit
        }
        return mainPlayerUrl(PLAYER_ID_RE.find(html)?.groupValues?.getOrNull(1))
    }

    // ------------------------------------------------------------------ 解混淆器（纯 Kotlin，不引 JS 引擎）

    /** 从 base.js 里找出签名解混淆函数并执行它 */
    internal class SigSolver(private val js: String) {
        private val fn = locateSigFunction(js)
        private val engine = JsEngine(js)

        fun solve(s: String): String {
            if (s.isEmpty()) throw ExtractException("YouTube 的 signatureCipher 里没有 s 字段")
            val out = try {
                engine.invoke(fn, listOf(JsVal.Str(s)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                throw ExtractException(if (msg.startsWith("YouTube")) msg else "YouTube 签名解混淆失败：" + msg)
            }
            val sig = (out as? JsVal.Str)?.value
                ?: throw ExtractException("YouTube 签名解混淆失败：解混淆函数没有返回字符串")
            if (sig.isEmpty()) throw ExtractException("YouTube 签名解混淆失败：解混淆结果是空字符串")
            if (sig.length > s.length * 4 + 16) {
                throw ExtractException("YouTube 签名解混淆失败：结果长度异常（" + sig.length + "）")
            }
            if (s.length >= 4 && sig == s) {
                throw ExtractException("YouTube 签名解混淆失败：解混淆函数没有改动签名，base.js 结构可能已经变化")
            }
            return sig
        }
    }

    /** 先按调用点（c&&d.set("sig", xxx(...)）找函数名，找不到再全量扫描 split+join 的函数 */
    private fun locateSigFunction(js: String): JsFunc {
        for (re in SIG_CALL_RES) {
            for (m in re.findAll(js)) {
                val name = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: continue
                if (name == "decodeURIComponent" || name == "encodeURIComponent") continue
                val fn = extractFunction(js, name) ?: continue
                if (looksLikeDescrambler(fn)) return fn
            }
        }
        var best: JsFunc? = null
        for (m in FN_DECL_RE.findAll(js)) {
            val name = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() }
                ?: m.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }
                ?: continue
            val open = m.range.last
            if (open < 0 || open >= js.length || js[open] != '(') continue
            val window = js.substring(open, minOf(js.length, open + 6000))
            if (!window.contains("split(\"\")") && !window.contains("split('')")) continue
            val fn = buildFromParen(js, open) ?: continue
            if (!looksLikeDescrambler(fn)) continue
            val cur = best
            if (cur == null || fn.body.size > cur.body.size) best = fn
        }
        return best ?: throw ExtractException(
            "在 YouTube player 脚本里没找到签名解混淆函数（base.js 结构可能已经变化）"
        )
    }

    private fun looksLikeDescrambler(fn: JsFunc): Boolean {
        val src = fn.bodySrc
        // 真实 base.js 的解混淆函数体只有 split + 一串 helper 调用 + join，helper 名是随机的，
        // reverse / splice 这些动作都在 helper 对象里，所以不能要求函数体里出现这些字面量
        if (!src.contains("split")) return false
        if (!src.contains("join")) return false
        return true
    }

    private class JsFunc(val params: List<String>, val body: List<Token>, val bodySrc: String = "")

    /** 按函数名从 base.js 里抠出函数体（function 声明、对象方法、箭头函数都支持） */
    private fun extractFunction(js: String, name: String): JsFunc? {
        if (name.isEmpty()) return null
        val q = Regex.escape(name)
        val decl = Regex("(?:function\\s+" + q + "|" + q + "\\s*[:=]\\s*function)\\s*\\(")
        val m = decl.find(js)
        if (m != null) {
            val open = js.indexOf('(', m.range.last)
            if (open >= 0) {
                val fn = buildFromParen(js, open)
                if (fn != null) return fn
            }
        }
        val arrow = Regex(q + "\\s*[:=]\\s*(?:\\([^)]*\\)|[A-Za-z0-9_$]+)\\s*=>")
        val am = arrow.find(js) ?: return null
        val head = am.value.substringBefore("=>")
        val raw = (if (head.contains('=')) head.substringAfter('=') else head.substringAfter(':')).trim()
        val params = if (raw.startsWith("(")) {
            raw.trim('(', ')').split(',').map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            listOf(raw).filter { it.isNotEmpty() }
        }
        return buildFromArrow(js, am.range.last + 1, params)
    }

    /** parenOpen 指向 '('：取出参数表与 { } 函数体 */
    private fun buildFromParen(js: String, parenOpen: Int): JsFunc? {
        val parenClose = JsScan.match(js, parenOpen, '(', ')') ?: return null
        val braceOpen = js.indexOf('{', parenClose)
        if (braceOpen < 0 || braceOpen - parenClose > 200) return null
        val between = js.substring(parenClose + 1, braceOpen)
        if (between.contains(';') || between.contains('}')) return null
        val braceClose = JsScan.match(js, braceOpen, '{', '}') ?: return null
        val params = js.substring(parenOpen + 1, parenClose).split(',')
            .map { it.trim().substringBefore('=').trim() }
            .filter { it.isNotEmpty() }
        val bodySrc = js.substring(braceOpen + 1, braceClose)
        val body = try {
            JsLexer(bodySrc).tokens()
        } catch (e: Exception) {
            return null
        }
        return JsFunc(params, body, bodySrc)
    }

    /** start 指向箭头函数体起点：块体直接取，表达式体包成 return */
    private fun buildFromArrow(js: String, start: Int, params: List<String>): JsFunc? {
        var i = start
        while (i < js.length && js[i].isWhitespace()) i++
        if (i >= js.length) return null
        val bodySrc: String = if (js[i] == '{') {
            val close = JsScan.match(js, i, '{', '}') ?: return null
            js.substring(i + 1, close)
        } else {
            val end = JsScan.exprEnd(js, i)
            "return " + js.substring(i, end) + ";"
        }
        val body = try {
            JsLexer(bodySrc).tokens()
        } catch (e: Exception) {
            return null
        }
        return JsFunc(params, body, bodySrc)
    }

    /** 找 helper 对象（形如 XX={...}）里的方法，找不到退回全局同名函数 */
    private fun extractMethod(js: String, owner: String, method: String): JsFunc? {
        val block = findObjectLiteral(js, owner)
        if (block != null) {
            val fn = extractFunction(block, method)
            if (fn != null) return fn
        }
        return extractFunction(js, method)
    }

    private fun findObjectLiteral(js: String, owner: String): String? {
        val q = Regex.escape(owner)
        val re = Regex("(?:var|let|const)?\\s*" + q + "\\s*=\\s*\\{")
        val m = re.find(js) ?: return null
        val open = js.indexOf('{', m.range.last)
        if (open < 0) return null
        val close = JsScan.match(js, open, '{', '}') ?: return null
        return js.substring(open, close + 1)
    }

    /** 括号配对扫描：跳过字符串、注释、正则字面量 */
    private object JsScan {
        fun match(src: String, open: Int, openCh: Char, closeCh: Char): Int? {
            if (open < 0 || open >= src.length || src[open] != openCh) return null
            var depth = 0
            var i = open
            var prev = ' '
            while (i < src.length) {
                val c = src[i]
                when {
                    c == '/' && i + 1 < src.length && src[i + 1] == '/' -> {
                        val nl = src.indexOf('\n', i)
                        i = if (nl < 0) src.length else nl + 1
                    }
                    c == '/' && i + 1 < src.length && src[i + 1] == '*' -> {
                        val end = src.indexOf("*/", i + 2)
                        i = if (end < 0) src.length else end + 2
                    }
                    c == '\'' || c == '"' || c == '\u0060' -> {
                        i = skipString(src, i, c) ?: return null
                        prev = c
                    }
                    c == '/' && isRegexStart(prev) -> {
                        i = skipRegex(src, i) ?: return null
                        prev = '/'
                    }
                    c == openCh -> {
                        depth++
                        i++
                        prev = c
                    }
                    c == closeCh -> {
                        depth--
                        i++
                        if (depth == 0) return i - 1
                        prev = c
                    }
                    c.isWhitespace() -> i++
                    else -> {
                        prev = c
                        i++
                    }
                }
            }
            return null
        }

        /** 表达式结束位置（不含）：depth 0 处的 ; 、 , ） ] } */
        fun exprEnd(src: String, start: Int): Int {
            var i = start
            var depth = 0
            var prev = ' '
            while (i < src.length) {
                val c = src[i]
                when {
                    c == '/' && i + 1 < src.length && src[i + 1] == '/' -> {
                        val nl = src.indexOf('\n', i)
                        i = if (nl < 0) src.length else nl + 1
                    }
                    c == '/' && i + 1 < src.length && src[i + 1] == '*' -> {
                        val end = src.indexOf("*/", i + 2)
                        i = if (end < 0) src.length else end + 2
                    }
                    c == '\'' || c == '"' || c == '\u0060' -> {
                        i = skipString(src, i, c) ?: src.length
                        prev = c
                    }
                    c == '/' && isRegexStart(prev) -> {
                        i = skipRegex(src, i) ?: src.length
                        prev = '/'
                    }
                    c == '(' || c == '[' || c == '{' -> {
                        depth++
                        i++
                        prev = c
                    }
                    c == ')' || c == ']' || c == '}' -> {
                        if (depth == 0) return i
                        depth--
                        i++
                        prev = c
                    }
                    c == ';' || c == ',' -> {
                        if (depth == 0) return i
                        i++
                        prev = c
                    }
                    c.isWhitespace() -> i++
                    else -> {
                        prev = c
                        i++
                    }
                }
            }
            return src.length
        }

        private fun isRegexStart(prev: Char): Boolean = !(
            prev.isLetterOrDigit() || prev == '_' || prev == '$' ||
                prev == ')' || prev == ']' || prev == '}' || prev == '\'' || prev == '"'
            )

        private fun skipString(src: String, start: Int, quote: Char): Int? {
            var i = start + 1
            while (i < src.length) {
                val c = src[i]
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == quote) return i + 1
                if (quote == '\u0060' && c == '$' && i + 1 < src.length && src[i + 1] == '{') return null
                i++
            }
            return null
        }

        private fun skipRegex(src: String, start: Int): Int? {
            var i = start + 1
            var inClass = false
            while (i < src.length) {
                val c = src[i]
                when {
                    c == '\\' -> i += 2
                    c == '[' -> {
                        inClass = true
                        i++
                    }
                    c == ']' -> {
                        inClass = false
                        i++
                    }
                    c == '/' && !inClass -> return i + 1
                    c == '\n' -> return null
                    else -> i++
                }
            }
            return null
        }
    }

    // ------------------------------------------------------------------ 迷你 JS 词法

    private class Token(val kind: Int, val text: String, val num: Double = 0.0) {
        companion object {
            const val NUM = 1
            const val STR = 2
            const val ID = 3
            const val PUNCT = 4
            const val EOF = 5
        }
    }

    /** 只认解混淆器用得到的语法；遇到正则、模板插值等直接抛中文异常，绝不猜 */
    private class JsLexer(private val src: String) {
        private var i = 0
        private val out = mutableListOf<Token>()

        fun tokens(): List<Token> {
            while (true) {
                skipTrivia()
                if (i >= src.length) break
                val c = src[i]
                when {
                    c.isDigit() || (c == '.' && i + 1 < src.length && src[i + 1].isDigit()) -> readNumber()
                    c == '\'' || c == '"' || c == '\u0060' -> readString(c)
                    c.isLetter() || c == '_' || c == '$' -> readIdent()
                    else -> readPunct()
                }
            }
            out += Token(Token.EOF, "")
            return out
        }

        private fun push(t: Token) {
            out += t
        }

        private fun skipTrivia() {
            while (i < src.length) {
                val c = src[i]
                when {
                    c.isWhitespace() -> i++
                    c == '/' && i + 1 < src.length && src[i + 1] == '/' -> {
                        val nl = src.indexOf('\n', i)
                        i = if (nl < 0) src.length else nl + 1
                    }
                    c == '/' && i + 1 < src.length && src[i + 1] == '*' -> {
                        val end = src.indexOf("*/", i + 2)
                        if (end < 0) throw ExtractException("YouTube 签名解混淆失败：base.js 里有未闭合的注释")
                        i = end + 2
                    }
                    else -> return
                }
            }
        }

        private fun readNumber() {
            val start = i
            if (src[i] == '0' && i + 1 < src.length && (src[i + 1] == 'x' || src[i + 1] == 'X')) {
                var j = i + 2
                while (j < src.length && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                val digits = src.substring(i + 2, j).replace("_", "")
                val value = try {
                    java.lang.Long.parseUnsignedLong(digits, 16).toDouble()
                } catch (e: Exception) {
                    throw ExtractException("YouTube 签名解混淆失败：base.js 里的十六进制数字无法解析（" + digits + "）")
                }
                i = j
                push(Token(Token.NUM, src.substring(start, i), value))
                return
            }
            var j = i
            var seenDot = false
            var seenExp = false
            while (j < src.length) {
                val c = src[j]
                when {
                    c.isDigit() || c == '_' -> j++
                    c == '.' && !seenDot && !seenExp -> {
                        seenDot = true
                        j++
                    }
                    (c == 'e' || c == 'E') && !seenExp && j + 1 < src.length &&
                        (src[j + 1].isDigit() ||
                            ((src[j + 1] == '+' || src[j + 1] == '-') && j + 2 < src.length && src[j + 2].isDigit())) -> {
                        seenExp = true
                        j += 2
                    }
                    else -> break
                }
            }
            val text = src.substring(start, j).replace("_", "")
            val value = text.toDoubleOrNull()
                ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里的数字无法解析（" + text + "）")
            i = j
            push(Token(Token.NUM, src.substring(start, i), value))
        }

        private fun readString(quote: Char) {
            val sb = StringBuilder()
            i++
            while (i < src.length) {
                val c = src[i]
                if (c == '\\') {
                    i++
                    if (i >= src.length) break
                    sb.append(readEscape())
                    continue
                }
                if (c == quote) {
                    i++
                    push(Token(Token.STR, sb.toString()))
                    return
                }
                if (quote == '\u0060' && c == '$' && i + 1 < src.length && src[i + 1] == '{') {
                    throw ExtractException("YouTube 签名解混淆失败：base.js 里用到了模板字符串插值，内置解混淆器不支持")
                }
                sb.append(c)
                i++
            }
            throw ExtractException("YouTube 签名解混淆失败：base.js 里有未闭合的字符串")
        }

        private fun readEscape(): String {
            val c = src[i]
            i++
            return when (c) {
                'n' -> "\n"
                't' -> "\t"
                'r' -> "\r"
                'b' -> "\b"
                'f' -> "\u000C"
                'v' -> "\u000B"
                '0' -> "\u0000"
                '\n' -> ""
                'x' -> {
                    val hex = src.substring(i, minOf(src.length, i + 2))
                    i += 2
                    val v = hex.toIntOrNull(16)
                        ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里的 \\x 转义无法解析")
                    v.toChar().toString()
                }
                'u' -> {
                    if (i < src.length && src[i] == '{') {
                        val end = src.indexOf('}', i)
                        if (end < 0) throw ExtractException("YouTube 签名解混淆失败：base.js 里的 \\u{} 转义不完整")
                        val hex = src.substring(i + 1, end)
                        i = end + 1
                        val cp = hex.toIntOrNull(16)
                            ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里的 \\u{} 转义无法解析")
                        String(Character.toChars(cp))
                    } else {
                        val hex = src.substring(i, minOf(src.length, i + 4))
                        i += 4
                        val v = hex.toIntOrNull(16)
                            ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里的 \\u 转义无法解析")
                        v.toChar().toString()
                    }
                }
                else -> c.toString()
            }
        }

        private fun readIdent() {
            val start = i
            while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '$')) i++
            push(Token(Token.ID, src.substring(start, i)))
        }

        private fun readPunct() {
            val c = src[i]
            if (c == '/' && isRegexStart()) {
                throw ExtractException("YouTube 签名解混淆失败：base.js 里用到了正则表达式，内置解混淆器不支持")
            }
            for (op in OPERATORS) {
                if (src.startsWith(op, i)) {
                    i += op.length
                    push(Token(Token.PUNCT, op))
                    return
                }
            }
            throw ExtractException("YouTube 签名解混淆失败：base.js 里有无法识别的字符（" + c + "）")
        }

        private fun isRegexStart(): Boolean {
            val last = out.lastOrNull() ?: return true
            if (last.kind == Token.NUM || last.kind == Token.STR || last.kind == Token.ID) return false
            val t = last.text
            return !(t == ")" || t == "]" || t == "}" || t == "++" || t == "--")
        }

        private val OPERATORS = arrayOf(
            ">>>=", "===", "!==", "**=", "<<=", ">>=", ">>>",
            "==", "!=", "<=", ">=", "&&", "||", "??", "++", "--",
            "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<", ">>", "**",
            "(", ")", "{", "}", "[", "]", ";", ",", ".", ":", "?",
            "=", "<", ">", "+", "-", "*", "/", "%", "!", "~", "&", "|", "^"
        )
    }

    // ------------------------------------------------------------------ 迷你 JS 值与执行环境

    private sealed class JsVal {
        class Num(val value: Double) : JsVal()
        class Str(val value: String) : JsVal()
        class Arr(val items: MutableList<JsVal>) : JsVal()
        class Fn(val def: JsFunc) : JsVal()
        class Meth(val recv: JsVal, val name: String) : JsVal()
        class Ref(val name: String) : JsVal()
        class Builtin(val name: String) : JsVal()
        object Undef : JsVal()
        object Null : JsVal()
    }

    private sealed class Signal {
        class Ret(val value: JsVal) : Signal()
        object Break : Signal()
        object Continue : Signal()
    }

    private class JsEnv(val parent: JsEnv? = null) {
        private val vars = HashMap<String, JsVal>()
        fun declare(name: String, value: JsVal) {
            vars[name] = value
        }

        fun get(name: String): JsVal? = vars[name] ?: parent?.get(name)
        fun set(name: String, value: JsVal): Boolean {
            if (vars.containsKey(name)) {
                vars[name] = value
                return true
            }
            return parent?.set(name, value) ?: false
        }
    }

    /** 负责从 base.js 里按需抠函数，并给解释器提供步数/深度保护 */
    private class JsEngine(private val js: String) {
        private val steps = java.util.concurrent.atomic.AtomicInteger(0)
        private val fnCache = HashMap<String, JsFunc?>()
        private val methodCache = HashMap<String, JsFunc?>()

        fun step() {
            if (steps.incrementAndGet() > MAX_JS_STEPS) {
                throw ExtractException("YouTube 签名解混淆失败：解混淆脚本执行步数过多（可能陷入死循环）")
            }
        }

        fun invoke(fn: JsFunc, args: List<JsVal>, depth: Int = 0): JsVal {
            if (depth > MAX_JS_DEPTH) {
                throw ExtractException("YouTube 签名解混淆失败：函数调用层数过深")
            }
            val env = JsEnv()
            for (i in fn.params.indices) {
                env.declare(fn.params[i], args.getOrElse(i) { JsVal.Undef })
            }
            env.declare("arguments", JsVal.Arr(args.toMutableList()))
            val signal = JsInterp(fn.body, env, this, depth).run()
            return (signal as? Signal.Ret)?.value ?: JsVal.Undef
        }

        fun findFunction(name: String): JsFunc? = synchronized(fnCache) {
            if (fnCache.containsKey(name)) return fnCache[name]
            val fn = extractFunction(js, name)
            fnCache[name] = fn
            fn
        }

        fun findMethod(owner: String, method: String): JsFunc? = synchronized(methodCache) {
            val key = owner + "." + method
            if (methodCache.containsKey(key)) return methodCache[key]
            val fn = extractMethod(js, owner, method)
            methodCache[key] = fn
            fn
        }

        companion object {
            const val MAX_JS_STEPS = 200000
            const val MAX_JS_DEPTH = 32
        }
    }

    private fun toNum(v: JsVal): Double = when (v) {
        is JsVal.Num -> v.value
        is JsVal.Str -> {
            val s = v.value.trim()
            if (s.isEmpty()) 0.0 else s.toDoubleOrNull() ?: Double.NaN
        }
        is JsVal.Arr -> if (v.items.isEmpty()) 0.0 else toNum(v.items[0])
        else -> Double.NaN
    }

    private fun toStr(v: JsVal): String = when (v) {
        is JsVal.Str -> v.value
        is JsVal.Num -> numToString(v.value)
        is JsVal.Arr -> v.items.joinToString(",") { joinElement(it) }
        is JsVal.Undef -> "undefined"
        is JsVal.Null -> "null"
        else -> "[object]"
    }

    private fun numToString(d: Double): String = when {
        d.isNaN() -> "NaN"
        d == Double.POSITIVE_INFINITY -> "Infinity"
        d == Double.NEGATIVE_INFINITY -> "-Infinity"
        d == d.toLong().toDouble() && Math.abs(d) < 1e15 -> d.toLong().toString()
        else -> d.toString()
    }

    private fun joinElement(v: JsVal): String = if (v is JsVal.Undef || v is JsVal.Null) "" else toStr(v)

    private fun truthy(v: JsVal): Boolean = when (v) {
        is JsVal.Num -> v.value != 0.0 && !v.value.isNaN()
        is JsVal.Str -> v.value.isNotEmpty()
        is JsVal.Arr -> true
        is JsVal.Undef, is JsVal.Null -> false
        else -> true
    }

    private fun jsTypeName(v: JsVal): String = when (v) {
        is JsVal.Num -> "number"
        is JsVal.Str -> "string"
        is JsVal.Fn -> "function"
        is JsVal.Undef -> "undefined"
        else -> "object"
    }

    private fun sameValue(a: JsVal, b: JsVal): Boolean = when {
        a is JsVal.Num && b is JsVal.Num -> a.value == b.value
        a is JsVal.Str && b is JsVal.Str -> a.value == b.value
        a is JsVal.Num && b is JsVal.Str -> a.value == toNum(b)
        a is JsVal.Str && b is JsVal.Num -> toNum(a) == b.value
        a is JsVal.Undef && b is JsVal.Undef -> true
        a is JsVal.Null && b is JsVal.Null -> true
        else -> false
    }

    private fun strictEquals(a: JsVal, b: JsVal): Boolean = when {
        a is JsVal.Num && b is JsVal.Num -> a.value == b.value
        a is JsVal.Str && b is JsVal.Str -> a.value == b.value
        a is JsVal.Arr && b is JsVal.Arr -> a === b
        a is JsVal.Undef && b is JsVal.Undef -> true
        a is JsVal.Null && b is JsVal.Null -> true
        else -> false
    }

    private fun looseEquals(a: JsVal, b: JsVal): Boolean = when {
        (a is JsVal.Undef || a is JsVal.Null) && (b is JsVal.Undef || b is JsVal.Null) -> true
        a is JsVal.Str && b is JsVal.Str -> a.value == b.value
        a is JsVal.Arr && b is JsVal.Arr -> a === b
        else -> sameValue(a, b)
    }

    private fun compareVals(a: JsVal, b: JsVal): Int? {
        if (a is JsVal.Str && b is JsVal.Str) return a.value.compareTo(b.value)
        val x = toNum(a)
        val y = toNum(b)
        if (x.isNaN() || y.isNaN()) return null
        return x.compareTo(y)
    }

    private fun applyBinary(op: String, a: JsVal, b: JsVal): JsVal = when (op) {
        "+" -> if (a is JsVal.Str || b is JsVal.Str) JsVal.Str(toStr(a) + toStr(b))
        else JsVal.Num(toNum(a) + toNum(b))
        "-" -> JsVal.Num(toNum(a) - toNum(b))
        "*" -> JsVal.Num(toNum(a) * toNum(b))
        "/" -> JsVal.Num(toNum(a) / toNum(b))
        "%" -> JsVal.Num(toNum(a) % toNum(b))
        "**" -> JsVal.Num(Math.pow(toNum(a), toNum(b)))
        "==" -> JsVal.Num(if (looseEquals(a, b)) 1.0 else 0.0)
        "!=" -> JsVal.Num(if (!looseEquals(a, b)) 1.0 else 0.0)
        "===" -> JsVal.Num(if (strictEquals(a, b)) 1.0 else 0.0)
        "!==" -> JsVal.Num(if (!strictEquals(a, b)) 1.0 else 0.0)
        "<" -> {
            val c = compareVals(a, b)
            JsVal.Num(if (c != null && c < 0) 1.0 else 0.0)
        }
        ">" -> {
            val c = compareVals(a, b)
            JsVal.Num(if (c != null && c > 0) 1.0 else 0.0)
        }
        "<=" -> {
            val c = compareVals(a, b)
            JsVal.Num(if (c != null && c <= 0) 1.0 else 0.0)
        }
        ">=" -> {
            val c = compareVals(a, b)
            JsVal.Num(if (c != null && c >= 0) 1.0 else 0.0)
        }
        "&" -> JsVal.Num((toInt32(toNum(a)) and toInt32(toNum(b))).toDouble())
        "|" -> JsVal.Num((toInt32(toNum(a)) or toInt32(toNum(b))).toDouble())
        "^" -> JsVal.Num((toInt32(toNum(a)) xor toInt32(toNum(b))).toDouble())
        "<<" -> JsVal.Num((toInt32(toNum(a)) shl (toInt32(toNum(b)) and 31)).toDouble())
        ">>" -> JsVal.Num((toInt32(toNum(a)) shr (toInt32(toNum(b)) and 31)).toDouble())
        ">>>" -> JsVal.Num(((toInt32(toNum(a)).toLong() and 0xFFFFFFFFL) shr (toInt32(toNum(b)) and 31)).toDouble())
        else -> throw ExtractException("YouTube 签名解混淆失败：base.js 里用到了不支持的运算符（" + op + "）")
    }

    private fun toInt(v: JsVal): Int {
        val d = toNum(v)
        return if (d.isNaN()) 0 else d.toInt()
    }

    private fun toInt32(d: Double): Int =
        if (d.isNaN() || d.isInfinite()) 0 else (d.toLong() and 0xFFFFFFFFL).toInt()

    private fun parseJsInt(s: String, radix: Int): Double {
        val t = s.trim()
        val digits = if (radix == 16) "0123456789abcdefABCDEF" else "0123456789"
        var i = 0
        if (i < t.length && (t[i] == '+' || t[i] == '-')) i++
        val start = i
        while (i < t.length && digits.indexOf(t[i]) >= 0) i++
        if (i == start) return Double.NaN
        val text = t.substring(0, i)
        return try {
            java.lang.Long.parseLong(text, radix).toDouble()
        } catch (e: Exception) {
            Double.NaN
        }
    }

    private fun normIndex(i: Int, size: Int): Int = if (i < 0) maxOf(0, size + i) else minOf(i, size)

    private fun encodeUriComponent(text: String): String {
        val out = StringBuilder(text.length)
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c == '-' || c == '_' || c == '.' || c == '~' || c == '!' || c == '\'' || c == '(' || c == ')' || c == '*'
            ) {
                out.append(c)
            } else {
                out.append('%')
                out.append(HEX[v shr 4])
                out.append(HEX[v and 0xF])
            }
        }
        return out.toString()
    }

    // ------------------------------------------------------------------ 迷你 JS 解释器

    /** 只实现解混淆器用得到的 JS 子集；遇到不认识的东西一律抛中文异常，绝不产出错误签名 */
    private class JsInterp(
        private val toks: List<Token>,
        private val env: JsEnv,
        private val engine: JsEngine,
        private val depth: Int = 0
    ) {
        private var p = 0

        fun run(): Signal? {
            while (p < toks.size && peek().kind != Token.EOF) {
                val s = statement()
                if (s != null) return s
            }
            return null
        }

        fun expressionValue(): JsVal = assignment()

        // ---------------- 记号辅助

        private fun peek(k: Int = 0): Token = toks[minOf(toks.size - 1, p + k)]

        private fun at(text: String): Boolean = peek().kind == Token.PUNCT && peek().text == text

        private fun atId(name: String): Boolean = peek().kind == Token.ID && peek().text == name

        private fun eat(text: String): Boolean {
            if (at(text)) {
                p++
                return true
            }
            return false
        }

        private fun expect(text: String) {
            if (!eat(text)) {
                throw ExtractException("YouTube 签名解混淆失败：base.js 语法不受支持（缺少 " + text + "）")
            }
        }

        private fun next(): Token {
            val t = toks[minOf(toks.size - 1, p)]
            if (p < toks.size - 1) p++
            return t
        }

        private fun nextId(): String {
            val t = peek()
            if (t.kind != Token.ID) {
                throw ExtractException("YouTube 签名解混淆失败：base.js 语法不受支持（需要标识符）")
            }
            p++
            return t.text
        }

        /** start 指向 '{' 之后：返回与之配对的 '}' 的下标 */
        private fun blockEnd(start: Int): Int {
            var d = 0
            var i = start
            while (i < toks.size) {
                val t = toks[i]
                if (t.kind == Token.PUNCT) {
                    if (t.text == "{") d++
                    else if (t.text == "}") {
                        if (d == 0) return i
                        d--
                    }
                }
                i++
            }
            return toks.size - 1
        }

        /** 语句结束位置（不含）：块到配对 '}' 之后，其它到 ';' 之后或所在块的 '}' 之前 */
        private fun stmtEnd(start: Int): Int {
            var i = start
            if (i < toks.size && toks[i].kind == Token.PUNCT && toks[i].text == "{") {
                var d = 0
                while (i < toks.size) {
                    val t = toks[i]
                    if (t.kind == Token.PUNCT) {
                        if (t.text == "{") d++
                        else if (t.text == "}") {
                            d--
                            if (d == 0) return i + 1
                        }
                    }
                    i++
                }
                return toks.size
            }
            var depth = 0
            while (i < toks.size) {
                val t = toks[i]
                if (t.kind == Token.EOF) return i
                if (t.kind == Token.PUNCT) {
                    when (t.text) {
                        "(", "[", "{" -> depth++
                        ")", "]" -> depth--
                        "}" -> if (depth == 0) return i else depth--
                        ";" -> if (depth == 0) return i + 1
                    }
                }
                i++
            }
            return toks.size
        }

        /** 从 start 起找括号深度为 0 的 target 记号下标 */
        private fun indexOfDepth0(start: Int, target: String): Int {
            var d = 0
            var i = start
            while (i < toks.size) {
                val t = toks[i]
                if (t.kind == Token.EOF) return i
                if (t.kind == Token.PUNCT) {
                    if (t.text == target && d == 0) return i
                    when (t.text) {
                        "(", "[", "{" -> d++
                        ")", "]", "}" -> d--
                    }
                }
                i++
            }
            return toks.size - 1
        }

        private fun evalSub(list: List<Token>): JsVal =
            JsInterp(list + Token(Token.EOF, ""), env, engine, depth).expressionValue()

        // ---------------- 语句

        private fun statement(): Signal? {
            engine.step()
            val t = peek()
            if (t.kind == Token.PUNCT) {
                if (t.text == ";") {
                    p++
                    return null
                }
                if (t.text == "{") {
                    p++
                    val end = blockEnd(p)
                    val body = toks.subList(p, end)
                    p = end + 1
                    return JsInterp(body, env, engine, depth).run()
                }
            }
            if (t.kind == Token.ID) {
                when (t.text) {
                    "var", "let", "const" -> {
                        p++
                        do {
                            declaration()
                        } while (eat(","))
                        eat(";")
                        return null
                    }
                    "return" -> {
                        p++
                        if (at(";") || at("}") || peek().kind == Token.EOF) {
                            if (at(";")) p++
                            return Signal.Ret(JsVal.Undef)
                        }
                        val v = assignment()
                        eat(";")
                        return Signal.Ret(v)
                    }
                    "if" -> return ifStatement()
                    "for" -> return forStatement()
                    "while" -> return whileStatement()
                    "function" -> {
                        p++
                        val name = if (peek().kind == Token.ID) next().text else ""
                        val fn = functionExpr()
                        if (name.isNotEmpty()) env.declare(name, JsVal.Fn(fn))
                        return null
                    }
                    "break" -> {
                        p++
                        eat(";")
                        return Signal.Break
                    }
                    "continue" -> {
                        p++
                        eat(";")
                        return Signal.Continue
                    }
                }
            }
            assignment()
            eat(";")
            return null
        }

        private fun declaration() {
            val name = nextId()
            if (eat("=")) env.declare(name, assignment()) else env.declare(name, JsVal.Undef)
        }

        private fun ifStatement(): Signal? {
            p++ // if
            expect("(")
            val cond = assignment()
            expect(")")
            val thenStart = p
            val thenEnd = stmtEnd(thenStart)
            val thenToks = toks.subList(thenStart, thenEnd)
            p = thenEnd
            var elseToks: List<Token>? = null
            if (atId("else")) {
                p++
                val es = p
                val ee = stmtEnd(es)
                elseToks = toks.subList(es, ee)
                p = ee
            }
            val branch = if (truthy(cond)) thenToks else (elseToks ?: return null)
            return JsInterp(branch, env, engine, depth).run()
        }

        private fun forStatement(): Signal? {
            p++ // for
            expect("(")
            val initEnd = indexOfDepth0(p, ";")
            val initToks = toks.subList(p, initEnd)
            if (initToks.isNotEmpty()) {
                JsInterp(initToks + Token(Token.EOF, ""), env, engine, depth).run()
            }
            p = initEnd + 1
            val condEnd = indexOfDepth0(p, ";")
            val condToks = toks.subList(p, condEnd)
            p = condEnd + 1
            val stepEnd = indexOfDepth0(p, ")")
            val stepToks = toks.subList(p, stepEnd)
            p = stepEnd + 1
            val bodyStart = p
            val bodyEnd = stmtEnd(bodyStart)
            val bodyToks = toks.subList(bodyStart, bodyEnd)
            p = bodyEnd
            var guard = 0
            while (true) {
                engine.step()
                if (++guard > MAX_LOOP) {
                    throw ExtractException("YouTube 签名解混淆失败：循环次数过多（可能陷入死循环）")
                }
                if (condToks.isNotEmpty() && !truthy(evalSub(condToks))) break
                val s = JsInterp(bodyToks, env, engine, depth).run()
                if (s is Signal.Ret) return s
                if (s is Signal.Break) break
                if (stepToks.isNotEmpty()) evalSub(stepToks)
            }
            return null
        }

        private fun whileStatement(): Signal? {
            p++ // while
            expect("(")
            val condEnd = indexOfDepth0(p, ")")
            val condToks = toks.subList(p, condEnd)
            p = condEnd + 1
            val bodyStart = p
            val bodyEnd = stmtEnd(bodyStart)
            val bodyToks = toks.subList(bodyStart, bodyEnd)
            p = bodyEnd
            var guard = 0
            while (truthy(evalSub(condToks))) {
                engine.step()
                if (++guard > MAX_LOOP) {
                    throw ExtractException("YouTube 签名解混淆失败：循环次数过多（可能陷入死循环）")
                }
                val s = JsInterp(bodyToks, env, engine, depth).run()
                if (s is Signal.Ret) return s
                if (s is Signal.Break) break
            }
            return null
        }

        // ---------------- 表达式

        private fun assignVar(name: String, v: JsVal) {
            if (!env.set(name, v)) env.declare(name, v)
        }

        private fun readIndex(name: String, idx: JsVal): JsVal {
            val target = env.get(name)
                ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里引用了未定义的变量 " + name)
            return index(target, idx)
        }

        private fun assignIndex(name: String, idx: JsVal, v: JsVal) {
            val target = env.get(name)
                ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里引用了未定义的变量 " + name)
            val arr = target as? JsVal.Arr
                ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里对非数组按下标赋值（" + name + "）")
            val i = toInt(idx)
            val pos = if (i < 0) arr.items.size + i else i
            if (pos < 0) throw ExtractException("YouTube 签名解混淆失败：base.js 里数组下标越界")
            while (arr.items.size <= pos) arr.items.add(JsVal.Undef)
            arr.items[pos] = v
        }

        private fun assignment(): JsVal {
            val save = p
            if (peek().kind == Token.ID) {
                val name = peek().text
                val n1 = peek(1)
                if (n1.kind == Token.PUNCT) {
                    if (n1.text == "=") {
                        p += 2
                        val v = assignment()
                        assignVar(name, v)
                        return v
                    }
                    if (COMPOUND.containsKey(n1.text)) {
                        p += 2
                        val cur = env.get(name) ?: JsVal.Undef
                        val rhs = assignment()
                        val v = applyBinary(COMPOUND[n1.text]!!, cur, rhs)
                        assignVar(name, v)
                        return v
                    }
                    if (n1.text == "[") {
                        val close = indexOfDepth0(p + 2, "]")
                        val after = toks.getOrNull(close + 1)
                        if (after != null && after.kind == Token.PUNCT &&
                            (after.text == "=" || COMPOUND.containsKey(after.text))
                        ) {
                            p += 2
                            val idx = assignment()
                            expect("]")
                            val opText = next().text
                            val rhs = assignment()
                            val v = if (opText == "=") rhs
                            else applyBinary(COMPOUND[opText]!!, readIndex(name, idx), rhs)
                            assignIndex(name, idx, v)
                            return v
                        }
                    }
                }
            }
            p = save
            return ternary()
        }

        private fun ternary(): JsVal {
            val cond = binary(1)
            if (at("?")) {
                p++
                val a = assignment()
                expect(":")
                val b = assignment()
                return if (truthy(cond)) a else b
            }
            return cond
        }

        private fun binary(minPrec: Int): JsVal {
            var left = unary()
            while (true) {
                val t = peek()
                if (t.kind != Token.PUNCT) break
                val prec = PREC[t.text] ?: break
                if (prec < minPrec) break
                p++
                when (t.text) {
                    "&&" -> {
                        if (!truthy(left)) {
                            skipAssignment()
                        } else {
                            val right = binary(prec + 1)
                            if (truthy(right)) left = right
                        }
                    }
                    "||" -> {
                        if (truthy(left)) skipAssignment() else left = binary(prec + 1)
                    }
                    "??" -> {
                        if (left !is JsVal.Undef && left !is JsVal.Null) {
                            skipAssignment()
                        } else {
                            left = binary(prec + 1)
                        }
                    }
                    "**" -> left = applyBinary(t.text, left, binary(prec))
                    else -> left = applyBinary(t.text, left, binary(prec + 1))
                }
            }
            return left
        }

        /** 短路时结构化跳过右操作数（不求值、不报错） */
        private fun skipAssignment() {
            skipUnary()
            while (true) {
                when {
                    at(".") -> {
                        p++
                        if (peek().kind != Token.ID) return
                        p++
                    }
                    at("[") -> p = indexOfDepth0(p + 1, "]") + 1
                    at("(") -> p = indexOfDepth0(p + 1, ")") + 1
                    at("?") -> {
                        p++
                        skipAssignment()
                        if (at(":")) p++
                        skipAssignment()
                    }
                    peek().kind == Token.PUNCT &&
                        (PREC.containsKey(peek().text) || COMPOUND.containsKey(peek().text)) -> {
                        p++
                        skipAssignment()
                    }
                    else -> return
                }
            }
        }

        private fun skipUnary() {
            while (peek().kind == Token.PUNCT &&
                (peek().text == "!" || peek().text == "-" || peek().text == "+" || peek().text == "~" ||
                    peek().text == "++" || peek().text == "--")
            ) {
                p++
            }
            if (peek().kind == Token.ID &&
                (peek().text == "typeof" || peek().text == "void" || peek().text == "new" || peek().text == "delete")
            ) {
                p++
            }
            when {
                at("(") -> p = indexOfDepth0(p + 1, ")") + 1
                at("[") -> p = indexOfDepth0(p + 1, "]") + 1
                at("{") -> p = indexOfDepth0(p + 1, "}") + 1
                peek().kind == Token.EOF -> return
                else -> p++
            }
        }

        private fun unary(): JsVal {
            val t = peek()
            if (t.kind == Token.PUNCT) {
                when (t.text) {
                    "!" -> {
                        p++
                        return JsVal.Num(if (truthy(unary())) 0.0 else 1.0)
                    }
                    "-" -> {
                        p++
                        return JsVal.Num(-toNum(unary()))
                    }
                    "+" -> {
                        p++
                        return JsVal.Num(toNum(unary()))
                    }
                    "~" -> {
                        p++
                        return JsVal.Num(toInt32(toNum(unary())).inv().toDouble())
                    }
                    "++" -> {
                        p++
                        val name = nextId()
                        val v = toNum(env.get(name) ?: JsVal.Undef) + 1.0
                        assignVar(name, JsVal.Num(v))
                        return JsVal.Num(v)
                    }
                    "--" -> {
                        p++
                        val name = nextId()
                        val v = toNum(env.get(name) ?: JsVal.Undef) - 1.0
                        assignVar(name, JsVal.Num(v))
                        return JsVal.Num(v)
                    }
                }
            }
            if (t.kind == Token.ID) {
                when (t.text) {
                    "typeof" -> {
                        p++
                        return JsVal.Str(jsTypeName(unary()))
                    }
                    "void" -> {
                        p++
                        unary()
                        return JsVal.Undef
                    }
                    "new" -> {
                        p++
                        return postfix()
                    }
                }
            }
            return postfix()
        }

        private fun postfix(): JsVal {
            var v = primary()
            while (true) {
                when {
                    at(".") -> {
                        p++
                        v = member(v, nextId())
                    }
                    at("[") -> {
                        p++
                        val idx = assignment()
                        expect("]")
                        v = index(v, idx)
                    }
                    at("(") -> {
                        p++
                        val args = mutableListOf<JsVal>()
                        if (!at(")")) {
                            do {
                                args += assignment()
                            } while (eat(","))
                        }
                        expect(")")
                        v = callValue(v, args)
                    }
                    else -> return v
                }
            }
        }

        private fun primary(): JsVal {
            engine.step()
            val t = peek()
            when {
                t.kind == Token.NUM -> {
                    p++
                    return JsVal.Num(t.num)
                }
                t.kind == Token.STR -> {
                    p++
                    return JsVal.Str(t.text)
                }
                t.kind == Token.ID -> {
                    when (t.text) {
                        "true" -> {
                            p++
                            return JsVal.Num(1.0)
                        }
                        "false" -> {
                            p++
                            return JsVal.Num(0.0)
                        }
                        "null" -> {
                            p++
                            return JsVal.Null
                        }
                        "undefined" -> {
                            p++
                            return JsVal.Undef
                        }
                        "function" -> {
                            p++
                            return JsVal.Fn(functionExpr())
                        }
                    }
                    val name = next().text
                    if (at("++") || at("--")) {
                        val delta = if (next().text == "++") 1.0 else -1.0
                        val cur = toNum(env.get(name) ?: JsVal.Undef)
                        assignVar(name, JsVal.Num(cur + delta))
                        return JsVal.Num(cur)
                    }
                    return env.get(name) ?: JsVal.Ref(name)
                }
                at("(") -> {
                    p++
                    val v = assignment()
                    expect(")")
                    return v
                }
                at("[") -> {
                    p++
                    val items = mutableListOf<JsVal>()
                    if (!at("]")) {
                        do {
                            if (at("]")) break
                            items += assignment()
                        } while (eat(","))
                    }
                    expect("]")
                    return JsVal.Arr(items)
                }
            }
            throw ExtractException("YouTube 签名解混淆失败：base.js 里有无法识别的表达式（" + t.text + "）")
        }

        private fun functionExpr(): JsFunc {
            if (peek().kind == Token.ID) p++
            expect("(")
            val params = mutableListOf<String>()
            if (!at(")")) {
                do {
                    params += nextId()
                } while (eat(","))
            }
            expect(")")
            expect("{")
            val end = blockEnd(p)
            val body = toks.subList(p, end)
            p = end + 1
            return JsFunc(params, body + Token(Token.EOF, ""), "")
        }

        // ---------------- 取值与调用

        private fun index(v: JsVal, idx: JsVal): JsVal = when (v) {
            is JsVal.Arr -> {
                val i = toInt(idx)
                val pos = if (i < 0) v.items.size + i else i
                v.items.getOrNull(pos) ?: JsVal.Undef
            }
            is JsVal.Str -> {
                val i = toInt(idx)
                val pos = if (i < 0) v.value.length + i else i
                if (pos in v.value.indices) JsVal.Str(v.value[pos].toString()) else JsVal.Undef
            }
            else -> throw ExtractException("YouTube 签名解混淆失败：base.js 里对非数组/字符串取了下标")
        }

        private fun member(v: JsVal, name: String): JsVal = when (v) {
            is JsVal.Arr -> if (name == "length") JsVal.Num(v.items.size.toDouble()) else JsVal.Meth(v, name)
            is JsVal.Str -> if (name == "length") JsVal.Num(v.value.length.toDouble()) else JsVal.Meth(v, name)
            is JsVal.Ref -> {
                if (v.name == "Math") {
                    JsVal.Builtin("Math." + name)
                } else {
                    val fn = engine.findMethod(v.name, name)
                        ?: throw ExtractException(
                            "YouTube 签名解混淆失败：base.js 里引用了未定义的对象方法 " + v.name + "." + name
                        )
                    JsVal.Fn(fn)
                }
            }
            else -> JsVal.Meth(v, name)
        }

        private fun callValue(v: JsVal, args: List<JsVal>): JsVal = when (v) {
            is JsVal.Meth -> invokeMethod(v.recv, v.name, args)
            is JsVal.Fn -> engine.invoke(v.def, args, depth + 1)
            is JsVal.Builtin -> callBuiltin(v.name, args)
            is JsVal.Ref -> callGlobal(v.name, args)
            else -> throw ExtractException("YouTube 签名解混淆失败：base.js 里调用了非函数值")
        }

        private fun callGlobal(name: String, args: List<JsVal>): JsVal {
            val a0 = args.getOrElse(0) { JsVal.Undef }
            return when (name) {
                "parseInt" -> JsVal.Num(parseJsInt(toStr(a0), (args.getOrNull(1) as? JsVal.Num)?.value?.toInt() ?: 10))
                "parseFloat" -> {
                    val s = toStr(a0).trim()
                    val m = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?").find(s)
                    JsVal.Num(m?.value?.toDoubleOrNull() ?: Double.NaN)
                }
                "String" -> JsVal.Str(toStr(a0))
                "Number" -> JsVal.Num(toNum(a0))
                "Boolean" -> JsVal.Num(if (truthy(a0)) 1.0 else 0.0)
                "isNaN" -> JsVal.Num(if (toNum(a0).isNaN()) 1.0 else 0.0)
                "encodeURIComponent" -> JsVal.Str(encodeUriComponent(toStr(a0)))
                "decodeURIComponent" -> JsVal.Str(percentDecode(toStr(a0)))
                "Array" -> JsVal.Arr(MutableList(toInt(a0).coerceIn(0, 100000)) { JsVal.Undef })
                else -> {
                    val fn = engine.findFunction(name)
                        ?: throw ExtractException("YouTube 签名解混淆失败：base.js 里调用了未定义的函数 " + name)
                    engine.invoke(fn, args, depth + 1)
                }
            }
        }

        private fun callBuiltin(name: String, args: List<JsVal>): JsVal {
            val a = toNum(args.getOrElse(0) { JsVal.Undef })
            val b = toNum(args.getOrElse(1) { JsVal.Undef })
            return when (name) {
                "Math.floor" -> JsVal.Num(Math.floor(a))
                "Math.ceil" -> JsVal.Num(Math.ceil(a))
                "Math.round" -> JsVal.Num(Math.floor(a + 0.5))
                "Math.abs" -> JsVal.Num(Math.abs(a))
                "Math.max" -> JsVal.Num(maxOf(a, b))
                "Math.min" -> JsVal.Num(minOf(a, b))
                "Math.pow" -> JsVal.Num(Math.pow(a, b))
                "Math.sqrt" -> JsVal.Num(Math.sqrt(a))
                else -> throw ExtractException("YouTube 签名解混淆失败：base.js 里用到了不支持的内置函数 " + name)
            }
        }

        private fun invokeMethod(recv: JsVal, name: String, args: List<JsVal>): JsVal = when (recv) {
            is JsVal.Arr -> arrayMethod(recv, name, args)
            is JsVal.Str -> stringMethod(recv, name, args)
            is JsVal.Num -> when (name) {
                "toString" -> JsVal.Str(numToString(recv.value))
                "toFixed" -> JsVal.Str(
                    String.format(
                        java.util.Locale.US,
                        "%." + toInt(args.getOrElse(0) { JsVal.Num(0.0) }) + "f",
                        recv.value
                    )
                )
                else -> throw ExtractException("YouTube 签名解混淆失败：base.js 里用到了不支持的数字方法 " + name)
            }
            else -> throw ExtractException(
                "YouTube 签名解混淆失败：base.js 里对 " + jsTypeName(recv) + " 调用了不支持的方法 " + name
            )
        }

        private fun arrayMethod(arr: JsVal.Arr, name: String, args: List<JsVal>): JsVal {
            val items = arr.items
            val a0 = args.getOrElse(0) { JsVal.Undef }
            return when (name) {
                "reverse" -> {
                    items.reverse()
                    arr
                }
                "splice" -> {
                    val start = normIndex(toInt(a0), items.size)
                    val count = if (args.size >= 2) toInt(args[1]).coerceAtLeast(0) else items.size - start
                    val end = (start + count).coerceAtMost(items.size)
                    val removed = items.subList(start, end).toMutableList()
                    items.subList(start, end).clear()
                    if (args.size > 2) items.addAll(start, args.subList(2, args.size))
                    JsVal.Arr(removed)
                }
                "join" -> JsVal.Str(items.joinToString(toStr(args.getOrElse(0) { JsVal.Str(",") })) { joinElement(it) })
                "push" -> {
                    items.addAll(args)
                    JsVal.Num(items.size.toDouble())
                }
                "unshift" -> {
                    items.addAll(0, args)
                    JsVal.Num(items.size.toDouble())
                }
                "pop" -> if (items.isEmpty()) JsVal.Undef else items.removeAt(items.size - 1)
                "shift" -> if (items.isEmpty()) JsVal.Undef else items.removeAt(0)
                "slice" -> {
                    val s = normIndex(toInt(a0), items.size)
                    val e = if (args.size >= 2) normIndex(toInt(args[1]), items.size) else items.size
                    JsVal.Arr(if (s < e) items.subList(s, e).toMutableList() else mutableListOf())
                }
                "indexOf" -> {
                    val idx = items.indexOfFirst { sameValue(it, a0) }
                    JsVal.Num(idx.toDouble())
                }
                "concat" -> {
                    val out = items.toMutableList()
                    for (a in args) {
                        if (a is JsVal.Arr) out.addAll(a.items) else out.add(a)
                    }
                    JsVal.Arr(out)
                }
                "sort" -> {
                    items.sortWith(Comparator { x, y -> compareVals(x, y) ?: 0 })
                    arr
                }
                "forEach" -> {
                    val fn = a0
                    for (i in items.indices) callValue(fn, listOf(items[i], JsVal.Num(i.toDouble()), arr))
                    JsVal.Undef
                }
                "map" -> {
                    val fn = a0
                    val out = mutableListOf<JsVal>()
                    for (i in items.indices) out += callValue(fn, listOf(items[i], JsVal.Num(i.toDouble()), arr))
                    JsVal.Arr(out)
                }
                "toString" -> JsVal.Str(items.joinToString(",") { joinElement(it) })
                else -> throw ExtractException("YouTube 签名解混淆失败：base.js 里用到了不支持的数组方法 " + name)
            }
        }

        private fun stringMethod(s: JsVal.Str, name: String, args: List<JsVal>): JsVal {
            val v = s.value
            val a0 = args.getOrElse(0) { JsVal.Undef }
            return when (name) {
                "split" -> {
                    val sep = toStr(a0)
                    if (sep.isEmpty()) {
                        JsVal.Arr(v.map { JsVal.Str(it.toString()) }.toMutableList())
                    } else {
                        JsVal.Arr(v.split(sep).map { JsVal.Str(it) }.toMutableList())
                    }
                }
                "charAt" -> {
                    val i = toInt(a0)
                    if (i in v.indices) JsVal.Str(v[i].toString()) else JsVal.Str("")
                }
                "charCodeAt" -> {
                    val i = toInt(a0)
                    if (i in v.indices) JsVal.Num(v[i].code.toDouble()) else JsVal.Num(Double.NaN)
                }
                "indexOf" -> JsVal.Num(v.indexOf(toStr(a0)).toDouble())
                "lastIndexOf" -> JsVal.Num(v.lastIndexOf(toStr(a0)).toDouble())
                "substring" -> {
                    val a = toInt(a0).coerceIn(0, v.length)
                    val b = if (args.size >= 2) toInt(args[1]).coerceIn(0, v.length) else v.length
                    JsVal.Str(v.substring(minOf(a, b), maxOf(a, b)))
                }
                "slice" -> {
                    val a = normIndex(toInt(a0), v.length)
                    val b = if (args.size >= 2) normIndex(toInt(args[1]), v.length) else v.length
                    JsVal.Str(if (a < b) v.substring(a, b) else "")
                }
                "toUpperCase" -> JsVal.Str(v.uppercase())
                "toLowerCase" -> JsVal.Str(v.lowercase())
                "trim" -> JsVal.Str(v.trim())
                "concat" -> JsVal.Str(v + args.joinToString("") { toStr(it) })
                "replace" -> JsVal.Str(v.replaceFirst(toStr(a0), toStr(args.getOrElse(1) { JsVal.Undef })))
                "repeat" -> JsVal.Str(v.repeat(toInt(a0).coerceIn(0, 10000)))
                "toString", "valueOf" -> JsVal.Str(v)
                else -> throw ExtractException("YouTube 签名解混淆失败：base.js 里用到了不支持的字符串方法 " + name)
            }
        }

        companion object {
            private val PREC = mapOf(
                "||" to 1, "??" to 1, "&&" to 2, "|" to 3, "^" to 4, "&" to 5,
                "==" to 6, "!=" to 6, "===" to 6, "!==" to 6,
                "<" to 7, ">" to 7, "<=" to 7, ">=" to 7,
                "<<" to 8, ">>" to 8, ">>>" to 8,
                "+" to 9, "-" to 9, "*" to 10, "/" to 10, "%" to 10, "**" to 11
            )
            private val COMPOUND = mapOf(
                "+=" to "+", "-=" to "-", "*=" to "*", "/=" to "/", "%=" to "%",
                "|=" to "|", "&=" to "&", "^=" to "^", "<<=" to "<<", ">>=" to ">>",
                ">>>=" to ">>>", "**=" to "**"
            )
            const val MAX_LOOP = 200000
        }
    }

    internal class CipherParts(val url: String?, val s: String?, val sp: String?)

    /**
     * 解析 signatureCipher：它本身是一段 urlencoded 查询串，形如
     * s=<签名>&sp=sig&url=<流地址>（字段顺序不固定，sp 可能缺失）。
     * 只做 %XX 解码，不把 + 当空格，避免把签名里的 + 弄丢。
     */
    internal fun parseCipher(raw: String): CipherParts {
        var url: String? = null
        var s: String? = null
        var sp: String? = null
        for (pair in raw.split("&")) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = percentDecode(pair.substring(0, eq))
            val value = percentDecode(pair.substring(eq + 1))
            when (key) {
                "url" -> if (url == null) url = value
                "s" -> if (s == null) s = value
                "sp" -> if (sp == null) sp = value
            }
        }
        return CipherParts(url, s, sp)
    }

    /** %XX 解码（按 UTF-8 还原多字节字符）；非法转义原样保留 */
    private fun percentDecode(text: String): String {
        if (text.indexOf('%') < 0) return text
        val out = StringBuilder(text.length)
        val bytes = java.io.ByteArrayOutputStream()
        fun flush() {
            if (bytes.size() > 0) {
                out.append(String(bytes.toByteArray(), Charsets.UTF_8))
                bytes.reset()
            }
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 < text.length) {
                val hi = hexDigit(text[i + 1])
                val lo = hexDigit(text[i + 2])
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            flush()
            out.append(c)
            i++
        }
        flush()
        return out.toString()
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    /** 把解混淆后的签名拼到流地址后面：&sp=<sig>，sp 缺省为 signature */
    internal fun appendSignature(url: String, sp: String?, signature: String): String {
        val name = sp?.takeIf { it.isNotBlank() } ?: "signature"
        val sep = when {
            url.endsWith("?") || url.endsWith("&") -> ""
            url.contains("?") -> "&"
            else -> "?"
        }
        return url + sep + encodeQueryValue(name) + "=" + encodeQueryValue(signature)
    }

    private val HEX = "0123456789ABCDEF".toCharArray()

    /** 只保留 URL 安全字符，其余按 UTF-8 字节做 %XX 编码 */
    private fun encodeQueryValue(text: String): String {
        val out = StringBuilder(text.length)
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == '~') {
                out.append(c)
            } else {
                out.append('%')
                out.append(HEX[v shr 4])
                out.append(HEX[v and 0xF])
            }
        }
        return out.toString()
    }

}
