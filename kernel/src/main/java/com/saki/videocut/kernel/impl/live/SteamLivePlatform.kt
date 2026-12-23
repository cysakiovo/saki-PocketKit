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
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldStr
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * Steam Broadcast（steamcommunity.com/broadcast/watch/<steamId>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/steambroadcast/steam_broadcast_api.dart,
 * steam_broadcast_link.dart and steam_broadcast_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需登录：
 * - 房间信息：观看页的 application_config[data-broadcastsinfo] + /broadcast/getbroadcastmpd/；
 * - 线路：getbroadcastmpd 返回的 hls_url 即 HLS master（可能带 cdn_auth_url_parameters）；
 * - 列表：/apps/allcontenthome 的广播 tab HTML（.Broadcast_Card）。
 * 清单只给 auto 一档；Steam 的公开页不提供独立清晰度选择。
 * 订阅限定（missing_subscription）与受限账号不取流，分别按需登录 / 不可用上报。
 * 页面解析依赖 Steam 的 class 名（参考实现对同一套选择器做了严格校验），
 * 若页面改版会得到空列表而不是假数据。
 */
object SteamLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_STEAM

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://steamcommunity.com"
    private const val WATCH_PATH = "/broadcast/watch/"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"
    private const val DEFAULT_ANCHOR = "Steam broadcaster"
    private const val DEFAULT_TITLE = "Steam Broadcast"
    private const val PAGE_SIZE = 10
    private const val MAX_PAGE = 10000

    private val STEAM_ID_RE = Regex("^7656119[0-9]{10}$")
    private val WATCH_LINK_RE = Regex("/broadcast/watch/(7656119[0-9]{10})")
    private val BROADCAST_TITLE_RE =
        Regex("^Steam Community\\s*::\\s*(.+?)\\s*::\\s*Broadcast$", RegexOption.IGNORE_CASE)
    private val VIEWER_RE =
        Regex("^\\s*([0-9][0-9,._\\s]*)\\s+viewers?\\b", RegexOption.IGNORE_CASE)
    private val AVATAR_PATH_RE = Regex("^/([0-9a-f]{40})(?:_medium|_full)?\\.jpg$")
    private val MEDIA_PATH_RE =
        Regex("^/broadcast/([0-9]{17})/[1-9][0-9]{0,19}/hls_manifest/0/([^/]+)/master\\.m3u8$")
    private val ORIGIN_QUERY_RE = Regex("(?i)(?:^|&)broadcast_origin=([^&#]*)")
    private val WHITESPACE_RE = Regex("\\s+")

    private const val DEFAULT_AVATAR = "fef49e7fa7e1997310d705b2a6158ff8dc1cdfeb"

    private data class SteamBroadcast(
        val steamId: String,
        val broadcaster: String,
        val title: String,
        val game: String,
        val cover: String?,
        val avatar: String?,
        val viewers: Long?,
        val live: Boolean,
        val playable: Boolean,
        val master: String?,
        val requiresLogin: Boolean,
        val restricted: Boolean
    )

    private data class SteamDetail(
        val room: LiveRoom,
        val master: String?,
        val requiresLogin: Boolean,
        val restricted: Boolean
    )

    private data class DirectoryPage(
        val cards: List<LiveCard>,
        val hasMore: Boolean
    )

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "steamcommunity.com")

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        fetchDetail(steamIdFromUrl(url)).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val detail = fetchDetail(steamIdFromUrl(url))
        if (detail.master == null) {
            return LiveSession(detail.room, emptyList(), noteFor(detail))
        }
        return LiveSession(detail.room, listOf(hlsStream(detail.room.roomId, detail.master)), null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        if (room.isLiving) listOf(LiveQuality(QUALITY_AUTO, "自动")) else emptyList()

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!quality.isAll && quality.id != QUALITY_AUTO && quality.label != "自动") return emptyList()
        val steamId = parseSteamId(room.roomId) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchDetail(steamId)
        if (detail.requiresLogin) throw LiveException(LiveErrorCode.NEED_LOGIN)
        if (detail.restricted) throw LiveException(LiveErrorCode.NEED_LOGIN)
        if (detail.master == null) {
            if (detail.room.isLiving) throw LiveException(LiveErrorCode.OFFLINE)
            return emptyList()
        }
        return listOf(hlsStream(steamId, detail.master))
    }

    private suspend fun fetchDetail(steamId: String): SteamDetail {
        val watch = getText(watchUrl(steamId), roomHeaders(steamId))
        val config = extractBroadcastConfig(watch)
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (config.fieldStr("steamid") != steamId) {
            throw LiveException(LiveErrorCode.ROOM_MISSING)
        }
        val broadcaster = parseBroadcaster(watch)
        val root = LiveHttp.json(broadcastApiUrl(steamId), roomHeaders(steamId, json = true))
        val broadcast = parseBroadcast(root, steamId, broadcaster)

        val room = LiveRoom(
            platform = LiveHttp.PLATFORM_STEAM,
            roomId = steamId,
            title = broadcast.title,
            anchor = broadcast.broadcaster,
            sourceUrl = watchUrl(steamId),
            coverUrl = broadcast.cover,
            area = broadcast.game.ifEmpty { null },
            online = broadcast.viewers,
            isLiving = broadcast.live,
            nativeQualities = if (broadcast.playable && broadcast.master != null) listOf(QUALITY_AUTO) else emptyList()
        )
        return SteamDetail(
            room = room,
            master = broadcast.master,
            requiresLogin = broadcast.requiresLogin,
            restricted = broadcast.restricted
        )
    }

    private fun noteFor(detail: SteamDetail): LiveErrorCode = when {
        detail.requiresLogin -> LiveErrorCode.NEED_LOGIN
        detail.restricted -> LiveErrorCode.NEED_LOGIN
        !detail.room.isLiving -> LiveErrorCode.OFFLINE
        else -> LiveErrorCode.PLATFORM_CHANGED
    }

    private fun hlsStream(steamId: String, master: String): LiveStream =
        LiveStream(
            url = master,
            mimeType = LiveHttp.HLS_MIME,
            quality = "自动",
            headers = mediaHeaders(steamId)
        )

    /* ------------------------------------------------------------ 推荐 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        if (safePage > MAX_PAGE) return LivePage(emptyList(), false)
        val directory = fetchDirectory(safePage)
        return LivePage(directory.cards, directory.hasMore)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> =
        listOf(
            LiveAreaGroup(
                name = "Steam Broadcasts",
                areas = listOf(
                    LiveAreaItem(
                        id = AREA_TRENDING,
                        name = "Trending Broadcasts",
                        group = "Steam Broadcasts"
                    )
                )
            )
        )

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        if (area.id != AREA_TRENDING) return LivePage(emptyList(), false)
        return recommend(page, auth)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val raw = keyword.trim()
        if (raw.isEmpty() || page < 1) return LivePage(emptyList(), false)
        val direct = parseSteamId(raw)
        if (direct != null) {
            if (page != 1) return LivePage(emptyList(), false)
            return try {
                LivePage(listOf(cardOf(fetchDetail(direct).room)), false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        if (page > MAX_PAGE) return LivePage(emptyList(), false)
        val directory = fetchDirectory(page)
        val query = raw.lowercase()
        val cards = directory.cards.filter { card ->
            card.roomId.lowercase().contains(query) ||
                card.anchor.lowercase().contains(query) ||
                card.title.lowercase().contains(query) ||
                card.area.orEmpty().lowercase().contains(query)
        }
        return LivePage(cards, directory.hasMore)
    }

    private suspend fun fetchDirectory(page: Int): DirectoryPage {
        val html = getText(directoryUrl(page), directoryHeaders())
        return parseDirectory(html, page)
    }

    private fun parseDirectory(html: String, page: Int): DirectoryPage {
        val cards = ArrayList<LiveCard>()
        val seen = HashSet<String>()
        for (block in broadcastBlocks(html)) {
            val steamId = WATCH_LINK_RE.find(block)?.groupValues?.get(1) ?: continue
            if (!seen.add(steamId)) continue
            val game = classText(block, "apphub_CardContentTitle")
            val contentType = classText(block, "apphub_CardContentType")
            val title = stripBroadcastSuffix(contentType.ifEmpty { game })
            val anchor = classAuthor(block).ifEmpty { DEFAULT_ANCHOR }
            val cover = mediaCover(classImage(block, "apphub_CardContentPreviewImage"), steamId)
            val avatar = avatarUrl(classImage(block, "appHubIconHolder"))
            val viewers = parseViewerCount(classText(block, "apphub_CardContentViewers"))
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_STEAM,
                    roomId = steamId,
                    title = title.ifEmpty { DEFAULT_TITLE },
                    anchor = anchor,
                    sourceUrl = watchUrl(steamId),
                    coverUrl = cover,
                    avatarUrl = avatar,
                    area = game.ifEmpty { null },
                    online = viewers
                )
            )
        }
        val nextPage = inputValue(html, "p")?.toIntOrNull()
        val nextOffset = inputValue(html, "broadcastsoffset")?.toIntOrNull()
        val hasMore = cards.isNotEmpty() && nextPage == page + 1 && nextOffset == page * PAGE_SIZE
        return DirectoryPage(cards, hasMore)
    }

    /* ------------------------------------------------------------ 纯函数（测试用） */

    fun steamIdFromUrl(url: String): String =
        parseSteamId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)

    fun parseSteamId(raw: String): String? {
        val value = raw.trim()
        if (STEAM_ID_RE.matches(value)) return value
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase()
        if (host != "steamcommunity.com" && host != "www.steamcommunity.com") return null
        if (uri.fragment != null) return null
        if (uri.port != -1 && uri.port != 80 && uri.port != 443) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size != 3 || segments[0] != "broadcast" || segments[1] != "watch") return null
        return segments[2].takeIf { STEAM_ID_RE.matches(it) }
    }

    private fun parseBroadcast(root: JsonObject, steamId: String, broadcaster: String): SteamBroadcast {
        val success = root.fieldStr("success").lowercase()
        val replay = runCatching { root.get("is_replay")?.asBoolean }.getOrNull() == true
        val live = when (success) {
            "ready" -> !replay
            "missing_subscription" -> true
            else -> false
        }
        val requiresLogin = success == "missing_subscription"
        val restricted = success == "user_restricted"
        val playable = live && !requiresLogin
        val rawMaster = if (live) root.fieldStr("hls_url") else ""
        var master = if (rawMaster.isEmpty()) null else mediaUrl(rawMaster, steamId)
        if (master != null) {
            val cdn = root.get("cdn_auth_url_parameters")
            if (cdn != null && !cdn.isJsonNull) {
                if (!cdn.isJsonPrimitive) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                master = appendCdnAuth(master, cdn.asString)
            }
        }
        if (live && !requiresLogin && success == "ready" && master == null) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val title = root.fieldStr("title").let(::cleanText).ifEmpty { DEFAULT_TITLE }
        return SteamBroadcast(
            steamId = steamId,
            broadcaster = broadcaster.ifEmpty { DEFAULT_ANCHOR },
            title = title,
            game = "",
            cover = null,
            avatar = null,
            viewers = root.fieldLong("num_viewers"),
            live = live,
            playable = playable,
            master = if (requiresLogin) null else master,
            requiresLogin = requiresLogin,
            restricted = restricted
        )
    }

    fun parseViewerCount(text: String): Long? {
        val match = VIEWER_RE.find(text) ?: return null
        val digits = match.groupValues[1].filter { it.isDigit() }
        if (digits.isEmpty() || digits.length > 12) return null
        return digits.toLongOrNull()
    }

    fun watchUrl(steamId: String): String = "$ORIGIN$WATCH_PATH$steamId"

    fun roomUrl(steamId: String): String = watchUrl(steamId)

    /* ------------------------------------------------------------ 端点 / 请求头 */

    private suspend fun getText(url: String, headers: Map<String, String>): String = try {
        ExtractHttp.getText(url, headers)
    } catch (e: CancellationException) {
        throw e
    } catch (e: LiveException) {
        throw e
    } catch (e: Exception) {
        throw LiveException(LiveErrorCode.NETWORK, cause = e)
    }

    private fun directoryUrl(page: Int): String {
        val offset = (page - 1) * PAGE_SIZE
        return "$ORIGIN/apps/allcontenthome?l=english&browsefilter=trend&appHubSubSection=13" +
            "&forceanon=1&p=$page&broadcastsoffset=$offset&numperpage=$PAGE_SIZE"
    }

    private fun broadcastApiUrl(steamId: String): String =
        "$ORIGIN/broadcast/getbroadcastmpd/?broadcastid=0&steamid=$steamId&viewertoken=0&sessionid="

    private fun directoryHeaders(): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "text/html, */*; q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Referer" to "$ORIGIN/?subsection=broadcasts",
        "X-Requested-With" to "XMLHttpRequest"
    )

    private fun roomHeaders(steamId: String, json: Boolean = false): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = UA
        headers["Accept"] =
            if (json) "application/json, text/javascript, */*; q=0.8" else "text/html,application/xhtml+xml,*/*;q=0.8"
        headers["Accept-Language"] = "en-US,en;q=0.9"
        headers["Referer"] = watchUrl(steamId)
        if (json) headers["X-Requested-With"] = "XMLHttpRequest"
        return headers
    }

    private fun mediaHeaders(steamId: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Origin" to ORIGIN,
        "Referer" to watchUrl(steamId)
    )

    /* ------------------------------------------------------------ HTML / JSON 解析 */

    private fun extractBroadcastConfig(html: String): JsonObject? {
        val marker = "data-broadcastsinfo"
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        val tagStart = html.lastIndexOf('<', idx)
        if (tagStart < 0) return null
        val tagEnd = html.indexOf('>', idx)
        if (tagEnd < 0) return null
        val tag = html.substring(tagStart, tagEnd + 1)
        val raw = attr(tag, "data-broadcastsinfo") ?: return null
        val decoded = unescapeHtml(raw)
        if (decoded.isBlank()) return null
        return runCatching { JsonParser.parseString(decoded).asJsonObject }.getOrNull()
    }

    private fun parseBroadcaster(html: String): String {
        val title = ogTitle(html) ?: titleTag(html) ?: return DEFAULT_ANCHOR
        val match = BROADCAST_TITLE_RE.find(stripTags(unescapeHtml(title)))
        return match?.groupValues?.get(1)?.let(::cleanText)?.ifEmpty { null } ?: DEFAULT_ANCHOR
    }

    private fun ogTitle(html: String): String? {
        val patterns = listOf(
            Regex("<meta[^>]*property\\s*=\\s*[\"']og:title[\"'][^>]*>", RegexOption.IGNORE_CASE),
            Regex("<meta[^>]*name\\s*=\\s*[\"']og:title[\"'][^>]*>", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val tag = pattern.find(html)?.value ?: continue
            return attr(tag, "content")
        }
        val contentFirst = Regex(
            "<meta[^>]*content\\s*=\\s*[\"'][^\"']*[\"'][^>]*property\\s*=\\s*[\"']og:title[\"'][^>]*>",
            RegexOption.IGNORE_CASE
        ).find(html)?.value
        return contentFirst?.let { attr(it, "content") }
    }

    private fun titleTag(html: String): String? =
        Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)

    private fun broadcastBlocks(html: String): List<String> {
        val parts = html.split("Broadcast_Card")
        if (parts.size <= 1) return emptyList()
        return parts.drop(1).map { "Broadcast_Card$it" }.filter { it.contains("/broadcast/watch/") }
    }

    private fun classText(block: String, marker: String): String {
        val tag = findClassTag(block, marker) ?: return ""
        val start = block.indexOf(tag) + tag.length
        val end = block.indexOf('<', start)
        if (end < 0) return ""
        return cleanText(block.substring(start, end))
    }

    private fun classAuthor(block: String): String {
        val tag = findClassTag(block, "apphub_CardContentAuthorName") ?: return ""
        val rest = block.substring(block.indexOf(tag) + tag.length)
        val anchorStart = rest.indexOf("<a")
        if (anchorStart in 0..32) {
            val anchorEnd = rest.indexOf("</a>", anchorStart)
            if (anchorEnd > anchorStart) {
                val inner = rest.substring(anchorStart, anchorEnd).substringAfter('>')
                val text = cleanText(stripTags(inner))
                if (text.isNotEmpty()) return text
            }
        }
        return cleanText(stripTags(rest.takeWhile { it != '<' }))
    }

    private fun classImage(block: String, marker: String): String? {
        val tag = findClassTag(block, marker) ?: return null
        if (tag.startsWith("<img", ignoreCase = true)) {
            return attr(tag, "src") ?: backgroundImage(tag)
        }
        val start = block.indexOf(tag) + tag.length
        val img = Regex("<img[^>]*>", RegexOption.IGNORE_CASE).find(block.substring(start))?.value ?: return null
        return attr(img, "src") ?: backgroundImage(img)
    }

    private fun backgroundImage(tag: String): String? {
        val style = attr(tag, "style") ?: return null
        return Regex("url\\(\\s*[\"']?([^\"')]+)[\"']?\\s*\\)").find(style)?.groupValues?.get(1)
    }

    private fun findClassTag(html: String, marker: String): String? {
        val pattern = Regex("<[A-Za-z0-9]+[^>]*class\\s*=\\s*[\"']([^\"']*)[\"'][^>]*>")
        for (match in pattern.findAll(html)) {
            val classes = match.groupValues[1].split(WHITESPACE_RE)
            if (classes.any { it == marker }) return match.value
        }
        return null
    }

    private fun attr(tag: String, name: String): String? {
        val pattern = Regex("\\b" + Regex.escape(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
        val match = pattern.find(tag) ?: return null
        return match.groupValues[1].ifEmpty { match.groupValues[2] }
    }

    private fun inputValue(html: String, name: String): String? {
        val pattern = Regex("<input\\b[^>]*\\bname\\s*=\\s*[\"']" + Regex.escape(name) + "[\"'][^>]*>")
        val tag = pattern.find(html)?.value ?: return null
        return attr(tag, "value")
    }

    private fun cleanText(value: String): String =
        unescapeHtml(value).replace(WHITESPACE_RE, " ").trim()

    private fun stripBroadcastSuffix(value: String): String =
        cleanText(value.replace(Regex(":\\s*Broadcast\\s*$", RegexOption.IGNORE_CASE), ""))

    private fun mediaCover(raw: String?, steamId: String): String? {
        val uri = raw?.let { httpUri(it) } ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        if (uri.host?.lowercase() != "steambroadcast.akamaized.net") return null
        if (!uri.path.orEmpty().startsWith("/broadcast/$steamId/")) return null
        return uri.toString()
    }

    private fun avatarUrl(raw: String?): String? {
        val uri = raw?.let { httpUri(it) } ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || uri.fragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (host.startsWith("avatars.") && host.endsWith(".steamstatic.com")) {
            val hash = AVATAR_PATH_RE.find(uri.path.orEmpty())?.groupValues?.get(1) ?: return uri.toString()
            if (hash == DEFAULT_AVATAR) return null
            return "https://${uri.host}/${hash}_full.jpg"
        }
        return uri.toString()
    }

    private fun mediaUrl(raw: String, steamId: String): String? {
        if (raw.length > 8192 || raw.any { it.isWhitespace() || it.code < 0x20 }) return null
        val uri = httpUri(raw) ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || uri.fragment != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "steamcontent.com" && !host.endsWith(".steamcontent.com")) return null
        val match = MEDIA_PATH_RE.find(uri.path.orEmpty()) ?: return null
        if (match.groupValues[1] != steamId) return null
        if (match.groupValues[2].lowercase() != host) return null
        if (!validBroadcastOrigin(uri.rawQuery)) return null
        return uri.toString()
    }

    private fun validBroadcastOrigin(rawQuery: String?): Boolean {
        val match = ORIGIN_QUERY_RE.find(rawQuery.orEmpty()) ?: return false
        val value = match.groupValues[1]
        if (value.isEmpty() || value.length > 255) return false
        val host = value.lowercase()
        return host == "steamserver.net" || host.endsWith(".steamserver.net")
    }

    private fun appendCdnAuth(master: String, rawValue: String): String {
        var raw = rawValue.trim()
        while (raw.startsWith("&") || raw.startsWith("?")) raw = raw.substring(1)
        if (raw.isEmpty()) return master
        if (raw.length > 4096 || raw.any { it.isWhitespace() || it == '#' }) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val pairs = raw.split('&')
        if (pairs.isEmpty() || pairs.size > 16) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        for (pair in pairs) {
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', "")
            if (!Regex("^[A-Za-z0-9_.~-]{1,128}$").matches(key)) {
                throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            }
            if (value.isEmpty() || value.length > 8) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            if (key == "broadcast_origin") throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        return "$master&$raw"
    }

    private fun httpUri(raw: String): URI? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrEmpty()) return null
        return uri
    }

    private fun cardOf(room: LiveRoom): LiveCard = LiveCard(
        platform = room.platform,
        roomId = room.roomId,
        title = room.title,
        anchor = room.anchor,
        sourceUrl = room.sourceUrl,
        coverUrl = room.coverUrl,
        area = room.area,
        online = room.online
    )

    private const val QUALITY_AUTO = "auto"
    private const val AREA_TRENDING = "trending"
}
