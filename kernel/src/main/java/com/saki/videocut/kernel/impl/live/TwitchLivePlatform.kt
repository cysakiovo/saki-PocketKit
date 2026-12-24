// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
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
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Twitch 直播（www.twitch.tv/<login>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/twitch/twitch_site.dart,
 * twitch_models.dart and twitch_web_integrity.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开链路：
 * - Twitch GraphQL（POST https://gql.twitch.tv/gql，Client-ID kimne78kx3ncx6brgo4mv6wki5h1ko，
 *   persisted query）：ChannelShell + StreamMetadata 取房间，PlaybackAccessToken 取 HLS 令牌，
 *   DirectoryPage_Game 取推荐/分区房间，SearchResultsPage_SearchResults 取搜索，
 *   SearchCategoryTags + BrowsePage_AllDirectories 取分类树。
 * - 线路：https://usher.ttvnw.net/api/channel/hls/<login>.m3u8?sig=...&token=...（参数见下），
 *   响应为 master playlist，按 #EXT-X-STREAM-INF 展开各档，Source（VIDEO=chunked）排最前。
 * - 设备号 Device-Id 按参考随机生成；参考在 GraphQL 返回 integrity 错误时的
 *   Client-Integrity 令牌 / Android 原生 TLS / Chromium 兜底（twitch_web_integrity.dart）
 *   本实现不复制。公开请求直接失败时抛 SIGN_REQUIRED，不绕过。
 * - OAuth：auth.tokenFor("twitch") 存在时，GraphQL 请求带 Authorization: OAuth <token>；
 *   没有 token 时沿用 cookies["twitch"] 里的 auth-token。token/Cookie 只发 gql.twitch.tv，
 *   usher 与媒体请求头不带它们。
 * - 关注直播：OAuth token + App 注入的公开 Helix Client-Id 可用时，调用 Helix /users 与
 *   /streams/followed 取关注频道正在直播的列表，置顶合并进推荐第一页；Helix 失败/无权限时
 *   退回 GQL 推荐并把 LivePage.noteCode 标为 RATE_LIMITED。token 只发 api.twitch.tv / gql.twitch.tv，
 *   不进入 usher 或媒体请求头。
 * - 只读接口；不绕过订阅/付费/DRM，不破解；OAuth 只代表用户本人已有的访问权限。
 */
object TwitchLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_TWITCH

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.LOGIN,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://www.twitch.tv"
    private const val GQL = "https://gql.twitch.tv/gql"
    private const val HELIX_USERS = "https://api.twitch.tv/helix/users"
    private const val HELIX_FOLLOWED = "https://api.twitch.tv/helix/streams/followed"
    private const val USHER = "https://usher.ttvnw.net/api/channel/hls/"
    private const val CLIENT_ID = "kimne78kx3ncx6brgo4mv6wki5h1ko"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/137.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 30
    private const val MAX_CATEGORIES = 24
    private const val SEARCH_REQUEST_ID = "808c9f2e-f52e-431c-8dc7-d2e3c1831d77"
    private const val DIRECTORY_REQUEST_ID = "JIRA-VXP-2397"

    private const val HASH_PLAYBACK = "ed230aa1e33e07eebb8928504583da78a5173989fadfb1ac94be06a04f3cdbe9"
    private const val HASH_CHANNEL_SHELL = "fea4573a7bf2644f5b3f2cbbdcbee0d17312e48d2e55f080589d053aad353f11"
    private const val HASH_STREAM_METADATA = "b57f9b910f8cd1a4659d894fe7550ccc81ec9052c01e438b290fd66a040b9b93"
    private const val HASH_SEARCH_CATEGORY_TAGS = "b4cb189d8d17aadf29c61e9d7c7e7dcfc932e93b77b3209af5661bffb484195f"
    private const val HASH_BROWSE_ALL_DIRECTORIES = "2f67f71ba89f3c0ed26a141ec00da1defecb2303595f5cda4298169549783d9e"
    private const val HASH_DIRECTORY_PAGE_GAME = "76cb069d835b8a02914c08dc42c421d0dafda8af5b113a3f19141824b901402f"
    private const val HASH_SEARCH_RESULTS = "7f3580f6ac6cd8aa1424cff7c974a07143827d6fa36bba1b54318fe7f0b68dc5"

    private val PLAY_SESSION_IDS = listOf("bdd22331a986c7f1073628f2fc5b19da", "064bc3ff1722b6f53b0b5b8c01e46ca5")
    private val LOGIN_RE = Regex("^[a-z0-9_]{1,25}$")
    private val HELIX_USER_ID_RE = Regex("^[0-9]{1,20}$")
    private val RESOLUTION_RE = Regex("^(\\d+)x(\\d+)$")
    private val PLAYLIST_ATTRIBUTE_RE = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
    private val RESERVED_LOGINS = setOf(
        "videos", "directory", "search", "settings", "login", "signup", "downloads", "jobs",
        "turbo", "subscriptions", "inventory", "wallet", "drops", "products", "purchase", "bits",
        "popout", "embed", "moderator", "dashboard", "messages", "friends", "following", "channel",
        "teams", "esports", "store", "payments", "security", "privacy", "terms", "about", "api",
        "chat", "prime", "gift", "checkout", "activate", "clips"
    )
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val random = Random()
    private val deviceId: String = buildString {
        val hex = "0123456789abcdef"
        repeat(32) { append(hex[random.nextInt(hex.length)]) }
    }
    private val cursors = ConcurrentHashMap<String, String>()

    private class VariantGroup(
        val id: String,
        val label: String,
        val sort: Long
    ) {
        val urls = LinkedHashSet<String>()
    }

    /* ------------------------------------------------------------ 平台入口 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "twitch.tv")

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        loadRoom(loginFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID), auth)

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val login = loginFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val room = loadRoom(login, auth)
        if (!room.isLiving) return LiveSession(room, emptyList(), LiveErrorCode.OFFLINE)
        val streams = fetchStreams(login, auth)
        val labels = streams.map { it.quality }.distinct()
        return LiveSession(
            room.copy(nativeQualities = labels),
            streams,
            if (streams.isEmpty()) LiveErrorCode.EMPTY else null
        )
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        val labels = room.nativeQualities.ifEmpty {
            fetchStreams(room.roomId, auth).map { it.quality }.distinct()
        }
        return labels.map { LiveQuality(id = it, label = it) }
    }

    override suspend fun streams(
        room: LiveRoom,
        quality: LiveQuality,
        auth: LiveAuth
    ): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val all = fetchStreams(room.roomId, auth)
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val base = directory("just-chatting", safePage, auth)
        if (safePage != 1) return base
        // 只有 OAuth token 与 App 注入的公开 Helix Client-Id 都在时才查关注直播。
        val token = auth.tokenFor(key) ?: return base
        val clientId = auth.clientIdFor(key) ?: return base
        val followed = try {
            fetchFollowedLiveCards(token, clientId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return base.copy(noteCode = LiveErrorCode.RATE_LIMITED)
        if (followed.isEmpty()) return base
        return base.copy(cards = mergeFollowedCards(followed, base.cards))
    }

    /**
     * Helix 关注直播：先用 /users 取当前用户 id，再取 /streams/followed（最多 20 条）。
     * 返回 null 表示失败/无权限（调用方退回推荐）；空列表表示暂无关注直播。
     * token 只放 Authorization: Bearer，Client-Id 是 App 注入的公开值；不进 URL。
     */
    private suspend fun fetchFollowedLiveCards(token: String, clientId: String): List<LiveCard>? {
        val headers = helixHeaders(token, clientId)
        val userRoot = ExtractHttp.getJson(HELIX_USERS, headers)
        val userData = userRoot.fieldArr("data") ?: return null
        val userId = userData.objAt(0)?.fieldStr("id")?.trim().orEmpty()
        if (!HELIX_USER_ID_RE.matches(userId)) return null
        val followedRoot = ExtractHttp.getJson("$HELIX_FOLLOWED?user_id=$userId&first=20", headers)
        return parseFollowedLiveCards(followedRoot)
    }

    /** Helix 请求头：OAuth token + 公开 Client-Id；只用于 api.twitch.tv，不用于 GQL/usher/媒体。 */
    internal fun helixHeaders(token: String, clientId: String): Map<String, String> = mapOf(
        "Client-Id" to clientId,
        "Authorization" to "Bearer $token",
        "Accept" to "application/json",
        "User-Agent" to UA
    )

    /** 解析 /helix/streams/followed；没有 data 字段视为失败（null），data 为空表示暂无直播。 */
    internal fun parseFollowedLiveCards(root: JsonObject): List<LiveCard>? {
        val data = root.fieldArr("data") ?: return null
        val out = LinkedHashMap<String, LiveCard>()
        for (i in 0 until data.size()) {
            val node = data.objAt(i) ?: continue
            val login = node.fieldStr("user_login").trim().lowercase()
            if (!LOGIN_RE.matches(login) || login in RESERVED_LOGINS) continue
            val anchor = node.fieldStr("user_name").trim().ifBlank { login }
            val title = node.fieldStr("title").trim().ifBlank { anchor }
            val thumb = node.fieldStr("thumbnail_url")
                .replace("{width}", "440")
                .replace("{height}", "248")
            val game = node.fieldStr("game_name").trim()
            out.putIfAbsent(
                login,
                LiveCard(
                    platform = key,
                    roomId = login,
                    title = title,
                    anchor = anchor,
                    sourceUrl = roomUrl(login),
                    coverUrl = secureUrl(thumb),
                    avatarUrl = null,
                    area = game.takeIf { it.isNotEmpty() },
                    online = node.fieldLong("viewer_count")
                )
            )
        }
        return out.values.toList()
    }

    /** 关注直播置顶，后面接 GQL 推荐；按 roomId 去重，保持各自原有顺序。 */
    internal fun mergeFollowedCards(followed: List<LiveCard>, base: List<LiveCard>): List<LiveCard> {
        val seen = HashSet<String>()
        val out = ArrayList<LiveCard>(followed.size + base.size)
        for (card in followed + base) {
            val id = card.roomId.trim().lowercase()
            if (id.isEmpty() || !seen.add(id)) continue
            out.add(card)
        }
        return out
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val root = gql(
            "SearchCategoryTags",
            HASH_SEARCH_CATEGORY_TAGS,
            JsonObject().apply {
                addProperty("userQuery", "")
                addProperty("limit", 100)
            },
            auth
        )
        val tags = root.fieldObj("data")?.fieldArr("searchCategoryTags")
            ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val categories = ArrayList<Pair<String, String>>()
        for (i in 0 until tags.size()) {
            val item = tags.objAt(i) ?: continue
            val id = item.fieldStr("id").trim()
            val name = item.fieldStr("tagName").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            categories.add(id to name)
            if (categories.size >= MAX_CATEGORIES) break
        }
        if (categories.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val groups = coroutineScope {
            categories.map { (id, name) ->
                async {
                    try {
                        val areas = subCategories(id, name, auth)
                        if (areas.isEmpty()) null else LiveAreaGroup(name = name, areas = areas)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }.filterNotNull()
        if (groups.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return groups
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage =
        directory(area.id, page.coerceAtLeast(1), auth)

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val query = keyword.trim()
        if (query.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        val cursor = if (safePage <= 1) "" else cursorFor("searchRooms", query, safePage)
        if (safePage > 1 && cursor.isEmpty()) return LivePage(emptyList(), false)
        val variables = JsonObject().apply {
            addProperty("platform", "web")
            addProperty("query", query)
            add(
                "options",
                JsonObject().apply {
                    add("targets", JsonNull.INSTANCE)
                    addProperty("shouldSkipDiscoveryControl", false)
                }
            )
            addProperty("requestID", SEARCH_REQUEST_ID)
            addProperty("includeIsDJ", true)
            if (cursor.isNotEmpty()) addProperty("cursor", cursor)
        }
        val root = gql("SearchResultsPage_SearchResults", HASH_SEARCH_RESULTS, variables, auth)
        val channels = root.fieldObj("data")?.fieldObj("searchFor")?.fieldObj("channels")
            ?: return emptyOrThrow(root)
        val edges = channels.fieldArr("edges") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        for (i in 0 until edges.size()) {
            val edge = edges.objAt(i) ?: continue
            val node = edge.fieldObj("item") ?: continue
            val login = node.fieldStr("login").trim()
            if (login.isEmpty()) continue
            val stream = node.fieldObj("stream")
            val anchor = node.fieldStr("displayName").ifBlank { login }
            val title = node.fieldObj("broadcastSettings")?.fieldStr("title").orEmpty().ifBlank { anchor }
            val preview = stream?.fieldStr("previewImageURL").orEmpty()
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = login,
                    title = title,
                    anchor = anchor,
                    sourceUrl = roomUrl(login),
                    coverUrl = previewTime(preview),
                    avatarUrl = secureUrl(node.fieldStr("profileImageURL")),
                    area = stream?.fieldObj("game")?.fieldStr("displayName")?.takeIf { it.isNotBlank() },
                    online = stream?.fieldLong("viewersCount")
                )
            )
        }
        val nextCursor = channels.fieldStr("cursor")
        saveCursor("searchRooms", query, safePage, nextCursor)
        return LivePage(cards.distinctBy { it.roomId }, nextCursor.isNotEmpty() && cards.isNotEmpty())
    }

    /* ------------------------------------------------------------ 房间 */

    private suspend fun loadRoom(login: String, auth: LiveAuth = LiveAuth.NONE): LiveRoom {
        val shell = gql(
            "ChannelShell",
            HASH_CHANNEL_SHELL,
            JsonObject().apply { addProperty("login", login) },
            auth
        )
        val userOrError = shell.fieldObj("data")?.fieldObj("userOrError")
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val meta = gql(
            "StreamMetadata",
            HASH_STREAM_METADATA,
            JsonObject().apply {
                addProperty("channelLogin", login)
                addProperty("includeIsDJ", true)
            },
            auth
        )
        val user = meta.fieldObj("data")?.fieldObj("user")
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val stream = user.fieldObj("stream")
        val shellStream = userOrError.fieldObj("stream")
        val online = stream?.fieldStr("type") == "live"
        val shellViewers = shellStream?.fieldLong("viewersCount") ?: 0L
        val streamViewers = stream?.fieldLong("viewersCount") ?: 0L
        val viewers = if (shellViewers > 0L) shellViewers else streamViewers
        val game = stream?.fieldObj("game")
        val area = game?.fieldStr("name").orEmpty().ifBlank { game?.fieldStr("displayName").orEmpty() }
        val title = user.fieldObj("lastBroadcast")?.fieldStr("title").orEmpty().ifBlank { login }
        val anchor = userOrError.fieldStr("displayName").ifBlank { login }
        val avatar = secureUrl(
            user.fieldStr("profileImageURL").ifBlank { userOrError.fieldStr("profileImageURL") }
        )
        return LiveRoom(
            platform = key,
            roomId = login,
            title = title,
            anchor = anchor,
            sourceUrl = roomUrl(login),
            coverUrl = avatar,
            area = area.takeIf { it.isNotBlank() },
            online = if (online) viewers else null,
            isLiving = online
        )
    }

    /* ------------------------------------------------------------ 线路 */

    private suspend fun fetchStreams(login: String, auth: LiveAuth = LiveAuth.NONE): List<LiveStream> {
        val tokenRoot = gql(
            "PlaybackAccessToken",
            HASH_PLAYBACK,
            JsonObject().apply {
                addProperty("isLive", true)
                addProperty("login", login)
                addProperty("isVod", false)
                addProperty("vodID", "")
                addProperty("playerType", "site")
                addProperty("isClip", false)
                addProperty("clipID", "")
                addProperty("platform", "site")
            },
            auth
        )
        val tokenObj = tokenRoot.fieldObj("data")?.fieldObj("streamPlaybackAccessToken")
        val token = tokenObj?.fieldStr("value").orEmpty()
        val signature = tokenObj?.fieldStr("signature").orEmpty()
        if (token.isEmpty() || signature.isEmpty()) return emptyList()
        val url = usherUrl(login, token, signature)
        // usher 不是 twitch.tv GraphQL：不带 Authorization / Cookie / OAuth token。
        val text = getText(url, usherHeaders())
        return parseMaster(url, text, login)
    }

    private fun usherUrl(login: String, token: String, signature: String): String {
        val params = listOf(
            "acmb" to "e30=",
            "allow_source" to "true",
            "cdm" to "wv",
            "fast_bread" to "true",
            "p" to random.nextInt(10000000).toString(),
            "platform" to "web",
            "play_session_id" to PLAY_SESSION_IDS[random.nextInt(PLAY_SESSION_IDS.size)],
            "player_backend" to "mediaplayer",
            "player_version" to "1.28.0-rc.1",
            "playlist_include_framerate" to "true",
            "reassignments_supported" to "true",
            "sig" to signature,
            "token" to token,
            "transcode_mode" to "cbr_v1"
        )
        return USHER + login + ".m3u8?" +
            params.joinToString("&") { (name, value) -> "$name=${encodeUrl(value)}" }
    }

    private fun parseMaster(masterUrl: String, text: String, login: String): List<LiveStream> {
        val base = runCatching { URI(masterUrl) }.getOrNull() ?: return emptyList()
        val groups = LinkedHashMap<String, VariantGroup>()
        var pending: Map<String, String>? = null
        for (rawLine in text.split(Regex("\\r?\\n"))) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pending = parseAttributes(line.substring("#EXT-X-STREAM-INF:".length))
                continue
            }
            if (line.isEmpty() || line.startsWith("#") || pending == null) continue
            val attributes = pending
            pending = null
            val bandwidth = attributes["BANDWIDTH"]?.toLongOrNull() ?: 0L
            val resolution = RESOLUTION_RE.matchEntire(attributes["RESOLUTION"].orEmpty())
            val height = resolution?.groupValues?.get(2)?.toIntOrNull() ?: 0
            val frameRate = attributes["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0
            val videoGroup = attributes["VIDEO"].orEmpty()
            val source = videoGroup.equals("chunked", ignoreCase = true)
            val id = "$height:${frameRate.roundToInt()}:$bandwidth:${videoGroup.lowercase()}"
            val resolved = runCatching { base.resolve(line) }.getOrNull() ?: continue
            val scheme = resolved.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") continue
            val group = groups.getOrPut(id) {
                VariantGroup(
                    id = id,
                    label = qualityLabel(bandwidth, height, frameRate, source),
                    sort = if (source) 1L shl 30 else bandwidth
                )
            }
            group.urls.add(resolved.toString())
        }
        val sorted = groups.values.sortedWith(
            compareByDescending<VariantGroup> { it.sort }.thenBy { it.id }
        )
        val headers = mediaHeaders(login)
        val out = ArrayList<LiveStream>()
        for (group in sorted) {
            for (url in group.urls) {
                out.add(
                    LiveStream(
                        url = url,
                        mimeType = LiveHttp.HLS_MIME,
                        quality = group.label,
                        headers = headers
                    )
                )
            }
        }
        return out.distinctBy { it.url }
    }

    private fun parseAttributes(value: String): Map<String, String> {
        val attributes = LinkedHashMap<String, String>()
        for (match in PLAYLIST_ATTRIBUTE_RE.findAll(value)) {
            val raw = match.groupValues[2]
            attributes[match.groupValues[1]] = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                raw.substring(1, raw.length - 1)
            } else {
                raw
            }
        }
        return attributes
    }

    private fun qualityLabel(bandwidth: Long, height: Int, frameRate: Double, source: Boolean): String {
        if (height > 0) {
            val fps = if (frameRate >= 45.0) frameRate.roundToInt().toString() else ""
            return "${height}P$fps" + if (source) "（原画）" else ""
        }
        if (source) return "原画"
        return when {
            bandwidth > 5_000_000 -> "1080P"
            bandwidth > 2_500_000 -> "720P"
            bandwidth > 1_000_000 -> "480P"
            bandwidth > 500_000 -> "360P"
            else -> "自动"
        }
    }

    /* ------------------------------------------------------------ 推荐 / 分区 */

    private suspend fun directory(slug: String, page: Int, auth: LiveAuth): LivePage {
        val cursor = if (page <= 1) "" else cursorFor("getCategoryRooms", slug, page)
        if (page > 1 && cursor.isEmpty()) return LivePage(emptyList(), false)
        val variables = JsonObject().apply {
            addProperty("imageWidth", 50)
            addProperty("slug", slug)
            add(
                "options",
                JsonObject().apply {
                    addProperty("sort", "VIEWER_COUNT")
                    add(
                        "recommendationsContext",
                        JsonObject().apply { addProperty("platform", "web") }
                    )
                    addProperty("requestID", DIRECTORY_REQUEST_ID)
                    add("freeformTags", JsonNull.INSTANCE)
                    add("tags", JsonArray())
                    add(
                        "broadcasterLanguages",
                        JsonArray().apply {
                            add("ZH")
                            add("KO")
                        }
                    )
                    add("systemFilters", JsonArray())
                }
            )
            addProperty("sortTypeIsRecency", false)
            addProperty("limit", PAGE_SIZE)
            addProperty("includeCostreaming", true)
            if (cursor.isNotEmpty()) addProperty("cursor", cursor)
        }
        val root = gql("DirectoryPage_Game", HASH_DIRECTORY_PAGE_GAME, variables, auth)
        val streams = root.fieldObj("data")?.fieldObj("game")?.fieldObj("streams")
            ?: return emptyOrThrow(root)
        val edges = streams.fieldArr("edges") ?: return LivePage(emptyList(), false)
        val hasNext = streams.fieldObj("pageInfo")?.boolField("hasNextPage") == true
        val cards = ArrayList<LiveCard>()
        for (i in 0 until edges.size()) {
            val edge = edges.objAt(i) ?: continue
            val node = edge.fieldObj("node") ?: continue
            val broadcaster = node.fieldObj("broadcaster") ?: continue
            val login = broadcaster.fieldStr("login").trim()
            if (login.isEmpty()) continue
            val preview = node.fieldStr("previewImageURL")
            val game = node.fieldObj("game")
            val area = game?.fieldStr("displayName").orEmpty().ifBlank { game?.fieldStr("name").orEmpty() }
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = login,
                    title = node.fieldStr("title"),
                    anchor = broadcaster.fieldStr("displayName").ifBlank { login },
                    sourceUrl = roomUrl(login),
                    coverUrl = previewTime(preview),
                    avatarUrl = secureUrl(broadcaster.fieldStr("profileImageURL")),
                    area = area.takeIf { it.isNotBlank() },
                    online = node.fieldLong("viewersCount")
                )
            )
        }
        val nextCursor = if (hasNext && edges.size() > 0) {
            edges.objAt(edges.size() - 1)?.fieldStr("cursor").orEmpty()
        } else {
            ""
        }
        saveCursor("getCategoryRooms", slug, page, nextCursor)
        return LivePage(cards.distinctBy { it.roomId }, hasNext)
    }

    private suspend fun subCategories(
        categoryId: String,
        categoryName: String,
        auth: LiveAuth = LiveAuth.NONE
    ): List<LiveAreaItem> {
        val variables = JsonObject().apply {
            addProperty("limit", 100)
            add(
                "options",
                JsonObject().apply {
                    add(
                        "recommendationsContext",
                        JsonObject().apply { addProperty("platform", "web") }
                    )
                    addProperty("requestID", DIRECTORY_REQUEST_ID)
                    addProperty("sort", "VIEWER_COUNT")
                    add(
                        "tags",
                        JsonArray().apply { add(categoryId) }
                    )
                }
            )
        }
        val root = gql("BrowsePage_AllDirectories", HASH_BROWSE_ALL_DIRECTORIES, variables, auth)
        val connection = root.fieldObj("data")?.fieldObj("directoriesWithTags") ?: return emptyList()
        val edges = connection.fieldArr("edges") ?: return emptyList()
        val out = ArrayList<LiveAreaItem>()
        for (i in 0 until edges.size()) {
            val node = edges.objAt(i)?.fieldObj("node") ?: continue
            val slug = node.fieldStr("slug").trim().ifBlank { node.fieldStr("id").trim() }
            val name = node.fieldStr("displayName").trim().ifBlank { node.fieldStr("name").trim() }
            if (slug.isEmpty() || name.isEmpty()) continue
            out.add(
                LiveAreaItem(
                    id = slug,
                    name = name,
                    group = categoryName,
                    parentId = categoryId
                )
            )
        }
        return out.distinctBy { it.id }
    }

    private fun emptyOrThrow(root: JsonObject): LivePage {
        if ((root.fieldArr("errors")?.size() ?: 0) > 0) {
            throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        }
        return LivePage(emptyList(), false)
    }

    private fun cursorFor(type: String, id: String, page: Int): String =
        cursors["$type|$id|$page"].orEmpty()

    private fun saveCursor(type: String, id: String, page: Int, cursor: String) {
        val key = "$type|$id|${page + 1}"
        if (cursor.isEmpty()) {
            cursors.remove(key)
        } else {
            cursors[key] = cursor
        }
    }

    /* ------------------------------------------------------------ GraphQL */

    private suspend fun gql(
        operationName: String,
        hash: String,
        variables: JsonObject,
        auth: LiveAuth = LiveAuth.NONE
    ): JsonObject {
        val body = JsonObject().apply {
            addProperty("operationName", operationName)
            add("variables", variables)
            add(
                "extensions",
                JsonObject().apply {
                    add(
                        "persistedQuery",
                        JsonObject().apply {
                            addProperty("version", 1)
                            addProperty("sha256Hash", hash)
                        }
                    )
                }
            )
        }
        val (status, text) = postText(GQL, body.toString(), auth)
        if (status != 200) {
            throw LiveException(
                when (status) {
                    401 -> LiveErrorCode.NEED_LOGIN
                    403 -> LiveErrorCode.SIGN_REQUIRED
                    404 -> LiveErrorCode.ROOM_MISSING
                    429 -> LiveErrorCode.SEARCH_BUSY
                    else -> LiveErrorCode.NETWORK
                },
                status
            )
        }
        val root = parseEnvelope(text) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED, status)
        if (hasIntegrityError(root)) throw LiveException(LiveErrorCode.SIGN_REQUIRED)
        return root
    }

    private fun parseEnvelope(text: String): JsonObject? {
        val element = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return null
        return when {
            element.isJsonObject -> element.asJsonObject
            element.isJsonArray -> element.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            else -> null
        }
    }

    private fun hasIntegrityError(root: JsonObject): Boolean {
        val errors = root.fieldArr("errors") ?: return false
        for (i in 0 until errors.size()) {
            val message = errors.objAt(i)?.fieldStr("message").orEmpty().lowercase()
            if (message.contains("failed integrity check") || message.contains("integrity token")) return true
        }
        return false
    }

    private suspend fun postText(
        url: String,
        body: String,
        auth: LiveAuth = LiveAuth.NONE
    ): Pair<Int, String> =
        suspendCancellableCoroutine { cont ->
            val builder = Request.Builder().url(url)
            gqlHeaders(auth).forEach { (name, value) -> builder.header(name, value) }
            val call = ExtractHttp.client.newCall(builder.post(body.toRequestBody(JSON_MEDIA)).build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(LiveException(LiveErrorCode.NETWORK, cause = e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        val text = r.body?.string().orEmpty()
                        if (cont.isActive) cont.resume(r.code to text)
                    }
                }
            })
        }

    private suspend fun getText(url: String, headers: Map<String, String>): String =
        try {
            ExtractHttp.getText(url, headers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }

    /* ------------------------------------------------------------ 请求头 / URL */

    private fun baseGqlHeaders(): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept-Language" to "en-US,en;q=0.9",
        "Accept" to "application/vnd.twitchtv.v5+json",
        "Client-ID" to CLIENT_ID,
        "Origin" to ORIGIN,
        "Referer" to "$ORIGIN/",
        "Device-Id" to deviceId
    )

    /**
     * OAuth token 优先，只用于 GraphQL；没有 token 时保持旧的 cookies["twitch"] auth-token 路径。
     * 带 token 时不再附加 Cookie，避免与旧会话混用。
     */
    internal fun gqlHeaders(auth: LiveAuth = LiveAuth.NONE): Map<String, String> {
        val token = auth.tokenFor(key)
        if (token != null) {
            return baseGqlHeaders() + ("Authorization" to "OAuth $token")
        }
        val base = auth.headersFor(key, baseGqlHeaders())
        val cookieToken = auth.cookieFor(key)
            ?.split(';')
            ?.asSequence()
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("auth-token=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.takeIf { it.isNotBlank() }
        return if (cookieToken == null) base else base + ("Authorization" to "OAuth $cookieToken")
    }

    /** usher 播放列表请求头：不带 Authorization / Cookie / OAuth token。 */
    internal fun usherHeaders(): Map<String, String> = baseGqlHeaders()

    internal fun mediaHeaders(login: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Origin" to ORIGIN,
        "Referer" to roomUrl(login)
    )

    private fun loginFromUrl(url: String): String? {
        val uri = runCatching { URI(LiveHttp.asUrl(url)) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host == "player.twitch.tv") {
            val channel = ExtractHttp.queryParam(url, "channel").orEmpty().trim().lowercase()
            return if (LOGIN_RE.matches(channel) && channel !in RESERVED_LOGINS) channel else null
        }
        if (host != "twitch.tv" && host != "www.twitch.tv" && host != "m.twitch.tv") return null
        val segment = uri.path.orEmpty().split('/').firstOrNull { it.isNotBlank() } ?: return null
        val login = runCatching { URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
            .trim()
            .lowercase()
        if (!LOGIN_RE.matches(login)) return null
        if (login in RESERVED_LOGINS) return null
        return login
    }

    private fun roomUrl(login: String): String = "$ORIGIN/$login"

    private fun previewTime(raw: String): String? {
        val url = raw.trim()
        if (url.isEmpty()) return null
        val sep = if (url.contains('?')) "&" else "?"
        return secureUrl("$url${sep}t=${System.currentTimeMillis() / 1000}")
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
}
