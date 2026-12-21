package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.Platform
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * 央视频（CCTV / 央视网 / 央视频 yangshipin）解析器。
 *
 * 本机 curl 实测（2026-12-05 / 2026-12-06，浏览器 UA，国内云主机，全部 200）：
 * 1. 页面取 guid（旧版单视频页，形态没变）：
 *    - http://tv.cctv.com/2016/02/05/VIDEUS7apq3lKrHG9Dncm03B160205.shtml → var guid = "efc5d49e5b3b4ab2b34f3a502b73d3ae"
 *    - https://news.cctv.com/2024/02/21/ARTIcU5tKIOIF2myEGCATkLo240221.shtml → videoCenterId: "5c846c0518444308ba32c4159df3b3e0"
 *    - 2025 / 2026 年的 VIDE 页仍然是 var guid = "..."，旧路径不用动。
 * 2. 新版 VIDA 专辑页（/YYYY/MM/DD/VIDAxxxx.shtml 与 /v/vs2/VIDAxxxx.html）：
 *    页面里没有任何 guid / videoCenterId / data-guid，只有 var itemid1="VIDA..."（PC 页）或
 *    var vida='VIDA...'（移动专辑页），播放器由 vodplayer.js 另行按专辑号加载，
 *    所以按专辑号走列表接口拿每一集的 guid：
 *    https://api.cntv.cn/NewVideo/getVideoListByAlbumIdNew?id={VIDA}&serviceId=tvcctv&pub=1&mode=0&p={页}&n=100
 *    → {"data":{"total":N,"list":[{id,title,url,guid,image,length,time,focus_date,brief,...}]}}
 *    实测：不带 cb 参数就是纯 JSON；n=100 可用；p 超出后 list 为空；按播出时间升序（密战 第1集…第30集）。
 *    专辑标题 / 台标 / 频道在 https://tv.cctv.com/v/vs2/{VIDA}.html 的
 *    video_album_title / video_album_logo / play_channel 里。
 * 3. 播放接口（无签名、无 Cookie）：
 *    https://vdn.apps.cntv.cn/api/getHttpVideoInfo.do?pid={guid}&url={URL 编码页面地址}&idl=32&idlr=32&modifyed=false
 *    返回 ack="yes" / title / image / play_channel / video.totalLength（字符串秒）/
 *    manifest{hls_h5e_url, hls_enc_url, hls_enc2_url} / hls_url。
 *    注意：video.chapters* 与 lowChapters 里的 url 全是空字符串，mp4 直链方案不可用，只能走 HLS。
 *    实测 url 参数填专辑页地址也能正常返回（pid 才是关键）。
 * 4. 清晰度（master 列表实测，档位因视频而异，必须动态解析）：
 *    - manifest.hls_h5e_url（dh5wx.cntv.kfcbest.com/asp/h5e/hls/main/...）→ 3~4 档：
 *      450=480x270(460800)、850=640x360(870400)、1200=1280x720(1228800)、2000=1280x720(2048000)
 *    - manifest.hls_enc_url（dhlswswx01/dhlsqqwx01.v.cntv.cn/asp/enc/hls/...）→ 同样 4 档
 *    - hls_url（hls.cntv.lxdns.com/asp/hls/...）→ 只有 1 档 450
 *    - manifest.hls_enc2_url（dhls2.cntv.cdn20.com）→ 403，不要用
 *    - 主机与路径强绑定：h5e 主机只服务 /asp/h5e/，enc 主机只服务 /asp/enc/，交叉访问 403。
 * 5. variant 必须带 Referer：master 里的 variant 是绝对路径相对引用
 *    （/asp/h5e/hls/{v}/0303000a/3/default/{guid}/{v}.m3u8），不带 Referer → 404，
 *    带 Referer: http://tv.cctv.com/ → 200。master 本身不带 Referer 也 200。
 * 6. media 列表：#EXTM3U / VERSION:3 / TARGETDURATION:10 / PLAYLIST-TYPE:VOD，300 段 × 10s，
 *    无 EXT-X-KEY、无 EXT-X-MAP，分片是裸相对名 0.ts、1.ts（相对列表所在目录）。
 * 7. 分片验活：.../asp/h5e/hls/2000/0303000a/3/default/{guid}/0.ts + Range: bytes=0-1023
 *    → 206、1024B、video/mp2t、头 0x47（MPEG-TS）；整片 0.ts = 2861548B。
 * 8. 封面兜底：vdn 的 image 为空时（2009 年的老片，例如
 *    http://tv.cctv.com/2009/12/02/VIDE1353996113655814.shtml），
 *    改用 https://api.cntv.cn/video/videoinfoByGuid?guid={guid}&serviceId=tvcctv 的 img 字段
 *    （实测 200；serviceId 只能是 tvcctv / tv，其它返回 1105 无效服务），
 *    再不行用页面 og:image，都没有就留空字符串（不抛异常）。
 *    反例（不要用）：api.cntv.cn 的 /video/videoinfo、/NewVideo/getVideoInfoById 一律 1100 拒绝访问；
 *    vdn 接口的 pid 传 VIDA 专辑号会返回「该视频不存在」。
 */
