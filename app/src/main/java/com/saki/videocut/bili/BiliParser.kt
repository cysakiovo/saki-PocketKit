package com.saki.videocut.bili

import androidx.annotation.StringRes
import com.saki.videocut.R

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoStats
import com.saki.videocut.model.VideoPage

/** 纯函数解析层，不联网。 */
object BiliParser {

    private val BV_REGEX = Regex("(?<![0-9A-Za-z])[Bb][Vv]([0-9A-Za-z]{10})(?![0-9A-Za-z])")
    private val AV_REGEX = Regex("(?<![0-9A-Za-z])[Aa][Vv](\\d{1,20})(?![0-9A-Za-z])")
    private val PAGE_REGEX = Regex("[?&]p=(\\d{1,4})(?![0-9])")
    private val SHORT_LINK_REGEX =
        Regex("(?:https?://)?(?:[\\w-]+\\.)*(?:b23\\.tv|bili2233\\.cn)/[^\\s\"'<>]*", RegexOption.IGNORE_CASE)
    private val URL_REGEX = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
    private val BARE_LINK_REGEX =
        Regex("(?:[\\w-]+\\.)*(?:bilibili\\.com|b23\\.tv|bili2233\\.cn)/[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
    private const val TRAILING_CHARS = "。，、！？；：,.!?)]}）】」』\"'>…~"

    private val AAC_AUDIO_PRIORITY = listOf(30280, 30232, 30216)
    private val SKIPPED_AUDIO_IDS = setOf(30250, 30251)

    /**
     * 从用户粘贴的任意文本里抽 bvid / aid。
     * b23.tv / bili2233.cn 短链需要跟随重定向才能解析，这里一律返回 null（交由 BiliApi.resolve 处理）。
     */
    fun parseInput(input: String): ParsedRef? {
        val text = input.trim()
        if (text.isEmpty()) return null
        val scan = SHORT_LINK_REGEX.replace(text, " ")
        val page = PAGE_REGEX.find(scan)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 } ?: 1
        val bv = BV_REGEX.find(scan)
        if (bv != null) {
            return ParsedRef(bvid = "BV" + bv.groupValues[1], aid = null, page = page, rawInput = input)
        }
        val av = AV_REGEX.find(scan)
        if (av != null) {
            val aid = av.groupValues[1].toLongOrNull()
            if (aid != null && aid > 0) {
                return ParsedRef(bvid = null, aid = aid, page = page, rawInput = input)
            }
        }
        return null
    }

    /** 抽出输入里的第一条链接（带 scheme 或裸域名），没有则返回 null。 */
    internal fun extractLink(input: String): String? {
        val text = input.trim()
        URL_REGEX.find(text)?.let { return trimPunctuation(it.value) }
        BARE_LINK_REGEX.find(text)?.let { return "https://" + trimPunctuation(it.value) }
        return null
    }

    private fun trimPunctuation(url: String): String {
        var end = url.length
        while (end > 0 && TRAILING_CHARS.indexOf(url[end - 1]) >= 0) end--
        return url.substring(0, end)
    }

    fun parseView(json: String): VideoInfo {
        val root = parseRoot(json)
        val code = root.int("code") ?: 0
        if (code != 0) throw BiliException(root.str("message") ?: "接口返回错误 code=$code", code)
        val data = root.field("data")?.asObjectOrNull()
            ?: throw BiliException("视频详情响应缺少 data 字段", code)
        val bvid = data.str("bvid").orEmpty()
        val aid = data.num("aid") ?: 0L
        val title = data.str("title").orEmpty()
        val cover = data.str("pic").orEmpty()
        val duration = data.int("duration") ?: 0
        val owner = data.field("owner")?.asObjectOrNull()?.str("name").orEmpty()
        var pages = data.arr("pages").mapNotNull { page ->
            val cid = page.num("cid") ?: return@mapNotNull null
            VideoPage(
                cid = cid,
                page = page.int("page") ?: 1,
                part = page.str("part").orEmpty(),
                durationSec = page.int("duration") ?: duration
            )
        }
        if (pages.isEmpty()) {
            val cid = data.num("cid")
            if (cid != null) {
                pages = listOf(VideoPage(cid = cid, page = 1, part = title, durationSec = duration))
            }
        }
        val stat = data.field("stat")?.asObjectOrNull()
        val stats = VideoStats(
            views = stat?.num("view") ?: 0L,
            danmaku = stat?.num("danmaku") ?: 0L,
            likes = stat?.num("like") ?: 0L,
            coins = stat?.num("coin") ?: 0L,
            favorites = stat?.num("favorite") ?: 0L,
            replies = stat?.num("reply") ?: 0L,
            shares = stat?.num("share") ?: 0L
        )
        return VideoInfo(
            bvid = bvid,
            aid = aid,
            title = title,
            coverUrl = cover,
            durationSec = duration,
            ownerName = owner,
            pages = pages,
            desc = data.str("desc").orEmpty(),
            pubTime = data.num("pubdate") ?: 0L,
            stats = stats
        )
    }

