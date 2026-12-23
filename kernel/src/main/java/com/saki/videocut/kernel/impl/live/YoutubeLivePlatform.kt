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
import com.saki.videocut.live.fieldArr
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/**
 * YouTube Live（watch?v=、youtu.be/、/live/<id>、/@handle/live、/channel/<UC...>/live）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/youtube/youtube_api.dart,
 * youtube_link.dart and youtube_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开链路（无登录、无签名）：
 * - 先取观看页 https://www.youtube.com/watch?v=<id>（Cookie SOCS=CAI），拿 INNERTUBE_API_KEY、
 *   ytInitialPlayerResponse、ytInitialData；
 * - 再 POST https://www.youtube.com/youtubei/v1/player?key=<apiKey>，使用参考里的 ANDROID
 *   client 上下文（clientVersion 21.08.266），合并两份 playabilityStatus/videoDetails；
 * - 线路来自 streamingData：hlsManifestUrl（再展开 master 变体）、formats[]、dashManifestUrl。
 *   需要登录/年龄验证/私有视频（LOGIN_REQUIRED、AGE_CHECK_REQUIRED、isPrivate、reason 含
 *   sign in/private）一律标 NEED_LOGIN，不绕过；已结束的直播返回离线房间。
 * 只支持 URL / 视频 ID / 频道 URL 定位，参考实现没有关键词搜索与推荐接口，因此能力只声明 PLAY。
 */
object YoutubeLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_YOUTUBE

    override val capabilities: Set<LiveCapability> = setOf(LiveCapability.PLAY)

    private const val ORIGIN = "https://www.youtube.com"
    private const val FALLBACK_API_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val RESPONSE_LIMIT = 16 * 1024 * 1024
    private const val MANIFEST_LIMIT = 4 * 1024 * 1024

    private val VIDEO_ID_RE = Regex("^[A-Za-z0-9_-]{11}$")
    private val HANDLE_RE = Regex("^[A-Za-z0-9_.-]{3,30}$")
    private val CHANNEL_ID_RE = Regex("^UC[A-Za-z0-9_-]{20,30}$")
    private val CHANNEL_SEGMENT_RE = Regex("^[A-Za-z0-9_.-]{1,100}$")
    private val RESOLUTION_RE = Regex("^([1-9][0-9]{0,4})x([1-9][0-9]{0,4})$")
    private val HLS_ATTRIBUTE_RE = Regex("""([A-Z0-9-]+)=("[^"\r\n\u0000]*"|[^,\s"]+)(?:,|$)""")
    private val CANONICAL_RE = Regex(
        """<link[^>]+rel=["']canonical["'][^>]+href=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val CANONICAL_HREF_FIRST_RE = Regex(
        """<link[^>]+href=["']([^"']+)["'][^>]+rel=["']canonical["']""",
        RegexOption.IGNORE_CASE
    )
    private val API_KEY_RE = Regex("\"INNERTUBE_API_KEY\"\\s*:\\s*\"([^\"]+)\"")

    private enum class State { LIVE, OFFLINE, RESTRICTED, UNKNOWN }

    private sealed interface Ref {
        data class Video(val id: String) : Ref
        data class Channel(val path: String) : Ref
    }

    private data class YtStream(
        val id: String,
        val label: String,
        val protocol: String,
        val codec: String,
        val height: Int?,
        val frameRate: Double,
        val bitrate: Int?,
        val url: String,
        val mimeType: String
    )

    private data class Info(
        val videoId: String,
        val channelId: String,
        val title: String,
        val author: String,
        val description: String,
        val thumbnail: String?,
        val category: String?,
        val viewers: Long?,
        val state: State,
        val streams: List<YtStream>
    )

    /* ------------------------------------------------------------ 平台入口 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "youtu.be", "youtube.com", "youtube-nocookie.com")

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val videoId = resolveVideoId(url)
        val info = fetchPlayer(videoId, includeMedia = false)
        return toRoom(info, emptyList())
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val videoId = resolveVideoId(url)
        val info = fetchPlayer(videoId, includeMedia = true)
        val labels = info.streams.map { it.label }.distinct()
        val room = toRoom(info, labels)
        val streams = toLiveStreams(info)
        val note = when {
            info.state == State.RESTRICTED -> LiveErrorCode.NEED_LOGIN
            info.state != State.LIVE -> LiveErrorCode.OFFLINE
            streams.isEmpty() -> LiveErrorCode.EMPTY
            else -> null
        }
        return LiveSession(room, streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        val labels = room.nativeQualities.ifEmpty {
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
        val info = fetchPlayer(room.roomId, includeMedia = true)
        if (info.state != State.LIVE) return emptyList()
        val all = toLiveStreams(info)
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private fun toRoom(info: Info, nativeQualities: List<String>): LiveRoom = LiveRoom(
        platform = key,
        roomId = info.videoId,
        title = info.title,
        anchor = info.author,
        sourceUrl = videoUrl(info.videoId),
        coverUrl = info.thumbnail,
        area = info.category?.takeIf { it.isNotBlank() },
        online = info.viewers,
        isLiving = info.state == State.LIVE,
        nativeQualities = nativeQualities
    )

    private fun toLiveStreams(info: Info): List<LiveStream> {
        val headers = mediaHeaders(info.videoId)
        return info.streams.map { stream ->
            LiveStream(
                url = stream.url,
                mimeType = stream.mimeType,
                quality = stream.label,
                headers = headers
            )
        }.distinctBy { it.url }
    }

    /* ------------------------------------------------------------ 定位视频 */

    private suspend fun resolveVideoId(url: String): String {
        val ref = parseOrReference(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return when (ref) {
            is Ref.Video -> ref.id
            is Ref.Channel -> resolveChannel(ref)
        }
    }

    private fun parseOrReference(raw: String): Ref? {
        parseRef(raw)?.let { return it }
        normalizeVideoId(raw)?.let { return Ref.Video(it) }
        normalizeHandle(raw)?.let { return Ref.Channel("@$it") }
        return null
    }

    private fun parseRef(raw: String): Ref? {
        val uri = parseUri(raw.trim()) ?: return null
        val scheme = uri.scheme ?: return null
        if (!scheme.equals("http", true) && !scheme.equals("https", true)) return null
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (!officialHost(host)) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." }) return null

        if (host == "youtu.be") {
            if (segments.size != 1) return null
            val id = normalizeVideoId(segments[0]) ?: return null
            return Ref.Video(id)
        }
        if (segments.size == 1 && segments[0] == "watch") {
            val id = normalizeVideoId(ExtractHttp.queryParam(raw.trim(), "v").orEmpty()) ?: return null
            return Ref.Video(id)
        }
        if (segments.size == 2 && segments[0].equals("embed", true) && segments[1].equals("live_stream", true)) {
            val channelId = ExtractHttp.queryParam(raw.trim(), "channel").orEmpty()
            if (!CHANNEL_ID_RE.matches(channelId)) return null
            return Ref.Channel("channel/$channelId")
        }
        if (segments.size == 2 && segments[0].lowercase() in setOf("live", "embed", "v")) {
            val id = normalizeVideoId(segments[1]) ?: return null
            return Ref.Video(id)
        }
        return channelPath(segments)?.let { Ref.Channel(it) }
    }

    private fun channelPath(segments: List<String>): String? {
        if (segments.isEmpty() || segments.size > 3) return null
        val values = segments.toMutableList()
        if (values.last().equals("live", true)) values.removeAt(values.lastIndex)
        if (values.size == 1 && values[0].startsWith("@")) {
            val handle = normalizeHandle(values[0].substring(1)) ?: return null
            return "@$handle"
        }
        if (values.size != 2) return null
        val prefix = values[0].lowercase()
        val id = values[1]
        if (prefix == "channel" && CHANNEL_ID_RE.matches(id)) return "channel/$id"
        if ((prefix == "c" || prefix == "user") && CHANNEL_SEGMENT_RE.matches(id)) return "$prefix/$id"
        return null
    }

    private suspend fun resolveChannel(ref: Ref.Channel): String {
        val base = "$ORIGIN/${ref.path}"
        val candidates = LinkedHashSet<String>()
        candidates.add(base)
        if (!base.trimEnd('/').endsWith("/live")) candidates.add(base.trimEnd('/') + "/live")
        var lastError: LiveException? = null
        for (candidate in candidates) {
            try {
                val finalUrl = ExtractHttp.expand(candidate, pageHeaders(""))
                val finalRef = parseRef(finalUrl)
                if (finalRef is Ref.Video) return finalRef.id
                val body = getText(finalUrl, pageHeaders(""))
                videoIdFromPage(body)?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                lastError = e
            } catch (e: Exception) {
                lastError = LiveException(LiveErrorCode.NETWORK, cause = e)
            }
        }
        throw lastError ?: LiveException(LiveErrorCode.OFFLINE)
    }

    private fun videoIdFromPage(body: String): String? {
        for (pattern in listOf(CANONICAL_RE, CANONICAL_HREF_FIRST_RE)) {
            val href = pattern.find(body)?.groupValues?.getOrNull(1) ?: continue
            val ref = parseRef(href)
            if (ref is Ref.Video) return ref.id
        }
        val initialPlayer = embeddedObject(body, "ytInitialPlayerResponse")
        val details = initialPlayer.fieldObj("videoDetails")
        val playerId = normalizeVideoId(details.fieldStr("videoId"))
        if (playerId != null && details?.boolField("isLive") == true) return playerId
        val initialData = embeddedObject(body, "ytInitialData")
        return findLiveVideoId(initialData)
    }

    /* ------------------------------------------------------------ 播放器接口 */

    private suspend fun fetchPlayer(videoId: String, includeMedia: Boolean): Info {
        val id = normalizeVideoId(videoId) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val page = getText(videoUrl(id), pageHeaders(id))
        val initialPlayer = embeddedObject(page, "ytInitialPlayerResponse")
        val initialData = embeddedObject(page, "ytInitialData")
        val apiKey = API_KEY_RE.find(page)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: FALLBACK_API_KEY
        val api = postJson(
            "$ORIGIN/youtubei/v1/player?key=" + encodeUrl(apiKey),
            playerBody(id),
            pageHeaders(id) + mapOf("Accept" to "application/json", "Origin" to ORIGIN)
        )

        val details = merge(
            initialPlayer.fieldObj("videoDetails"),
            api.fieldObj("videoDetails")
        )
        val apiStatus = api.fieldObj("playabilityStatus")
        val initialStatus = initialPlayer.fieldObj("playabilityStatus")
        val status = if (apiStatus.fieldStr("status").isNotEmpty()) apiStatus else initialStatus
        val statusCode = status.fieldStr("status").uppercase()
        val reason = status.fieldStr("reason").lowercase()
        val micro = merge(
            initialPlayer.fieldObj("microformat")?.fieldObj("playerMicroformatRenderer"),
            api.fieldObj("microformat")?.fieldObj("playerMicroformatRenderer")
        )
        val liveDetails = micro.fieldObj("liveBroadcastDetails") ?: JsonObject()
        val isLive = details.boolField("isLive") || liveDetails.boolField("isLiveNow")
        val isLiveContent = isLive || details.boolField("isLiveContent") || details.boolField("isUpcoming") ||
            liveDetails.size() > 0
        val restricted = details.boolField("isPrivate") ||
            statusCode in setOf("LOGIN_REQUIRED", "AGE_CHECK_REQUIRED", "CONTENT_CHECK_REQUIRED") ||
            reason.contains("sign in") || reason.contains("private")
        if (reason.isNotEmpty() && regionBlocked(reason)) {
            throw LiveException(LiveErrorCode.REGION_BLOCKED)
        }
        val state = when {
            restricted -> State.RESTRICTED
            isLive && statusCode == "OK" -> State.LIVE
            isLiveContent || statusCode == "LIVE_STREAM_OFFLINE" -> State.OFFLINE
            statusCode.isEmpty() -> State.UNKNOWN
            else -> throw LiveException(LiveErrorCode.ROOM_MISSING)
        }

        val title = details.fieldStr("title").trim()
        val author = details.fieldStr("author").trim()
        if (title.isEmpty() && author.isEmpty() && state != State.RESTRICTED) {
            throw LiveException(LiveErrorCode.ROOM_MISSING)
        }
        val thumbnail = thumbnailFrom(details.get("thumbnail"))
            ?: thumbnailFrom(micro.get("thumbnail"))
        val streaming = api.fieldObj("streamingData")
        val streams = if (state == State.LIVE && includeMedia) {
            buildStreams(streaming, id)
        } else {
            emptyList()
        }
        return Info(
            videoId = id,
            channelId = details.fieldStr("channelId"),
            title = title.ifEmpty { author.ifEmpty { id } },
            author = author,
            description = details.fieldStr("shortDescription"),
            thumbnail = thumbnail,
            category = micro.fieldStr("category").trim().takeIf { it.isNotEmpty() },
            viewers = if (state == State.LIVE) currentViewers(initialData) else null,
            state = state,
            streams = streams
        )
    }

    private fun playerBody(videoId: String): String {
        val client = JsonObject().apply {
            addProperty("clientName", "ANDROID")
            addProperty("clientVersion", "21.08.266")
            addProperty("platform", "DESKTOP")
            addProperty("clientScreen", "EMBED")
            addProperty("clientFormFactor", "UNKNOWN_FORM_FACTOR")
            addProperty("browserName", "Chrome")
        }
        val user = JsonObject().apply { addProperty("lockedSafetyMode", false) }
        val request = JsonObject().apply { addProperty("useSsl", true) }
        val context = JsonObject().apply {
            add("client", client)
            add("user", user)
            add("request", request)
        }
        val root = JsonObject().apply {
            addProperty("videoId", videoId)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
            add("context", context)
        }
        return root.toString()
    }

    private fun regionBlocked(reason: String): Boolean =
        reason.contains("not available in your country") ||
            reason.contains("blocked it in your country") ||
            reason.contains("not available in your region")

    /* ------------------------------------------------------------ 线路 */

    private suspend fun buildStreams(streaming: JsonObject?, videoId: String): List<YtStream> {
        if (streaming == null) return emptyList()
        val result = ArrayList<YtStream>()
        val seen = HashSet<String>()
        val hlsRaw = streaming.fieldStr("hlsManifestUrl").trim()
        if (hlsRaw.isNotEmpty()) {
            val master = runCatching { mediaUri(hlsRaw) }.getOrNull()
            if (master != null) {
                var variants = emptyList<YtStream>()
                try {
                    val text = getText(master.toString(), mediaHeaders(videoId))
                    variants = parseHlsVariants(master, text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    variants = emptyList()
                }
                for (variant in variants) {
                    if (seen.add(variant.id)) result.add(variant)
                }
                if (result.none { it.protocol == "hls" } && seen.add("hls:auto")) {
                    result.add(
                        YtStream(
                            id = "hls:auto",
                            label = displayLabel("HLS Auto", "", "HLS"),
                            protocol = "hls",
                            codec = "",
                            height = null,
                            frameRate = 0.0,
                            bitrate = null,
                            url = master.toString(),
                            mimeType = LiveHttp.HLS_MIME
                        )
                    )
                }
            }
        }

        val formats = streaming.fieldArr("formats")
        if (formats != null && formats.size() <= 64) {
            for (i in 0 until formats.size()) {
                val format = formats.objAt(i) ?: continue
                val url = format.fieldStr("url").trim()
                val itag = format.intOf("itag") ?: continue
                val qualityLabel = format.fieldStr("qualityLabel").trim()
                if (url.isEmpty() || qualityLabel.isEmpty()) continue
                if (!mediaUriOrNull(url)) continue
                val id = "http:$itag"
                if (!seen.add(id)) continue
                val mimeRaw = format.fieldStr("mimeType")
                val codec = codecOf(mimeRaw)
                val mime = mimeRaw.substringBefore(';').trim().ifEmpty { "video/mp4" }
                result.add(
                    YtStream(
                        id = id,
                        label = displayLabel(qualityLabel, codec, "HTTP"),
                        protocol = "http",
                        codec = codec,
                        height = format.intOf("height"),
                        frameRate = format.doubleOf("fps") ?: 0.0,
                        bitrate = format.intOf("bitrate"),
                        url = url,
                        mimeType = mime
                    )
                )
            }
        }

        val dashRaw = streaming.fieldStr("dashManifestUrl").trim()
        if (dashRaw.isNotEmpty() && mediaUriOrNull(dashRaw) && seen.add("dash:auto")) {
            result.add(
                YtStream(
                    id = "dash:auto",
                    label = displayLabel("DASH Auto", "", "DASH"),
                    protocol = "dash",
                    codec = "",
                    height = null,
                    frameRate = 0.0,
                    bitrate = null,
                    url = dashRaw,
                    mimeType = "application/dash+xml"
                )
            )
        }

        result.sortWith(
            compareByDescending<YtStream> { qualitySort(it) }.thenBy { it.id }
        )
        return result
    }

    private fun parseHlsVariants(source: URI, text: String): List<YtStream> {
        if (text.length > MANIFEST_LIMIT) throw IllegalArgumentException("manifest too large")
        val lines = text.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || lines[0] != "#EXTM3U") throw IllegalArgumentException("not a master playlist")
        var pending: Map<String, String>? = null
        val result = ArrayList<YtStream>()
        val seen = HashSet<String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                if (pending != null || result.size >= 64) throw IllegalArgumentException("bad variant count")
                pending = parseAttributes(line.substring(18))
                continue
            }
            if (line.startsWith("#")) continue
            val attributes = pending ?: continue
            pending = null
            val height = RESOLUTION_RE.matchEntire(attributes["RESOLUTION"].orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            val frameRate = attributes["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0
            val bandwidth = attributes["BANDWIDTH"]?.toIntOrNull()
            val codec = codecOf(attributes["CODECS"].orEmpty())
            val frameId = if (frameRate > 30.0) frameRate.roundToInt().toString() else "0"
            val id = "hls:${height ?: 0}:$frameId:${codec.ifEmpty { "auto" }}"
            if (!seen.add(id)) throw IllegalArgumentException("duplicate variant")
            val resolved = runCatching { source.resolve(line) }.getOrNull()
            if (resolved == null || !mediaUriOrNull(resolved.toString())) {
                throw IllegalArgumentException("bad variant uri")
            }
            val url = resolved.toString()
            val rawLabel = if (height == null) "HLS Auto" else "${height}p" + (if (frameId == "0") "" else frameId)
            result.add(
                YtStream(
                    id = id,
                    label = displayLabel(rawLabel, codec, "HLS"),
                    protocol = "hls",
                    codec = codec,
                    height = height,
                    frameRate = frameRate,
                    bitrate = bandwidth,
                    url = url,
                    mimeType = LiveHttp.HLS_MIME
                )
            )
        }
        if (pending != null || result.isEmpty()) throw IllegalArgumentException("incomplete master playlist")
        return result
    }

    private fun parseAttributes(text: String): Map<String, String> {
        val values = LinkedHashMap<String, String>()
        var offset = 0
        while (offset < text.length) {
            val match = HLS_ATTRIBUTE_RE.matchAt(text, offset)
                ?: throw IllegalArgumentException("malformed attributes")
            val name = match.groupValues[1]
            if (values.containsKey(name)) throw IllegalArgumentException("duplicate attribute")
            val raw = match.groupValues[2]
            values[name] = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                raw.substring(1, raw.length - 1)
            } else {
                raw
            }
            offset = match.range.last + 1
        }
        return values
    }

    private fun qualitySort(stream: YtStream): Int {
        val height = stream.height ?: 0
        val fps = stream.frameRate.roundToInt().coerceIn(0, 999)
        val protocol = when (stream.protocol) {
            "hls" -> 30
            "http" -> 20
            "dash" -> 10
            else -> 0
        }
        return height * 1000 + fps + protocol
    }

    private fun displayLabel(rawLabel: String, codec: String, protocol: String): String {
        val parts = ArrayList<String>()
        parts.add(rawLabel)
        if (codec.isNotEmpty()) parts.add(codec.uppercase())
        parts.add(protocol)
        return parts.joinToString(" · ")
    }

    private fun codecOf(raw: String): String {
        val lower = raw.lowercase()
        if (lower.contains("av01")) return "av1"
        if (lower.contains("vp09") || lower.contains("vp9")) return "vp9"
        if (lower.contains("hev1") || lower.contains("hvc1")) return "h265"
        if (lower.contains("avc1") || lower.contains("h264")) return "h264"
        return ""
    }

    /* ------------------------------------------------------------ 页面提取 */

    private fun embeddedObject(text: String, marker: String): JsonObject {
        var offset = text.indexOf(marker)
        while (offset >= 0) {
            val start = text.indexOf('{', offset + marker.length)
            if (start < 0) break
            var depth = 0
            var quoted = false
            var escaped = false
            var index = start
            while (index < text.length) {
                val ch = text[index]
                if (quoted) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        quoted = false
                    }
                } else if (ch == '"') {
                    quoted = true
                } else if (ch == '{') {
                    depth += 1
                } else if (ch == '}') {
                    depth -= 1
                    if (depth == 0) {
                        val parsed = runCatching {
                            JsonParser.parseString(text.substring(start, index + 1)).asJsonObject
                        }.getOrNull()
                        if (parsed != null) return parsed
                        break
                    }
                }
                index += 1
            }
            offset = text.indexOf(marker, offset + marker.length)
        }
        return JsonObject()
    }

    private fun findLiveVideoId(root: JsonObject): String? {
        var visited = 0
        fun walk(value: com.google.gson.JsonElement?): String? {
            if (value == null) return null
            if (++visited > 250000) return null
            if (value.isJsonArray) {
                for (item in value.asJsonArray) {
                    walk(item)?.let { return it }
                }
            } else if (value.isJsonObject) {
                val obj = value.asJsonObject
                val id = normalizeVideoId(obj.fieldStr("videoId"))
                if (id != null && looksLive(obj)) return id
                for ((_, child) in obj.entrySet()) {
                    walk(child)?.let { return it }
                }
            }
            return null
        }
        return walk(root)
    }

    private fun looksLive(obj: JsonObject): Boolean {
        if (obj.boolField("isLive") || obj.boolField("isLiveNow")) return true
        val text = obj.toString().lowercase()
        return text.contains("badge_style_type_live_now") ||
            text.contains("thumbnail_overlay_time_status_style_live") ||
            text.contains("\"label\":\"live\"")
    }

    private fun currentViewers(initialData: JsonObject): Long? {
        var visited = 0
        fun walk(value: com.google.gson.JsonElement?): Long? {
            if (value == null) return null
            if (++visited > 250000) return null
            if (value.isJsonArray) {
                for (item in value.asJsonArray) {
                    walk(item)?.let { return it }
                }
            } else if (value.isJsonObject) {
                val obj = value.asJsonObject
                val renderer = obj.fieldObj("videoViewCountRenderer")
                if (renderer != null && renderer.boolField("isLive")) {
                    val text = runsText(renderer.get("viewCount"))
                    val digits = text.filter { it.isDigit() }
                    val number = digits.toLongOrNull()
                    if (number != null && number >= 0) return number
                }
                for ((_, child) in obj.entrySet()) {
                    walk(child)?.let { return it }
                }
            }
            return null
        }
        return walk(initialData)
    }

    private fun runsText(value: com.google.gson.JsonElement?): String {
        val map = value?.takeIf { it.isJsonObject }?.asJsonObject ?: return ""
        val simple = map.fieldStr("simpleText").trim()
        if (simple.isNotEmpty()) return simple
        val runs = map.fieldArr("runs") ?: return ""
        val builder = StringBuilder()
        for (i in 0 until runs.size()) {
            builder.append(runs.objAt(i)?.fieldStr("text").orEmpty())
        }
        return builder.toString()
    }

    private fun thumbnailFrom(value: com.google.gson.JsonElement?): String? {
        val obj = value?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val list = obj.fieldArr("thumbnails") ?: return null
        if (list.size() > 64) return null
        for (index in list.size() - 1 downTo 0) {
            val raw = list.objAt(index)?.fieldStr("url").orEmpty().trim()
            if (raw.isEmpty()) continue
            if (isImageUri(raw)) return raw
        }
        return null
    }

    /* ------------------------------------------------------------ 请求 / 小工具 */

    private fun pageHeaders(videoId: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Cookie" to "SOCS=CAI",
        "Referer" to if (videoId.isEmpty()) "$ORIGIN/" else videoUrl(videoId)
    )

    private fun mediaHeaders(videoId: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Referer" to videoUrl(videoId),
        "Origin" to ORIGIN
    )

    private suspend fun getText(url: String, headers: Map<String, String>): String =
        try {
            val text = ExtractHttp.getText(url, headers)
            if (text.length > RESPONSE_LIMIT) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            text
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }

    private suspend fun postJson(url: String, body: String, headers: Map<String, String>): JsonObject =
        try {
            ExtractHttp.postJson(url, body, headers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }

    private fun normalizeVideoId(raw: String): String? {
        val value = raw.trim()
        return if (VIDEO_ID_RE.matches(value)) value else null
    }

    private fun normalizeHandle(raw: String): String? {
        val value = raw.trim().removePrefix("@")
        if (value.length < 3 || value.length > 30) return null
        return if (HANDLE_RE.matches(value)) value else null
    }

    private fun videoUrl(videoId: String): String = "$ORIGIN/watch?v=$videoId"

    private fun officialHost(host: String): Boolean =
        host == "youtu.be" ||
            host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")

    private fun mediaHost(host: String): Boolean =
        host == "googlevideo.com" || host.endsWith(".googlevideo.com") ||
            host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")

    private fun imageHost(host: String): Boolean =
        host == "ytimg.com" || host.endsWith(".ytimg.com") ||
            host == "ggpht.com" || host.endsWith(".ggpht.com")

    private fun parseUri(raw: String): URI? {
        if (raw.isEmpty() || raw.length > 65536) return null
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return null
        return runCatching { URI(raw) }.getOrNull()
    }

    private fun mediaUri(raw: String): URI {
        val uri = parseUri(raw) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val host = uri.host?.lowercase() ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val scheme = uri.scheme ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (!scheme.equals("https", true) || !uri.rawUserInfo.isNullOrEmpty() ||
            !uri.rawFragment.isNullOrEmpty() || !mediaHost(host)
        ) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        return uri
    }

    private fun mediaUriOrNull(raw: String): Boolean =
        runCatching { mediaUri(raw) }.isSuccess

    private fun isImageUri(raw: String): Boolean {
        val uri = parseUri(raw) ?: return false
        val host = uri.host?.lowercase() ?: return false
        val scheme = uri.scheme ?: return false
        return scheme.equals("https", true) &&
            uri.rawUserInfo.isNullOrEmpty() &&
            uri.rawFragment.isNullOrEmpty() &&
            imageHost(host)
    }

    private fun merge(base: JsonObject?, overrides: JsonObject?): JsonObject {
        val out = JsonObject()
        base?.entrySet()?.forEach { (name, value) -> out.add(name, value) }
        overrides?.entrySet()?.forEach { (name, value) -> out.add(name, value) }
        return out
    }

    private fun JsonObject.boolField(name: String): Boolean {
        val element = get(name) ?: return false
        if (!element.isJsonPrimitive) return false
        if (element.asJsonPrimitive.isBoolean) {
            return runCatching { element.asBoolean }.getOrDefault(false)
        }
        val text = runCatching { element.asString }.getOrNull()?.trim()?.lowercase()
        return text == "true" || text == "1"
    }

    private fun JsonObject.intOf(name: String): Int? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching { element.asInt }.getOrNull()
    }

    private fun JsonObject.doubleOf(name: String): Double? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching { element.asDouble }.getOrNull()
    }
}