object CctvExtractor : Extractor {

    override val platform: Platform = Platform.CCTV

    /** variant / 分片都认这个 Referer（实测不带就 404）。 */
    private const val REFERER = "http://tv.cctv.com/"

    /** 专辑分集列表接口（实测 200，无需鉴权）。 */
    private const val ALBUM_LIST_API = "https://api.cntv.cn/NewVideo/getVideoListByAlbumIdNew"

    /** 单视频补充信息接口（封面 img / 简介 brief / 频道 channel / 时长 len / 发布时间）。 */
    private const val VIDEO_META_API = "https://api.cntv.cn/video/videoinfoByGuid"

    /** 移动专辑页：里面有 video_album_title / video_album_logo / play_channel。 */
    private const val ALBUM_PAGE_PREFIX = "https://tv.cctv.com/v/vs2/"

    /** SourceRef.extra 里标记「这是专辑而不是单个视频」。 */
    private const val EXTRA_ALBUM = "album"

    private const val ALBUM_PAGE_SIZE = 100
    private const val ALBUM_MAX_PAGES = 10

    private val HOSTS = arrayOf("cctv.com", "cctv.cn", "cntv.cn", "yangshipin.cn")

    /** 实测可用的 h5e / enc CDN 主机（接口每次返回的主机都不同，个别主机会吐 HTML 错误页）。 */
    private val H5E_HOSTS = listOf(
        "dh5wx.cntv.kfcbest.com",
        "dh5qq01.v.cntv.cn",
        "dh5wswx02.v.cntv.cn",
        "dh5ws01.v.cntv.cn"
    )
    private val ENC_HOSTS = listOf(
        "dhls.cntv.kcdnvip.com",
        "dhlsqqwx01.v.cntv.cn",
        "dhlswswx01.v.cntv.cn"
    )

    private val cache = ConcurrentHashMap<String, JsonObject>()

    /** guid → 该集页面地址（专辑列表里给的），vdn 接口的 url 参数用。 */
    private val pageUrlCache = ConcurrentHashMap<String, String>()

    /** guid → videoinfoByGuid 的补充信息。 */
    private val metaCache = ConcurrentHashMap<String, JsonObject>()

    private val GUID_PATTERNS = listOf(
        Regex("""var\s+guid\s*=\s*["']([\da-fA-F]{16,40})"""),
        Regex("""videoCenterId(?:["']\s*,|:)\s*["']([\da-fA-F]{16,40})"""),
        Regex("""changePlayer\s*\(\s*["']([\da-fA-F]{16,40})"""),
        Regex("""load[Vv]ideo\s*\(\s*["']([\da-fA-F]{16,40})"""),
        Regex("""var\s+initMyAray\s*=\s*["']([\da-fA-F]{16,40})"""),
        Regex("""var\s+ids\s*=\s*\[["']([\da-fA-F]{16,40})"""),
        Regex("""[?&]pid=([\da-fA-F]{16,40})""")
    )

