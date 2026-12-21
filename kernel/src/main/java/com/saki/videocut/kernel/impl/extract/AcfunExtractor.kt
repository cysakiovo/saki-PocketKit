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

// AcFun 解析器。
//
// 本机 curl 实测（2026-12-05，样例 https://www.acfun.cn/v/ac35457073，浏览器 UA）：
// 1. 任务提示里的公开 API 已经废了：https://api.aixifan.com/videos/ac35457073 与
//    https://api.aixifan.com/plays/35457073?quality=1 都返回 502 Bad Gateway（nginx HTML），
//    所以改走「视频页内嵌 JSON」。
// 2. 视频页 https://www.acfun.cn/v/ac{acid} 200（约 150KB），页面里多处出现
//    window.videoInfo = {…}，取第一个并做括号配对解析（要跳过字符串里的花括号）。
//    顶层键：currentVideoId、currentVideoInfo、videoList[]、title、coverUrl、durationMillis、
//    user{name,href}、description、viewCount、likeCountShow、tagList[]、createTime、shareUrl、status。
// 3. currentVideoInfo.ksPlayJson 是字符串（样例 9.7KB），再解析一层：
//    adaptationSet[0].representation[] 共 6 档，每档字段 id / url / backupUrl[] / m3u8Slice /
//    maxBitrate / avgBitrate / codecs / width / height / frameRate / quality / qualityType /
//    qualityLabel / comment / hdrType。
//    qualityType 实测有 1080p60 / 1080p / 720p60 / 720p / 540p / 360p，
//    qualityLabel 是 1080P60 / 1080P / 720P60 / 720P / …。
// 4. representation[].url 形如
//    https://tx-safety-video.acfun.cn/mediacloud/acfun/acfun_video/…-hls_1080p_h264_60_1.m3u8?pkey=…&safety_id=…
//    （pkey / safety_id 是限时签名，所以每次 fetchPlay 都重新抓页面，不做缓存）。
//    实测：GET 200 application/vnd.apple.mpegurl 13248 字节，不带 Referer 也 200；
//    是媒体播放列表（没有 EXT-X-STREAM-INF），35 段，段名是相对路径且每段自带 pkey/safety_id；
//    首段 Range: bytes=0-1023 → 206 application/octet-stream 1024（带/不带 Referer 都通）。
//    backupUrl（ali-safety-video.acfun.cn）同样 200。HlsDownloader 用 URI(base).resolve(ref) 拼段地址，
//    相对段名 + 段自带签名可以直接下载。
// 5. currentVideoInfo.ksPlayJsonHevc 是 HEVC 版（同样 6 档，hash 不同，codecs 字段为空），直链同样 200。
// 6. 多 P（未实测）：videoList[] 每项带自己的 id / title / durationMillis；yt-dlp 的 acfun.py 用
//    https://www.acfun.cn/v/ac{acid}_{n} 取对应分 P 的 ksPlayJson。这里按同样做法实现，并用
//    currentVideoInfo.id == VideoPage.key 校验分 P 是否对得上。
//    实测情况：yt-dlp 测试用例 ac35468952_2 现在 404（视频已删）；单集页面 ac35457073_1 与主页面同
//    currentVideoId，ac35457073_2 页面有 videoInfo 但没有 currentVideoId（无效分 P）；
//    用搜索接口抽检 120 个视频（关键词 合集/第2集/P2/第二话/EP02/分集）全部只有 1 集，没找到真实多 P 样本。
// 7. 番剧页 /bangumi/aa… 走的是 window.bangumiData，本次不做，matches 也不接，交给通用解析器。
// 8. AcFun 没有数字 qn，这里自定义稳定编号：按 height 分档（2160→216、1440→144、1080→108、720→72、
//    540→54、480→48、360→36、其它→24），帧率 >= 50 再 +5，HEVC 档整体 +1000。
//    注意竖屏视频的 height 是长边：样例 ac35457073 是 1080x1920，所以实测 qn 是
//    1080P60=149、1080P=144、720P60=113、720P=108、540P=72、360P=54。
//    quality=0 时默认选最高 H264 档，避免默认给到 H265 预览不了。
object AcfunExtractor : Extractor {

    override val platform = Platform.ACFUN

    private const val REFERER = "https://www.acfun.cn/"
    private const val PAGE = "https://www.acfun.cn/v/ac"
    private const val MARK = "window.videoInfo"

    private val PC_REGEX = Regex("""acfun\.cn/v/ac(\d+)(?:_(\d+))?""", RegexOption.IGNORE_CASE)
    private val MOBILE_REGEX = Regex("""acfun\.cn/v/\?ac=(\d+)""", RegexOption.IGNORE_CASE)

