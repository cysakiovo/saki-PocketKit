// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveCapability
import com.saki.videocut.live.LiveCard
import com.saki.videocut.live.LiveErrorCode
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LivePage
import com.saki.videocut.live.LivePlatform
import com.saki.videocut.live.LiveQuality
import com.saki.videocut.live.LiveRoom
import com.saki.videocut.live.LiveSession
import com.saki.videocut.live.LiveStream
import com.saki.videocut.live.fieldArr
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI

/**
 * 网易 CC 直播（cc.163.com/<ccid>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/cc/cc_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口（参考 `_loadRoomDetail`）：
 * 1. GET https://api.cc.163.com/v1/activitylives/anchor/lives?anchor_ccid=<id> → channel_id
 * 2. GET https://cc.163.com/live/channel/?channelids=<channel_id>&anchor_ccid=<id> → data[0]
 * 播放地址来自 data[0].quickplay（直播）或 data[0].stream_list；CDN_FMT/cdn 里是
 * m3u8 前的查询串或完整 URL，按参考的拼接规则还原，不编造地址。
 * 分区目录（久游/大神游戏注册表）未移植，因此不声明 AREA。
 */
object NeteaseCcLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_NETEASECC

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val HOME_URL = "https://cc.163.com"
    private const val API_ANCHOR_LIVES = "https://api.cc.163.com/v1/activitylives/anchor/lives"
    private const val API_CHANNEL = "$HOME_URL/live/channel/"
    private const val API_RECOMMEND = "$HOME_URL/api/category/live/"
    private const val API_SEARCH = "$HOME_URL/search/anchor"

    private const val PAGE_SIZE = 30

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"

    private val ROOM_ID_RE = Regex("^[1-9][0-9]{0,31}$")

    /** 参考 getPlayQualites 里的 reflect 表。 */
    private val REFLECT: Map<String, String> = mapOf(
        "blueray" to "原画",
        "original" to "原画",
        "high" to "高清",
        "medium" to "标准",
        "standard" to "标准",
        "low" to "低清",
        "ultra" to "蓝光"
    )

    private val PREFERRED_LINES: Set<String> = setOf("hs", "ks", "ali", "fws", "wy")

    private data class CcQuality(
        val key: String,
        val label: String,
        val sort: Int,
        val urls: List<String>
    )

    private data class CcDetail(
        val room: LiveRoom,
        val qualities: List<CcQuality>
    )

    /* ------------------------------------------------------------ 地址识别 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "cc.163.com")

    fun roomUrl(roomId: String): String = "$HOME_URL/$roomId"

    fun roomIdFromUrl(url: String): String? =
        LiveHttp.pathId(LiveHttp.asUrl(url))?.takeIf { ROOM_ID_RE.matches(it) }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return loadDetail(roomId, url).room
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = loadDetail(roomId, url)
        val streams = flatten(detail.qualities, LiveQuality.ALL)
        val note = when {
            streams.isNotEmpty() -> null
            !detail.room.isLiving -> LiveErrorCode.OFFLINE
            else -> LiveErrorCode.EMPTY
        }
        return LiveSession(detail.room, streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(id = it, label = it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = room.roomId.trim().takeIf { ROOM_ID_RE.matches(it) }
            ?: roomIdFromUrl(room.sourceUrl)
            ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = loadDetail(roomId, room.sourceUrl)
        return flatten(detail.qualities, quality)
    }

    private suspend fun loadDetail(roomId: String, sourceUrl: String): CcDetail {
        val headers = apiHeaders()
        val anchorRoot = LiveHttp.json(
            "$API_ANCHOR_LIVES?anchor_ccid=${encodeUrl(roomId)}",
            headers
        )
        val anchor = anchorRoot.fieldObj("data")?.fieldObj(roomId)
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val channelId = anchor.fieldStr("channel_id").trim()
        if (channelId.isEmpty()) throw LiveException(LiveErrorCode.ROOM_MISSING)

        val realRoot = LiveHttp.json(
            "$API_CHANNEL?channelids=${encodeUrl(channelId)}&anchor_ccid=${encodeUrl(roomId)}",
            headers
        )
        val list = realRoot.fieldArr("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val info = list.objAt(0) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)

        val audience = parseAudience(info)
        val nativeMetric = audience.first.ifEmpty { audience.second }
        val live = info.fieldStr("status").trim().toIntOrNull() == 1
        val quickplay = info.get("quickplay")
        val rawData: JsonElement? = if (quickplay != null && !quickplay.isJsonNull) {
            quickplay
        } else {
            info.get("stream_list")
        }
        val link = info.fieldStr("m3u8").trim()
        val qualities = parseQualities(rawData, link)
        val room = LiveRoom(
            platform = key,
            roomId = info.fieldStr("ccid").trim().ifEmpty { roomId },
            title = info.fieldStr("title"),
            anchor = info.fieldStr("nickname"),
            sourceUrl = sourceUrl,
            coverUrl = secureUrl(info.fieldStr("cover")),
            avatarUrl = secureUrl(info.fieldStr("purl")),
            area = info.fieldStr("gamename").ifBlank { null },
            online = parseAudienceCount(nativeMetric),
            isLiving = live,
            nativeQualities = qualities.map { it.label }.distinct()
        )
        return CcDetail(room, qualities)
    }

    /* ------------------------------------------------------------ CC 清晰度解析 */

    /**
     * 参考 getPlayQualites：
     * - 直播 quickplay 形状：{qualityKey: {CDN_FMT: {line: 查询串或完整URL}, vbr}}；
     *   此时 `link`（m3u8）是基址，查询串按 `_resolveLiveCdnUrl` 拼到基址后。
     * - 点播/录制 stream_list 形状（有 resolution 包裹）：直接取 cdn 里的完整 URL。
     */
    private fun parseQualities(rawData: JsonElement?, link: String): List<CcQuality> {
        if (rawData == null || rawData.isJsonNull || !rawData.isJsonObject) return emptyList()
        val rawObj = rawData.asJsonObject
        val resolution = rawObj.get("resolution")
        val isLiveStream = resolution == null || resolution.isJsonNull
        val qualityObj = if (isLiveStream) {
            rawObj
        } else {
            resolution?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyList()
        }
        val out = ArrayList<CcQuality>()
        for ((key, value) in qualityObj.entrySet()) {
            if (value == null || !value.isJsonObject) continue
            val valueObj = value.asJsonObject
            val cdn = if (isLiveStream) valueObj.fieldObj("CDN_FMT") else valueObj.fieldObj("cdn")
            if (cdn == null) continue
            val preferred = ArrayList<String>()
            val others = ArrayList<String>()
            for ((line, lineValue) in cdn.entrySet()) {
                val lineValueText = primitiveText(lineValue)
                val url = if (isLiveStream && link.isNotEmpty()) {
                    resolveLiveCdnUrl(link, lineValueText)
                } else {
                    normalizeDirectUrl(lineValueText)
                }
                if (!isHttpUrl(url)) continue
                val target = if (line.lowercase() in PREFERRED_LINES) preferred else others
                if (!target.contains(url)) target.add(url)
            }
            val lines = preferred + others
            if (lines.isEmpty()) continue
            val bitrateKbps = optInt(valueObj, "vbr") ?: 0
            out.add(
                CcQuality(
                    key = key,
                    label = ccLabel(key),
                    sort = qualitySort(key, bitrateKbps),
                    urls = lines
                )
            )
        }
        out.sortWith(compareByDescending<CcQuality> { it.sort })
        return out
    }

    private fun resolveLiveCdnUrl(baseUrl: String, lineValue: String): String {
        val value = lineValue.trim()
        if (value.startsWith("//")) return "https:$value"
        val scheme = schemeOf(value)
        if (scheme != null) return if (scheme == "http" || scheme == "https") value else ""
        if (value.isEmpty()) return baseUrl
        val suffix = value.replace(Regex("^[?&]+"), "")
        val separator = if (baseUrl.contains('?')) "&" else "?"
        return baseUrl + separator + suffix
    }

    private fun normalizeDirectUrl(lineValue: String): String {
        val value = lineValue.trim()
        return if (value.startsWith("//")) "https:$value" else value
    }

    /** 参考 `_qualitySort`：已知档位按档位名排序，未知档位按 vbr 排。 */
    private fun qualitySort(rawKey: String, bitrateKbps: Int): Int {
        val token = rawKey.lowercase().replace(Regex("[^a-z0-9]+"), "")
        val rank = when (token) {
            "blueray", "original", "origin", "source" -> 6
            "ultra" -> 5
            "high", "hd" -> 4
            "medium", "standard", "sd" -> 3
            "low", "ld" -> 2
            else -> 0
        }
        return if (rank == 0) bitrateKbps else rank * 1000000 + bitrateKbps.coerceIn(0, 999999)
    }

    /** 参考 reflect 表 + LiveQualityLabel 的 cc 通用映射。 */
    private fun ccLabel(key: String): String {
        REFLECT[key]?.let { return it }
        val token = key.lowercase().replace(Regex("[^a-z0-9]+"), "")
        return when (token) {
            "original", "origin", "origion", "source" -> "原画"
            "blue", "bluray", "blueray" -> "蓝光"
            "uhd", "super", "superhd", "fullhd", "fhd" -> "超清"
            "hd", "high" -> "高清"
            "sd", "standard", "medium" -> "标清"
            "low", "ld", "smooth", "fluent" -> "流畅"
            "auto" -> "自动"
            "default" -> "默认"
            else -> key
        }
    }

    private fun flatten(qualities: List<CcQuality>, quality: LiveQuality): List<LiveStream> {
        val selected = if (quality.isAll) {
            qualities
        } else {
            qualities.filter {
                it.label == quality.label || it.label == quality.id || it.key == quality.id
            }
        }
        val out = ArrayList<LiveStream>()
        val seen = HashSet<String>()
        for (entry in selected) {
            for (url in entry.urls) {
                if (!seen.add(url)) continue
                out.add(
                    LiveStream(
                        url = url,
                        mimeType = streamMime(url),
                        quality = entry.label,
                        headers = playHeaders()
                    )
                )
            }
        }
        return out
    }

    private fun streamMime(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').lowercase()
        return if (clean.endsWith(".flv")) LiveHttp.FLV_MIME else LiveHttp.HLS_MIME
    }

    private fun playHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "$HOME_URL/", ua = UA)

    /* ------------------------------------------------------------ 推荐 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val start = (safePage - 1) * PAGE_SIZE
        val url = "$API_RECOMMEND?format=json&start=$start&size=$PAGE_SIZE"
        val root = LiveHttp.json(url, apiHeaders())
        val list = root.fieldArr("lives") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val cuteid = item.fieldStr("cuteid").trim()
            if (cuteid.isEmpty() || cuteid == "null") continue
            val nick = item.fieldStr("nickname")
            val audience = parseAudience(item)
            val metric = audience.first.ifEmpty { audience.second }
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = cuteid,
                    title = item.fieldStr("title").ifBlank { nick },
                    anchor = nick,
                    sourceUrl = roomUrl(cuteid),
                    coverUrl = secureUrl(item.fieldStr("cover")),
                    avatarUrl = secureUrl(item.fieldStr("purl")),
                    area = item.fieldStr("gamename").ifBlank { item.fieldStr("game_name") }.ifBlank { null },
                    online = parseAudienceCount(metric)
                )
            )
        }
        return LivePage(cards.distinctBy { it.roomId }, list.size() >= PAGE_SIZE)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = "$API_SEARCH?query=${encodeUrl(keyword)}&size=$PAGE_SIZE&page=$safePage"
        val root = LiveHttp.json(url, apiHeaders())
        val list = root.fieldObj("webcc_anchor")?.fieldArr("result")
            ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val cuteid = item.fieldStr("cuteid").trim()
            if (cuteid.isEmpty() || cuteid == "null") continue
            val nick = item.fieldStr("nickname")
            val portrait = secureUrl(item.fieldStr("portrait"))
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = cuteid,
                    title = item.fieldStr("title").ifBlank { nick },
                    anchor = nick,
                    sourceUrl = roomUrl(cuteid),
                    coverUrl = portrait,
                    avatarUrl = portrait,
                    area = item.fieldStr("gamename").ifBlank { item.fieldStr("game_name") }.ifBlank { null }
                )
            )
        }
        return LivePage(cards.distinctBy { it.roomId }, list.size() >= PAGE_SIZE)
    }

    /* ------------------------------------------------------------ 工具 */

    private fun apiHeaders(): Map<String, String> = ExtractHttp.headers(ua = UA)

    /**
     * 参考 parseRoomAudience：webcc_visitor/hot_score/visitor/total_visitor 是热度，
     * vision_visitor/online_num 是当前在线人数；两者不混为一个字段。
     */
    private fun parseAudience(room: JsonObject): Pair<String, String> {
        val popularity = firstAudienceValue(
            listOf(
                room.get("webcc_visitor"),
                room.get("hot_score"),
                room.get("visitor"),
                room.get("total_visitor")
            )
        )
        val online = firstAudienceValue(
            listOf(room.get("vision_visitor"), room.get("online_num"))
        )
        return popularity to online
    }

    private fun firstAudienceValue(values: List<JsonElement?>): String {
        for (element in values) {
            if (element == null || element.isJsonNull || !element.isJsonPrimitive) continue
            val text = runCatching { element.asString }.getOrDefault("").trim()
            if (text.isNotEmpty() && text != "null" && text.any { it.isDigit() }) return text
        }
        return ""
    }

    private fun parseAudienceCount(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return text.toLongOrNull() ?: parseCnNumber(text)
    }

    private fun primitiveText(element: JsonElement?): String {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return ""
        return runCatching { element.asString }.getOrDefault("").trim()
    }

    private fun optInt(obj: JsonObject, name: String): Int? {
        val element = obj.get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching {
            val primitive = element.asJsonPrimitive
            if (primitive.isNumber) {
                primitive.asNumber.toInt()
            } else {
                val text = primitive.asString.trim()
                text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
            }
        }.getOrNull()
    }

    private fun schemeOf(value: String): String? {
        val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:").find(value)?.value ?: return null
        return scheme.dropLast(1).lowercase()
    }

    private fun isHttpUrl(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.isAbsolute && !uri.host.isNullOrEmpty()
    }
}