    /** 新版专辑页：地址里就是专辑号（PC 页 / 移动专辑页 /v/vs2/ 通用）。 */
    private val ALBUM_URL_RE = Regex("""/(VIDA[A-Za-z0-9]{8,40})(?:\.shtml|\.html|/|$)""")

    /** 页面内联的专辑号变量。 */
    private val ALBUM_VAR_PATTERNS = listOf(
        Regex("""itemid1\s*=\s*["'](VIDA[A-Za-z0-9]{8,40})["']"""),
        Regex("""\bvida\s*=\s*["'](VIDA[A-Za-z0-9]{8,40})["']"""),
        Regex("""album_id\s*[=:]\s*["'](VIDA[A-Za-z0-9]{8,40})["']""")
    )

    private val ALBUM_TITLE_RE = Regex("""video_album_title\s*=\s*["']([^"']+)["']""")
    private val ALBUM_LOGO_RE = Regex("""video_album_logo\s*=\s*["']([^"']+)["']""")
    private val PLAY_CHANNEL_RE = Regex("""\bplay_channel\s*=\s*["']([^"']+)["']""")
    private val OG_IMAGE_TAG_RE = Regex("""<meta[^>]*og:image[^>]*>""", RegexOption.IGNORE_CASE)
    private val OG_TITLE_TAG_RE = Regex("""<meta[^>]*og:title[^>]*>""", RegexOption.IGNORE_CASE)
    private val META_CONTENT_RE = Regex("""content\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)

    private val BANDWIDTH_RE = Regex("""BANDWIDTH=(\d+)""")
    private val RESOLUTION_RE = Regex("""RESOLUTION=(\d+)x(\d+)""")

    private data class CctvQ(
        val qn: Int,
        val label: String,
        val url: String,
        val bandwidth: Long,
        val width: Int,
        val height: Int
    )

    private data class PendingVariant(val bandwidth: Long, val width: Int, val height: Int)

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, *HOSTS)
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        if (!ExtractHttp.hostMatches(url, *HOSTS)) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }.getOrDefault(url)
        }
        if (!ExtractHttp.hostMatches(url, *HOSTS)) throw ExtractException("这不是央视频的链接")
        val pid = ExtractHttp.queryParam(url, "pid")?.takeIf { isGuid(it) }
        if (pid != null) return SourceRef(platform = platform, id = pid, rawInput = text, url = url)
        // 页面抓不到也继续：地址里带 VIDA 专辑号的话不用页面也能解析。
        val html = runCatching { ExtractHttp.getText(url, ExtractHttp.headers(referer = REFERER)) }.getOrNull()
        val guid = html?.let { extractGuidOrNull(it) }
        if (guid != null) return SourceRef(platform = platform, id = guid, rawInput = text, url = url)
        val album = html?.let { extractAlbumId(it) } ?: albumIdFromUrl(url)
        if (album != null) {
            return SourceRef(
                platform = platform,
                id = album,
                rawInput = text,
                url = url,
                extra = mapOf(EXTRA_ALBUM to "1")
            )
        }
        if (html == null) throw ExtractException("央视频页面打不开：网络错误")
        throw ExtractException("没能从这个页面里找到视频 ID，可能它不是视频页（新版专辑页请把整条链接发到 QQ 群反馈）")
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val headers = ExtractHttp.headers(referer = REFERER)
        if (isAlbum(ref)) return fetchAlbumInfo(ref, headers)
        val json = loadInfo(ref)
        val meta = loadMeta(ref.id)
        if (ref.url.isNotBlank()) pageUrlCache[ref.id] = ref.url
        val title = json.str("title").ifBlank { meta.str("title") }.ifBlank { "央视频视频" }
        val duration = json.obj("video")?.str("totalLength")?.toDoubleOrNull()?.toInt()
            ?: parseDuration(meta.str("len"))
        val owner = json.str("play_channel").ifBlank { json.str("produce") }
            .ifBlank { meta.str("channel") }.ifBlank { "央视网" }
        return VideoInfo(
            bvid = ref.id,
            aid = 0L,
            title = title,
            coverUrl = pickCover(json.str("image"), meta.str("img"), ref.url),
            durationSec = duration,
            ownerName = owner,
            pages = listOf(
                VideoPage(
                    cid = ref.id.hashCode().toLong() and 0x7fffffffL,
                    page = 1,
                    part = title,
                    durationSec = duration,
                    key = ref.id
                )
            ),
            platform = platform,
            sourceId = ref.id,
            sourceUrl = ref.url,
            headers = headers,
            desc = meta.str("brief"),
            pubTime = parsePubTime(meta.str("focus_date"), meta.str("time"))
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        // 专辑分集的 guid 存在 VideoPage.key 里；单视频就是 ref.id。
        val guid = page.key.takeIf { isGuid(it) }
            ?: ref.id.takeIf { isGuid(it) }
            ?: throw ExtractException("这一集没有可用的视频 ID（专辑分集信息可能已变更），请重新解析一次")
        val target = if (guid == ref.id) ref else ref.copy(
            id = guid,
            url = pageUrlCache[guid] ?: ref.url,
            extra = emptyMap()
        )
        val json = loadInfo(target)
        val headers = ExtractHttp.headers(referer = REFERER)
        val masters = candidateMasters(json)
        if (masters.isEmpty()) throw ExtractException("央视频接口没有返回 HLS 播放地址，可能该视频已下线")

        var variants: List<CctvQ> = emptyList()
        var pick: CctvQ? = null
        for (master in masters) {
            val text = runCatching { ExtractHttp.getText(master, headers) }.getOrNull() ?: continue
            val list = normalizeQn(parseMaster(master, text))
            if (list.isEmpty()) continue
            val want = pickQuality(list, quality)
            val order = listOf(want) + list.filter { it !== want }
            val alive = order.firstOrNull { playlistHasSegments(it.url, headers) } ?: continue
            variants = list
            pick = alive
            break
        }
        val chosen = pick
            ?: throw ExtractException("央视频清晰度列表解析失败，可能接口已下线或该视频需要登录")
        val options = variants.map { QualityOption(it.qn, it.label) }
        val streams = variants.map { v ->
            MediaStream(
                qualityId = v.qn,
                label = v.label,
                directUrl = v.url,
                container = "m3u8",
                headers = headers,
                videoBandwidth = v.bandwidth
            )
        }
        return PlayResult(chosen.qn, options, streams)
    }

    private fun isAlbum(ref: SourceRef): Boolean =
        ref.extra[EXTRA_ALBUM] == "1" || ref.id.startsWith("VIDA")

    /** 新版专辑：列表接口拿分集 guid，移动专辑页拿标题 / 台标 / 频道。 */
    private suspend fun fetchAlbumInfo(ref: SourceRef, headers: Map<String, String>): VideoInfo {
        val albumId = ref.id
        val items = loadAlbumItems(albumId)
        if (items.isEmpty()) {
            throw ExtractException("这个专辑里没有找到可下载的视频（专辑号 " + albumId + "），可能已下架或需要登录")
        }
        val pageHtml = runCatching { ExtractHttp.getText(ALBUM_PAGE_PREFIX + albumId + ".html", headers) }
            .getOrNull().orEmpty()
        val first = items.first()
        val title = ALBUM_TITLE_RE.find(pageHtml)?.groupValues?.getOrNull(1).orEmpty()
            .ifBlank { metaContent(OG_TITLE_TAG_RE, pageHtml) }
            .ifBlank { first.str("title") }
            .ifBlank { "央视频专辑" }
        val owner = PLAY_CHANNEL_RE.find(pageHtml)?.groupValues?.getOrNull(1).orEmpty().ifBlank { "央视网" }
        val pages = items.mapIndexed { index, item ->
            val guid = item.str("guid")
            val url = item.str("url")
            if (guid.isNotBlank() && url.isNotBlank()) pageUrlCache[guid] = url
            VideoPage(
                cid = if (guid.isNotBlank()) guid.hashCode().toLong() and 0x7fffffffL else (index + 1).toLong(),
                page = index + 1,
                part = item.str("title").ifBlank { "第" + (index + 1) + "集" },
                durationSec = parseDuration(item.str("length")),
                key = guid
            )
        }
        val cover = normalizeUrl(ALBUM_LOGO_RE.find(pageHtml)?.groupValues?.getOrNull(1).orEmpty())
            .ifBlank { first.str("image") }
            .ifBlank { normalizeUrl(metaContent(OG_IMAGE_TAG_RE, pageHtml)) }
        return VideoInfo(
            bvid = albumId,
            aid = 0L,
            title = title,
            coverUrl = cover,
            durationSec = pages.firstOrNull()?.durationSec ?: 0,
            ownerName = owner,
            pages = pages,
            platform = platform,
            sourceId = albumId,
            sourceUrl = ref.url,
            headers = headers,
            desc = first.str("brief"),
            pubTime = parsePubTime(first.str("focus_date"), first.str("time"))
        )
    }

    /** 专辑分集列表；不带 cb 参数就是纯 JSON，按 guid 去重，页数有上限。 */
    private suspend fun loadAlbumItems(albumId: String): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val seen = mutableSetOf<String>()
        var total = -1
        for (p in 1..ALBUM_MAX_PAGES) {
            val api = ALBUM_LIST_API + "?id=" + albumId + "&serviceId=tvcctv&pub=1&mode=0&p=" + p +
                "&n=" + ALBUM_PAGE_SIZE
            val text = runCatching { ExtractHttp.getText(api, ExtractHttp.headers(referer = REFERER)) }.getOrNull()
                ?: break
            val json = runCatching { ExtractHttp.parseObject(jsonBody(text)) }.getOrNull() ?: break
            val data = json.obj("data") ?: break
            if (total < 0) total = data.int("total")
            val list = data.arr("list").mapNotNull { e -> e.takeIf { it.isJsonObject }?.asJsonObject }
            if (list.isEmpty()) break
            for (item in list) {
                val guid = item.str("guid")
                if (guid.isBlank() || !seen.add(guid)) continue
                out += item
            }
            if (total > 0 && out.size >= total) break
        }
        return out
    }

    private suspend fun loadInfo(ref: SourceRef): JsonObject {
        cache[ref.id]?.let { return it }
        val pageUrl = ref.url.ifBlank { REFERER }
        val api = "https://vdn.apps.cntv.cn/api/getHttpVideoInfo.do?pid=" + ref.id +
            "&url=" + URLEncoder.encode(pageUrl, "UTF-8") + "&idl=32&idlr=32&modifyed=false"
        val json = runCatching { ExtractHttp.getJson(api, ExtractHttp.headers(referer = REFERER)) }
            .getOrElse { throw ExtractException("央视频播放接口请求失败：" + (it.message ?: "网络错误")) }
        if (!json.str("ack").equals("yes", ignoreCase = true)) {
            val tip = json.str("tip_msg").ifBlank { json.str("message") }
            throw ExtractException(tip.ifBlank { "央视频接口没有返回可播放的视频，可能该视频已下架或需要登录" })
        }
        if (json.flag("is_invalid_copyright")) throw ExtractException("该视频因版权限制暂不支持下载")
        if (json.flag("is_protected")) throw ExtractException("该视频受版权保护，暂不支持下载")
        if (json.str("play") == "0") throw ExtractException("该视频暂不支持下载（播放接口返回不可播）")
        cache[ref.id] = json
        return json
    }

    /** 补充信息（封面 / 简介 / 频道 / 时长 / 发布时间）；拿不到就返回空对象，绝不抛异常。 */
    private suspend fun loadMeta(guid: String): JsonObject {
        if (!isGuid(guid)) return JsonObject()
        metaCache[guid]?.let { return it }
        val api = VIDEO_META_API + "?guid=" + guid + "&serviceId=tvcctv"
        val json = runCatching { ExtractHttp.getJson(api, ExtractHttp.headers(referer = REFERER)) }.getOrNull()
            ?: return JsonObject()
        if (json.str("vid").isBlank() && json.str("title").isBlank()) return JsonObject()
        metaCache[guid] = json
        return json
    }

    /** 封面兜底：vdn image → videoinfoByGuid img → 页面 og:image → 空字符串。 */
    private suspend fun pickCover(primary: String, secondary: String, pageUrl: String): String {
        if (primary.isNotBlank()) return primary
        if (secondary.isNotBlank()) return secondary
        if (pageUrl.isBlank()) return ""
        val html = runCatching { ExtractHttp.getText(pageUrl, ExtractHttp.headers(referer = REFERER)) }.getOrNull()
            ?: return ""
        return normalizeUrl(metaContent(OG_IMAGE_TAG_RE, html))
    }

    private fun extractGuidOrNull(html: String): String? {
        for (re in GUID_PATTERNS) {
            val id = re.find(html)?.groupValues?.getOrNull(1).orEmpty()
            if (id.isNotBlank() && isGuid(id)) return id
        }
        return null
    }

    private fun albumIdFromUrl(url: String): String? =
        ALBUM_URL_RE.find(url)?.groupValues?.getOrNull(1)

    private fun extractAlbumId(html: String): String? {
        for (re in ALBUM_VAR_PATTERNS) {
            val id = re.find(html)?.groupValues?.getOrNull(1).orEmpty()
            if (id.isNotBlank()) return id
        }
        return null
    }

    private fun isGuid(value: String): Boolean =
        value.length in 16..40 && value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }

    /** 兼容 jsonp 包装（cb({...})）和纯 JSON。 */
    private fun jsonBody(text: String): String {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start in 0 until end) text.substring(start, end + 1) else text
    }

    private fun metaContent(tagRe: Regex, html: String): String {
        if (html.isBlank()) return ""
        val tag = tagRe.find(html)?.value ?: return ""
        return META_CONTENT_RE.find(tag)?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun normalizeUrl(raw: String): String {
        val text = raw.trim()
        return when {
            text.isEmpty() -> ""
            text.startsWith("//") -> "https:" + text
            else -> text
        }
    }

    /** "00:41:13" / "41:13" / "2473" → 秒；解析不了返回 0。 */
    private fun parseDuration(raw: String): Int {
        val text = raw.trim()
        if (text.isEmpty()) return 0
        if (!text.contains(':')) return text.toDoubleOrNull()?.toInt() ?: 0
        var seconds = 0
        for (part in text.split(':')) {
            val value = part.trim().toIntOrNull() ?: return 0
            seconds = seconds * 60 + value
        }
        return seconds
    }

    /** focus_date 可能是毫秒时间戳（videoinfoByGuid）或 "yyyy-MM-dd HH:mm:ss"（专辑列表）。 */
    private fun parsePubTime(focusDate: String, time: String): Long {
        val numeric = focusDate.trim().toLongOrNull()
        if (numeric != null && numeric > 0L) return if (numeric < 100000000000L) numeric * 1000L else numeric
        val text = time.trim().ifBlank { focusDate.trim() }
        if (text.isEmpty()) return 0L
        return runCatching {
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
            format.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            format.parse(text)?.time ?: 0L
        }.getOrDefault(0L)
    }

    /** 解析 master 列表；master 本身已经是 media 列表时兜底成单档。 */
    private fun parseMaster(base: String, text: String): List<CctvQ> {
        if (!isPlaylist(text)) return emptyList()
        val out = mutableListOf<CctvQ>()
        var pending: PendingVariant? = null
        var sawVariant = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                sawVariant = true
                val bandwidth = BANDWIDTH_RE.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val res = RESOLUTION_RE.find(line)
                pending = PendingVariant(
                    bandwidth = bandwidth,
                    width = res?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0,
                    height = res?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                )
                continue
            }
            if (line.startsWith("#")) continue
            val p = pending ?: continue
            pending = null
            out += CctvQ(
                qn = qnOf(p.bandwidth),
                label = labelOf(p.height, (p.bandwidth / 1000L).toInt()),
                url = resolveUrl(base, line),
                bandwidth = p.bandwidth,
                width = p.width,
                height = p.height
            )
        }
        if (out.isNotEmpty()) return out
        if (sawVariant) return emptyList()
        if (!text.contains("#EXTINF")) return emptyList()
        val maxbr = ExtractHttp.queryParam(base, "maxbr")?.toLongOrNull()?.times(1000L) ?: 0L
        return listOf(
            CctvQ(
                qn = qnOf(maxbr),
                label = labelOf(0, (maxbr / 1000L).toInt()),
                url = base,
                bandwidth = maxbr,
                width = 0,
                height = 0
            )
        )
    }

    private fun qnOf(bandwidth: Long): Int = (bandwidth / 10000L).toInt().coerceAtLeast(1)

    private fun labelOf(height: Int, kbps: Int): String {
        val name = when {
            height >= 1080 -> "超清"
            height >= 720 -> "高清"
            height >= 540 -> "标清"
            height >= 360 -> "流畅"
            height > 0 -> "极速"
            else -> "默认"
        }
        val parts = mutableListOf(name)
        if (height > 0) parts += height.toString() + "P"
        if (kbps > 0) parts += kbps.toString() + "kbps"
        return parts.joinToString(" ")
    }

    private fun pickQuality(list: List<CctvQ>, quality: Int): CctvQ {
        if (quality <= 0) return list.first()
        list.firstOrNull { it.qn == quality }?.let { return it }
        return list.firstOrNull { it.qn <= quality } ?: list.last()
    }

    private suspend fun playlistHasSegments(url: String, headers: Map<String, String>): Boolean {
        val text = runCatching { ExtractHttp.getText(url, headers) }.getOrNull() ?: return false
        if (!isPlaylist(text) || !text.contains("#EXTINF")) return false
        return text.lineSequence().any { it.isNotBlank() && !it.trim().startsWith("#") }
    }

    /** 只有以 #EXTM3U 开头的文本才算播放列表：CDN 偶尔会用 200 返回 HTML 错误页。 */
    private fun isPlaylist(text: String): Boolean = text.trimStart().startsWith("#EXTM3U")

    /** 按码率降序 + qn 去重。 */
    private fun normalizeQn(list: List<CctvQ>): List<CctvQ> {
        val used = mutableSetOf<Int>()
        return list.sortedByDescending { it.bandwidth }.map { v ->
            var qn = v.qn
            while (!used.add(qn)) qn++
            if (qn == v.qn) v else v.copy(qn = qn)
        }
    }

    /** master 候选：接口原值 + 同路径换主机（h5e 主机只服务 /asp/h5e/，enc 主机只服务 /asp/enc/）。 */
    private fun candidateMasters(json: JsonObject): List<String> {
        val manifest = json.obj("manifest")
        val h5e = manifest?.str("hls_h5e_url").orEmpty()
        val enc = manifest?.str("hls_enc_url").orEmpty()
        val plain = json.str("hls_url")
        val out = LinkedHashSet<String>()
        if (h5e.isNotBlank()) {
            out += h5e
            out += swapHosts(h5e, H5E_HOSTS)
        }
        if (enc.isNotBlank()) {
            out += enc
            out += swapHosts(enc, ENC_HOSTS)
        }
        if (plain.isNotBlank()) out += plain
        return out.toList()
    }

    private fun swapHosts(url: String, hosts: List<String>): List<String> {
        val cur = runCatching { URI(url).host }.getOrNull() ?: return emptyList()
        val marker = "://" + cur
        val idx = url.indexOf(marker)
        if (idx < 0) return emptyList()
        val head = url.substring(0, idx + 3)
        val tail = url.substring(idx + marker.length)
        return hosts.filterNot { it.equals(cur, true) }.map { head + it + tail }
    }

    private fun resolveUrl(base: String, location: String): String =
        runCatching { URI(base).resolve(location).toString() }.getOrDefault(location)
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
