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
import java.util.concurrent.ConcurrentHashMap

/**
 * 好看视频（haokan.baidu.com）解析器。
 *
 * 本机 curl 实测（2026-12-05，Chrome126 桌面 UA，样例 vid=9182896717567225983
 * 「速成肉鸡短暂的一生…」，时长 189s）：
 * 1. 网页播放页已经下线：https://haokan.baidu.com/v?vid=<vid> 对**任何** vid 都返回同一份
 *    17724 字节的离线壳页（window.__PRELOADED_STATE__.pagepd = "web_hkoffline"），
 *    里面只有 curVideoRelate[]（相关视频），没有主视频字段，所以不能从 /v 页取流。
 * 2. 旧接口 https://haokan.baidu.com/web/api/{feed/related,video/detail,base,index} 全部返回
 *    「出错了(゜-゜)つロ」HTML 错误页，已废弃；m.haokan.baidu.com 本机超时。
 * 3. 唯一可用配方（无 Cookie、无签名、无风控）：
 *    GET https://mbd.baidu.com/newspage/data/videolanding?nid=sv_<vid>
 *    - nid 必须带 sv_ 前缀：实测 nid=<vid> 返回 window.jsonData = null；
 *    - 必须用桌面 UA：实测 iPhone UA 被 301 到移动页，jsonData 变成 []；
 *    - 200，HTML 里内联 window.jsonData = {...}（中文是 \uXXXX 转义，字符串里可能有花括号，
 *      所以下面按「字符串感知」的括号配对截取，不能用 indexOf('}')）。
 * 4. jsonData 结构（实测）：
 *    author{name, icon, third_id, uk, type, fansNum}；playCount；
 *    header{title, keywords, description}；
 *    curVideoMeta{id, title, poster, thread_id, publish_time, duration(秒, int),
 *      6s_play_url(6 秒预览，忽略), playurl, clarityUrl[]}。
 *    clarityUrl[] 每项：{key, rank, title, url, videoBps(kbps), vodVideoHW("360$$640" = 高$$宽),
 *      videoSize(MB, double), vodMoovSize, transType("cae"), gopAlign}。
 *    实测档位：sd/rank0「标清」360x640、hd/rank1「高清」576x1024、sc/rank2「超清」720x1280、
 *    1080p/rank3「蓝光」1080x1920；playurl 与 sc 档同一条地址。
 *    不是所有视频都有 1080p（实测 vid=10415726996781922131 只有 sd/hd/sc 三档）。
 * 5. 直链形如 https://vd2.bdstatic.com/mda-xxxx/<档>/cae_h264/<ts>/mda-xxxx.mp4（vd2/vd3.bdstatic.com），
 *    是**已经合并好的单文件 mp4**（container = "mp4"，走 directUrl）。
 *    实测 4 个档位 + playurl 用 Range: bytes=0-1023 请求全部 206 video/mp4，
 *    带不带 Referer / UA 都通（这里仍按约定带上 Referer + 浏览器 UA）。
 * 6. 无效 vid（nid=sv_123）返回 200 但 window.jsonData = null → 抛「不存在或已下线」。
 * 7. 限制：只支持带 vid 参数的链接（haokan.baidu.com/v?vid=...、www.haokan.com/v?vid=...）；
 *    离线壳页里没有主视频 vid，所以不做页面内正则兜底（会误抓到相关视频）。
 */
object HaokanExtractor : Extractor {

    override val platform = Platform.HAOKAN

    private const val LANDING = "https://mbd.baidu.com/newspage/data/videolanding?nid=sv_"
    private const val PAGE = "https://haokan.baidu.com/v?vid="

    private val VID_PARAM = Regex("""(?i)[?&]vid=(\d{6,25})""")
    private val VID_SV = Regex("""(?i)sv_(\d{6,25})""")

    private val cache = ConcurrentHashMap<String, JsonObject>()