    /** x/player/pagelist 的 data 是数组。 */
    internal fun parsePageList(json: String): List<VideoPage> {
        val root = parseRoot(json)
        val code = root.int("code") ?: 0
        if (code != 0) throw BiliException(root.str("message") ?: "分P列表接口错误 code=$code", code)
        val data = root.field("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return data.mapNotNull { element ->
            val obj = element.asObjectOrNull() ?: return@mapNotNull null
            val cid = obj.num("cid") ?: return@mapNotNull null
            VideoPage(
                cid = cid,
                page = obj.int("page") ?: 1,
                part = obj.str("part").orEmpty(),
                durationSec = obj.int("duration") ?: 0
            )
        }
    }

    fun parsePlay(json: String): PlayResult {
        val root = parseRoot(json)
        val code = root.int("code") ?: 0
        if (code != 0) throw BiliException(root.str("message") ?: "接口返回错误 code=$code", code)
        val data = root.field("data")?.asObjectOrNull()
            ?: throw BiliException("播放地址响应缺少 data 字段", code)
        val currentQuality = data.int("quality") ?: 0
        val dash = data.field("dash")?.asObjectOrNull()
        var streams = if (dash != null) parseDash(dash) else emptyList()
        if (streams.isEmpty()) streams = parseDurl(data)
        val available = streams.map { it.qualityId }.toSet()
        return PlayResult(
            currentQuality = currentQuality,
            qualityOptions = buildQualityOptions(data, available),
            streams = streams.sortedByDescending { it.qualityId }
        )
    }

    fun qualityLabel(qn: Int): String = when (qn) {
        6 -> "240P 极速"
        16 -> "360P 流畅"
        32 -> "480P 清晰"
        64 -> "720P 高清"
        80 -> "1080P 高清"
        112 -> "1080P+ 高码率"
        116 -> "1080P60"
        120 -> "4K"
        125 -> "HDR 真彩"
        126 -> "杜比视界"
        127 -> "8K 超高清"
        else -> "未知清晰度 qn=$qn"
    }

    /** 与 [qualityLabel] 一一对应的字符串资源 id，供 UI 层按当前语言展示清晰度名。 */
    @StringRes
    fun qualityLabelRes(qn: Int): Int = when (qn) {
        6 -> R.string.vm_quality_240p
        16 -> R.string.vm_quality_360p
        32 -> R.string.vm_quality_480p
        64 -> R.string.vm_quality_720p
        80 -> R.string.vm_quality_1080p
        112 -> R.string.vm_quality_1080p_plus
        116 -> R.string.vm_quality_1080p60
        120 -> R.string.vm_quality_4k
        125 -> R.string.vm_quality_hdr
        126 -> R.string.vm_quality_dolby
        127 -> R.string.vm_quality_8k
        else -> R.string.vm_quality_unknown
    }

    private fun parseDash(dash: JsonObject): List<MediaStream> {
        val videoByQn = LinkedHashMap<Int, JsonObject>()
        for (video in dash.arr("video")) {
            val qn = video.int("id") ?: continue
            if (video.str("baseUrl", "base_url") == null) continue
            val current = videoByQn[qn]
            if (current == null || codecRank(video.int("codecid") ?: 0) < codecRank(current.int("codecid") ?: 0)) {
                videoByQn[qn] = video
            }
        }
        if (videoByQn.isEmpty()) return emptyList()
        val audio = pickAudio(dash.arr("audio"))
        return videoByQn.map { (qn, video) ->
            MediaStream(
                qualityId = qn,
                label = qualityLabel(qn),
                codecId = video.int("codecid") ?: 7,
                videoUrl = video.str("baseUrl", "base_url"),
                videoBackupUrls = video.strList("backupUrl", "backup_url"),
                audioUrl = audio?.str("baseUrl", "base_url"),
                audioBackupUrls = audio?.strList("backupUrl", "backup_url") ?: emptyList(),
                audioId = audio?.int("id") ?: 0,
                videoBandwidth = video.num("bandwidth") ?: 0L,
                audioBandwidth = audio?.num("bandwidth") ?: 0L
            )
        }
    }

