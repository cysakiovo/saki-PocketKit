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
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * 17LIVE 直播平台。
 *
 * Ported/adapted from pure_live lib/shared/platforms/seventeenlive/
 * seventeenlive_api.dart, seventeenlive_site.dart and seventeenlive_link.dart
 * @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口（参考实现如此，无需登录）：
 * - 房间：GET https://api-dsa.17app.co/api/v1/lives/<roomId>
 *   （status=2 在播；pullURLsInfo.rtmpURLs / rtmpUrls 给 enhanced/hd/h264/standard 四档 FLV）
 * - 列表：GET /api/v1/sections?count=20&typeTab=2&region=JP&cursor=<opaque>（游标分页，
 *   跳过 TopBanner/ArchiveVideo/Vod 板块）。
 * - 搜索：GET /api/v1/liveStreams/search?query=<keyword>（当前直播，最多 100 条窗口）。
 * 房间请求与播放请求需带 Origin/Referer=https://17.live 与 UA；请求头与参考实现一致。
 *
 * 注意：2026-12-23 本机网络（中国大陆）访问 17.live 超时、api-dsa.17app.co 返回 502，
 * 因此解析逻辑完全按参考实现移植，未在真机联网验证；若地区不可达会抛 NETWORK。
 */
object SeventeenLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_LIVE17

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://17.live"
    private const val API_ORIGIN = "https://api-dsa.17app.co"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 30
    private const val MAX_PAGE = 20
    private const val STATE_LIVE = 2
    private const val STATE_OFFLINE = 0

    private val ROOM_ID_RE = Regex("^[1-9][0-9]{0,11}$")
    private val LOCALE_RE = Regex("^[a-z]{2}(?:-[a-z]{2,4})?$")

    private val IMAGE_HOSTS = setOf("cdn.17app.co", "assets-17app.akamaized.net")

    private data class SeventeenStream(val qualityId: String, val urls: List<String>)

    private data class SeventeenRoom(
        val roomId: String,
        val userId: String,
        val nickname: String,
        val title: String,
        val avatar: String?,
        val cover: String?,
        val followers: Long?,
        val liveViewers: Long?,
        val sessionViewers: Long?,
        val audioOnly: Boolean,
        val state: Int,
        val streams: List<SeventeenStream>
    )

    private fun JsonObject?.boolField(name: String): Boolean {
        val element = this?.get(name) ?: return false
        if (element.isJsonNull || !element.isJsonPrimitive) return false
        return runCatching { element.asBoolean }.getOrDefault(false)
    }

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "17.live")

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toLiveRoom(fetchRoom(roomId))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchRoom(roomId)
        val room = toLiveRoom(detail)
        if (detail.state == STATE_OFFLINE) return LiveSession(room, emptyList(), LiveErrorCode.OFFLINE)
        if (detail.state != STATE_LIVE) return LiveSession(room, emptyList(), LiveErrorCode.UNSUPPORTED)
        val streams = buildStreams(detail, LiveQuality.ALL)
        return LiveSession(room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val roomId = normalizeRoomId(room.roomId) ?: return emptyList()
        val detail = fetchRoom(roomId)
        if (detail.state != STATE_LIVE) return emptyList()
        return detail.streams.map { LiveQuality(id = it.qualityId, label = qualityLabel(it.qualityId)) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = normalizeRoomId(room.roomId) ?: return emptyList()
        val detail = fetchRoom(roomId)
        if (detail.state != STATE_LIVE) return emptyList()
        return buildStreams(detail, quality)
    }

    private fun buildStreams(detail: SeventeenRoom, quality: LiveQuality): List<LiveStream> {
        val headers = mediaHeaders(detail.roomId)
        val out = ArrayList<LiveStream>()
        for (stream in detail.streams) {
            val label = qualityLabel(stream.qualityId)
            if (!quality.isAll && quality.id != stream.qualityId && quality.label != label) continue
            for (url in stream.urls) {
                out.add(
                    LiveStream(
                        url = url,
                        mimeType = LiveHttp.FLV_MIME,
                        quality = label,
                        headers = headers
                    )
                )
            }
        }
        return out.distinctBy { it.url }
    }

    private fun qualityLabel(qualityId: String): String = when (qualityId) {
        "enhanced" -> "Enhanced · FLV"
        "hd" -> "HD · FLV"
        "h264" -> "H.264 · FLV"
        "standard" -> "Standard · FLV"
        else -> "$qualityId · FLV"
    }

    private fun toLiveRoom(detail: SeventeenRoom): LiveRoom = LiveRoom(
        platform = key,
        roomId = detail.roomId,
        title = detail.title,
        anchor = detail.nickname,
        sourceUrl = roomUrl(detail.roomId),
        coverUrl = detail.cover ?: detail.avatar,
        area = if (detail.audioOnly) "Audio" else null,
        online = if (detail.state == STATE_LIVE) detail.liveViewers else null,
        isLiving = detail.state == STATE_LIVE
    )

    private fun toCard(detail: SeventeenRoom): LiveCard = LiveCard(
        platform = key,
        roomId = detail.roomId,
        title = detail.title,
        anchor = detail.nickname,
        sourceUrl = roomUrl(detail.roomId),
        coverUrl = detail.cover ?: detail.avatar,
        avatarUrl = detail.avatar,
        area = if (detail.audioOnly) "Audio" else null,
        online = if (detail.state == STATE_LIVE) detail.liveViewers else null
    )

    private suspend fun fetchRoom(roomId: String): SeventeenRoom {
        val id = normalizeRoomId(roomId) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val root = try {
            LiveHttp.json("$API_ORIGIN/api/v1/lives/$id", requestHeaders(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        }
        return parseRoom(id, root, requireOwner = true, includeStreams = true)
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
    }

    private fun parseRoom(
        requestedRoomId: String,
        data: JsonObject,
        requireOwner: Boolean,
        includeStreams: Boolean
    ): SeventeenRoom? {
        val responseRoomId = data.fieldLong("liveStreamID")?.toInt()?.takeIf { it > 0 }?.toString() ?: return null
        if (responseRoomId != requestedRoomId) return null
        val user = data.fieldObj("userInfo") ?: return null
        val ownerRoomId = user.fieldLong("roomID")?.toInt()?.takeIf { it > 0 }?.toString()
        if (requireOwner && ownerRoomId != requestedRoomId) return null
        if (ownerRoomId != null && ownerRoomId != requestedRoomId) return null
        val userId = data.fieldStr("userID").trim()
        if (userId.isEmpty() || user.fieldStr("userID").trim() != userId) return null
        val status = data.fieldInt("status", -1)
        val state = when (status) {
            STATE_LIVE -> STATE_LIVE
            STATE_OFFLINE -> STATE_OFFLINE
            else -> -1
        }
        val nickname = user.fieldStr("displayName").trim().ifBlank { user.fieldStr("openID").trim() }
        if (nickname.isEmpty()) return null
        val title = data.fieldStr("caption").trim().ifBlank { nickname }
        val avatar = image(user.fieldStr("picture"))
        val cover = image(data.fieldStr("coverPhoto").ifBlank { data.fieldStr("thumbnail") })
        val streams = if (includeStreams && state == STATE_LIVE) parseStreams(data) else emptyList()
        return SeventeenRoom(
            roomId = requestedRoomId,
            userId = userId,
            nickname = nickname,
            title = title,
            avatar = avatar,
            cover = cover,
            followers = user.fieldLong("followerCount")?.takeIf { it >= 0L },
            liveViewers = if (state == STATE_LIVE) data.fieldLong("liveViewerCount")?.takeIf { it >= 0L } else null,
            sessionViewers = if (state == STATE_LIVE) data.fieldLong("viewerCount")?.takeIf { it >= 0L } else null,
            audioOnly = data.fieldInt("audioOnly", 0) == 1,
            state = state,
            streams = streams
        )
    }

    private fun parseStreams(data: JsonObject): List<SeventeenStream> {
        val pull = data.fieldObj("pullURLsInfo")
        val providers = pull?.fieldArr("rtmpURLs") ?: data.fieldArr("rtmpUrls") ?: return emptyList()
        val qualityOrder = listOf("enhanced", "hd", "h264", "standard")
        val urls = HashMap<String, MutableList<String>>()
        val seen = HashMap<String, HashSet<String>>()
        fun add(qualityId: String, raw: String) {
            if (raw.isBlank()) return
            val url = mediaUrl(raw) ?: return
            if ((seen[qualityId] ?: HashSet<String>().also { seen[qualityId] = it }).add(url)) {
                (urls[qualityId] ?: ArrayList<String>().also { urls[qualityId] = it }).add(url)
            }
        }
        for (i in 0 until providers.size()) {
            val provider = providers.objAt(i) ?: continue
            add("enhanced", provider.fieldStr("urlQualityEnhancedHD"))
            add("hd", provider.fieldStr("urlLowBitrateHD"))
            add("hd", provider.fieldStr("webUrl"))
            add("hd", provider.fieldStr("url"))
            add("h264", provider.fieldStr("url264"))
            add("standard", provider.fieldStr("urlLowQuality"))
            add("standard", provider.fieldStr("webUrlLowQuality"))
            add("standard", provider.fieldStr("urlHighQuality"))
        }
        return qualityOrder.mapNotNull { qualityId ->
            val list = urls[qualityId] ?: return@mapNotNull null
            if (list.isEmpty()) null else SeventeenStream(qualityId = qualityId, urls = list.toList())
        }
    }

    private fun mediaUrl(raw: String): String? {
        if (raw.isEmpty() || raw.length > 65536) return null
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (!host.endsWith(".17app.co") || !host.contains("pull-rtmp")) return null
        val path = uri.path?.lowercase() ?: return null
        if (!path.endsWith(".flv")) return null
        return raw
    }

    /* ------------------------------------------------------------ 列表与搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceIn(1, MAX_PAGE)
        var cursor: String? = null
        var current = 1
        while (current <= safePage) {
            val uri = "$API_ORIGIN/api/v1/sections?count=20&typeTab=2&region=JP&cursor=" +
                encodeUrl(cursor.orEmpty())
            val root = try {
                LiveHttp.json(uri, catalogHeaders())
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                throw e
            }
            val sections = root.fieldArr("sections") ?: return LivePage(emptyList(), false)
            val cards = ArrayList<LiveCard>()
            val seenIds = HashSet<String>()
            for (i in 0 until sections.size()) {
                val section = sections.objAt(i) ?: continue
                val sectionId = section.fieldStr("id")
                if (sectionId == "TopBanner" || sectionId == "ArchiveVideo" || sectionId == "Vod") continue
                val grids = section.fieldArr("grids") ?: continue
                for (j in 0 until grids.size()) {
                    val stream = grids.objAt(j)?.fieldObj("stream") ?: continue
                    val liveStreamId = stream.fieldLong("liveStreamID")?.toInt()?.takeIf { it > 0 }?.toString()
                        ?: continue
                    val room = parseRoom(liveStreamId, stream, requireOwner = false, includeStreams = false)
                        ?: continue
                    if (room.state == STATE_LIVE && seenIds.add(room.roomId)) cards.add(toCard(room))
                }
            }
            val rawCursor = root.get("cursor")
            val nextCursor = if (rawCursor != null && rawCursor.isJsonPrimitive) {
                runCatching { rawCursor.asString }.getOrNull()
                    ?.takeIf { it.isNotEmpty() && it != cursor && it.length <= 512 && it.none { ch -> ch.code < 0x20 } }
            } else {
                null
            }
            if (current == safePage) return LivePage(cards, nextCursor != null)
            if (nextCursor == null) return LivePage(emptyList(), false)
            cursor = nextCursor
            current += 1
        }
        return LivePage(emptyList(), false)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        if (page != 1) return LivePage(emptyList(), false)
        val raw = keyword.trim()
        if (raw.isEmpty()) return LivePage(emptyList(), false)
        val directId = roomIdFromUrl(raw) ?: normalizeRoomId(raw)
        if (directId != null) {
            val detail = try {
                fetchRoom(directId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) return LivePage(emptyList(), false)
                throw e
            }
            return LivePage(listOf(toCard(detail)), false)
        }
        if (raw.contains("://")) return LivePage(emptyList(), false)
        val term = if (raw.length > 100) raw.substring(0, 100) else raw
        val url = "$API_ORIGIN/api/v1/liveStreams/search?query=" + encodeUrl(term)
        val array = try {
            val text = ExtractHttp.getText(url, catalogHeaders())
            JsonParser.parseString(text).asJsonArray
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.SEARCH_GENERIC, cause = e)
        }
        val cards = ArrayList<LiveCard>()
        val seenIds = HashSet<String>()
        for (i in 0 until array.size()) {
            val row = array.objAt(i) ?: continue
            val liveStreamId = row.fieldLong("liveStreamID")?.toInt()?.takeIf { it > 0 }?.toString() ?: continue
            val room = parseRoom(liveStreamId, row, requireOwner = true, includeStreams = false) ?: continue
            if (room.state == STATE_LIVE && seenIds.add(room.roomId)) cards.add(toCard(room))
        }
        return LivePage(cards.take(PAGE_SIZE), false)
    }

    /* ------------------------------------------------------------ 请求头与解析 */

    private fun requestHeaders(roomId: String): Map<String, String> = ExtractHttp.headers(
        referer = roomUrl(roomId),
        ua = USER_AGENT,
        extra = mapOf(
            "Origin" to ORIGIN,
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "en-US,en;q=0.9"
        )
    )

    private fun catalogHeaders(): Map<String, String> = ExtractHttp.headers(
        referer = "$ORIGIN/",
        ua = USER_AGENT,
        extra = mapOf(
            "Origin" to ORIGIN,
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "ja-JP,ja;q=0.9,en;q=0.8"
        )
    )

    private fun mediaHeaders(roomId: String): Map<String, String> = ExtractHttp.headers(
        referer = roomUrl(roomId),
        ua = USER_AGENT,
        extra = mapOf("Origin" to ORIGIN)
    )

    private fun image(raw: String): String? {
        if (raw.isBlank()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.scheme == null) {
            if (raw.contains("..") || !Regex("^[a-zA-Z0-9._/?=&-]+$").matches(raw)) return null
            return "https://cdn.17app.co/" + raw.trimStart('/')
        }
        val scheme = uri.scheme.lowercase()
        if (scheme != "https" && scheme != "http") return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host !in IMAGE_HOSTS) return null
        return if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
    }

    /* ------------------------------------------------------------ 纯函数 */

    fun roomUrl(roomId: String): String = "$ORIGIN/en/live/$roomId"

    fun normalizeRoomId(raw: String): String? = raw.trim().takeIf { ROOM_ID_RE.matches(it) }

    fun roomIdFromUrl(raw: String): String? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "17.live" && host != "www.17.live") return null
        val segments = (uri.path ?: "").split('/').filter { it.isNotEmpty() }
        val candidate = when {
            segments.size == 2 && segments[0].equals("live", ignoreCase = true) -> segments[1]
            segments.size == 3 && LOCALE_RE.matches(segments[0]) && segments[1].equals("live", ignoreCase = true) -> segments[2]
            segments.size == 3 && segments[0].equals("profile", ignoreCase = true) &&
                segments[1].equals("r", ignoreCase = true) -> segments[2]
            segments.size == 4 && LOCALE_RE.matches(segments[0]) &&
                segments[1].equals("profile", ignoreCase = true) &&
                segments[2].equals("r", ignoreCase = true) -> segments[3]
            else -> null
        }
        return candidate?.let { normalizeRoomId(it) }
    }
}