    private data class HkQuality(val qn: Int, val label: String, val url: String, val sizeBytes: Long, val bps: Long)

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, "haokan.baidu.com", "haokan.com")
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        if (!ExtractHttp.hostMatches(url, "haokan.baidu.com", "haokan.com")) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }.getOrDefault(url)
        }
        if (!ExtractHttp.hostMatches(url, "haokan.baidu.com", "haokan.com")) {
            throw ExtractException("这不是好看视频的链接，请粘贴 haokan.baidu.com 的视频页")
        }
        val vid = vidOf(url)
        if (vid.isBlank()) {
            throw ExtractException("没能从这个链接里找到好看视频的 vid，请粘贴形如 https://haokan.baidu.com/v?vid=数字 的链接")
        }
        // 顺手做存在性校验：接口返回 null / 没有可播放地址都会抛中文异常
        loadLanding(vid)
        return SourceRef(Platform.HAOKAN, vid, 1, text, PAGE + vid)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val json = loadLanding(ref.id)
        val meta = json.hkObj("curVideoMeta")
            ?: throw ExtractException("该好看视频不存在或已下线")
        val title = meta.hkStr("title")
            .ifBlank { json.hkObj("header")?.hkStr("title").orEmpty() }
            .ifBlank { "好看视频" }
        val duration = meta.hkInt("duration")
        val owner = json.hkObj("author")?.hkStr("name").orEmpty().ifBlank { "好看视频" }
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = title,
            coverUrl = meta.hkStr("poster"),
            durationSec = duration,
            ownerName = owner,
            pages = listOf(VideoPage(0L, 1, "正片", duration, key = ref.id)),
            platform = Platform.HAOKAN,
            sourceId = ref.id,
            sourceUrl = ref.url.ifBlank { PAGE + ref.id },
            headers = ExtractHttp.headers(referer = ref.url.ifBlank { PAGE + ref.id })
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val json = loadLanding(ref.id)
        val meta = json.hkObj("curVideoMeta")
            ?: throw ExtractException("该好看视频不存在或已下线")
        val referer = ref.url.ifBlank { PAGE + ref.id }
        val headers = ExtractHttp.headers(referer = referer, ua = ExtractHttp.BROWSER_UA)

        val cands = LinkedHashMap<Int, HkQuality>()
        meta.hkArr("clarityUrl").forEachIndexed { index, element ->
            val item = runCatching { element.asJsonObject }.getOrNull() ?: return@forEachIndexed
            val url = item.hkStr("url")
            if (!url.startsWith("http")) return@forEachIndexed
            val rank = item.hkInt("rank", index)
            val qn = (rank + 1) * 10
            val sizeMb = item.hkDouble("videoSize")
            val size = if (sizeMb > 0) (sizeMb * 1024.0 * 1024.0).toLong() else 0L
            val bps = item.hkLong("videoBps") * 1000L
            val label = labelOf(item.hkStr("title"), item.hkStr("vodVideoHW"), qn)
            val old = cands[qn]
            if (old == null || old.url.isBlank()) cands[qn] = HkQuality(qn, label, url, size, bps)
        }
        if (cands.isEmpty()) {
            // 个别视频 clarityUrl 缺失，只给 playurl（实测就是超清档）
            val play = meta.hkStr("playurl")
            if (!play.startsWith("http")) {
                throw ExtractException("好看视频没有返回可播放地址，该视频可能已下线或需要登录")
            }
            cands[30] = HkQuality(30, "默认", play, 0L, 0L)
        }

        val list = cands.values.sortedBy { it.qn }
        val current = if (quality != 0 && cands.containsKey(quality)) quality else list.last().qn
        val options = list.map { QualityOption(it.qn, it.label, false) }
        val streams = list.map { q ->
            MediaStream(
                qualityId = q.qn,
                label = q.label,
                directUrl = q.url,
                container = "mp4",
                headers = headers,
                sizeBytes = q.sizeBytes,
                videoBandwidth = q.bps
            )
        }
        return PlayResult(current, options, streams)
    }

    /** 取 vid：优先 URL 参数，其次 sv_ 前缀（分享文案里偶尔直接带 nid=sv_xxx）。 */
    private fun vidOf(url: String): String {
        val fromParam = ExtractHttp.queryParam(url, "vid")
        if (!fromParam.isNullOrBlank() && fromParam.all { it.isDigit() }) return fromParam
        VID_PARAM.find(url)?.let { return it.groupValues[1] }
        VID_SV.find(url)?.let { return it.groupValues[1] }
        return ""
    }

    private fun labelOf(title: String, hw: String, qn: Int): String {
        val height = hw.substringBefore("$$").trim().toIntOrNull() ?: 0
        val name = title.trim()
        return when {
            name.isNotBlank() && height > 0 -> "$name ${height}P"
            name.isNotBlank() -> name
            height > 0 -> "${height}P"
            else -> "清晰度$qn"
        }
    }

    /**
     * 拉 landing 页并抽出 window.jsonData。
     * 必须桌面 UA + sv_ 前缀；jsonData 为 null / [] / 缺失都按「不存在或已下线」处理。
     */
    private suspend fun loadLanding(vid: String): JsonObject {
        cache[vid]?.let { return it }
        val url = LANDING + vid
        val html = runCatching {
            ExtractHttp.getText(url, ExtractHttp.headers(referer = PAGE + vid, ua = ExtractHttp.BROWSER_UA))
        }.getOrElse { throw ExtractException("好看视频接口请求失败，请稍后重试") }
        val json = jsonDataOf(html)
            ?: throw ExtractException("该好看视频不存在或已下线（接口没有返回视频数据）")
        val meta = json.hkObj("curVideoMeta")
        if (meta == null || (meta.hkStr("playurl").isBlank() && meta.hkArr("clarityUrl").isEmpty())) {
            throw ExtractException("该好看视频不存在或已下线")
        }
        cache[vid] = json
        return json
    }

    /** 从 HTML 里截出 window.jsonData 的 JSON 文本并解析；按字符串感知配对花括号。 */
    private fun jsonDataOf(html: String): JsonObject? {
        val marker = html.indexOf("window.jsonData")
        if (marker < 0) return null
        val eq = html.indexOf('=', marker)
        if (eq < 0) return null
        var i = eq + 1
        while (i < html.length && html[i].isWhitespace()) i++
        if (i >= html.length || html[i] != '{') return null
        val start = i
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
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
                        if (depth == 0) {
                            end = i + 1
                            break
                        }
                    }
                }
            }
            i++
        }
        if (end <= start) return null
        return runCatching { ExtractHttp.parseObject(html.substring(start, end)) }.getOrNull()
    }
}

private fun JsonElement.hkStr(): String = runCatching { asString }.getOrDefault("")

private fun JsonObject.hkStr(key: String): String = get(key)?.hkStr().orEmpty()

private fun JsonObject.hkObj(key: String): JsonObject? = runCatching { getAsJsonObject(key) }.getOrNull()

private fun JsonObject.hkArr(key: String): List<JsonElement> =
    runCatching { getAsJsonArray(key).toList() }.getOrDefault(emptyList())

private fun JsonObject.hkInt(key: String, def: Int = 0): Int =
    runCatching { get(key)?.asInt ?: def }.getOrDefault(def)

private fun JsonObject.hkLong(key: String, def: Long = 0L): Long =
    runCatching { get(key)?.asLong ?: def }.getOrDefault(def)

private fun JsonObject.hkDouble(key: String, def: Double = 0.0): Double =
    runCatching { get(key)?.asDouble ?: def }.getOrDefault(def)
