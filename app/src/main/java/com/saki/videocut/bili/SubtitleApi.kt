package com.saki.videocut.bili

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CancellationException
import okhttp3.Request
import java.util.Locale
import kotlin.math.roundToLong

/** 一条字幕轨（来自 /x/player/wbi/v2 的 data.subtitle.subtitles 数组）。 */
data class SubtitleTrack(val id: Long, val lang: String, val langDoc: String, val url: String)

/** 一句字幕，时间单位秒。 */
data class SubtitleCue(val fromSec: Double, val toSec: Double, val text: String)

/**
 * B 站官方字幕（CC / AI 字幕）提取。
 *
 * 实测结论（2026-12-05，云端直连 api.bilibili.com，无登录态）：
 *  - 列表接口 /x/player/wbi/v2 与旧 /x/player/v2 都要求登录态才下发字幕：有字幕的视频
 *    返回 code 0，但 data.subtitle.subtitles 为空数组且 data.need_login_subtitle = true；
 *    带上有效 SESSDATA 才会给出 subtitle_url。所以无 SESSDATA 时 [listTracks] 一律返回空列表。
 *  - 这两个端点不挑 UA（okhttp UA 与浏览器 UA 都是 200），也不强制 wbi 签名（带与不带都 200）；
 *    签名方案只作为第一层尝试，失败自动降级到无签名与旧端点。
 *  - subtitle_url 常是 http://aisubtitle.hdslb.com/bfs/subtitle/xxx.json?auth_key=...，
 *    这里统一升级成 https（query 里的 auth_key 原样保留）。
 *  - aisubtitle CDN 只认 auth_key：auth_key 缺失或过期返回 HTTP 403（HTML 页面），
 *    [fetchCues] 会如实抛 [BiliException]，调用方需要重新 [listTracks] 拿新地址。
 */
object SubtitleApi {

    private const val API = BiliHttp.API_BASE
    private const val PLAYER_WBI_V2_PATH = "/x/player/wbi/v2"
    private const val PLAYER_V2_PATH = "/x/player/v2"

    /** 与 BiliApiImpl.RETRYABLE_CODES 对齐：这些错误码换下一组 URL / UA 再试。 */
    private val RETRYABLE_CODES = setOf(-412, -352, -509, -799, -400, -404)

    private val LINE_BREAKS = Regex("[\\r\\n]+")

    /**
     * 拉字幕轨列表。
     *
     * @param bvid BV 号（与 [aid] 二选一，优先 bvid）
     * @param aid av 号
     * @param cid 分 P 的 cid，必填
     * @param sessdata 登录态 SESSDATA（裸值，不带 SESSDATA= 前缀）。不传拿不到字幕轨。
     * @return 没有字幕（或无登录态被服务端隐藏）时返回空列表；接口报错抛 [BiliException]。
     */
    suspend fun listTracks(
        bvid: String?,
        aid: Long?,
        cid: Long,
        sessdata: String?
    ): List<SubtitleTrack> {
        val bv = bvid?.trim()?.takeIf { it.isNotEmpty() }
        val av = aid?.takeIf { it > 0L }
        if (bv == null && av == null) throw BiliException("缺少 bvid / aid")
        if (cid <= 0L) throw BiliException("缺少 cid")

        BiliHttp.ensureCookies()
        val headers = BiliHttp.apiHeaders()
        val browserHeaders = headers + ("User-Agent" to Wbi.BROWSER_USER_AGENT)
        val sessionCookie = sessdata?.trim()?.takeIf { it.isNotEmpty() }?.let { "SESSDATA=" + it }

        val idQuery = if (bv != null) "bvid=" + bv else "aid=" + av
        val plainQuery = idQuery + "&cid=" + cid + "&qn=0&fnver=0&fnval=1&fourk=1"

        // 候选顺序：wbi 签名 + 浏览器 UA -> 无签名 wbi（浏览器 UA / okhttp UA）-> 旧 /x/player/v2。
        val attempts = ArrayList<Pair<String, Map<String, String>>>(5)
        try {
            Wbi.keys()
            val params = mutableMapOf<String, String>()
            if (bv != null) params["bvid"] = bv else params["aid"] = av.toString()
            params["cid"] = cid.toString()
            params["qn"] = "0"
            params["fnver"] = "0"
            params["fnval"] = "1"
            params["fourk"] = "1"
            val signed = API + PLAYER_WBI_V2_PATH + "?" + Wbi.query(Wbi.sign(params))
            attempts += signed to browserHeaders
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // wbi 密钥拿不到就跳过签名方案，走无签名兜底。
        }
        attempts += (API + PLAYER_WBI_V2_PATH + "?" + plainQuery) to browserHeaders
        attempts += (API + PLAYER_WBI_V2_PATH + "?" + plainQuery) to headers
        attempts += (API + PLAYER_V2_PATH + "?" + plainQuery) to headers
        attempts += (API + PLAYER_V2_PATH + "?" + plainQuery) to browserHeaders

        var lastError: Exception? = null
        for ((url, attemptHeaders) in attempts) {
            val json = try {
                BiliHttp.getJson(listOf(url), attemptHeaders, sessionCookie)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                continue
            }
            val root = JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
            if (root == null) {
                lastError = BiliException("字幕接口响应格式异常")
                continue
            }
            val code = root.get("code").asIntOrNull() ?: -1
            if (code != 0) {
                val message = root.get("message").asStringOrEmpty().ifBlank { "未知错误" }
                val error = BiliException("获取字幕列表失败：" + message + "（code " + code + "）", code)
                if (code in RETRYABLE_CODES) {
                    lastError = error
                    continue
                }
                throw error
            }
            val data = root.get("data").asObjectOrNull()
            if (data == null) {
                lastError = BiliException("字幕接口未返回 data")
                continue
            }
            // 首个成功响应即返回：空列表也是有效结果，不再多打请求。
            return parseTracks(data)
        }
        throw lastError ?: BiliException("获取字幕列表失败")
    }

