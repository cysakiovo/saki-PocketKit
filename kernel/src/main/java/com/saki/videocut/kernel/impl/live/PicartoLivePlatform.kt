// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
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
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException

/**
 * Picarto 直播（picarto.tv/<channel>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/picarto/picarto_api.dart,
 * picarto_hls.dart and picarto_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需登录：
 * - 列表：https://ptvintern.picarto.tv/api/explore?type=stream（只取 adult=false 且正在直播）
 * - 频道：/api/channel/detail/<channel>（channel + getMultiStreams + getLoadBalancerUrl）
 * - 分类：/api/languages-categories（areaId 为分类数字 id）
 * - 搜索：/api/search?type=searchProfiles（含离线频道，只给频道卡片）
 * - 线路：getMultiStreams 给出 stream_name，master 为
 *   https://<origin>.picarto.tv/stream/hls/<stream_name>/index.m3u8；
 *   再读 master 展开各档位（有外挂音轨或无变体时只给 master 自适应一档）。
 * 频道页、master 与 API 均带 Origin/Referer；不破解私有频道（private=true）。
 */
object PicartoLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_PICARTO

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://picarto.tv"
    private const val API_ORIGIN = "https://ptvintern.picarto.tv"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 30
    private const val SEARCH_PAGE_SIZE = 20
    private const val MAX_PAGE = 10000
    private const val MANIFEST_LIMIT = 1024 * 1024
    private const val QUALITY_AUTO = "master"
    private const val QUALITY_AUTO_LABEL = "HLS Auto"

    private val CHANNEL_RE = Regex("^[a-zA-Z0-9_]{1,50}$")
    private val RESERVED_CHANNELS = setOf(
        "explore", "search", "settings", "login", "signup", "register",
        "password", "terms", "privacy", "help", "about"
    )
    private val ORIGIN_RE = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
    private val STREAM_NAME_RE = Regex("^[a-zA-Z0-9_+-]{1,150}$")
    private val RESOLUTION_RE = Regex("^([1-9][0-9]*)x([1-9][0-9]*)$")
    private val ATTRIBUTE_RE = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

    private data class Channel(
        val name: String,
        val id: Long,
        val online: Boolean,
        val isPrivate: Boolean,
        val title: String,
        val avatar: String?,
        val cover: String?,
        val area: String?,
        val viewers: Long?,
        val totalViews: Long?
    )

    private data class Detail(val room: LiveRoom, val master: String?, val channel: Channel)

    private class HlsGroup(
        val label: String,
        var bandwidth: Long,
        val urls: LinkedHashSet<String> = LinkedHashSet()
    )

    private data class Manifest(val label: String, val urls: List<String>)

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "picarto.tv")

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        fetchDetail(channelFromUrl(url)).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val detail = fetchDetail(channelFromUrl(url))
        if (detail.master == null) {
            val note = when {
                !detail.channel.online -> LiveErrorCode.OFFLINE
                detail.channel.isPrivate -> LiveErrorCode.NEED_LOGIN
                else -> LiveErrorCode.PLATFORM_CHANGED
            }
            return LiveSession(detail.room, emptyList(), note)
        }
        return try {
            val streams = fetchStreams(detail.master)
            LiveSession(detail.room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            LiveSession(detail.room, emptyList(), e.code)
        }
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        val detail = fetchDetail(channelOf(room))
        if (detail.master == null) return emptyList()
        return try {
            fetchStreams(detail.master).distinctBy { it.quality }.map { stream ->
                val id = if (stream.quality == QUALITY_AUTO_LABEL) QUALITY_AUTO else stream.quality
                LiveQuality(id = id, label = stream.quality)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            emptyList()
        }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val detail = fetchDetail(channelOf(room))
        if (detail.master == null) {
            if (detail.channel.isPrivate) throw LiveException(LiveErrorCode.NEED_LOGIN)
            return emptyList()
        }
        val streams = fetchStreams(detail.master)
        if (quality.isAll) return streams
        return streams.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private fun channelOf(room: LiveRoom): String =
        channelName(room.roomId) ?: throw LiveException(LiveErrorCode.URL_INVALID)

    private suspend fun fetchDetail(name: String): Detail {
        val root = LiveHttp.json("$API_ORIGIN/api/channel/detail/${encodeUrl(name)}", apiHeaders())
        val channelNode = root.fieldObj("channel") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val channel = parseChannel(channelNode, expectedName = name, detail = true)
        var cover = channel.cover
        if (!channel.online || channel.isPrivate) {
            return Detail(channel.toRoom(), null, channel)
        }
        val origin = root.fieldObj("getLoadBalancerUrl")?.fieldStr("origin").orEmpty()
        if (!ORIGIN_RE.matches(origin) || origin.length > 63) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val streams = root.fieldObj("getMultiStreams")?.fieldArr("streams")
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val matches = ArrayList<JsonObject>()
        for (i in 0 until streams.size()) {
            val item = streams.objAt(i) ?: continue
            if (item.stringOrEmpty("channelId") == channel.id.toString()) matches.add(item)
        }
        if (matches.size != 1) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val stream = matches.single()
        val streamName = stream.fieldStr("stream_name")
        if (!STREAM_NAME_RE.matches(streamName)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val streamCover = imageUrl(stream.fieldStr("thumbnail_image"))
        if (streamCover != null) cover = streamCover
        val master = "https://$origin.picarto.tv/stream/hls/$streamName/index.m3u8"
        val room = channel.toRoom().copy(coverUrl = cover ?: channel.cover)
        return Detail(room, master, channel)
    }

    private suspend fun fetchStreams(master: String): List<LiveStream> {
        val content = try {
            ExtractHttp.getText(master, mediaHeaders())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        val manifest = parseHls(content, master)
        return manifest.flatMap { group ->
            group.urls.map { url ->
                LiveStream(
                    url = url,
                    mimeType = LiveHttp.HLS_MIME,
                    quality = group.label,
                    headers = mediaHeaders()
                )
            }
        }.distinctBy { it.url }
    }

    /* ------------------------------------------------------------ 列表 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage =
        fetchDirectory(page, PAGE_SIZE, categoryId = null)

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val root = LiveHttp.json("$API_ORIGIN/api/languages-categories", apiHeaders())
        val rows = root.fieldArr("categories") ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val areas = ArrayList<LiveAreaItem>()
        areas.add(LiveAreaItem(id = AREA_PUBLIC, name = "Public directory", group = "Picarto"))
        for (i in 0 until rows.size()) {
            val item = rows.objAt(i) ?: continue
            val id = item.fieldInt("id", -1)
            val label = item.fieldStr("label").trim()
            if (id <= 0 || label.isEmpty()) continue
            areas.add(LiveAreaItem(id = id.toString(), name = label, group = "Picarto"))
            if (areas.size >= 200) break
        }
        return listOf(LiveAreaGroup(name = "Picarto", areas = areas))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        if (area.id == AREA_PUBLIC) return fetchDirectory(page, PAGE_SIZE, categoryId = null)
        val id = area.id.toIntOrNull() ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        if (id <= 0) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return fetchDirectory(page, PAGE_SIZE, categoryId = id)
    }

    private suspend fun fetchDirectory(page: Int, pageSize: Int, categoryId: Int?): LivePage {
        val safePage = page.coerceAtLeast(1)
        if (safePage > MAX_PAGE) return LivePage(emptyList(), false)
        val params = ArrayList<Pair<String, String>>()
        params.add("first" to pageSize.toString())
        params.add("page" to safePage.toString())
        params.add("filter_params[adult]" to "false")
        params.add("order_by[field]" to "viewers")
        params.add("order_by[order]" to "DESC")
        params.add("type" to "stream")
        if (categoryId != null) {
            params.add("filter_params[languages]" to "")
            params.add("filter_params[categories]" to "$categoryId: true")
        }
        val root = LiveHttp.json(buildUrl("$API_ORIGIN/api/explore", params), apiHeaders())
        val rows = root.fieldArr("data") ?: return LivePage(emptyList(), false)
        val currentPage = root.fieldInt("current_page", safePage)
        if (currentPage != safePage) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val lastPage = root.fieldInt("last_page", safePage)
        val cards = ArrayList<LiveCard>()
        val seen = HashSet<String>()
        for (i in 0 until rows.size()) {
            val row = rows.objAt(i) ?: continue
            if (jsonBool(row, "adult") == true) continue
            if (categoryId != null && !hasCategory(row, categoryId)) continue
            val channel = try {
                parseChannel(row, expectedName = null, detail = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                continue
            }
            if (!channel.online || channel.isPrivate) continue
            if (!seen.add(channel.name.lowercase())) continue
            cards.add(channel.toCard())
        }
        return LivePage(cards, safePage < lastPage)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val query = keyword.trim()
        val safePage = page.coerceAtLeast(1)
        if (query.isEmpty() || query.length > 100 || safePage > MAX_PAGE) {
            return LivePage(emptyList(), false)
        }
        val url = buildUrl(
            "$API_ORIGIN/api/search",
            listOf(
                "first" to SEARCH_PAGE_SIZE.toString(),
                "page" to safePage.toString(),
                "q" to query,
                "type" to "searchProfiles",
                "tag_search" to "false"
            )
        )
        val root = LiveHttp.json(url, apiHeaders())
        val rows = root.fieldObj("searchProfiles")?.fieldArr("data")
            ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        val seen = HashSet<String>()
        for (i in 0 until rows.size()) {
            val row = rows.objAt(i) ?: continue
            val name = channelName(row.fieldStr("name")) ?: continue
            if (!seen.add(name.lowercase())) continue
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_PICARTO,
                    roomId = name,
                    title = name,
                    anchor = name,
                    sourceUrl = "$ORIGIN/$name",
                    avatarUrl = imageUrl(row.fieldStr("avatar"))
                )
            )
            if (cards.size >= SEARCH_PAGE_SIZE) break
        }
        return LivePage(cards, rows.size() >= SEARCH_PAGE_SIZE)
    }

    /* ------------------------------------------------------------ HLS 解析 */

    private fun parseHls(content: String, master: String): List<Manifest> {
        if (content.length > MANIFEST_LIMIT) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val lines = content.lines()
        if (lines.firstOrNull { it.isNotBlank() }?.trim() != "#EXTM3U") {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val groups = LinkedHashMap<String, HlsGroup>()
        var pending: Map<String, String>? = null
        var externalAudio = false
        var hasMedia = false
        var hasMediaUri = false
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO") && line.contains("URI=")) {
                externalAudio = true
            }
            if (line.startsWith("#EXTINF:")) hasMedia = true
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                if (pending != null) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                pending = parseAttributes(line.substring("#EXT-X-STREAM-INF:".length))
                continue
            }
            if (line.isEmpty() || line.startsWith("#")) continue
            if (pending == null) {
                if (hasMedia) {
                    resolveMedia(master, line) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                    hasMediaUri = true
                }
                continue
            }
            val attributes = pending
            pending = null
            val url = resolveMedia(master, line) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val resolution = attributes["RESOLUTION"].orEmpty()
            val size = RESOLUTION_RE.find(resolution)
            if (resolution.isNotEmpty() && size == null) {
                throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            }
            val bandwidth = attributes["BANDWIDTH"]?.toLongOrNull()
            if (bandwidth == null || bandwidth <= 0L) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val frameRate = attributes["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0
            if (!frameRate.isFinite() || frameRate < 0.0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val label = if (size == null) {
                "HLS " + String.format(Locale.US, "%.1f", bandwidth / 1_000_000.0) + " Mbps"
            } else {
                val height = size.groupValues[2]
                val fps = if (frameRate > 0.0) {
                    val number = if (frameRate == Math.rint(frameRate)) frameRate.toInt().toString() else frameRate.toString()
                    " ${number}fps"
                } else {
                    ""
                }
                "${height}p$fps"
            }
            val group = groups.getOrPut(label) { HlsGroup(label = label, bandwidth = bandwidth) }
            if (bandwidth > group.bandwidth) group.bandwidth = bandwidth
            group.urls.add(url)
            if (groups.size > 100) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        if (pending != null || (groups.isEmpty() && !hasMediaUri)) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        if (externalAudio || groups.isEmpty()) {
            return listOf(Manifest(label = QUALITY_AUTO_LABEL, urls = listOf(master)))
        }
        return groups.values
            .sortedByDescending { it.bandwidth }
            .map { Manifest(label = it.label, urls = it.urls.toList()) }
    }

    private fun parseAttributes(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (match in ATTRIBUTE_RE.findAll(raw)) {
            var value = match.groupValues[2]
            if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length - 1)
            }
            result[match.groupValues[1]] = value
        }
        return result
    }

    private fun resolveMedia(master: String, raw: String): String? {
        val resolved = runCatching { URI(master).resolve(raw.trim()) }.getOrNull() ?: return null
        val scheme = resolved.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (resolved.host.isNullOrEmpty() || !resolved.userInfo.isNullOrEmpty()) return null
        if (resolved.fragment != null) return null
        return resolved.toString()
    }

    /* ------------------------------------------------------------ 解析 / 请求 */

    private fun parseChannel(node: JsonObject, expectedName: String?, detail: Boolean): Channel {
        val name = channelName(node.fieldStr("name")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (expectedName != null && !name.equals(expectedName, ignoreCase = true)) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val id = node.fieldInt("id", -1).toLong()
        if (id <= 0L) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val online = jsonBool(node, "online") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val isPrivate = if (detail) {
            jsonBool(node, "private") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        } else {
            false
        }
        val categories = node.fieldArr("categories")
        val area = if (categories == null) {
            null
        } else {
            val labels = ArrayList<String>()
            for (i in 0 until categories.size()) {
                val item = categories.objAt(i) ?: continue
                val label = item.fieldStr("name").trim()
                if (label.isNotEmpty()) labels.add(label)
            }
            labels.joinToString(" / ").ifEmpty { null }
        }
        val viewers = node.fieldInt("viewers", -1).takeIf { it >= 0 }?.toLong()
        val total = node.fieldInt("total_views", -1).takeIf { it >= 0 }?.toLong()
        return Channel(
            name = name,
            id = id,
            online = online,
            isPrivate = isPrivate,
            title = node.fieldStr("title").trim(),
            avatar = imageUrl(node.fieldStr("avatar")),
            cover = imageUrl(node.fieldStr("image_thumbnail")),
            area = area,
            viewers = viewers,
            totalViews = total
        )
    }

    private fun Channel.toRoom(): LiveRoom = LiveRoom(
        platform = LiveHttp.PLATFORM_PICARTO,
        roomId = name,
        title = title.ifEmpty { name },
        anchor = name,
        sourceUrl = "$ORIGIN/$name",
        coverUrl = cover,
        area = area,
        online = viewers,
        isLiving = online,
        nativeQualities = if (online && !isPrivate) listOf(QUALITY_AUTO) else emptyList()
    )

    private fun Channel.toCard(): LiveCard = LiveCard(
        platform = LiveHttp.PLATFORM_PICARTO,
        roomId = name,
        title = title.ifEmpty { name },
        anchor = name,
        sourceUrl = "$ORIGIN/$name",
        coverUrl = cover,
        avatarUrl = avatar,
        area = area,
        online = viewers
    )

    private fun hasCategory(row: JsonObject, categoryId: Int): Boolean {
        val categories = row.fieldArr("categories") ?: return false
        for (i in 0 until categories.size()) {
            val item = categories.objAt(i) ?: continue
            if (item.fieldInt("id", -1) == categoryId) return true
        }
        return false
    }

    fun channelFromUrl(url: String): String =
        channelName(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)

    fun channelName(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        if (CHANNEL_RE.matches(value)) {
            return value.takeIf { !RESERVED_CHANNELS.contains(it.lowercase()) }
        }
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()
        if (host != "picarto.tv" && host != "www.picarto.tv") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != (if (scheme == "https") 443 else 80)) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size != 1) return null
        val name = segments.single()
        if (!CHANNEL_RE.matches(name)) return null
        return name.takeIf { !RESERVED_CHANNELS.contains(it.lowercase()) }
    }

    private fun apiHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "$ORIGIN/", ua = UA, extra = mapOf("Origin" to ORIGIN))

    private fun mediaHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "$ORIGIN/", ua = UA, extra = mapOf("Origin" to ORIGIN))

    private fun imageUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 8192) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrEmpty() || !uri.userInfo.isNullOrEmpty()) return null
        return secureUrl(value)
    }

    private fun jsonBool(obj: JsonObject, name: String): Boolean? {
        val element = obj.get(name) ?: return null
        if (!element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isBoolean) return primitive.asBoolean
        if (primitive.isString) {
            return when (primitive.asString.trim().lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
        }
        return null
    }

    private fun buildUrl(base: String, params: List<Pair<String, String>>): String {
        if (params.isEmpty()) return base
        return base + "?" + params.joinToString("&") { (key, value) ->
            encodeUrl(key) + "=" + encodeUrl(value)
        }
    }

    private const val AREA_PUBLIC = "live"
}
