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
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * TwitCasting 直播平台。
 *
 * Ported/adapted from pure_live lib/shared/platforms/twitcasting/twitcasting_api.dart
 * and twitcasting_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需登录（仅公开频道；带密码房间只识别到房间信息，不解析线路）：
 * - 频道页：GET https://twitcasting.tv/<channel>（校验 twitter:creator / data-user-id）
 * - 状态：GET https://twitcasting.tv/streamserver.php?target=<channel>&mode=client&player=pc_web
 *   movie.live 决定是否在播；tc-hls.streams 的 high / medium / low 为 HLS 线路。
 * - 列表：GET https://frontendapi.twitcasting.tv/top/category?id=<category>&count=60
 *   （固定 60 条窗口，本地分页）。
 * - 分区：twitcasting.tv 首页 `a.tw-top-tab-item[data-channel]`；搜索：search.twitcasting.tv 的
 *   公开 HTML 搜索页（#tw-search-result-live 里的 live 行，最多 50 条窗口，本地分页）。
 *
 * 播放请求头为参考实现的 playHeaders：Referer/Origin=https://twitcasting.tv/ + UA。
 */
object TwitcastingLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_TWITCASTING

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://twitcasting.tv"
    private const val DIRECTORY_ORIGIN = "https://frontendapi.twitcasting.tv"
    private const val SEARCH_ORIGIN = "https://search.twitcasting.tv"
    private const val USER_AGENT = "Mozilla/5.0"
    private const val DIRECTORY_WINDOW = 60
    private const val PAGE_SIZE = 30
    private const val SEARCH_PAGE_SIZE = 20
    private const val SEARCH_WINDOW = 50

    private val CHANNEL_RE = Regex("^(?:(?:c|g|f|ig):)?[a-z0-9_]{1,64}$")
    private val CATEGORY_RE = Regex("^[a-zA-Z0-9_]{1,80}$")
    private val RESERVED_CHANNELS = setOf(
        "search", "help", "login", "logout", "settings", "signup", "register",
        "terms", "privacy", "about", "index", "show", "categories"
    )

    /** 参考实现 playHeaders：所有公开请求（页面 / streamserver / 播放列表）共用。 */
    private val HEADERS: Map<String, String> = ExtractHttp.headers(
        referer = "$ORIGIN/",
        ua = USER_AGENT,
        extra = mapOf("Origin" to ORIGIN)
    )

    private data class Detail(
        val room: LiveRoom,
        val streams: List<LiveStream>,
        val locked: Boolean
    )

    private fun JsonObject?.boolField(name: String): Boolean {
        val element = this?.get(name) ?: return false
        if (element.isJsonNull || !element.isJsonPrimitive) return false
        return runCatching { element.asBoolean }.getOrDefault(false)
    }

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "twitcasting.tv")

    /* ------------------------------------------------------------ 频道与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val channel = channelFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return loadChannel(channel, includeMedia = false).room
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val channel = channelFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = loadChannel(channel, includeMedia = true)
        if (detail.locked) return LiveSession(detail.room, emptyList(), LiveErrorCode.UNSUPPORTED)
        if (!detail.room.isLiving) return LiveSession(detail.room, emptyList(), LiveErrorCode.OFFLINE)
        if (detail.streams.isEmpty()) return LiveSession(detail.room, emptyList(), LiveErrorCode.EMPTY)
        return LiveSession(detail.room, detail.streams, null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val channel = sanitizeChannel(room.roomId) ?: return emptyList()
        val detail = loadChannel(channel, includeMedia = true)
        if (!detail.room.isLiving) return emptyList()
        return detail.streams
            .map { it.quality }
            .distinct()
            .map { LiveQuality(id = it.removePrefix("HLS "), label = it) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val channel = sanitizeChannel(room.roomId) ?: return emptyList()
        val detail = loadChannel(channel, includeMedia = true)
        if (!detail.room.isLiving) return emptyList()
        val all = detail.streams
        if (quality.isAll) return all
        return all.filter {
            it.quality == quality.label ||
                it.quality == quality.id ||
                it.quality == "HLS ${quality.id}"
        }
    }

    private suspend fun loadChannel(channel: String, includeMedia: Boolean): Detail {
        val page = try {
            ExtractHttp.getText("$ORIGIN/$channel", HEADERS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        if (page.contains("Enter the secret word to access")) {
            return Detail(
                room = LiveRoom(
                    platform = key,
                    roomId = channel,
                    title = channel,
                    anchor = channel,
                    sourceUrl = roomUrl(channel),
                    isLiving = true
                ),
                streams = emptyList(),
                locked = true
            )
        }
        val creator = metaContent(page, "name", "twitter:creator", "content")
        if (creator == null || sanitizeChannel(creator) != channel) {
            throw LiveException(LiveErrorCode.ROOM_MISSING)
        }
        val headerUserId = Regex("""<div[^>]*tw-user-header[^>]*data-user-id=\x22([^\x22]+)\x22""")
            .find(page)?.groupValues?.getOrNull(1)
        if (headerUserId == null || sanitizeChannel(headerUserId) != channel) {
            throw LiveException(LiveErrorCode.ROOM_MISSING)
        }

        val nick = capture(page, """<span[^>]*class="[^"]*tw-user-nav2-name[^"]*"[^>]*>([\s\S]*?)</span>""")
            ?.let { stripTags(it) }
            ?.takeIf { it.isNotBlank() }
            ?: channel
        val titleTag = capture(
            page,
            """<span[^>]*class="[^"]*tw-player-page-title-description[^"]*"[^>]*>([\s\S]*?)</span>"""
        )?.let { stripTags(it) }
        val twitterTitle = metaContent(page, "property", "og:title", "content")
        val title = titleTag?.takeIf { it.isNotBlank() }
            ?: twitterTitle?.takeIf { it.isNotBlank() }
            ?: channel
        val cover = metaContent(page, "property", "og:image", "content")?.let { picture(it) }

        val statusRoot = try {
            val statusText = ExtractHttp.getText(
                "$ORIGIN/streamserver.php?target=$channel&mode=client&player=pc_web",
                HEADERS
            )
            ExtractHttp.parseObject(statusText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        val movie = statusRoot.fieldObj("movie") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val live = movie.boolField("live")
        val movieId = movie.fieldLong("id")?.takeIf { it > 0L }

        val streams = ArrayList<LiveStream>()
        if (live && includeMedia && movieId != null) {
            val tc = statusRoot.fieldObj("tc-hls")?.fieldObj("streams")
            if (tc != null) {
                for (name in listOf("high", "medium", "low")) {
                    val url = tc.fieldStr(name).trim()
                    if (url.isEmpty() || !isStreamUrl(url, movieId)) continue
                    streams.add(
                        LiveStream(
                            url = url,
                            mimeType = LiveHttp.HLS_MIME,
                            quality = "HLS $name",
                            headers = HEADERS
                        )
                    )
                }
            }
        }

        return Detail(
            room = LiveRoom(
                platform = key,
                roomId = channel,
                title = title,
                anchor = nick,
                sourceUrl = roomUrl(channel),
                coverUrl = cover,
                isLiving = live
            ),
            streams = streams.distinctBy { it.url },
            locked = false
        )
    }

    private fun isStreamUrl(raw: String, movieId: Long): Boolean {
        if (!raw.startsWith("https://") || raw.length > 4096) return false
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return false
        val host = uri.host?.lowercase() ?: return false
        if (host != "twitcasting.tv" && !host.endsWith(".twitcasting.tv")) return false
        if (uri.port != -1 && uri.port != 443) return false
        val path = uri.path ?: return false
        return Regex("^/tc[.]livehls/v1/streams/$movieId/hls/[0-9]+[.][0-9]+/media[.]m3u8$").matches(path)
    }

    /* ------------------------------------------------------------ 列表 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage =
        directory(category = "", page = page)

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val html = try {
            ExtractHttp.getText("$ORIGIN/", HEADERS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.SEARCH_GENERIC, cause = e)
        }
        val areas = ArrayList<LiveAreaItem>()
        val seen = HashSet<String>()
        val anchors = Regex("""<a\b[^>]*tw-top-tab-item[^>]*>[\s\S]*?</a>""").findAll(html)
        for (match in anchors) {
            val block = match.value
            val channel = Regex("""data-channel=\x22([^\x22]+)\x22""").find(block)?.groupValues?.getOrNull(1)?.trim()
                ?: continue
            if (!CATEGORY_RE.matches(channel) || !seen.add(channel)) continue
            val name = stripTags(block.substringAfter('>').substringBeforeLast("</a>"))
            if (name.isEmpty()) continue
            areas.add(LiveAreaItem(id = channel, name = name, group = "TwitCasting"))
        }
        if (areas.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return listOf(LiveAreaGroup(name = "TwitCasting", areas = areas))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        if (!CATEGORY_RE.matches(area.id)) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return directory(category = area.id, page = page)
    }

    private suspend fun directory(category: String, page: Int): LivePage {
        val safePage = page.coerceIn(1, 1000)
        val offset = (safePage - 1) * PAGE_SIZE
        // 网站目录是固定 60 条刷新窗口，不是无限分页。
        if (offset >= DIRECTORY_WINDOW) return LivePage(emptyList(), false)
        val url = "$DIRECTORY_ORIGIN/top/category?id=" + encodeUrl(category) + "&count=$DIRECTORY_WINDOW"
        val root = try {
            ExtractHttp.getJson(url, HEADERS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED, cause = e)
        }
        val movies = root.fieldArr("movies")
        val cards = ArrayList<LiveCard>()
        if (movies != null) {
            for (i in 0 until movies.size()) {
                val row = movies.objAt(i) ?: continue
                if (!row.boolField("is_live") || row.boolField("is_locked") ||
                    row.boolField("is_group") || row.boolField("is_deleted")
                ) {
                    continue
                }
                val channel = sanitizeChannel(row.fieldStr("user_id")) ?: continue
                val movieId = row.fieldLong("id")?.takeIf { it > 0L } ?: continue
                val liveUrl = row.fieldStr("live_url").trim()
                if (liveUrl.isNotEmpty() && liveUrl != "/$channel/movie/$movieId") continue
                val title = row.fieldStr("telop").ifBlank { row.fieldStr("title") }.ifBlank { channel }
                cards.add(
                    LiveCard(
                        platform = key,
                        roomId = channel,
                        title = title,
                        anchor = row.fieldStr("user_name").ifBlank { channel },
                        sourceUrl = roomUrl(channel),
                        coverUrl = picture(row.fieldStr("thumbnail_url")),
                        avatarUrl = picture(row.fieldStr("user_icon_url")),
                        online = row.fieldLong("current_viewer_count")?.takeIf { it >= 0 }
                    )
                )
            }
        }
        val start = offset.coerceAtMost(cards.size)
        val end = (start + PAGE_SIZE).coerceAtMost(cards.size)
        val slice = cards.subList(start, end).toList()
        val hasMore = end < cards.size && safePage * PAGE_SIZE < DIRECTORY_WINDOW
        return LivePage(slice, hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceIn(1, 1000)
        val raw = keyword.trim()
        if (raw.isEmpty() || raw.length > 2048) return LivePage(emptyList(), false)
        if (safePage == 1) {
            val direct = channelFromUrl(raw)
            if (direct != null) {
                val detail = try {
                    loadChannel(direct, includeMedia = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LiveException) {
                    if (e.code == LiveErrorCode.ROOM_MISSING) return LivePage(emptyList(), false)
                    throw e
                }
                val card = LiveCard(
                    platform = key,
                    roomId = direct,
                    title = detail.room.title,
                    anchor = detail.room.anchor,
                    sourceUrl = detail.room.sourceUrl,
                    coverUrl = detail.room.coverUrl,
                    online = null
                )
                return LivePage(listOf(card), false)
            }
        }
        val term = if (raw.length > 100) raw.substring(0, 100) else raw
        if (term.contains("://")) return LivePage(emptyList(), false)
        val offset = (safePage - 1) * SEARCH_PAGE_SIZE
        if (offset >= SEARCH_WINDOW) return LivePage(emptyList(), false)
        val url = "$SEARCH_ORIGIN/search/text/" + encodeUrl(term).replace("+", "%20") + "?hl=en"
        val html = try {
            ExtractHttp.getText(url, HEADERS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.SEARCH_GENERIC, cause = e)
        }
        val rows = parseSearchRows(html)
        val slice = rows.drop(offset).take(SEARCH_PAGE_SIZE)
        val hasMore = offset + slice.size < rows.size
        return LivePage(slice, hasMore)
    }

    private fun parseSearchRows(html: String): List<LiveCard> {
        val marker = html.indexOf("id=\"tw-search-result-live\"")
        if (marker < 0) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val rest = html.substring(marker)
        val nextSection = rest.indexOf("id=\"tw-search-result-", 10)
        val scope = if (nextSection > 0) rest.substring(0, nextSection) else rest
        // 只按外层行切分；行内还有 tw-search-result-row-user 之类的子块，不能一起切。
        val pieces = Regex("""<div[^>]*class="tw-search-result-row"[^>]*>""").split(scope)
        val cards = ArrayList<LiveCard>()
        for (chunk in pieces.drop(1)) {
            if (!chunk.contains("data-status=\"live\"") || !chunk.contains("data-can-play=\"true\"")) continue
            val anchorTag = Regex("""<a[^>]*tw-movie-thumbnail2[^>]*>""").find(chunk)?.value ?: continue
            val href = Regex("""href=\x22/([^/\x22]+)/movie/([0-9]+)\x22""").find(anchorTag) ?: continue
            val channel = sanitizeChannel(href.groupValues[1]) ?: continue
            href.groupValues[2].toLongOrNull()?.takeIf { it > 0L } ?: continue
            val title = capture(
                chunk,
                """<span[^>]*class="[^"]*tw-movie-thumbnail-title[^"]*"[^>]*>([\s\S]*?)</span>"""
            )?.let { stripTags(it) }?.takeIf { it.isNotBlank() } ?: channel
            val nick = capture(
                chunk,
                """<span[^>]*class="[^"]*username[^"]*"[^>]*>([\s\S]*?)</span>"""
            )?.let { stripTags(it) }?.takeIf { it.isNotBlank() } ?: channel
            val cover = imageNear(chunk, "tw-movie-thumbnail2-image")?.let { picture(it) }
            val avatar = imageNear(chunk, "userimage32")?.let { picture(it) }
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = channel,
                    title = title,
                    anchor = nick,
                    sourceUrl = roomUrl(channel),
                    coverUrl = cover,
                    avatarUrl = avatar
                )
            )
        }
        return cards.distinctBy { it.roomId }
    }

    /* ------------------------------------------------------------ 解析与纯函数 */

    private fun sanitizeChannel(raw: String): String? {
        val value = raw.trim().lowercase()
        if (!CHANNEL_RE.matches(value) || value in RESERVED_CHANNELS) return null
        return value
    }

    /** 只接受频道根链接 twitcasting.tv/<channel>；movie/archive 链接不算当前直播。 */
    fun channelFromUrl(raw: String): String? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "twitcasting.tv" && host != "www.twitcasting.tv") return null
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return null
        val segments = (uri.path ?: "").split('/').filter { it.isNotEmpty() }
        if (segments.size != 1) return null
        return sanitizeChannel(segments[0])
    }

    fun roomUrl(channel: String): String = "$ORIGIN/$channel"

    private fun metaContent(html: String, attr: String, attrValue: String, target: String): String? {
        val tag = Regex("""<meta\b[^>]*$attr="$attrValue"[^>]*>""").find(html)?.value ?: return null
        return Regex("""\b$target=\x22([^\x22]*)\x22""").find(tag)?.groupValues?.getOrNull(1)
    }

    private fun capture(text: String, pattern: String): String? =
        Regex(pattern).find(text)?.groupValues?.getOrNull(1)

    /** marker 之后一段内的 <img src="...">（HTML 属性顺序不定，用窗口找更稳）。 */
    private fun imageNear(html: String, marker: String): String? {
        val start = html.indexOf(marker)
        if (start < 0) return null
        val segment = html.substring(start, minOf(html.length, start + 600))
        return Regex("""<img\b[^>]*\bsrc=\x22([^\x22]+)\x22""").find(segment)?.groupValues?.getOrNull(1)
    }

    private fun picture(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val fixed = if (value.startsWith("//")) "https:$value" else value
        val secure = secureUrl(fixed) ?: return null
        val uri = runCatching { URI(secure) }.getOrNull() ?: return null
        if (!uri.userInfo.isNullOrEmpty() || uri.host.isNullOrEmpty()) return null
        return secure
    }
}