    private fun codecRank(codecId: Int): Int = when (codecId) {
        7 -> 0   // AVC，兼容性最好
        12 -> 1  // HEVC
        13 -> 2  // AV1
        else -> 3
    }

    private fun pickAudio(audios: List<JsonObject>): JsonObject? {
        val usable = audios.filter { it.str("baseUrl", "base_url") != null }
        for (id in AAC_AUDIO_PRIORITY) {
            val hit = usable.firstOrNull { it.int("id") == id }
            if (hit != null) return hit
        }
        return usable.firstOrNull { (it.int("id") ?: 0) !in SKIPPED_AUDIO_IDS }
    }

    private fun parseDurl(data: JsonObject): List<MediaStream> {
        val first = data.arr("durl").firstOrNull() ?: return emptyList()
        val url = first.str("url", "baseUrl", "base_url") ?: return emptyList()
        val qn = data.int("quality") ?: 0
        return listOf(
            MediaStream(
                qualityId = qn,
                label = qualityLabel(qn),
                codecId = data.int("video_codecid") ?: 7,
                directUrl = url,
                directBackupUrls = first.strList("backup_url", "backupUrl"),
                sizeBytes = first.num("size") ?: 0L
            )
        )
    }

    private fun buildQualityOptions(data: JsonObject, available: Set<Int>): List<QualityOption> {
        val acceptQuality = data.field("accept_quality")?.takeIf { it.isJsonArray }?.asJsonArray
        val acceptDescription = data.field("accept_description")?.takeIf { it.isJsonArray }?.asJsonArray
        if (acceptQuality != null && acceptQuality.size() > 0) {
            val options = ArrayList<QualityOption>()
            for (i in 0 until acceptQuality.size()) {
                val qn = acceptQuality.get(i).asStringOrNull()?.trim()?.toIntOrNull() ?: continue
                val description = acceptDescription?.get(i)?.asStringOrNull()?.takeIf { it.isNotEmpty() }
                options.add(
                    QualityOption(
                        qn = qn,
                        label = description ?: qualityLabel(qn),
                        needLogin = qn !in available
                    )
                )
            }
            if (options.isNotEmpty()) return options.sortedByDescending { it.qn }
        }
        return available.sortedDescending().map { QualityOption(qn = it, label = qualityLabel(it), needLogin = false) }
    }
}

private fun parseRoot(json: String): JsonObject {
    val element = try {
        JsonParser.parseString(json)
    } catch (e: Exception) {
        throw BiliException("响应不是合法 JSON：" + e.message)
    }
    return element.asObjectOrNull() ?: throw BiliException("响应不是 JSON 对象")
}

private fun JsonElement?.asObjectOrNull(): JsonObject? =
    if (this != null && this.isJsonObject) this.asJsonObject else null

private fun JsonElement?.asStringOrNull(): String? =
    if (this != null && this.isJsonPrimitive) this.asString else null

private fun JsonObject.field(vararg names: String): JsonElement? {
    for (name in names) {
        val element = get(name)
        if (element != null && !element.isJsonNull) return element
    }
    return null
}

private fun JsonObject.str(vararg names: String): String? =
    field(*names)?.asStringOrNull()?.takeIf { it.isNotEmpty() }

private fun JsonObject.num(vararg names: String): Long? =
    field(*names)?.asStringOrNull()?.trim()?.toLongOrNull()

private fun JsonObject.int(vararg names: String): Int? = num(*names)?.toInt()

private fun JsonObject.arr(vararg names: String): List<JsonObject> {
    val element = field(*names) ?: return emptyList()
    if (!element.isJsonArray) return emptyList()
    return element.asJsonArray.mapNotNull { it.asObjectOrNull() }
}

private fun JsonObject.strList(vararg names: String): List<String> {
    val element = field(*names) ?: return emptyList()
    return if (element.isJsonArray) {
        element.asJsonArray.mapNotNull { it.asStringOrNull()?.takeIf { s -> s.isNotEmpty() } }
    } else {
        listOfNotNull(element.asStringOrNull()?.takeIf { s -> s.isNotEmpty() })
    }
}
