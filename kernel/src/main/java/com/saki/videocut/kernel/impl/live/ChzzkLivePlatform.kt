// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import kotlinx.coroutines.CancellationException

/**
 * CHZZK（Naver）直播平台。
 *
 * Ported/adapted from pure_live lib/shared/platforms/chzzk/chzzk_api.dart,
 * chzzk_site.dart and chzzk_link.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需登录：
 * - 频道：GET https://api.chzzk.naver.com/service/v1/channels/<32 位 hex channelId>
 * - 直播：GET https://api.chzzk.naver.com/service/v3.1/channels/<channelId>/live-detail
 *   返回 status（OPEN/CLOSE/CLOSED）、livePlaybackJson、krOnlyViewing、adult 等。
 * - 线路：livePlaybackJson.media[] 里 protocol=HLS、mediaId=HLS/LLHLS 的 akamaized.net
 *   播放列表；再读 master m3u8 展开 RESOLUTION/FRAME-RATE 变体作为清晰度。
 * - 广场：GET /service/v1/lives（游标分页）；搜索：GET /service/v1/search/channels。
 *
 * 地区限制（krOnlyViewing）或成人房间可能不返回 playback：loadSession 用
 * REGION_BLOCKED / NEED_LOGIN 标注；媒体 host 只接受 *.akamaized.net，图片只接受
 * *.pstatic.net / *.akamaized.net（与参考实现一致）。
 */
object ChzzkLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_CHZZK

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val API_ORIGIN = "https://api.chzzk.naver.com"
    private const val WEB_ORIGIN = "https://chzzk.naver.com"
    private const val PAGE_SIZE = 30
    private const val SEARCH_PAGE_SIZE = 20
    private const val MAX_PAGE = 20

    private val CHANNEL_ID = Regex("^[a-f0-9]{32}$")

    private val API_HEADERS: Map<String, String> = ExtractHttp.headers(
        referer = "$WEB_ORIGIN/",
        ua = ExtractHttp.BROWSER_UA,
        extra = mapOf(
            "Origin" to WEB_ORIGIN,
            "Accept" to "application/json, text/plain, */*"
        )
    )

    /** 播放列表请求/播放请求共用：参考实现 mediaHeaders = UA + Referer。 */
    private val MEDIA_HEADERS: Map<String, String> = ExtractHttp.headers(
        referer = "$WEB_ORIGIN/",
        ua = ExtractHttp.BROWSER_UA
    )

    private data class ChzzkMedia(val mediaId: String, val url: String)

    private data class Variant(val quality: String, val url: String, val rank: Long)

    private data class RoomState(
        val room: LiveRoom,
        val media: List<ChzzkMedia>,
        val regionRestricted: Boolean,
        val adult: Boolean
    )

    private fun JsonObject?.boolField(name: String): Boolean {
        val element = this?.get(name) ?: return false
        if (element.isJsonNull || !element.isJsonPrimitive) return false
        return runCatching { element.asBoolean }.getOrDefault(false)
    }

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "chzzk.naver.com")

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom = roomState(url).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val state = roomState(url)
        if (!state.room.isLiving) return LiveSession(state.room, emptyList(), LiveErrorCode.OFFLINE)
        val streams = buildStreams(state.media, LiveQuality.ALL)
        val note = when {
            streams.isNotEmpty() -> null
            state.regionRestricted -> LiveErrorCode.REGION_BLOCKED
            state.adult -> LiveErrorCode.NEED_LOGIN
            else -> LiveErrorCode.EMPTY
        }
        return LiveSession(state.room, streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val media = mediaOfRoom(room.roomId) ?: return emptyList()
        return buildStreams(media, LiveQuality.ALL)
            .map { it.quality }
            .distinct()
            .map { LiveQuality(id = it, label = it) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val media = mediaOfRoom(room.roomId) ?: return emptyList()
        return buildStreams(media, quality)
    }

    private suspend fun roomState(url: String): RoomState {
        val channelId = channelIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val channelRoot = api("/service/v1/channels/$channelId")
        val channel = channelRoot.fieldObj("content") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val returnedId = channel.fieldStr("channelId").trim().lowercase()
        if (returnedId.isNotEmpty() && returnedId != channelId) {
            throw LiveException(LiveErrorCode.ROOM_MISSING)
        }
        val channelName = channel.fieldStr("channelName").ifBlank { channelId }
        val channelImage = image(channel.fieldStr("channelImageUrl"))

        val detailRoot = api("/service/v3.1/channels/$channelId/live-detail")
        val content = detailRoot.fieldObj("content")
        if (content == null) {
            return RoomState(
                room = LiveRoom(
                    platform = key,
                    roomId = channelId,
                    title = channelName,
                    anchor = channelName,
                    sourceUrl = roomUrl(channelId),
                    coverUrl = channelImage,
                    isLiving = false
                ),
                media = emptyList(),
                regionRestricted = false,
                adult = false
            )
        }

        val isLive = content.fieldStr("status") == "OPEN"
        val title = content.fieldStr("liveTitle").ifBlank { channelName }
        val cover = image(content.fieldStr("liveImageUrl"))
            ?: image(content.fieldStr("defaultThumbnailImageUrl"))
            ?: channelImage
        val area = content.fieldStr("liveCategoryValue").ifBlank { content.fieldStr("liveCategory") }.ifBlank { null }
        val online = if (content.boolField("cvExposure")) {
            content.fieldLong("concurrentUserCount")?.takeIf { it >= 0 }
        } else {
            null
        }
        val regionRestricted = content.boolField("krOnlyViewing")
        val adult = content.boolField("adult")
        val media = if (isLive) parseMedia(content) else emptyList()
        return RoomState(
            room = LiveRoom(
                platform = key,
                roomId = channelId,
                title = title,
                anchor = channelName,
                sourceUrl = roomUrl(channelId),
                coverUrl = cover,
                area = area,
                online = online,
                isLiving = isLive
            ),
            media = media,
            regionRestricted = regionRestricted,
            adult = adult
        )
    }

    /** 按 channelId 重新取 live-detail 中的媒体列表（离线 / 非 OPEN 返回 null）。 */
    private suspend fun mediaOfRoom(roomId: String): List<ChzzkMedia>? {
        val channelId = roomId.trim().lowercase()
        if (!CHANNEL_ID.matches(channelId)) return null
        val root = api("/service/v3.1/channels/$channelId/live-detail")
        val content = root.fieldObj("content") ?: return null
        if (content.fieldStr("status") != "OPEN") return null
        return parseMedia(content)
    }

    private suspend fun api(
        path: String,
        query: String? = null,
        errorCode: LiveErrorCode = LiveErrorCode.ROOM_MISSING
    ): JsonObject {
        val url = API_ORIGIN + path + if (query.isNullOrBlank()) "" else "?$query"
        val root = LiveHttp.json(url, API_HEADERS)
        if (root.fieldInt("code", -1) != 200) {
            throw LiveException(errorCode, root.fieldInt("code", -1))
        }
        return root
    }

    private fun parseMedia(content: JsonObject): List<ChzzkMedia> {
        val raw = content.fieldStr("livePlaybackJson")
        if (raw.isBlank()) return emptyList()
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return emptyList()
        val array = root.fieldArr("media") ?: return emptyList()
        val result = ArrayList<ChzzkMedia>()
        val seen = HashSet<String>()
        for (i in 0 until array.size()) {
            val item = array.objAt(i) ?: continue
            if (item.fieldStr("protocol") != "HLS") continue
            val mediaId = item.fieldStr("mediaId")
            if (mediaId != "HLS" && mediaId != "LLHLS") continue
            val url = item.fieldStr("path").trim()
            if (!isMediaUrl(url) || !seen.add(url)) continue
            result.add(ChzzkMedia(mediaId = mediaId, url = url))
        }
        return result
    }

    private fun isMediaUrl(raw: String): Boolean {
        if (!raw.startsWith("https://") || raw.length > 16384) return false
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return false
        val host = ExtractHttp.hostOf(raw)
        return host == "akamaized.net" || host.endsWith(".akamaized.net")
    }

    private fun image(raw: String): String? {
        if (raw.isBlank()) return null
        val expanded = raw.replace("{type}", "480")
        val url = secureUrl(expanded) ?: return null
        val host = ExtractHttp.hostOf(url)
        return url.takeIf {
            host == "pstatic.net" || host.endsWith(".pstatic.net") ||
                host == "akamaized.net" || host.endsWith(".akamaized.net")
        }
    }

    private suspend fun buildStreams(media: List<ChzzkMedia>, quality: LiveQuality): List<LiveStream> {
        if (media.isEmpty()) return emptyList()
        val variants = ArrayList<Variant>()
        for (item in media) {
            val parsed = resolveVariants(item.url)
            if (parsed.isNotEmpty()) {
                variants.addAll(parsed)
            } else {
                variants.add(Variant(quality = item.mediaId, url = item.url, rank = 0L))
            }
        }
        val sorted = variants
            .distinctBy { it.url }
            .sortedWith(compareByDescending<Variant> { it.rank }.thenBy { it.quality })
        val streams = sorted.map {
            LiveStream(
                url = it.url,
                mimeType = LiveHttp.HLS_MIME,
                quality = it.quality,
                headers = MEDIA_HEADERS
            )
        }
        if (quality.isAll) return streams
        return streams.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private suspend fun resolveVariants(mediaUrl: String): List<Variant> {
        val text = try {
            ExtractHttp.getText(mediaUrl, MEDIA_HEADERS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return emptyList()
        }
        if (!text.contains("#EXTM3U") || text.length > 512 * 1024) return emptyList()
        return parseMaster(mediaUrl, text)
    }

    /** 解析 master m3u8 的 #EXT-X-STREAM-INF 变体（相对地址基于 master 所在目录）。 */
    private fun parseMaster(masterUrl: String, text: String): List<Variant> {
        val clean = masterUrl.substringBefore('?').substringBefore('#')
        val base = clean.substringBeforeLast('/', "")
        val out = ArrayList<Variant>()
        var attrs: String? = null
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                attrs = line.substringAfter(":")
                continue
            }
            if (line.startsWith("#")) continue
            val current = attrs ?: continue
            attrs = null
            val resolution = attr(current, "RESOLUTION") ?: continue
            val height = resolution.substringAfterLast('x').toIntOrNull() ?: continue
            if (height <= 0) continue
            val bandwidth = attr(current, "BANDWIDTH")?.toLongOrNull() ?: 0L
            val frameRate = attr(current, "FRAME-RATE")?.toDoubleOrNull() ?: 0.0
            val fps = if (frameRate >= 50.0) "60" else ""
            val label = "${height}p$fps · HLS"
            val url = when {
                line.startsWith("https://") -> line
                line.startsWith("http://") -> "https://" + line.removePrefix("http://")
                else -> base + "/" + line.trimStart('/')
            }
            if (!url.startsWith("https://")) continue
            val rank = height.toLong() * 10_000_000L + bandwidth.coerceAtLeast(0L)
            out.add(Variant(quality = label, url = url, rank = rank))
        }
        return out
    }

    private fun attr(attrs: String, name: String): String? =
        Regex("(?:^|,)" + Regex.escape(name) + "=([^,]*)")
            .find(attrs)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.trim('"')

    /* ------------------------------------------------------------ 广场与搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceIn(1, MAX_PAGE)
        var cursorLive: Long? = null
        var cursorViewers: Long? = null
        var rows: List<JsonObject> = emptyList()
        var hasMore = false
        var current = 1
        while (current <= safePage) {
            val query = buildString {
                append("size=").append(if (cursorLive != null) PAGE_SIZE + 1 else PAGE_SIZE)
                if (cursorLive != null && cursorViewers != null) {
                    append("&concurrentUserCount=").append(cursorViewers)
                    append("&liveId=").append(cursorLive)
                }
            }
            val payload = api("/service/v1/lives", query, LiveErrorCode.PLAZA_LOAD_FAILED).fieldObj("content")
                ?: return LivePage(emptyList(), false)
            val data = payload.fieldArr("data") ?: return LivePage(emptyList(), false)
            val items = ArrayList<JsonObject>(data.size())
            for (n in 0 until data.size()) {
                val item = data.objAt(n) ?: continue
                // 服务端游标是包含边界的：续页首条若等于游标 liveId 则去掉。
                if (n == 0 && current > 1 && cursorLive != null) {
                    val liveId = item.get("liveId")?.let { runCatching { it.asLong }.getOrNull() }
                    if (liveId == cursorLive) continue
                }
                items.add(item)
            }
            val next = payload.fieldObj("page")?.fieldObj("next")
            val nextLive = next?.fieldLong("liveId")
            val nextViewers = next?.fieldLong("concurrentUserCount")
            if (current == safePage) {
                rows = items.take(PAGE_SIZE)
                hasMore = nextLive != null && nextViewers != null && rows.isNotEmpty()
                break
            }
            if (nextLive == null || nextViewers == null || items.isEmpty()) {
                return LivePage(emptyList(), false)
            }
            cursorLive = nextLive
            cursorViewers = nextViewers
            current += 1
        }
        val cards = rows.mapNotNull { liveCard(it) }.distinctBy { it.roomId }
        return LivePage(cards, hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceIn(1, MAX_PAGE)
        val query = keyword.trim()
        if (query.isEmpty()) return LivePage(emptyList(), false)
        val term = if (query.length > 100) query.substring(0, 100) else query
        val offset = (safePage - 1) * SEARCH_PAGE_SIZE
        val url = "$API_ORIGIN/service/v1/search/channels?keyword=" + encodeUrl(term) +
            "&offset=$offset&size=$SEARCH_PAGE_SIZE"
        val root = try {
            LiveHttp.json(url, API_HEADERS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw LiveException(LiveErrorCode.SEARCH_GENERIC, cause = e)
        }
        val code = root.fieldInt("code", -1)
        if (code != 200) throw LiveException(LiveErrorCode.SEARCH_GENERIC, code)
        val payload = root.fieldObj("content") ?: return LivePage(emptyList(), false)
        val array = payload.fieldArr("data") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        for (i in 0 until array.size()) {
            val channel = array.objAt(i)?.fieldObj("channel") ?: continue
            val id = channel.fieldStr("channelId").trim().lowercase()
            if (!CHANNEL_ID.matches(id)) continue
            val name = channel.fieldStr("channelName").ifBlank { id }
            val avatar = image(channel.fieldStr("channelImageUrl"))
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = id,
                    title = name,
                    anchor = name,
                    sourceUrl = roomUrl(id),
                    coverUrl = avatar,
                    avatarUrl = avatar
                )
            )
        }
        return LivePage(cards.distinctBy { it.roomId }, cards.size >= SEARCH_PAGE_SIZE)
    }

    private fun liveCard(item: JsonObject): LiveCard? {
        val channel = item.fieldObj("channel") ?: return null
        val id = channel.fieldStr("channelId").trim().lowercase()
        if (!CHANNEL_ID.matches(id)) return null
        val name = channel.fieldStr("channelName").ifBlank { id }
        val title = item.fieldStr("liveTitle").ifBlank { name }
        val cover = image(item.fieldStr("liveImageUrl")) ?: image(item.fieldStr("defaultThumbnailImageUrl"))
        val avatar = image(channel.fieldStr("channelImageUrl"))
        val online = if (item.boolField("cvExposure")) {
            item.fieldLong("concurrentUserCount")?.takeIf { it >= 0 }
        } else {
            null
        }
        val area = item.fieldStr("liveCategoryValue").ifBlank { item.fieldStr("liveCategory") }.ifBlank { null }
        return LiveCard(
            platform = key,
            roomId = id,
            title = title,
            anchor = name,
            sourceUrl = roomUrl(id),
            coverUrl = cover,
            avatarUrl = avatar,
            area = area,
            online = online
        )
    }

    /* ------------------------------------------------------------ 纯函数 */

    fun roomUrl(channelId: String): String = "$WEB_ORIGIN/live/$channelId"

    /** 链接 / 裸 channelId → 32 位 hex channelId。 */
    fun channelIdFromUrl(raw: String): String? {
        val text = raw.trim()
        if (CHANNEL_ID.matches(text.lowercase())) return text.lowercase()
        val withoutQuery = text.substringBefore('?').substringBefore('#')
        val afterScheme = if (withoutQuery.contains("://")) withoutQuery.substringAfter("://") else withoutQuery
        val authority = afterScheme.substringBefore('/')
        val host = authority.substringAfter('@').substringBefore(':').lowercase().removePrefix("www.")
        if (host != "chzzk.naver.com") return null
        val path = afterScheme.substringAfter('/', "").trim('/')
        val segments = path.split('/').filter { it.isNotBlank() }
        val candidate = when {
            segments.size >= 2 && segments[0].equals("live", ignoreCase = true) -> segments[1]
            segments.isNotEmpty() -> segments[0]
            else -> null
        }
        return candidate?.trim()?.lowercase()?.takeIf { CHANNEL_ID.matches(it) }
    }
}
