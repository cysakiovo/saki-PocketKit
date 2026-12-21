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
import com.saki.videocut.model.VideoStats
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * 快手专用解析器。
 *
 * 之前快手链接落到 GenericExtractor，结果全是错的（封面空白、时长 2:13:20、标题是网页标题、平台显示「网页视频」），
 * 所以这里单独走快手的页面内嵌数据。
 *
 * 配方（2026-12-05 在云端实测）：
 * 1. 短链 https://v.kuaishou.com/xxxxx → 手动跟随 30x → https://www.kuaishou.com/short-video/<photoId>
 *    （也可能是 m.kuaishou.com/short-video/<photoId> 或带 ?photoId= 的地址，统一只取 photoId）。
 * 2. 先 GET https://www.kuaishou.com/new-reco 拿 Set-Cookie 里的 did / clientid / kpf / kpn，
 *    再带这组 Cookie + 桌面 UA + Referer 请求 https://www.kuaishou.com/short-video/<photoId>。
 * 3. 页面 SSR 内嵌 window.__APOLLO_STATE__（apollo 归一化缓存），数据就在里面：
 *      VisionVideoDetailPhoto:<photoId>  → caption / duration(毫秒) / coverUrl / photoUrl / videoResource / timestamp / viewCount / realLikeCount
 *      VisionVideoDetailAuthor:<id>      → name / id
 *      videoResource.json.h264|hevc.adaptationSet[].representation[] → url / backupUrl / width / height / avgBitrate(kbps) / qualityType / qualityLabel
 *    注意所有数字字段都是字符串；duration 单位是毫秒（实测 16033 = 16 秒），VideoInfo.durationSec 要换算成秒。
 * 4. 没有数据时退到 POST https://www.kuaishou.com/graphql 的 visionVideoDetail（部分网络下服务端会直接给数据）。
 *
 * 实测结论：
 * - 封面 coverUrl（p*.a.yximgs.com）不带任何头 / 带 B 站 Referer + okhttp UA 都是 200 image/jpeg，
 *   ui/RemoteImage.kt 用 BiliHttp.cdnHeaders() 就能加载，不需要特殊请求头。
 * - mp4 直链（photoUrl / representation.url / backupUrl）curl -r 0-1023 → 206 + video/mp4 + ftypisom，不挑请求头。
 * - 抽帧看过 photoUrl 的画面，没有快手水印。
 *
 * 已知限制：
 * - 详情页是否内嵌数据由服务端风控决定：同一 IP 连续请求几次后会退化成通用页（<title>短视频-快手</title>，没有 photo 实体）。
 *   本解析器会换新 did 重试，仍失败就抛中文异常，不会把错的网页标题当结果。
 * - 短链展开依赖服务端按 UA 跳转：数据中心 IP 上 v.kuaishou.com 一律 302 到 https://kuaishou.com/（拿不到 photoId），
 *   手机网络 / App 内复制的链接可以正常展开。
 * - 不需要登录；风控严格时可能要求人机验证（graphql 返回 result=400002 + 验证码地址）。
 */
object KuaishouExtractor : Extractor {

    override val platform: Platform = Platform.KUAISHOU

    private const val PAGE = "https://www.kuaishou.com/short-video/"
    private const val HOME = "https://www.kuaishou.com/new-reco"
    private const val GRAPHQL = "https://www.kuaishou.com/graphql"
    private const val ATTEMPTS = 2

    /** 分享文案里常见的短链 */
    private val SHORT_LINK = Regex("""https?://v\.kuaishou\.com/[A-Za-z0-9_-]+""")

    /** 没写协议头的快手链接（v.kuaishou.com/xxx）也能命中；前面必须是边界，避免误伤 notkuaishou.com */
    private val KS_HOST = Regex("""(?i)(?<![A-Za-z0-9.-])(?:[a-z0-9-]+\.)*kuaishou\.com/[^\s"'<>]*""")

