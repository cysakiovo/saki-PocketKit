// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveAreaGroup
import com.saki.videocut.live.LiveAreaItem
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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Kick 直播（kick.com/<slug>）。
 *
 * Ported/adapted from pure_live lib/core/site/kick/kick_api.dart, kick_site.dart,
 * kick_hls.dart and kick_link.dart @ 8435e9e2 (AGPL-3.0). 该目录在 master @ 21a333f 之前
 * 已被移除，因此参考的是历史提交，而不是 21a333f 的树。
 *
 * 匿名公开链路：
 * - 房间：GET https://kick.com/api/v2/channels/<slug>，livestream 为 null / is_live=false /
 *   is_banned=true 即离线；playback_url 是 IVS HLS master。
 * - 线路：读 playback_url 的 master playlist，按 #EXT-X-STREAM-INF 展开各档（HLS）。
 * - 列表：GET /stream/livestreams/en?page=<n>&limit=30；搜索：GET /api/search?searched_word=；
 *   只有“公开列表”一个分区。
 * 注意：参考实现写明 Cloudflare 会对 dart:io 的 TLS 返回 403，所以它走 Android 原生 TLS 通道
 * （AndroidNativeHttp.getKickJson）。本类不复制任何 TLS 指纹绕过，只使用 App 现有的
 * OkHttp（Android 上即系统 Conscrypt TLS）正常请求；若设备上仍被 Cloudflare 拒绝，
 * 会以 SIGN_REQUIRED 失败，届时按 B 档处理。没有登录、Cookie 或签名。
 */
object KickLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_KICK

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://kick.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 30
    private const val MAX_PAGE = 1000
    private const val MANIFEST_LIMIT = 4 * 1024 * 1024
    private const val RESERVED_AREA = "public"

    private val SLUG_RE = Regex("^[a-z0-9_-]{1,100}$")
    private val RESERVED_SLUGS = setOf(
        "auth", "browse", "categories", "category", "dashboard", "following", "search", "settings",
        "video", "videos"
    )
    private val RESOLUTION_RE = Regex("^[1-9][0-9]{0,4}x([1-9][0-9]{0,4})$")
    private val ATTRIBUTE_RE = Regex("""([A-Z0-9-]+)=("[^"\r\n\u0000]*"|[^,\s"]+)(?:,|$)""")

    private data class Channel(
        val id: Long,
        val slug: String,
        val name: String,
        val avatar: String?,
        val isLive: Boolean,
        val isBanned: Boolean
    )

    private data class Live(
        val channel: Channel,
        val title: String,
        val cover: String?,
        val category: String?,
        val viewers: Long?,
        val mature: Boolean,
        val playbackUrl: String?
    )

    private data class Detail(val room: LiveRoom, val live: Live?)

    private data class Variant(
        val id: String,
        val label: String,
        val height: Int,
        val frameRate: Double,
        val bandwidth: Long,
        val url: String
    )

    /* ------------------------------------------------------------ 平台入口 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "kick.com")

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        fetchDetail(slugFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val slug = slugFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchDetail(slug)
        val live = detail.live
        if (live == null) return LiveSession(detail.room, emptyList(), LiveErrorCode.OFFLINE)
        val variants = fetchVariants(slug, live.playbackUrl)
        val streams = toStreams(variants, slug)
        val labels = variants.map { it.id }.distinct()
        return LiveSession(
            detail.room.copy(nativeQualities = labels),
            streams,
            if (streams.isEmpty()) LiveErrorCode.EMPTY else null
        )
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        val ids = room.nativeQualities.ifEmpty {
            val detail = fetchDetail(room.roomId)
            val live = detail.live ?: return emptyList()
            fetchVariants(room.roomId, live.playbackUrl).map { it.id }.distinct()
        }
        return ids.map { LiveQuality(id = it, label = qualityLabel(it)) }
    }

    override suspend fun streams(
        room: LiveRoom,
        quality: LiveQuality,
        auth: LiveAuth
    ): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val detail = fetchDetail(room.roomId)
        val live = detail.live ?: return emptyList()
        val all = toStreams(fetchVariants(room.roomId, live.playbackUrl), room.roomId)
        if (quality.isAll) return all
        val wanted = setOf(quality.id, quality.label, qualityLabel(quality.id), qualityLabel(quality.label))
        return all.filter { it.quality in wanted }
    }

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage =
        directory(page.coerceAtLeast(1))

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> = listOf(
        LiveAreaGroup(
            name = "Kick",
            areas = listOf(LiveAreaItem(id = RESERVED_AREA, name = "公开列表", group = "Kick"))
        )
    )

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        if (area.id != RESERVED_AREA) return LivePage(emptyList(), false)
        return directory(page.coerceAtLeast(1))
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        if (page != 1) return LivePage(emptyList(), false)
        val query = keyword.trim()
        if (query.isEmpty()) return LivePage(emptyList(), false)
        if (query.length > 50) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val root = getJson("$ORIGIN/api/search?searched_word=" + encodeUrl(query))
        val result = LinkedHashMap<String, LiveCard>()
        val lives = root.fieldObj("livestreams")?.fieldArr("tags")
        if (lives != null) {
            for (i in 0 until lives.size()) {
                val item = lives.objAt(i) ?: continue
                val live = parseLive(item, null, null) ?: continue
                result[live.channel.slug] = liveCard(live)
            }
        }
        val channels = root.fieldArr("channels")
        if (channels != null) {
            for (i in 0 until channels.size()) {
                val item = channels.objAt(i) ?: continue
                val channel = parseChannel(item, boolField(item, "isLive"), searchShape = true) ?: continue
                result.putIfAbsent(channel.slug, channelCard(channel))
            }
        }
        return LivePage(result.values.toList(), false)
    }

    /* ------------------------------------------------------------ 房间 */

    private suspend fun fetchDetail(slug: String): Detail {
        val root = getJson("$ORIGIN/api/v2/channels/$slug")
        val liveObj = root.fieldObj("livestream")
        val channel = parseChannel(root, liveObj != null, searchShape = false)
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (channel.slug != slug) throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (liveObj == null || channel.isBanned || !boolField(liveObj, "is_live")) {
            return Detail(baseRoom(channel), null)
        }
        val live = parseLive(liveObj, channel, root.fieldStr("playback_url"))
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val room = LiveRoom(
            platform = key,
            roomId = channel.slug,
            title = live.title.ifBlank { channel.name },
            anchor = channel.name,
            sourceUrl = roomUrl(channel.slug),
            coverUrl = live.cover ?: channel.avatar,
            area = live.category,
            online = live.viewers,
            isLiving = true
        )
        return Detail(room, live)
    }

    private fun baseRoom(channel: Channel): LiveRoom = LiveRoom(
        platform = key,
        roomId = channel.slug,
        title = channel.name,
        anchor = channel.name,
        sourceUrl = roomUrl(channel.slug),
        coverUrl = channel.avatar,
        isLiving = false
    )

    private fun parseChannel(data: JsonObject, isLive: Boolean, searchShape: Boolean): Channel? {
        val user = data.fieldObj("user") ?: return null
        val slug = normalizeSlug(data.fieldStr("slug")) ?: return null
        val id = longOf(data, "id") ?: return null
        val avatarRaw = when (searchShape) {
            true -> user.fieldStr("profilePic").ifBlank {
                user.fieldStr("profile_pic").ifBlank { user.fieldStr("profilepic") }
            }
            false -> user.fieldStr("profile_pic").ifBlank {
                user.fieldStr("profilePic").ifBlank { user.fieldStr("profilepic") }
            }
        }
        return Channel(
            id = id,
            slug = slug,
            name = user.fieldStr("username").ifBlank { slug },
            avatar = secureUrl(avatarRaw),
            isLive = isLive,
            isBanned = boolField(data, "is_banned")
        )
    }

    private fun parseLive(data: JsonObject, owner: Channel?, playbackOverride: String?): Live? {
        val channel = owner ?: parseChannel(data.fieldObj("channel") ?: return null, true, false) ?: return null
        val channelId = longOf(data, "channel_id") ?: return null
        val embeddedId = data.fieldObj("channel")?.let { longOf(it, "id") } ?: channel.id
        if (channelId != embeddedId || channelId != channel.id) return null
        val categories = data.fieldArr("categories")
        val category = if (categories != null && categories.size() > 0) {
            categories.objAt(0)?.fieldStr("name")?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val showViewCount = boolOrNull(data, "show_view_count")
        val viewers = if (showViewCount == false) null else longOf(data, "viewer_count") ?: longOf(data, "viewers")
        val play = playbackOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: data.fieldObj("channel")?.fieldStr("playback_url")?.trim()?.takeIf { it.isNotEmpty() }
        val thumbnail = data.get("thumbnail")
        val coverRaw = when {
            thumbnail == null || thumbnail.isJsonNull -> ""
            thumbnail.isJsonObject -> {
                val obj = thumbnail.asJsonObject
                obj.fieldStr("url").ifBlank { obj.fieldStr("src") }
            }
            thumbnail.isJsonPrimitive -> runCatching { thumbnail.asString }.getOrDefault("")
            else -> ""
        }
        return Live(
            channel = channel,
            title = data.fieldStr("session_title").trim(),
            cover = secureUrl(coverRaw),
            category = category,
            viewers = viewers,
            mature = boolField(data, "is_mature"),
            playbackUrl = play
        )
    }

    /* ------------------------------------------------------------ 列表 / 搜索 */

    private suspend fun directory(page: Int): LivePage {
        if (page > MAX_PAGE) return LivePage(emptyList(), false)
        val root = getJson("$ORIGIN/stream/livestreams/en?page=$page&limit=$PAGE_SIZE")
        if (root.fieldInt("current_page", page) != page) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val list = root.fieldArr("data") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val live = parseLive(item, null, null) ?: continue
            cards.add(liveCard(live))
        }
        val next = root.get("next_page_url")
        val hasMore = next != null && !next.isJsonNull && cards.isNotEmpty()
        return LivePage(cards.distinctBy { it.roomId }, hasMore)
    }

    private fun liveCard(live: Live): LiveCard = LiveCard(
        platform = key,
        roomId = live.channel.slug,
        title = live.title.ifBlank { live.channel.name },
        anchor = live.channel.name,
        sourceUrl = roomUrl(live.channel.slug),
        coverUrl = live.cover ?: live.channel.avatar,
        avatarUrl = live.channel.avatar,
        area = live.category,
        online = live.viewers
    )

    private fun channelCard(channel: Channel): LiveCard = LiveCard(
        platform = key,
        roomId = channel.slug,
        title = channel.name,
        anchor = channel.name,
        sourceUrl = roomUrl(channel.slug),
        coverUrl = channel.avatar,
        avatarUrl = channel.avatar
    )

    /* ------------------------------------------------------------ 线路 */

    private suspend fun fetchVariants(slug: String, playbackUrl: String?): List<Variant> {
        val url = playbackUrl?.trim().orEmpty()
        if (url.isEmpty()) return emptyList()
        val source = mediaUri(url) ?: return emptyList()
        val text = getText(url, apiHeaders())
        return parseMaster(source, text)
    }

    private fun parseMaster(source: URI, text: String): List<Variant> {
        if (text.length > MANIFEST_LIMIT) return emptyList()
        val lines = text.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || lines[0] != "#EXTM3U") return emptyList()
        var pending: Map<String, String>? = null
        val result = ArrayList<Variant>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                if (pending != null || result.size >= 32) return emptyList()
                pending = parseAttributes(line.substring(18)) ?: return emptyList()
                continue
            }
            if (line.startsWith("#")) {
                if (pending != null) return emptyList()
                continue
            }
            val attributes = pending ?: continue
            pending = null
            val resolution = RESOLUTION_RE.matchEntire(attributes["RESOLUTION"].orEmpty()) ?: continue
            val bandwidth = attributes["BANDWIDTH"]?.toLongOrNull() ?: continue
            if (bandwidth <= 0) continue
            val frameRate = attributes["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0
            if (!frameRate.isFinite() || frameRate < 0.0) continue
            val height = resolution.groupValues[1].toIntOrNull() ?: continue
            val uri = runCatching { source.resolve(line) }.getOrNull() ?: continue
            if (mediaUri(uri.toString()) == null) continue
            val id = height.toString() + "p" + if (frameRate >= 50.0) "60" else ""
            result.add(
                Variant(
                    id = id,
                    label = qualityLabel(id),
                    height = height,
                    frameRate = frameRate,
                    bandwidth = bandwidth,
                    url = uri.toString()
                )
            )
        }
        if (pending != null || result.isEmpty()) return emptyList()
        val sorted = result.sortedWith(
            compareByDescending<Variant> { it.height * 10_000_000L + it.bandwidth }
                .thenByDescending { it.frameRate }
        )
        val seen = HashSet<String>()
        return sorted.filter { seen.add(it.id) }
    }

    private fun parseAttributes(value: String): Map<String, String>? {
        if (value.endsWith(",")) return null
        val attributes = LinkedHashMap<String, String>()
        var offset = 0
        while (offset < value.length) {
            val match = ATTRIBUTE_RE.matchAt(value, offset) ?: return null
            val name = match.groupValues[1]
            if (attributes.containsKey(name)) return null
            val raw = match.groupValues[2]
            attributes[name] = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                raw.substring(1, raw.length - 1)
            } else {
                raw
            }
            offset = match.range.last + 1
        }
        return attributes
    }

    private fun toStreams(variants: List<Variant>, slug: String): List<LiveStream> {
        val headers = mediaHeaders(slug)
        return variants.map {
            LiveStream(url = it.url, mimeType = LiveHttp.HLS_MIME, quality = it.label, headers = headers)
        }.distinctBy { it.url }
    }

    private fun qualityLabel(id: String): String = "$id · HLS"

    /* ------------------------------------------------------------ HTTP */

    private fun apiHeaders(): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "en-US,en;q=0.9",
        "Origin" to ORIGIN,
        "Referer" to "$ORIGIN/"
    )

    private fun mediaHeaders(slug: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Origin" to ORIGIN,
        "Referer" to "$ORIGIN/$slug/"
    )

    private suspend fun getJson(url: String): JsonObject {
        val text = getText(url, apiHeaders())
        return runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
    }

    private suspend fun getText(url: String, headers: Map<String, String>): String =
        suspendCancellableCoroutine { cont ->
            val builder = Request.Builder().url(url)
            headers.forEach { (name, value) -> builder.header(name, value) }
            val call = ExtractHttp.client.newCall(builder.get().build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(LiveException(LiveErrorCode.NETWORK, cause = e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        if (!r.isSuccessful) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    LiveException(
                                        when (r.code) {
                                            401, 403 -> LiveErrorCode.SIGN_REQUIRED
                                            404 -> LiveErrorCode.ROOM_MISSING
                                            429 -> LiveErrorCode.SEARCH_BUSY
                                            else -> LiveErrorCode.NETWORK
                                        },
                                        r.code
                                    )
                                )
                            }
                            return
                        }
                        val text = r.body?.string().orEmpty()
                        if (cont.isActive) cont.resume(text)
                    }
                }
            })
        }

    /* ------------------------------------------------------------ 小工具 */

    private fun slugFromUrl(url: String): String? {
        val uri = runCatching { URI(LiveHttp.asUrl(url)) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "kick.com" && host != "www.kick.com") return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size != 1) return null
        val slug = runCatching { URLDecoder.decode(segments[0], "UTF-8") }.getOrDefault(segments[0])
        return normalizeSlug(slug)
    }

    private fun normalizeSlug(raw: String): String? {
        val slug = raw.trim().lowercase()
        if (slug.isEmpty() || slug.length > 100) return null
        if (slug in RESERVED_SLUGS) return null
        return if (SLUG_RE.matches(slug)) slug else null
    }

    private fun roomUrl(slug: String): String = "$ORIGIN/$slug"

    private fun mediaUri(raw: String): URI? {
        if (raw.isEmpty() || raw.length > 65536) return null
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val scheme = uri.scheme ?: return null
        if (!scheme.equals("https", true)) return null
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) return null
        if (host != "live-video.net" && !host.endsWith(".live-video.net")) return null
        return uri
    }

    private fun boolField(obj: JsonObject, name: String): Boolean = boolOrNull(obj, name) == true

    private fun boolOrNull(obj: JsonObject, name: String): Boolean? {
        val element = obj.get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isBoolean) return runCatching { primitive.asBoolean }.getOrNull()
        val text = runCatching { primitive.asString }.getOrNull()?.trim()?.lowercase() ?: return null
        return when (text) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

    private fun longOf(obj: JsonObject, name: String): Long? {
        val element = obj.get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching { element.asLong }.getOrNull()
            ?: runCatching { element.asString.trim().toLongOrNull() }.getOrNull()
    }
}