    private data class AcRep(
        val qn: Int,
        val label: String,
        val hevc: Boolean,
        val url: String,
        val backups: List<String>,
        val bitrate: Long
    )

    override fun matches(text: String): Boolean {
        val url = ExtractHttp.firstUrl(text) ?: return false
        if (!ExtractHttp.hostMatches(url, "acfun.cn")) return false
        return PC_REGEX.containsMatchIn(url) || MOBILE_REGEX.containsMatchIn(url)
    }

    override suspend fun resolve(text: String): SourceRef {
        var url = ExtractHttp.firstUrl(text) ?: throw ExtractException("没能从这段文字里找到链接")
        if (!ExtractHttp.hostMatches(url, "acfun.cn")) {
            url = runCatching { ExtractHttp.expand(url, ExtractHttp.headers()) }.getOrDefault(url)
        }
        if (!ExtractHttp.hostMatches(url, "acfun.cn")) {
            throw ExtractException("这不是 AcFun 的视频链接，请粘贴 www.acfun.cn/v/ac 开头的视频页")
        }
        if (url.contains("/bangumi/")) {
            throw ExtractException("暂不支持 AcFun 番剧（bangumi）页面，请粘贴普通视频页")
        }
        val m = PC_REGEX.find(url) ?: MOBILE_REGEX.find(url)
            ?: throw ExtractException("没能从这个链接里找到 AcFun 视频编号（需要 /v/ac 数字 或 ?ac=数字）")
        val acid = m.groupValues[1]
        val part = m.groupValues.getOrNull(2)?.toIntOrNull() ?: 1
        val vi = loadVideoInfo(acid, 1, "")
        val parts = vi.arr("videoList").size
        if (part > 1 && parts <= 1) {
            throw ExtractException("这个 AcFun 视频只有一集，没有第 " + part + " 集")
        }
        val canonical = PAGE + acid + if (part > 1) "_" + part else ""
        return SourceRef(Platform.ACFUN, acid, part, text, canonical)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val vi = loadVideoInfo(ref.id, 1, "")
        val cur = vi.obj("currentVideoInfo")
        val title = vi.str("title").ifBlank { cur?.str("title").orEmpty() }.ifBlank { "AcFun 视频" }
        val cover = fixUrl(vi.str("coverUrl").ifBlank { cur?.str("coverUrl").orEmpty() })
        val duration = (vi.long("durationMillis") / 1000L).toInt()
        val owner = vi.obj("user")?.str("name")?.ifBlank { "AcFun 用户" } ?: "AcFun 用户"
        val list = vi.arr("videoList").mapNotNull { it as? JsonObject }
        val pages = if (list.size > 1) {
            list.mapIndexed { i, o ->
                VideoPage(
                    cid = o.str("id").toLongOrNull() ?: 0L,
                    page = i + 1,
                    part = o.str("title").ifBlank { "P" + (i + 1) },
                    durationSec = (o.long("durationMillis") / 1000L).toInt(),
                    key = o.str("id")
                )
            }
        } else {
            val id = cur?.str("id").orEmpty()
            listOf(VideoPage(id.toLongOrNull() ?: 0L, 1, "正片", duration, key = id))
        }
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = title,
            coverUrl = cover,
            durationSec = duration,
            ownerName = owner,
            pages = pages,
            platform = Platform.ACFUN,
            sourceId = ref.id,
            sourceUrl = ref.url,
            headers = ExtractHttp.headers(referer = REFERER)
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val partNo = if (page.page > 1) page.page else 1
        val vi = loadVideoInfo(ref.id, partNo, page.key)
        val cur = vi.obj("currentVideoInfo")
            ?: throw ExtractException("AcFun 页面里没有播放信息，可能该视频已下架")
        val h264 = repsOf(cur.str("ksPlayJson"), false)
        val hevc = repsOf(cur.str("ksPlayJsonHevc"), true)
        // 先按流地址（去掉签名参数）去重：H265 清单里偶尔会重复给出与 H264 完全相同的地址，
        // 这时保留先出现的 H264，避免把同一路流错标成 H265
        val merged = (h264 + hevc).distinctBy { it.url.substringBefore("?") }
        val all = merged.distinctBy { it.qn }
        if (all.isEmpty()) {
            throw ExtractException("AcFun 没有返回可用的播放地址（该视频可能已下架，或需要登录）")
        }
        val headers = ExtractHttp.headers(referer = REFERER)
        val ordered = if (quality != 0) {
            all.sortedWith(
                compareBy<AcRep> { if (it.qn == quality) 0 else 1 }
                    .thenBy { if (it.hevc) 1 else 0 }
                    .thenByDescending { it.qn }
            )
        } else {
            all.sortedWith(compareBy<AcRep> { if (it.hevc) 1 else 0 }.thenByDescending { it.qn })
        }
        val pick = ordered.firstOrNull { playlistOk(it, headers) }
            ?: throw ExtractException("AcFun 返回的播放地址不可用，请稍后重试")
        val options = all.map { QualityOption(it.qn, it.label) }
        val streams = all.map { r ->
            MediaStream(
                qualityId = r.qn,
                label = r.label,
                codecId = if (r.hevc) 12 else 7,
                directUrl = r.url,
                directBackupUrls = r.backups,
                videoBandwidth = r.bitrate,
                container = "m3u8",
                headers = headers
            )
        }
        return PlayResult(pick.qn, options, streams)
    }