    private val PHOTO_PATH = Regex("""/short-video/([A-Za-z0-9_-]{6,})""")
    private val PHOTO_PARAM = Regex("""[?&]photoId=([A-Za-z0-9_-]{6,})""")
    private val APOLLO_MARK = Regex("""window\.__APOLLO_STATE__\s*=""")
    private val TITLE_TAG = Regex("""<title>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL)
    private val COUNT_UNIT = Regex("""^([0-9]+(?:\.[0-9]+)?)\s*([万亿]?)""")

    private val DETAIL_QUERY =
        "query visionVideoDetail(\$photoId: String, \$type: String, \$page: String, \$webPageArea: String) {" +
            " visionVideoDetail(photoId: \$photoId, type: \$type, page: \$page, webPageArea: \$webPageArea) {" +
            " status type author { id name }" +
            " photo { id duration caption coverUrl photoUrl timestamp viewCount realLikeCount likeCount" +
            " manifest { adaptationSet { representation {" +
            " id url backupUrl width height avgBitrate qualityType qualityLabel" +
            " } } } } } }"

    private val cache = ConcurrentHashMap<String, KsDetail>()

    /** 一档码率 */
    internal data class KsRep(
        val url: String,
        val backups: List<String>,
        val width: Int,
        val height: Int,
        val kbps: Int,
        val qualityType: String,
        val qualityLabel: String,
        val hevc: Boolean
    ) {
        /** 短边决定清晰度档位（竖屏 720x1280 也算 720P） */
        val shortSide: Int get() = if (width > 0 && height > 0) minOf(width, height) else 0
    }

    internal data class KsDetail(
        val id: String,
        val caption: String,
        val durationMs: Long,
        val coverUrl: String,
        val authorName: String,
        val authorId: String,
        val timestampMs: Long,
        val views: Long,
        val likes: Long,
        val reps: List<KsRep>
    ) {
        /** VideoInfo.durationSec 是秒；快手给的是毫秒 */
        val durationSec: Int
            get() = when {
                durationMs <= 0L -> 0
                durationMs < 1000L -> durationMs.toInt()
                else -> ((durationMs + 500L) / 1000L).toInt()
            }
    }

    // ------------------------------------------------------------------ 接口实现

    /** 不发网络请求：域名命中就算快手（短链也算）。 */
    override fun matches(text: String): Boolean {
        if (text.isBlank()) return false
        val url = ExtractHttp.firstUrl(text)
        if (url != null && ExtractHttp.hostMatches(url, "kuaishou.com")) return true
        return SHORT_LINK.containsMatchIn(text) || KS_HOST.containsMatchIn(text)
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: KS_HOST.find(text)?.value
        ?: throw ExtractException("没能从这段文字里找到快手链接")
        if (!url.startsWith("http", ignoreCase = true)) url = "https://$url"

        var id = photoIdOf(url)
        if (id.isBlank()) {
            // 短链 / 跳转链：手动跟随 30x 拿最终地址（移动 UA 和桌面 UA 各试一次）
            val mobile = runCatching {
                ExtractHttp.expand(url, ExtractHttp.headers(ua = ExtractHttp.MOBILE_UA))
            }.getOrDefault(url)
            id = photoIdOf(mobile)
            if (id.isBlank()) {
                val desktop = runCatching {
                    ExtractHttp.expand(url, ExtractHttp.headers(ua = ExtractHttp.BROWSER_UA))
                }.getOrDefault(mobile)
                id = photoIdOf(desktop)
            }
            if (id.isBlank()) {
                throw ExtractException(
                    "没能从这个快手链接里找到视频 ID（短链展开到 ${ExtractHttp.hostOf(mobile)} 就没有下文了），" +
                        "请在快手 App 里点「复制链接」后重试"
                )
            }
        }
        // 顺手做存在性校验：页面被风控 / 视频已删除都会在这里抛中文异常
        loadDetail(id)
        return SourceRef(Platform.KUAISHOU, id, 1, text, PAGE + id)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val detail = loadDetail(idOf(ref))
        return buildInfo(detail)
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val detail = loadDetail(idOf(ref))
        return buildPlay(detail, quality)
    }

    // ------------------------------------------------------------------ 组装

    internal fun buildInfo(detail: KsDetail): VideoInfo {
        val duration = detail.durationSec
        return VideoInfo(
            bvid = detail.id,
            aid = 0L,
            title = detail.caption.ifBlank { "快手视频 ${detail.id}" },
            coverUrl = detail.coverUrl,
            durationSec = duration,
            ownerName = detail.authorName,
            pages = listOf(VideoPage(0L, 1, "正片", duration, key = detail.id)),
            platform = Platform.KUAISHOU,
            sourceId = detail.id,
            sourceUrl = PAGE + detail.id,
            headers = ExtractHttp.headers(referer = PAGE + detail.id, ua = ExtractHttp.BROWSER_UA),
            desc = detail.caption,
            pubTime = detail.timestampMs,
            stats = VideoStats(views = detail.views, likes = detail.likes)
        )
    }

    internal fun buildPlay(detail: KsDetail, quality: Int): PlayResult {
        if (detail.reps.isEmpty()) {
            throw ExtractException("快手没有返回可播放地址，该视频可能已删除或需要登录")
        }
        val headers = ExtractHttp.headers(referer = PAGE + detail.id, ua = ExtractHttp.BROWSER_UA)
        // 清晰度低的在前；同清晰度 H264 在前（兼容性最好），再按码率
        val sorted = detail.reps.sortedWith(
            compareBy<KsRep> { it.shortSide }.thenBy { if (it.hevc) 1 else 0 }.thenBy { it.kbps }
        )
        val cands = LinkedHashMap<Int, KsRep>()
        sorted.forEachIndexed { index, rep -> cands[(index + 1) * 10] = rep }
        val list = cands.entries.sortedBy { it.key }
        val current = if (quality != 0 && cands.containsKey(quality)) quality else defaultQuality(list)
        val options = list.map { (qn, rep) -> QualityOption(qn, labelOf(rep), false) }
        val streams = list.map { (qn, rep) ->
            MediaStream(
                qualityId = qn,
                label = labelOf(rep),
                codecId = if (rep.hevc) 12 else 7,
                directUrl = rep.url,
                directBackupUrls = rep.backups,
                videoBandwidth = rep.kbps * 1000L,
                sizeBytes = sizeOf(rep, detail.durationSec),
                headers = headers,
                container = "mp4"
            )
        }
        return PlayResult(current, options, streams)
    }

    /** 默认选清晰度最高的 H264 档（HEVC 取决于设备硬解） */
    private fun defaultQuality(list: List<Map.Entry<Int, KsRep>>): Int {
        val h264 = list.filter { !it.value.hevc }
        val pool = if (h264.isNotEmpty()) h264 else list
        return pool.maxByOrNull { it.value.shortSide * 100000 + it.value.kbps }?.key ?: list.last().key
    }

    private fun labelOf(rep: KsRep): String {
        val codec = if (rep.hevc) "HEVC" else "H264"
        val resolution = if (rep.shortSide > 0) "${rep.shortSide}P" else rep.qualityType
        val parts = listOf(rep.qualityLabel, resolution, codec)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return parts.joinToString(" ").ifBlank { "默认" }
    }

    private fun sizeOf(rep: KsRep, durationSec: Int): Long =
        if (rep.kbps > 0 && durationSec > 0) rep.kbps * 1000L / 8L * durationSec else 0L

    // ------------------------------------------------------------------ 取数

    private fun idOf(ref: SourceRef): String {
        val id = ref.id.ifBlank { photoIdOf(ref.url) }.ifBlank { photoIdOf(ref.rawInput) }
        if (id.isBlank()) throw ExtractException("没能从这个快手链接里找到视频 ID，请粘贴快手视频页或分享短链")
        return id
    }

    /** 短链 / 长链 / 带参数链接里取 photoId */
    internal fun photoIdOf(url: String): String {
        if (url.isBlank()) return ""
        PHOTO_PATH.find(url)?.let { return it.groupValues[1] }
        PHOTO_PARAM.find(url)?.let { return it.groupValues[1] }
        return ""
    }

    private suspend fun loadDetail(photoId: String): KsDetail {
        cache[photoId]?.let { return it }
        repeat(ATTEMPTS) { attempt ->
            val cookie = runCatching { warmUpCookie() }.getOrDefault("")
            val html = runCatching { ExtractHttp.getText(PAGE + photoId, pageHeaders(cookie)) }.getOrNull()
            if (!html.isNullOrBlank()) {
                val detail = runCatching { parseDetailHtml(html, photoId) }.getOrNull()
                if (detail != null) {
                    cache[photoId] = detail
                    return detail
                }
            }
            if (attempt < ATTEMPTS - 1) delay(800L)
        }
        // 页面被风控时退到 graphql（部分网络下服务端会直接返回数据）
        runCatching { fetchByGraphql(photoId) }.getOrNull()?.let {
            cache[photoId] = it
            return it
        }
        throw ExtractException("快手没有返回视频数据（页面被风控拦截或视频已删除），请稍后重试")
    }

    private fun pageHeaders(cookie: String): Map<String, String> =
        ExtractHttp.headers(
            referer = HOME,
            ua = ExtractHttp.BROWSER_UA,
            cookie = cookie.ifBlank { null },
            extra = mapOf("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        )

    /** GET 首页拿 did 等 Cookie，拼成请求头用的 Cookie 串 */
    private suspend fun warmUpCookie(): String {
        val request = Request.Builder()
            .url(HOME)
            .header("User-Agent", ExtractHttp.BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .get()
            .build()
        val call = ExtractHttp.client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume("")
                }

                override fun onResponse(call: Call, response: Response) {
                    val cookie = response.use { r ->
                        r.headers.values("Set-Cookie")
                            .mapNotNull { raw ->
                                val pair = raw.substringBefore(';').trim()
                                pair.takeIf { it.isNotEmpty() && it.contains('=') && !it.startsWith("=") }
                            }
                            .distinct()
                            .joinToString("; ")
                    }
                    if (cont.isActive) cont.resume(cookie)
                }
            })
        }
    }

    private suspend fun fetchByGraphql(photoId: String): KsDetail? {
        val variables = JsonObject().apply {
            addProperty("photoId", photoId)
            addProperty("page", "detail")
            addProperty("type", "PHOTO")
            addProperty("webPageArea", "pc")
        }
        val body = JsonObject().apply {
            addProperty("operationName", "visionVideoDetail")
            add("variables", variables)
            addProperty("query", DETAIL_QUERY)
        }.toString()
        val headers = ExtractHttp.headers(
            referer = PAGE + photoId,
            ua = ExtractHttp.BROWSER_UA,
            extra = mapOf(
                "Content-Type" to "application/json",
                "Origin" to "https://www.kuaishou.com",
                "Accept" to "application/json, text/plain, */*"
            )
        )
        return parseGraphqlDetail(ExtractHttp.postJson(GRAPHQL, body, headers), photoId)
    }

    // ------------------------------------------------------------------ 解析

    /**
     * 从详情页 HTML 里解析 window.__APOLLO_STATE__。
     * 没有 photo 实体（风控退化页 / 假 photoId）时返回 null，交给上层重试或抛异常。
     */
    internal fun parseDetailHtml(html: String, photoId: String): KsDetail? {
        val jsonText = extractApolloState(html) ?: return null
        val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return null
        val store = root.ksObj("defaultClient") ?: root
        val photo = store.photoEntity(photoId) ?: return null
        val author = store.authorEntity()

        val reps = LinkedHashMap<String, KsRep>()
        val resource = photo.get("videoResource").ksUnwrap().ksObj()
        if (resource != null) {
            resource.ksObj("h264")?.let { collectManifest(it, false, reps) }
            resource.ksObj("hevc")?.let { collectManifest(it, true, reps) }
        }
        if (reps.isEmpty()) {
            store.entrySet()
                .filter { it.key.startsWith("VisionVideoSetRepresentation:") && it.value.isJsonObject }
                .forEach { collectRep(it.value.asJsonObject, false, reps) }
        }
        if (reps.isEmpty()) {
            photo.ksStr("photoUrl").takeIf { it.startsWith("http") }
                ?.let { reps[it] = KsRep(it, emptyList(), 0, 0, 0, "", "默认", false) }
            photo.ksStr("photoH265Url").takeIf { it.startsWith("http") }
                ?.let { reps[it] = KsRep(it, emptyList(), 0, 0, 0, "", "默认", true) }
        }
        if (reps.isEmpty()) return null

        val caption = photo.ksStr("caption").ifBlank { titleOf(html) }
        val likes = photo.ksLong("realLikeCount").takeIf { it > 0L } ?: countOf(photo.ksStr("likeCount"))
        return KsDetail(
            id = photo.ksStr("id").ifBlank { photoId },
            caption = caption,
            durationMs = photo.ksLong("duration"),
            coverUrl = photo.ksStr("coverUrl"),
            authorName = author?.ksStr("name").orEmpty(),
            authorId = author?.ksStr("id").orEmpty(),
            timestampMs = photo.ksLong("timestamp"),
            views = countOf(photo.ksStr("viewCount")),
            likes = likes,
            reps = reps.values.toList()
        )
    }

    /** graphql visionVideoDetail 的响应（data.visionVideoDetail.photo） */
    internal fun parseGraphqlDetail(json: JsonObject, photoId: String): KsDetail? {
        val detail = json.ksObj("data")?.ksObj("visionVideoDetail") ?: return null
        val photo = detail.ksObj("photo") ?: return null
        val author = detail.ksObj("author")

        val reps = LinkedHashMap<String, KsRep>()
        photo.ksObj("manifest")?.let { collectManifest(it, false, reps) }
        if (reps.isEmpty()) {
            photo.ksStr("photoUrl").takeIf { it.startsWith("http") }
                ?.let { reps[it] = KsRep(it, emptyList(), 0, 0, 0, "", "默认", false) }
        }
        if (reps.isEmpty()) return null

        val likes = photo.ksLong("realLikeCount").takeIf { it > 0L } ?: countOf(photo.ksStr("likeCount"))
        return KsDetail(
            id = photo.ksStr("id").ifBlank { photoId },
            caption = photo.ksStr("caption"),
            durationMs = photo.ksLong("duration"),
            coverUrl = photo.ksStr("coverUrl"),
            authorName = author?.ksStr("name").orEmpty(),
            authorId = author?.ksStr("id").orEmpty(),
            timestampMs = photo.ksLong("timestamp"),
            views = countOf(photo.ksStr("viewCount")),
            likes = likes,
            reps = reps.values.toList()
        )
    }

    /** 按花括号配对取出 __APOLLO_STATE__ 的 JSON（字符串里的花括号和转义要跳过） */
    private fun extractApolloState(html: String): String? {
        val mark = APOLLO_MARK.find(html) ?: return null
        val start = html.indexOf('{', mark.range.last + 1)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        var i = start
        while (i < html.length) {
            val c = html[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return html.substring(start, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun titleOf(html: String): String {
        val raw = TITLE_TAG.find(html)?.groupValues?.getOrNull(1).orEmpty()
        return raw.substringBeforeLast("-快手").trim()
    }

    private fun JsonObject.photoEntity(photoId: String): JsonObject? {
        val exact = get("VisionVideoDetailPhoto:$photoId")
        if (exact != null && exact.isJsonObject) return exact.asJsonObject
        val all = entrySet()
            .filter { it.key.startsWith("VisionVideoDetailPhoto:") && it.value.isJsonObject }
            .map { it.value.asJsonObject }
        return all.firstOrNull { it.ksStr("id") == photoId } ?: all.firstOrNull()
    }

    private fun JsonObject.authorEntity(): JsonObject? =
        entrySet()
            .firstOrNull { it.key.startsWith("VisionVideoDetailAuthor:") && it.value.isJsonObject }
            ?.value?.asJsonObject

    private fun collectManifest(manifest: JsonObject, hevc: Boolean, out: MutableMap<String, KsRep>) {
        manifest.ksArr("adaptationSet").forEach { set ->
            set.ksObj()?.ksArr("representation")?.forEach { rep ->
                rep.ksObj()?.let { collectRep(it, hevc, out) }
            }
        }
    }

    private fun collectRep(rep: JsonObject, hevc: Boolean, out: MutableMap<String, KsRep>) {
        val url = rep.ksStr("url")
        if (!url.startsWith("http")) return
        val backups = rep.get("backupUrl").ksUnwrap()?.let { el ->
            if (el.isJsonArray) {
                el.asJsonArray.mapNotNull { item ->
                    item.takeIf { it.isJsonPrimitive }?.asString
                }
            } else {
                null
            }
        }.orEmpty().filter { it.startsWith("http") }
        out[url] = KsRep(
            url = url,
            backups = backups,
            width = rep.ksInt("width"),
            height = rep.ksInt("height"),
            kbps = rep.ksInt("avgBitrate"),
            qualityType = rep.ksStr("qualityType"),
            qualityLabel = rep.ksStr("qualityLabel"),
            hevc = hevc
        )
    }

    /** "31.5万" / "52238" 这类计数字符串转数字 */
    private fun countOf(text: String): Long {
        val match = COUNT_UNIT.find(text.trim()) ?: return 0L
        val value = match.groupValues[1].toDoubleOrNull() ?: return 0L
        val unit = when (match.groupValues[2]) {
            "万" -> 10_000L
            "亿" -> 100_000_000L
            else -> 1L
        }
        return (value * unit).toLong()
    }

    // ------------------------------------------------------------------ gson 小工具

    private fun JsonElement?.ksObj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject?.ksObj(name: String): JsonObject? =
        this?.get(name).ksObj()

    private fun JsonObject?.ksArr(name: String): JsonArray =
        this?.get(name)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()

    private fun JsonObject?.ksStr(name: String): String {
        val el = this?.get(name) ?: return ""
        if (el.isJsonNull || !el.isJsonPrimitive) return ""
        return runCatching { el.asString }.getOrDefault("")
    }

    private fun JsonObject?.ksLong(name: String): Long =
        ksStr(name).trim().toDoubleOrNull()?.toLong() ?: 0L

    private fun JsonObject?.ksInt(name: String): Int = ksLong(name).toInt()

    /** apollo 的 {"type":"json","json":X} 包装拆掉 */
    private fun JsonElement?.ksUnwrap(): JsonElement? {
        val el = this ?: return null
        if (!el.isJsonObject) return el
        val inner = el.asJsonObject.get("json")
        return if (inner != null && !inner.isJsonNull) inner else el
    }
}
