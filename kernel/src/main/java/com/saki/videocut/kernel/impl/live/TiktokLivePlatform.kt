// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveCapability
import com.saki.videocut.live.LiveErrorCode
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LivePlatform
import com.saki.videocut.live.LiveQuality
import com.saki.videocut.live.LiveRoom
import com.saki.videocut.live.LiveSession
import com.saki.videocut.live.LiveStream
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * TikTok LIVE（www.tiktok.com/@user/live、/share/live/<roomId>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/tiktok/tiktok_api.dart,
 * tiktok_link.dart and tiktok_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口（无需登录，无签名）：
 * - 房间：https://www.tiktok.com/api-live/user/room/?aid=1988&sourceType=54&staleTime=600000&uniqueId=<user>
 * - /share/live/<roomId> 先用 webcast.tiktok.com/webcast/room/info/?aid=1988&room_id=<id> 换用户名
 * - 线路：liveRoom.streamData / hevcStreamData 的 pull_data.stream_data（JSON 字符串）里
 *   data.<quality>.main.{flv,hls}，sdk_params 带编码/分辨率/码率；FLV 排在 HLS 前。
 * 匿名拿不到线路的情况：直播间仅订阅者/付费可见（secret/liveSubOnly/paidEvent），
 * 由本实现标注 NEED_LOGIN，不尝试绕过。
 */
object TiktokLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_TIKTOK

    override val capabilities: Set<LiveCapability> = setOf(LiveCapability.PLAY)

    private const val ORIGIN = "https://www.tiktok.com"
    private const val WEBCAST_ORIGIN = "https://webcast.tiktok.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val USER_ROOM_API = "$ORIGIN/api-live/user/room/"
    private const val ROOM_INFO_API = "$WEBCAST_ORIGIN/webcast/room/info/"

    private val USERNAME_RE = Regex("^[a-z0-9_](?:[a-z0-9._]{0,22}[a-z0-9_])?$")
    private val ROOM_ID_RE = Regex("^[1-9][0-9]{14,24}$")
    private val QUALITY_ID_RE = Regex("^[a-z0-9_]{1,24}$")
    private val RESOLUTION_RE = Regex("^(?:[1-9][0-9]{1,4}x[1-9][0-9]{1,4}|[1-9][0-9]{2,4}p)$")
    private val MEDIA_HOSTS = listOf("tiktokcdn.com", "tiktokv.com", "byteoversea.com")
    private val SHORT_HOSTS = setOf("vm.tiktok.com", "vt.tiktok.com")

    private enum class State { LIVE, OFFLINE, UNKNOWN }

    private enum class Restriction { NONE, PRIVATE, SUBSCRIBERS_ONLY, PAID }

    private sealed interface Link {
        data class Username(val name: String) : Link
        data class RoomId(val id: String) : Link
    }

    private class StreamBuilder(
        val id: String,
        val qualityId: String,
        val protocol: String,
        val codec: String,
        var resolution: String,
        var bitrate: Int?
    ) {
        val urls = LinkedHashSet<String>()
    }

    private data class Parsed(
        val room: LiveRoom,
        val streams: List<LiveStream>,
        val note: LiveErrorCode?
    )

    /* ------------------------------------------------------------ 平台入口 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "tiktok.com")

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom = load(url, includeMedia = false).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val parsed = load(url, includeMedia = true)
        val labels = parsed.streams.map { it.quality }.distinct()
        return LiveSession(parsed.room.copy(nativeQualities = labels), parsed.streams, parsed.note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        val labels = if (room.nativeQualities.isNotEmpty()) {
            room.nativeQualities
        } else {
            streams(room, LiveQuality.ALL, auth).map { it.quality }.distinct()
        }
        return labels.map { LiveQuality(id = it, label = it) }
    }

    override suspend fun streams(
        room: LiveRoom,
        quality: LiveQuality,
        auth: LiveAuth
    ): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val parsed = load("$ORIGIN/@${room.roomId}/live", includeMedia = true)
        val all = parsed.streams
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    /* ------------------------------------------------------------ 房间解析 */

    private suspend fun load(url: String, includeMedia: Boolean): Parsed {
        val username = resolveUsername(url)
        val root = getJson(userRoomUrl(username), apiHeaders(username))
        val statusCode = root.fieldInt("statusCode", 0)
        if (statusCode != 0) {
            val message = root.fieldStr("message").lowercase()
            val missing = statusCode == 19881007 ||
                message.contains("not exist") ||
                message.contains("not_found")
            throw LiveException(if (missing) LiveErrorCode.ROOM_MISSING else LiveErrorCode.NETWORK, statusCode)
        }
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val user = data.fieldObj("user") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val live = data.fieldObj("liveRoom")

        val actualUsername = normalizeUsername(user.fieldStr("uniqueId"))
        if (actualUsername != username) throw LiveException(LiveErrorCode.ROOM_MISSING)

        val stats = data.fieldObj("stats")
        val liveStatus = if (live != null && live.get("status") != null) {
            live.fieldInt("status", -1)
        } else {
            user.fieldInt("status", -1)
        }
        val state = when (liveStatus) {
            2 -> State.LIVE
            4 -> State.OFFLINE
            else -> State.UNKNOWN
        }
        val restriction = if (state == State.LIVE && live != null) restrictionOf(user, live) else Restriction.NONE
        val roomStats = live?.fieldObj("liveRoomStats")
        val nickname = user.fieldStr("nickname")
        val title = live?.fieldStr("title").orEmpty().ifBlank { nickname }
        val currentViewers = if (state == State.LIVE) roomStats?.fieldInt("userCount", -1)?.takeIf { it >= 0 } else null
        val cover = imageUrl(live?.fieldStr("coverUrl").orEmpty().ifBlank { live?.fieldStr("squareCoverImg").orEmpty() })
        val avatar = imageUrl(
            user.fieldStr("avatarLarger").ifBlank {
                user.fieldStr("avatarMedium").ifBlank { user.fieldStr("avatarThumb") }
            }
        )

        val room = LiveRoom(
            platform = key,
            roomId = username,
            title = title,
            anchor = nickname,
            sourceUrl = "$ORIGIN/@$username/live",
            coverUrl = cover,
            area = "TikTok LIVE",
            online = currentViewers?.toLong(),
            isLiving = state == State.LIVE
        )

        val streams = if (state == State.LIVE && includeMedia && restriction == Restriction.NONE && live != null) {
            parseStreams(live, username)
        } else {
            emptyList()
        }
        val note = when {
            state != State.LIVE -> LiveErrorCode.OFFLINE
            restriction != Restriction.NONE -> LiveErrorCode.NEED_LOGIN
            includeMedia && streams.isEmpty() -> LiveErrorCode.EMPTY
            else -> null
        }
        return Parsed(room, streams, note)
    }

    private fun restrictionOf(user: JsonObject, live: JsonObject): Restriction {
        if (user.boolField("secret")) return Restriction.PRIVATE
        if (live.fieldInt("liveSubOnly", 0) == 1) return Restriction.SUBSCRIBERS_ONLY
        val paidEvent = live.get("paidEvent")
        if (paidEvent != null && paidEvent.isJsonObject) {
            val paidType = paidEvent.asJsonObject.fieldInt("paid_type", 0)
            if (paidType > 0) return Restriction.PAID
        }
        return Restriction.NONE
    }

    private suspend fun resolveUsername(url: String): String {
        var target = url.trim()
        var uri = parseUri(target) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        if (uri.host?.lowercase() in SHORT_HOSTS) {
            target = try {
                ExtractHttp.expand(target, apiHeaders(null))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw LiveException(LiveErrorCode.NETWORK, cause = e)
            }
            uri = parseUri(target) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        }
        val link = parseLink(uri) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return when (link) {
            is Link.Username -> link.name
            is Link.RoomId -> usernameFromRoomId(link.id)
        }
    }

    private fun parseLink(uri: URI): Link? {
        val host = uri.host?.lowercase() ?: return null
        if (host != "tiktok.com" && host != "www.tiktok.com" && host != "m.tiktok.com") return null
        if (!uri.rawUserInfo.isNullOrEmpty()) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." }) return null
        if (segments.size == 1 && segments[0].startsWith("@")) {
            val username = normalizeUsername(segments[0].substring(1)) ?: return null
            return Link.Username(username)
        }
        if (segments.size == 2 && segments[0].startsWith("@") && segments[1].equals("live", true)) {
            val username = normalizeUsername(segments[0].substring(1)) ?: return null
            return Link.Username(username)
        }
        if (segments.size == 3 && segments[0].equals("share", true) && segments[1].equals("live", true)) {
            val roomId = normalizeRoomId(segments[2]) ?: return null
            return Link.RoomId(roomId)
        }
        return null
    }

    private suspend fun usernameFromRoomId(roomId: String): String {
        val root = getJson("$ROOM_INFO_API?aid=1988&room_id=$roomId", apiHeaders(null))
        val statusCode = root.fieldInt("status_code", 0)
        if (statusCode != 0) throw LiveException(LiveErrorCode.ROOM_MISSING, statusCode)
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (data.fieldStr("id") != roomId) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val owner = data.fieldObj("owner") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        return normalizeUsername(owner.fieldStr("display_id")) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
    }

    /* ------------------------------------------------------------ 线路解析 */

    private fun parseStreams(live: JsonObject, username: String): List<LiveStream> {
        val builders = LinkedHashMap<String, StreamBuilder>()
        readContainer(live.get("streamData"), "h264", builders)
        readContainer(live.get("hevcStreamData"), "h265", builders)
        val sorted = builders.values
            .filter { it.urls.isNotEmpty() }
            .sortedWith(compareByDescending<StreamBuilder> { qualitySort(it.qualityId, it.codec, it.protocol) }
                .thenBy { it.id })
        val out = ArrayList<LiveStream>()
        val headers = mediaHeaders(username)
        for (builder in sorted) {
            val parts = ArrayList<String>()
            parts.add(qualityName(builder.qualityId))
            if (builder.resolution.isNotEmpty()) parts.add(builder.resolution)
            parts.add(builder.codec.uppercase())
            parts.add(builder.protocol.uppercase())
            val label = parts.joinToString(" · ")
            val mime = if (builder.protocol == "flv") LiveHttp.FLV_MIME else LiveHttp.HLS_MIME
            for (url in builder.urls) {
                out.add(LiveStream(url = url, mimeType = mime, quality = label, headers = headers))
            }
        }
        return out.distinctBy { it.url }
    }

    private fun readContainer(value: com.google.gson.JsonElement?, fallbackCodec: String, builders: MutableMap<String, StreamBuilder>) {
        val container = value?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        try {
            val pull = container.fieldObj("pull_data") ?: return
            val raw = pull.fieldStr("stream_data")
            if (raw.isBlank() || raw.length > 4 * 1024 * 1024) return
            val decoded = parseObject(raw) ?: return
            val data = decoded.fieldObj("data") ?: return
            if (data.size() > 32) return
            for ((key, element) in data.entrySet()) {
                val qualityId = normalizeQualityId(key) ?: continue
                if (qualityId == "ao") continue
                val main = element?.takeIf { it.isJsonObject }?.asJsonObject?.fieldObj("main") ?: continue
                val sdkRaw = main.fieldStr("sdk_params")
                val sdk = if (sdkRaw.isBlank() || sdkRaw.length > 4 * 1024 * 1024) null else parseObject(sdkRaw)
                val codec = codec(sdk?.fieldStr("VCodec").orEmpty().ifBlank { sdk?.fieldStr("v_codec").orEmpty() }, fallbackCodec)
                    ?: continue
                val resolution = resolutionOf(sdk?.fieldStr("resolution").orEmpty())
                val bitrate = sdk?.fieldInt("vbitrate", -1)?.takeIf { it > 0 }
                for (protocol in listOf("flv", "hls")) {
                    val rawUrl = main.fieldStr(protocol)
                    if (rawUrl.isEmpty()) continue
                    if (!trustedMediaUri(rawUrl)) continue
                    val id = "$codec:$qualityId:$protocol"
                    val builder = builders.getOrPut(id) {
                        StreamBuilder(id, qualityId, protocol, codec, resolution, bitrate)
                    }
                    if (builder.resolution.isEmpty() && resolution.isNotEmpty()) builder.resolution = resolution
                    if (builder.bitrate == null) builder.bitrate = bitrate
                    builder.urls.add(rawUrl)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 单个容器解析失败不影响另一个（hevc）容器。
        }
    }

    private fun qualitySort(qualityId: String, codec: String, protocol: String): Int {
        val quality = when (qualityId) {
            "origin" -> 10000
            "uhd_60" -> 9000
            "hd_60" -> 8000
            "uhd" -> 7000
            "hd" -> 6000
            "sd" -> 5000
            "ld" -> 4000
            "auto" -> 3000
            else -> 1000
        }
        val codecRank = if (codec == "h264") 100 else 0
        val protocolRank = if (protocol == "flv") 20 else 10
        return quality + codecRank + protocolRank
    }

    private fun normalizeQualityId(raw: String): String? {
        val value = raw.trim().lowercase()
        return if (QUALITY_ID_RE.matches(value)) value else null
    }

    private fun codec(raw: String, fallback: String): String? {
        val value = raw.trim().lowercase()
        return when (value) {
            "" -> fallback
            "avc" -> "h264"
            "hevc" -> "h265"
            "h264", "h265" -> value
            else -> null
        }
    }

    private fun resolutionOf(raw: String): String {
        val value = raw.trim().lowercase()
        return if (RESOLUTION_RE.matches(value)) value else ""
    }

    /* ------------------------------------------------------------ URL / 请求 */

    private fun userRoomUrl(username: String): String {
        val params = listOf(
            "aid" to "1988",
            "sourceType" to "54",
            "staleTime" to "600000",
            "uniqueId" to username
        )
        return USER_ROOM_API + "?" + params.joinToString("&") { "${it.first}=${encodeUrl(it.second)}" }
    }

    private fun apiHeaders(username: String?): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "en-US,en;q=0.9",
        "Origin" to ORIGIN,
        "Referer" to if (username == null) "$ORIGIN/live" else "$ORIGIN/@$username/live"
    )

    private fun mediaHeaders(username: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Origin" to ORIGIN,
        "Referer" to "$ORIGIN/@$username/live"
    )

    private suspend fun getJson(url: String, headers: Map<String, String>): JsonObject =
        try {
            LiveHttp.json(url, headers)
        } catch (e: LiveException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }

    /* ------------------------------------------------------------ 小工具 */

    private fun normalizeUsername(raw: String): String? {
        val value = raw.trim().lowercase()
        return if (USERNAME_RE.matches(value)) value else null
    }

    private fun normalizeRoomId(raw: String): String? = raw.trim().takeIf { ROOM_ID_RE.matches(it) }

    private fun parseObject(raw: String): JsonObject? =
        runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()

    private fun parseUri(raw: String): URI? {
        if (raw.isEmpty() || raw.length > 4 * 1024 * 1024) return null
        return runCatching { URI(raw) }.getOrNull()
    }

    private fun trustedMediaUri(raw: String): Boolean {
        if (raw.length > 65536) return false
        val uri = parseUri(raw) ?: return false
        val scheme = uri.scheme ?: return false
        if (!scheme.equals("https", true)) return false
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) return false
        val host = uri.host?.lowercase() ?: return false
        return MEDIA_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private fun imageUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.length > 8192) return null
        val uri = parseUri(value) ?: return null
        val scheme = uri.scheme ?: return null
        if (!scheme.equals("https", true)) return null
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) return null
        if (uri.host.isNullOrEmpty()) return null
        return value
    }

    private fun qualityName(id: String): String = when (id) {
        "origin" -> "原画"
        "uhd_60" -> "蓝光60"
        "hd_60" -> "超清60"
        "uhd" -> "蓝光"
        "hd" -> "超清"
        "sd" -> "标清"
        "ld" -> "流畅"
        "auto" -> "自动"
        else -> id.uppercase()
    }

    private fun JsonObject.boolField(name: String): Boolean {
        val element = get(name) ?: return false
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isBoolean) return false
        return runCatching { element.asBoolean }.getOrDefault(false)
    }
}