    // 抓视频页并取出 window.videoInfo。partNo > 1 时走 ac{acid}_{n}，并用 expectId 校验分 P。
    private suspend fun loadVideoInfo(acid: String, partNo: Int, expectId: String): JsonObject {
        val suffix = if (partNo > 1) "_" + partNo else ""
        val html = runCatching { ExtractHttp.getText(PAGE + acid + suffix, ExtractHttp.headers(referer = REFERER)) }
            .getOrElse { throw ExtractException("AcFun 页面加载失败，请稍后重试") }
        val vi = extractVideoInfo(html)
            ?: throw ExtractException("没能从 AcFun 页面里找到视频信息（该视频可能已下架，或链接有误）")
        val cur = vi.obj("currentVideoInfo")
        if (cur == null || cur.str("ksPlayJson").isBlank()) {
            throw ExtractException("AcFun 页面里没有播放信息（该视频可能已下架，或需要登录）")
        }
        if (partNo > 1 && expectId.isNotBlank() && cur.str("id").isNotBlank() && cur.str("id") != expectId) {
            throw ExtractException("AcFun 第 " + partNo + " 集的播放信息对不上，请重新解析这个视频")
        }
        return vi
    }

    // window.videoInfo = {…}：取第一个出现的位置，做字符串感知的花括号配对。
    private fun extractVideoInfo(html: String): JsonObject? {
        val mark = html.indexOf(MARK)
        if (mark < 0) return null
        val eq = html.indexOf('=', mark + MARK.length)
        if (eq < 0) return null
        var start = eq + 1
        while (start < html.length && html[start].isWhitespace()) start++
        if (start >= html.length || html[start] != '{') return null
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
                        if (depth == 0) {
                            val raw = html.substring(start, i + 1)
                            return runCatching { ExtractHttp.parseObject(raw) }.getOrNull()
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    private fun repsOf(playJson: String, hevc: Boolean): List<AcRep> {
        if (playJson.isBlank()) return emptyList()
        val root = runCatching { ExtractHttp.parseObject(playJson) }.getOrNull() ?: return emptyList()
        for (set in root.arr("adaptationSet")) {
            val setObj = set as? JsonObject ?: continue
            val out = setObj.arr("representation").mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val url = o.str("url")
                if (!url.startsWith("http")) return@mapNotNull null
                val backups = o.arr("backupUrl").map { it.strOrEmpty() }.filter { it.startsWith("http") }
                val height = o.int("height")
                val fps = o.str("frameRate").toDoubleOrNull() ?: 0.0
                val base = o.str("qualityLabel").ifBlank { o.str("qualityType") }.ifBlank { height.toString() + "P" }
                AcRep(
                    qn = qnOf(height, fps, hevc),
                    label = base + if (hevc) " H265" else "",
                    hevc = hevc,
                    url = url,
                    backups = backups,
                    bitrate = o.long("avgBitrate")
                )
            }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    private fun qnOf(height: Int, fps: Double, hevc: Boolean): Int {
        val base = when {
            height >= 2160 -> 216
            height >= 1440 -> 144
            height >= 1080 -> 108
            height >= 720 -> 72
            height >= 540 -> 54
            height >= 480 -> 48
            height >= 360 -> 36
            else -> 24
        }
        val hi = if (fps >= 50.0) 5 else 0
        return base + hi + if (hevc) 1000 else 0
    }

    // 直链是限时签名，下载前先确认播放列表真的能取到（主地址失败就换 backupUrl）。
    private suspend fun playlistOk(rep: AcRep, headers: Map<String, String>): Boolean {
        for (u in listOf(rep.url) + rep.backups) {
            val text = runCatching { ExtractHttp.getText(u, headers) }.getOrNull() ?: continue
            if (text.contains("#EXTM3U")) return true
            if (text.lineSequence().any { it.isNotBlank() && !it.startsWith("#") }) return true
        }
        return false
    }

    private fun fixUrl(u: String): String = when {
        u.isBlank() -> ""
        u.startsWith("//") -> "https:" + u
        u.startsWith("http") -> u
        else -> "https://" + u
    }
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
