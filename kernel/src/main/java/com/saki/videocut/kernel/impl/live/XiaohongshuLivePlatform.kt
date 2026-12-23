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
import com.saki.videocut.live.objAt
import java.net.URI

/**
 * 小红书直播（www.xiaohongshu.com/livestream/{roomId}）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/xiaohongshu/xiaohongshu_api.dart,
 * xiaohongshu_share.dart, xiaohongshu_link.dart and xiaohongshu_site.dart @ 21a333f (AGPL-3.0).
 *
 * 公开 SSR 分享页匿名可读：页面内 window.__INITIAL_STATE__ 的 liveStream.roomData
 * 提供房间信息与 pullConfig（JSON 字符串，含 h264/h265 多清晰度、m3u8/flv 地址）。
 * 参考没有公开的推荐/分区/关键词搜索接口，所以只声明 PLAY；搜索框里的分享链接/
 * 短链（xhslink.com）在房间解析时展开。受限场次（monetizeType/joinLimitTypes 非 0）
 * 不取流并留 NEED_LOGIN。
 */
object XiaohongshuLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_XIAOHONGSHU

    override val capabilities: Set<LiveCapability> = setOf(LiveCapability.PLAY)

    private const val ORIGIN = "https://www.xiaohongshu.com"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/87.0.4280.141 Mobile Safari/537.36"
    private const val STATE_MARKER = "window.__INITIAL_STATE__="
    private const val RESPONSE_LIMIT = 2 * 1024 * 1024
    private const val PULL_CONFIG_LIMIT = 65536

    private val ROOM_ID_RE = Regex("^[1-9][0-9]{0,19}$")
    private val SCRIPT_RE = Regex("""<script[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
    private val URL_IN_TEXT_RE = Regex("""https?://[^\s，。；！？、【】《》「」『』（）·…]+""")
    private val CANONICAL_PATH_RE = Regex("^/livestream/([1-9][0-9]{0,19})/?$")
    private val DYNAMIC_PATH_RE = Regex("^/livestream/dynpath[A-Za-z0-9]{8}/([1-9][0-9]{0,19})/?$")
    private val LEGACY_PATH_RE =
        Regex("^/hina/livestream/([1-9][0-9]{0,19})(?:/[A-Za-z0-9_-]{1,64})?/?$")
    private val SHORT_PATH_RE = Regex("^/(?:[A-Za-z]{1,4}/)?[A-Za-z0-9]{1,64}/?$")
    private val DEEP_LINK_RE = Regex("^xhsdiscover://live_audience\\?(?:.*&)?room_id=([1-9][0-9]{0,19})(?:&.*)?$")

    private const val ACCESS_PUBLIC = 0
    private const val ACCESS_RESTRICTED = 1
    private const val ACCESS_UNKNOWN = 2

    private data class XhsStream(
        val url: String,
        val codec: String,
        val qualityType: String,
        val label: String
    ) {
        val qualityLabel: String get() = "$label · ${codec.uppercase()}"
        val mimeType: String
            get() = if (url.substringBefore('?').endsWith(".m3u8")) LiveHttp.HLS_MIME else LiveHttp.FLV_MIME
    }

    private data class XhsShare(
        val roomId: String,
        val title: String,
        val nickname: String,
        val cover: String?,
        val avatar: String?,
        val live: Boolean?,
        val access: Int,
        val streams: List<XhsStream>
    )

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "xiaohongshu.com", "xhslink.com")

    private fun pageHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "$ORIGIN/", ua = UA)

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val id = resolveRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toRoom(fetchShare(id))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val id = resolveRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val share = fetchShare(id)
        val streams = streamsOf(share)
        val note = when {
            share.live == false -> LiveErrorCode.OFFLINE
            share.live == null -> LiveErrorCode.UNKNOWN
            share.access != ACCESS_PUBLIC -> LiveErrorCode.NEED_LOGIN
            streams.isEmpty() -> LiveErrorCode.EMPTY
            else -> null
        }
        return LiveSession(toRoom(share), streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(id = it, label = it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val all = streamsOf(fetchShare(room.roomId))
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private fun streamsOf(share: XhsShare): List<LiveStream> {
        if (share.live != true || share.access != ACCESS_PUBLIC) return emptyList()
        return share.streams.map { source ->
            LiveStream(
                url = source.url,
                mimeType = source.mimeType,
                quality = source.qualityLabel,
                headers = pageHeaders()
            )
        }.distinctBy { it.url }
    }

    private fun toRoom(share: XhsShare): LiveRoom = LiveRoom(
        platform = key,
        roomId = share.roomId,
        title = share.title.ifBlank { share.nickname },
        anchor = share.nickname,
        sourceUrl = watchUrl(share.roomId),
        coverUrl = share.cover,
        isLiving = share.live == true,
        nativeQualities = streamsOf(share).map { it.quality }.distinct()
    )

    private suspend fun fetchShare(roomId: String): XhsShare {
        val html = ExtractHttp.getText("$ORIGIN/livestream/$roomId", pageHeaders())
        if (html.length > RESPONSE_LIMIT) throw LiveException(LiveErrorCode.UNKNOWN)
        return parsePage(html, roomId)
    }

    /* ------------------------------------------------------------ SSR 解析 */

    private fun parsePage(page: String, roomId: String): XhsShare {
        val scripts = SCRIPT_RE.findAll(page)
            .map { it.groupValues[1] }
            .filter { it.trimStart().startsWith(STATE_MARKER) }
            .toList()
        if (scripts.isEmpty()) throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (scripts.size != 1) throw LiveException(LiveErrorCode.UNKNOWN)
        var source = scripts.single().trimStart().substring(STATE_MARKER.length).trim()
        if (source.endsWith(";")) source = source.dropLast(1).trimEnd()
        val root = runCatching {
            JsonParser.parseString(hydrationJson(source)).asJsonObject
        }.getOrNull() ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val state = root.fieldObj("liveStream") ?: throw LiveException(LiveErrorCode.UNKNOWN)
        return parseState(state, roomId)
    }

    /** 只把字符串外的裸 undefined 换成 null，不执行 JS、不改字符串内容。 */
    private fun hydrationJson(source: String): String {
        val out = StringBuilder(source.length + 16)
        var quoted = false
        var escaped = false
        var i = 0
        while (i < source.length) {
            val ch = source[i]
            if (quoted) {
                out.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    quoted = false
                }
            } else if (ch == '"') {
                quoted = true
                out.append(ch)
            } else if (source.startsWith("undefined", i)) {
                out.append("null")
                i += "undefined".length - 1
            } else {
                out.append(ch)
            }
            i += 1
        }
        return out.toString()
    }

    private fun parseState(state: JsonObject, roomId: String): XhsShare {
        val pageStatus = state.fieldStr("pageStatus")
        if (pageStatus == "error") throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (pageStatus != "success") throw LiveException(LiveErrorCode.UNKNOWN)
        val roomData = state.fieldObj("roomData") ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val room = roomData.fieldObj("roomInfo") ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val host = roomData.fieldObj("hostInfo") ?: throw LiveException(LiveErrorCode.UNKNOWN)

        val responseId = room.get("roomId")?.takeIf { it.isJsonPrimitive }?.let { element ->
            runCatching { element.asString }.getOrNull()
        }
        if (responseId != null && responseId != roomId) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val status = room.fieldInt("status", -1)
        if (status < 0) throw LiveException(LiveErrorCode.UNKNOWN)
        val live = when (status) {
            2 -> true
            3 -> false
            else -> null
        }
        val liveStatus = state.fieldStr("liveStatus")
        if ((live == true && liveStatus != "success") || (live == false && liveStatus != "end")) {
            throw LiveException(LiveErrorCode.UNKNOWN)
        }
        if (live == true && responseId == null) throw LiveException(LiveErrorCode.UNKNOWN)

        val access = parseAccess(room)
        val streams = if (live == true && access == ACCESS_PUBLIC) {
            parsePullConfig(room.get("pullConfig"), roomId)
        } else {
            emptyList()
        }
        return XhsShare(
            roomId = roomId,
            title = room.fieldStr("roomTitle"),
            nickname = host.fieldStr("nickName"),
            cover = secureUrl(room.fieldStr("roomCover")),
            avatar = secureUrl(host.fieldStr("avatar")),
            live = live,
            access = access,
            streams = streams
        )
    }

    private fun parseAccess(room: JsonObject): Int {
        val monetization = room.get("monetizeType")
        val limits = room.get("joinLimitTypes")
        if (monetization == null || monetization.isJsonNull || limits == null || limits.isJsonNull) {
            return ACCESS_UNKNOWN
        }
        if (!monetization.isJsonPrimitive) throw LiveException(LiveErrorCode.UNKNOWN)
        val value = runCatching { monetization.asInt }.getOrNull()
        if (value == null || value < 0) throw LiveException(LiveErrorCode.UNKNOWN)
        if (!limits.isJsonArray) throw LiveException(LiveErrorCode.UNKNOWN)
        val arr = limits.asJsonArray
        if (arr.size() > 16) throw LiveException(LiveErrorCode.UNKNOWN)
        val values = ArrayList<Int>(arr.size())
        for (i in 0 until arr.size()) {
            val item = arr.get(i)
            if (!item.isJsonPrimitive) throw LiveException(LiveErrorCode.UNKNOWN)
            val limit = runCatching { item.asInt }.getOrNull()
            if (limit == null || limit < 0) throw LiveException(LiveErrorCode.UNKNOWN)
            values += limit
        }
        return if (value != 0 || values.any { it != 0 }) ACCESS_RESTRICTED else ACCESS_PUBLIC
    }

    private fun parsePullConfig(rawElement: com.google.gson.JsonElement?, roomId: String): List<XhsStream> {
        if (rawElement == null || rawElement.isJsonNull) return emptyList()
        if (!rawElement.isJsonPrimitive || !rawElement.asJsonPrimitive.isString) {
            throw LiveException(LiveErrorCode.UNKNOWN)
        }
        val raw = rawElement.asString
        if (raw.isEmpty()) return emptyList()
        if (raw.length > PULL_CONFIG_LIMIT) throw LiveException(LiveErrorCode.UNKNOWN)
        val config = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val result = ArrayList<XhsStream>()
        val seen = HashSet<String>()
        for (codec in listOf("h264", "h265")) {
            val rowsElement = config.get(codec) ?: continue
            if (rowsElement.isJsonNull) continue
            if (!rowsElement.isJsonArray) throw LiveException(LiveErrorCode.UNKNOWN)
            val rows = rowsElement.asJsonArray
            if (rows.size() > 32) throw LiveException(LiveErrorCode.UNKNOWN)
            for (i in 0 until rows.size()) {
                val row = rows.objAt(i) ?: throw LiveException(LiveErrorCode.UNKNOWN)
                val url = row.fieldStr("master_url").trim()
                val quality = row.fieldStr("quality_type").trim()
                val label = row.fieldStr("quality_type_name").trim()
                if (url.isEmpty() || quality.isEmpty() || label.isEmpty()) {
                    throw LiveException(LiveErrorCode.UNKNOWN)
                }
                if (!validMediaUrl(url, roomId)) throw LiveException(LiveErrorCode.UNKNOWN)
                if (seen.add("$codec|$quality|$url")) {
                    result += XhsStream(url = url, codec = codec, qualityType = quality, label = label)
                }
            }
        }
        return result
    }

    private fun validMediaUrl(raw: String, roomId: String): Boolean {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase() ?: return false
        if (!host.endsWith(".xhscdn.com") || host == ".xhscdn.com") return false
        if (uri.userInfo != null || uri.rawFragment != null) return false
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return false
        val path = uri.path ?: return false
        return path == "/live/$roomId.m3u8" || path == "/live/$roomId.flv"
    }

    /* ------------------------------------------------------------ 输入解析 */

    private fun watchUrl(roomId: String): String = "$ORIGIN/livestream/$roomId"

    private suspend fun resolveRoomId(input: String): String? {
        val raw = input.trim()
        if (raw.isEmpty()) return null
        directRoomId(raw)?.let { return it }
        val urls = ArrayList<String>()
        if (raw.contains("http://") || raw.contains("https://")) {
            for (match in URL_IN_TEXT_RE.findAll(raw)) {
                var url = match.value
                while (url.length > 1 && url.endsWith('.')) url = url.dropLast(1)
                urls += url
            }
        } else {
            urls += raw
        }
        for (url in urls) {
            directRoomId(url)?.let { return it }
            if (isShortLink(url)) {
                val finalUrl = try {
                    ExtractHttp.expand(url, pageHeaders())
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (finalUrl != null) directRoomId(finalUrl)?.let { return it }
            }
        }
        return null
    }

    private fun directRoomId(raw: String): String? {
        val value = raw.trim()
        if (ROOM_ID_RE.matches(value)) return value
        DEEP_LINK_RE.matchEntire(value)?.let { return it.groupValues[1] }
        if (value.length > 8192) return null
        if (value.any { it.code < 0x20 || it.code == 0x7f }) return null
        // 参考在路径检查前拒绝 %、反斜杠与 ..，避免编码路径混淆。
        val pathOnly = value.substringBefore('?').substringBefore('#')
        if (pathOnly.contains('%') || pathOnly.contains('\\') || Regex("(^|/)\\.\\.?(/|$)").containsMatchIn(pathOnly)) {
            return null
        }
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "www.xiaohongshu.com" && host != "xiaohongshu.com") return null
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return null
        val path = uri.path ?: return null
        CANONICAL_PATH_RE.matchEntire(path)?.let { return it.groupValues[1] }
        DYNAMIC_PATH_RE.matchEntire(path)?.let { return it.groupValues[1] }
        LEGACY_PATH_RE.matchEntire(path)?.let { return it.groupValues[1] }
        return null
    }

    private fun isShortLink(raw: String): Boolean {
        val value = raw.trim()
        if (value.length > 8192) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (uri.userInfo != null) return false
        if (uri.host?.lowercase() != "xhslink.com") return false
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return false
        return SHORT_PATH_RE.matches(uri.path.orEmpty())
    }
}