    /**
     * 下载并解析一条字幕轨的 JSON（形如 body 数组，元素含 from / to / content）。
     *
     * @param track [listTracks] 返回的轨道；[SubtitleTrack.url] 是 http 也会被升级成 https。
     * @param sessdata 登录态 SESSDATA（裸值）。字幕文件本身靠 auth_key 鉴权，这里只是顺带带上。
     * @return 按开始时间升序的字幕句；字幕文件里 body 为空数组时返回空列表。
     * @throws BiliException 地址失效（HTTP 401/403，auth_key 过期）、网络失败或返回非 JSON 时抛出。
     */
    suspend fun fetchCues(track: SubtitleTrack, sessdata: String?): List<SubtitleCue> {
        val raw = track.url.trim()
        if (raw.isEmpty()) throw BiliException("字幕地址为空")
        val url = toHttps(raw)

        val headers = LinkedHashMap(BiliHttp.cdnHeaders())
        headers["Accept"] = "application/json, text/plain, */*"
        val builder = Request.Builder().url(url)
        headers.forEach { (key, value) -> builder.header(key, value) }
        val s = sessdata?.trim()?.takeIf { it.isNotEmpty() }
        if (s != null) {
            builder.tag(
                BiliHttp.SessionCookie::class.java,
                BiliHttp.SessionCookie("SESSDATA=" + s)
            )
        }

        val response = try {
            BiliHttp.client.newCall(builder.build()).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BiliException("字幕文件下载失败：" + (e.message ?: e.javaClass.simpleName))
        }

        return response.use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw BiliException(
                    "字幕地址已失效（HTTP " + resp.code + "），auth_key 可能已过期，请重新获取字幕列表",
                    resp.code
                )
            }
            if (!resp.isSuccessful) {
                throw BiliException("字幕文件下载失败（HTTP " + resp.code + "）", resp.code)
            }
            if (!body.trimStart().startsWith("{")) {
                val snippet = body.take(80).replace('\n', ' ').replace('\r', ' ')
                throw BiliException("字幕文件返回非 JSON（可能被风控拦截）：" + snippet, resp.code)
            }
            parseCues(body)
        }
    }

    /** 纯文本，一行一句。 */
    fun toPlainText(cues: List<SubtitleCue>): String {
        val builder = StringBuilder()
        for (cue in cues) {
            val line = cue.text.replace(LINE_BREAKS, " ").trim()
            if (line.isEmpty()) continue
            if (builder.isNotEmpty()) builder.append('\n')
            builder.append(line)
        }
        return builder.toString()
    }

    /** 标准 SRT：序号从 1 开始，时间戳 HH:MM:SS,mmm --> HH:MM:SS,mmm，块之间空一行。 */
    fun toSrt(cues: List<SubtitleCue>): String {
        val builder = StringBuilder()
        var index = 1
        for (cue in cues) {
            val text = cue.text.trim()
            if (text.isEmpty()) continue
            val start = if (cue.fromSec.isFinite() && cue.fromSec > 0.0) cue.fromSec else 0.0
            val end = if (cue.toSec.isFinite() && cue.toSec > start) cue.toSec else start
            builder.append(index++).append('\n')
            builder.append(srtTime(start)).append(" --> ").append(srtTime(end)).append('\n')
            builder.append(text).append("\n\n")
        }
        return builder.toString()
    }

    // ---------------------------------------------------------------- 内部实现

    private fun parseTracks(data: JsonObject): List<SubtitleTrack> {
        val subtitles = data.get("subtitle").asObjectOrNull()?.get("subtitles").asArrayOrNull()
            ?: return emptyList()
        val tracks = ArrayList<SubtitleTrack>(subtitles.size())
        val seen = HashSet<String>()
        for (element in subtitles) {
            val item = element.asObjectOrNull() ?: continue
            val url = item.get("subtitle_url").asStringOrEmpty().trim()
            if (url.isEmpty()) continue
            if (!seen.add(url)) continue
            tracks += SubtitleTrack(
                id = item.get("id").asLongOrNull() ?: 0L,
                lang = item.get("lan").asStringOrEmpty(),
                langDoc = item.get("lan_doc").asStringOrEmpty(),
                url = toHttps(url)
            )
        }
        return tracks
    }

    private fun parseCues(body: String): List<SubtitleCue> {
        val root = JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
            ?: throw BiliException("字幕文件格式异常")
        val array = root.get("body").asArrayOrNull()
            ?: root.get("data").asObjectOrNull()?.get("body").asArrayOrNull()
            ?: throw BiliException("字幕文件缺少 body 字段")
        val cues = ArrayList<SubtitleCue>(array.size())
        for (element in array) {
            val item = element.asObjectOrNull() ?: continue
            val text = item.get("content").asStringOrEmpty().trim()
            if (text.isEmpty()) continue
            val from = item.get("from").asDoubleOrNull() ?: 0.0
            val rawTo = item.get("to").asDoubleOrNull() ?: from
            val to = if (rawTo < from) from else rawTo
            cues += SubtitleCue(fromSec = from, toSec = to, text = text)
        }
        cues.sortWith(compareBy({ it.fromSec }, { it.toSec }))
        return cues
    }

    /** subtitle_url 常是 http://，统一升级成 https；协议相对地址补 https:。query 原样保留。 */
    private fun toHttps(url: String): String = when {
        url.startsWith("http://", ignoreCase = true) -> "https://" + url.substring("http://".length)
        url.startsWith("//") -> "https:" + url
        else -> url
    }

    private fun srtTime(seconds: Double): String {
        var ms = (seconds * 1000.0).roundToLong()
        if (ms < 0L) ms = 0L
        val hours = ms / 3_600_000L
        ms %= 3_600_000L
        val minutes = ms / 60_000L
        ms %= 60_000L
        val secs = ms / 1000L
        ms %= 1000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, secs, ms)
    }

    private fun JsonElement?.asObjectOrNull(): JsonObject? =
        this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonElement?.asArrayOrNull(): JsonArray? =
        this?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonElement?.asStringOrEmpty(): String =
        (this as? JsonPrimitive)?.asString.orEmpty()

    private fun JsonElement?.asIntOrNull(): Int? {
        val primitive = this as? JsonPrimitive ?: return null
        return if (primitive.isNumber) primitive.asInt else primitive.asString.trim().toIntOrNull()
    }

    private fun JsonElement?.asLongOrNull(): Long? {
        val primitive = this as? JsonPrimitive ?: return null
        return if (primitive.isNumber) primitive.asLong else primitive.asString.trim().toLongOrNull()
    }

    private fun JsonElement?.asDoubleOrNull(): Double? {
        val primitive = this as? JsonPrimitive ?: return null
        return if (primitive.isNumber) primitive.asDouble else primitive.asString.trim().toDoubleOrNull()
    }
}
