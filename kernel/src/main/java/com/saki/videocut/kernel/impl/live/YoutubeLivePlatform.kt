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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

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
 * 推荐与搜索（2026-12-24 新增）：
 * - 推荐：抓 https://www.youtube.com/live 的 ytInitialData，取「Live Now」货架里真正的直播条目
 *   （没有 upcomingEventData / 发布时间 / 时长的小时级条目）；该页没有续页令牌，只返回第一页。
 * - 搜索：抓 https://www.youtube.com/results?search_query=<词>&sp=EgJAAQ%3D%3D 的直播筛选结果，
 *   只保留带 BADGE_STYLE_TYPE_LIVE_NOW 的条目；续页用初始页里的 continuationCommand.token
 *   走 youtubei/v1/search，令牌按关键词缓存在内存里。
 * - 带 Cookie 时页头和 youtubei 请求都会带登录态，推荐 / 搜索按账号结果返回；Cookie 只发往
 *   youtube.com，不进入媒体地址请求头。
 * 订阅直播（OAuth，实验性，2026-12-24）：
 * - auth.tokenFor("youtube") 只用于 Google Data API subscriptions（Authorization: Bearer），
 *   最多 2 页 / 100 个订阅，最多检查 20 个频道（4 个一批并发），结果按 token 哈希缓存 5 分钟；
 *   token 不进入 URL、媒体请求头，也不当作 YouTube 站内 Cookie。
 * - 用公开频道 /live 页确认正在直播的订阅并置顶合并进 recommend(page=1)；Data API 失败/无权限/
 *   配额时退回匿名 /live，并在 LivePage.noteCode 标 RATE_LIMITED；空订阅不算失败。
 * - token 不能解锁年龄限制、频道会员或 DRM；需要登录的播放器状态仍走原有 NEED_LOGIN 分支。
 */
object YoutubeLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_YOUTUBE

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.SEARCH,
        LiveCapability.PLAY,
        LiveCapability.LOGIN
    )

    private const val ORIGIN = "https://www.youtube.com"
    private const val FALLBACK_API_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val RESPONSE_LIMIT = 16 * 1024 * 1024
    private const val MANIFEST_LIMIT = 4 * 1024 * 1024
    private const val LIVE_SEARCH_FILTER = "EgJAAQ%3D%3D"
    private const val SEARCH_SESSION_TTL_MS = 30 * 60 * 1000L
    private const val DATA_API_SUBSCRIPTIONS = "https://www.googleapis.com/youtube/v3/subscriptions"
    internal const val SUBSCRIPTION_PAGE_SIZE = 50
    internal const val SUBSCRIPTION_MAX_PAGES = 2
    internal const val SUBSCRIPTION_MAX_CHANNELS = 100
    internal const val SUBSCRIPTION_MAX_CHECKS = 20
    private const val SUBSCRIPTION_CHECK_CONCURRENCY = 4
    private const val SUBSCRIPTION_CACHE_TTL_MS = 5 * 60 * 1000L
    private const val SUBSCRIPTION_FAILURE_TTL_MS = 60 * 1000L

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
    private val CLIENT_VERSION_RE = Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")

    private enum class State { LIVE, OFFLINE, RESTRICTED, UNKNOWN }

    /** 搜索续页：youtubei 需要初始页的 API key、WEB 客户端版本和下一段 token。 */
    private data class SearchSession(
        val page: Int,
        val token: String,
        val apiKey: String,
        val clientVersion: String,
        val createdAt: Long
    )

    private val searchSessions = ConcurrentHashMap<String, SearchSession>()
    private val subscriptionCaches = ConcurrentHashMap<String, SubscriptionCacheEntry>()

    /** 订阅列表里的频道条目；只使用频道 id / 标题 / 头像，不保存 OAuth token。 */
    internal data class SubscribedChannel(
        val channelId: String,
        val title: String,
        val avatarUrl: String? = null
    )

    /** YouTube Data API subscriptions 的一页：频道与下一页 token。 */
    internal data class SubscriptionPage(
        val channels: List<SubscribedChannel>,
        val nextPageToken: String?
    )

    private data class SubscriptionCacheEntry(
        val createdAt: Long,
        val cards: List<LiveCard>?,
        val failed: Boolean
    )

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
        val videoId = resolveVideoId(url, auth)
        val info = fetchPlayer(videoId, includeMedia = false, auth = auth)
        return toRoom(info, emptyList())
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val videoId = resolveVideoId(url, auth)
        val info = fetchPlayer(videoId, includeMedia = true, auth = auth)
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

    /* ------------------------------------------------------------ 推荐 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        if (page > 1) return LivePage(emptyList(), false)
        val html = getText(
            "$ORIGIN/live?hl=en&gl=US",
            pageHeaders("", auth)
        )
        val base = parseRecommendCards(embeddedObject(html, "ytInitialData"))
        // Google OAuth token 只用于 Data API；公开 /live 页仍走 Cookie 路径，token 不当站内 Cookie。
        if (!subscriptionsEnabled(auth)) return LivePage(base, false)
        val token = auth.tokenFor(key) ?: return LivePage(base, false)
        val subscribed = loadSubscribedLiveCards(token, auth)
            ?: return LivePage(base, false, LiveErrorCode.RATE_LIMITED)
        return LivePage(mergeSubscriptionCards(subscribed, base), false)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val query = keyword.trim()
        if (query.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        if (query.length > 512) return LivePage(emptyList(), false)
        if (safePage == 1) {
            val result = fetchSearchPage(query, auth)
            val token = findContinuationToken(result.data.first)
            if (token != null) {
                rememberSearchSession(
                    query,
                    SearchSession(
                        page = 2,
                        token = token,
                        apiKey = result.data.second,
                        clientVersion = result.clientVersion,
                        createdAt = System.currentTimeMillis()
                    )
                )
            } else {
                searchSessions.remove(query)
            }
            return LivePage(result.cards, token != null)
        }
        val session = searchSessions[query] ?: return LivePage(emptyList(), false)
        if (session.page != safePage) return LivePage(emptyList(), false)
        if (System.currentTimeMillis() - session.createdAt > SEARCH_SESSION_TTL_MS) {
            searchSessions.remove(query)
            return LivePage(emptyList(), false)
        }
        val data = fetchSearchContinuation(query, session, auth)
        val next = findContinuationToken(data)
        if (next != null) {
            rememberSearchSession(
                query,
                session.copy(
                    page = safePage + 1,
                    token = next,
                    createdAt = System.currentTimeMillis()
                )
            )
        } else {
            searchSessions.remove(query)
        }
        val cards = parseSearchCards(data)
        return LivePage(cards, next != null)
    }

    private data class SearchPage(
        val data: Pair<JsonObject, String>,
        val clientVersion: String,
        val cards: List<LiveCard>
    )

    private suspend fun fetchSearchPage(query: String, auth: LiveAuth): SearchPage {
        val html = getText(
            "$ORIGIN/results?search_query=" + encodeUrl(query) +
                "&sp=" + LIVE_SEARCH_FILTER + "&hl=en&gl=US",
            pageHeaders("", auth)
        )
        val data = embeddedObject(html, "ytInitialData")
        val apiKey = API_KEY_RE.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: FALLBACK_API_KEY
        val clientVersion = CLIENT_VERSION_RE.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            ?: "2.20240101.00.00"
        return SearchPage(
            data = data to apiKey,
            clientVersion = clientVersion,
            cards = parseSearchCards(data)
        )
    }

    private suspend fun fetchSearchContinuation(
        query: String,
        session: SearchSession,
        auth: LiveAuth
    ): JsonObject {
        val root = JsonObject().apply {
            add("context", webContext(session.clientVersion))
            addProperty("continuation", session.token)
        }
        val headers = pageHeaders("", auth) + mapOf(
            "Accept" to "application/json",
            "Origin" to ORIGIN,
            "X-Youtube-Client-Name" to "1",
            "X-Youtube-Client-Version" to session.clientVersion
        )
        return postJson(
            "$ORIGIN/youtubei/v1/search?key=" + encodeUrl(session.apiKey),
            root.toString(),
            headers
        )
    }

    private fun webContext(clientVersion: String): JsonObject = JsonObject().apply {
        add("client", JsonObject().apply {
            addProperty("clientName", "WEB")
            addProperty("clientVersion", clientVersion)
            addProperty("hl", "en")
            addProperty("gl", "US")
        })
        add("user", JsonObject().apply { addProperty("lockedSafetyMode", false) })
    }

    private fun rememberSearchSession(query: String, session: SearchSession) {
        val now = System.currentTimeMillis()
        if (searchSessions.size > 12) {
            for (key in searchSessions.keys.toList()) {
                val value = searchSessions[key] ?: continue
                if (now - value.createdAt > SEARCH_SESSION_TTL_MS) searchSessions.remove(key)
            }
            if (searchSessions.size > 24) searchSessions.clear()
        }
        searchSessions[query] = session
    }

    private fun findContinuationToken(root: JsonObject): String? {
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
                val token = obj.fieldObj("continuationCommand")?.fieldStr("token")
                if (!token.isNullOrBlank()) return token
                for ((_, child) in obj.entrySet()) {
                    walk(child)?.let { return it }
                }
            }
            return null
        }
        return walk(root)
    }

    /** 深度优先收集 videoRenderer，按 [filter] 留下直播条目并按视频 id 去重。 */
    private fun collectVideoRenderers(
        root: JsonObject,
        filter: (JsonObject) -> Boolean
    ): List<LiveCard> {
        val cards = LinkedHashMap<String, LiveCard>()
        var visited = 0
        fun walk(value: com.google.gson.JsonElement?) {
            if (value == null) return
            if (++visited > 250000) return
            if (value.isJsonArray) {
                for (item in value.asJsonArray) walk(item)
            } else if (value.isJsonObject) {
                val obj = value.asJsonObject
                val renderer = obj.fieldObj("videoRenderer")
                if (renderer != null) {
                    if (filter(renderer)) {
                        cardOf(renderer)?.let { cards[it.roomId] = it }
                    }
                    return
                }
                for ((_, child) in obj.entrySet()) walk(child)
            }
        }
        walk(root)
        return cards.values.toList()
    }

    private fun cardOf(renderer: JsonObject): LiveCard? {
        val id = normalizeVideoId(renderer.fieldStr("videoId")) ?: return null
        val title = runsText(renderer.get("title")).trim().ifEmpty { id }
        val author = runsText(renderer.get("ownerText"))
            .ifEmpty { runsText(renderer.get("longBylineText")) }
            .ifEmpty { runsText(renderer.get("shortBylineText")) }
            .trim()
        return LiveCard(
            platform = key,
            roomId = id,
            title = title,
            anchor = author,
            sourceUrl = "$ORIGIN/live/$id",
            coverUrl = thumbnailFrom(renderer.get("thumbnail")),
            online = parseViewers(renderer.get("viewCountText")),
            area = null
        )
    }

    private fun parseViewers(value: com.google.gson.JsonElement?): Long? {
        val raw = runsText(value)
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        return digits.toLongOrNull()?.takeIf { it >= 0 }
    }

    /** /live 页：没有预约、没有发布时间、没有时长的 videoRenderer 才是正在直播。 */
    private fun isLiveNow(renderer: JsonObject): Boolean =
        !renderer.has("upcomingEventData") &&
            !renderer.has("publishedTimeText") &&
            !renderer.has("lengthText") &&
            !renderer.fieldStr("videoId").isNullOrBlank()

    /** 搜索页：只认 LIVE_NOW 徽标，避免把普通视频当成直播。 */
    private fun hasLiveBadge(renderer: JsonObject): Boolean {
        val badges = renderer.fieldArr("badges") ?: return false
        for (index in 0 until badges.size()) {
            val badge = badges.objAt(index)?.fieldObj("metadataBadgeRenderer") ?: continue
            if (badge.fieldStr("style") == "BADGE_STYLE_TYPE_LIVE_NOW") return true
        }
        return false
    }

    private fun isLiveNowForSearch(renderer: JsonObject): Boolean = hasLiveBadge(renderer)

    /** 供 JVM 单测直接喂 /live 的 ytInitialData，验证直播条目的筛选。 */
    internal fun parseRecommendCards(data: JsonObject): List<LiveCard> =
        collectVideoRenderers(data) { renderer -> isLiveNow(renderer) }

    /** 供 JVM 单测直接喂直播搜索的 ytInitialData。 */
    internal fun parseSearchCards(data: JsonObject): List<LiveCard> =
        collectVideoRenderers(data) { renderer -> isLiveNowForSearch(renderer) }

    /** 搜索页 / 续页响应里的下一段令牌；没有更多时为 null。 */
    internal fun parseSearchToken(data: JsonObject): String? = findContinuationToken(data)


    /* ------------------------------------------------------------ 订阅直播（OAuth，实验性） */

    /** token 存在才启用订阅直播；无 token 时 recommend 的路径与旧版完全一致。 */
    internal fun subscriptionsEnabled(auth: LiveAuth): Boolean = auth.tokenFor(key) != null

    /**
     * 订阅直播：按 token 隔离缓存 5 分钟。返回 null 表示拉取失败（已在缓存里记短失败态），
     * 调用方应静默退回匿名 /live，并在 LivePage.noteCode 标注 RATE_LIMITED。
     */
    private suspend fun loadSubscribedLiveCards(token: String, auth: LiveAuth): List<LiveCard>? {
        val cacheKey = subscriptionCacheKey(token)
        val now = System.currentTimeMillis()
        subscriptionCaches[cacheKey]?.let { entry ->
            val ttl = if (entry.failed) SUBSCRIPTION_FAILURE_TTL_MS else SUBSCRIPTION_CACHE_TTL_MS
            if (now - entry.createdAt < ttl) return entry.cards
        }
        val cards = try {
            val channels = fetchSubscribedChannels(token)
            if (channels.isEmpty()) emptyList() else detectSubscribedLiveCards(channels, auth)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rememberSubscriptionCache(
                cacheKey,
                SubscriptionCacheEntry(createdAt = now, cards = null, failed = true)
            )
            return null
        }
        rememberSubscriptionCache(
            cacheKey,
            SubscriptionCacheEntry(createdAt = now, cards = cards, failed = false)
        )
        return cards
    }

    /**
     * 最多 2 页（每页 50）拿订阅频道。Authorization: Bearer 只在这里发送，
     * 且 URL 必须通过 [tokenHostAllowed] 的白名单检查；token 不进入 URL。
     */
    private suspend fun fetchSubscribedChannels(token: String): List<SubscribedChannel> {
        val pages = ArrayList<SubscriptionPage>()
        var pageToken: String? = null
        var pageIndex = 0
        while (pageIndex < SUBSCRIPTION_MAX_PAGES) {
            val url = subscriptionApiUrl(pageToken)
            if (!tokenHostAllowed(url)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val text = getText(url, dataApiHeaders(token))
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
                ?: throw LiveException(LiveErrorCode.RATE_LIMITED)
            val page = parseSubscriptionPage(root) ?: throw LiveException(LiveErrorCode.RATE_LIMITED)
            pages.add(page)
            pageIndex += 1
            val next = page.nextPageToken
            if (next.isNullOrBlank()) break
            pageToken = next
        }
        return collectSubscriptionChannels(pages)
    }

    /** 用公开频道 /live 页检测直播；最多检查 20 个，4 个一批并发。 */
    private suspend fun detectSubscribedLiveCards(
        channels: List<SubscribedChannel>,
        auth: LiveAuth
    ): List<LiveCard> {
        val limited = channels.take(SUBSCRIPTION_MAX_CHECKS)
        val liveVideoIds = LinkedHashMap<String, String>()
        for (chunk in limited.chunked(SUBSCRIPTION_CHECK_CONCURRENCY)) {
            val found = coroutineScope {
                chunk.map { channel ->
                    async {
                        val videoId = try {
                            liveVideoIdForChannel(channel.channelId, auth)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        channel.channelId to videoId
                    }
                }.awaitAll()
            }
            for ((channelId, videoId) in found) {
                if (videoId != null && videoId.isNotBlank()) liveVideoIds[channelId] = videoId
            }
        }
        return subscribedLiveCards(limited, liveVideoIds)
    }

    /** 复用现有公开频道 /live 解析：expand → parseRef → videoIdFromPage。 */
    private suspend fun liveVideoIdForChannel(channelId: String, auth: LiveAuth): String? {
        if (!CHANNEL_ID_RE.matches(channelId)) return null
        val url = "$ORIGIN/channel/$channelId/live"
        val finalUrl = try {
            ExtractHttp.expand(url, pageHeaders("", auth))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            url
        }
        val ref = parseRef(finalUrl)
        if (ref is Ref.Video) return ref.id
        val body = getText(finalUrl, pageHeaders("", auth))
        return videoIdFromPage(body)
    }

    /** 解析 subscriptions API 一页；error 响应返回 null（由调用方降级）。 */
    internal fun parseSubscriptionPage(root: JsonObject): SubscriptionPage? {
        if (root.fieldObj("error") != null) return null
        val items = root.fieldArr("items")
            ?: return SubscriptionPage(emptyList(), nextSubscriptionPageToken(root))
        if (items.size() > 100) return null
        val channels = ArrayList<SubscribedChannel>()
        for (index in 0 until items.size()) {
            val snippet = items.objAt(index)?.fieldObj("snippet") ?: continue
            val resourceId = snippet.fieldObj("resourceId")
            val channelId = resourceId?.fieldStr("channelId").orEmpty().trim()
            if (!CHANNEL_ID_RE.matches(channelId)) continue
            val title = snippet.fieldStr("title").trim().ifEmpty { channelId }
            channels.add(
                SubscribedChannel(
                    channelId = channelId,
                    title = title,
                    avatarUrl = dataApiThumbnail(snippet)
                )
            )
        }
        return SubscriptionPage(channels, nextSubscriptionPageToken(root))
    }

    /** Data API 的 snippet.thumbnails 是对象（default/medium/high…），不是 innertube 的数组。 */
    private fun dataApiThumbnail(snippet: JsonObject): String? {
        val thumbs = snippet.fieldObj("thumbnails") ?: return null
        for (name in listOf("high", "medium", "default", "standard", "maxres")) {
            val raw = thumbs.fieldObj(name)?.fieldStr("url").orEmpty().trim()
            if (raw.isNotEmpty() && isImageUri(raw)) return raw
        }
        return null
    }

    /** 订阅分页上限（2 页 / 100 个）与去重；顺序按接口返回。 */
    internal fun collectSubscriptionChannels(pages: List<SubscriptionPage>): List<SubscribedChannel> {
        val out = LinkedHashMap<String, SubscribedChannel>()
        for (page in pages.take(SUBSCRIPTION_MAX_PAGES)) {
            for (channel in page.channels) {
                if (out.size >= SUBSCRIPTION_MAX_CHANNELS) return out.values.toList()
                out.putIfAbsent(channel.channelId, channel)
            }
        }
        return out.values.toList()
    }

    /** 只保留已确认直播的订阅频道；卡片 sourceUrl 走 /live/<videoId>，可被现有解析器识别。 */
    internal fun subscribedLiveCards(
        subscribed: List<SubscribedChannel>,
        liveVideoIds: Map<String, String>
    ): List<LiveCard> {
        val out = LinkedHashMap<String, LiveCard>()
        for (channel in subscribed) {
            val videoId = liveVideoIds[channel.channelId]?.trim() ?: continue
            if (!VIDEO_ID_RE.matches(videoId)) continue
            val title = channel.title.ifBlank { videoId }
            out.putIfAbsent(
                videoId,
                LiveCard(
                    platform = key,
                    roomId = videoId,
                    title = title,
                    anchor = title,
                    sourceUrl = "$ORIGIN/live/$videoId",
                    coverUrl = channel.avatarUrl,
                    avatarUrl = channel.avatarUrl
                )
            )
        }
        return out.values.toList()
    }

    /** 订阅卡片置顶，后面接匿名 /live；按 roomId（videoId）去重。 */
    internal fun mergeSubscriptionCards(subscribed: List<LiveCard>, base: List<LiveCard>): List<LiveCard> {
        val out = LinkedHashMap<String, LiveCard>()
        for (card in subscribed) out.putIfAbsent(card.roomId, card)
        for (card in base) out.putIfAbsent(card.roomId, card)
        return out.values.toList()
    }

    internal fun subscriptionApiUrl(pageToken: String? = null): String {
        val base = "$DATA_API_SUBSCRIPTIONS?part=snippet&mine=true" +
            "&maxResults=$SUBSCRIPTION_PAGE_SIZE&order=alphabetical"
        return if (pageToken.isNullOrBlank()) base else "$base&pageToken=${encodeUrl(pageToken)}"
    }

    /** 只有 Data API 域名才允许带 Bearer token。 */
    internal fun tokenHostAllowed(url: String): Boolean {
        val uri = parseUri(url) ?: return false
        val host = uri.host?.lowercase() ?: return false
        val scheme = uri.scheme ?: return false
        return scheme.equals("https", true) && host == "www.googleapis.com"
    }

    /** Data API 请求头；非法 token 不生成 Authorization，token 不进 URL。 */
    internal fun dataApiHeaders(token: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/json"
        headers["User-Agent"] = UA
        val safe = safeBearerToken(token)
        if (safe != null) headers["Authorization"] = "Bearer $safe"
        return headers
    }

    private fun safeBearerToken(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 8192) return null
        if (value.any { it == '\r' || it == '\n' || it.code < 0x20 || it.code > 0x7e }) return null
        return value
    }

    /** 缓存 key 用 token 的 SHA-256，避免把 token 本身放进内存 key / 日志。 */
    internal fun subscriptionCacheKey(token: String): String {
        val digest = runCatching {
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        }.getOrNull() ?: return "len-${token.length}"
        val builder = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            builder.append("0123456789abcdef"[value ushr 4])
            builder.append("0123456789abcdef"[value and 0x0f])
        }
        return builder.toString()
    }

    private fun rememberSubscriptionCache(key: String, entry: SubscriptionCacheEntry) {
        val now = System.currentTimeMillis()
        if (subscriptionCaches.size > 12) {
            for (existingKey in subscriptionCaches.keys.toList()) {
                val existing = subscriptionCaches[existingKey] ?: continue
                val ttl = if (existing.failed) SUBSCRIPTION_FAILURE_TTL_MS else SUBSCRIPTION_CACHE_TTL_MS
                if (now - existing.createdAt > ttl) subscriptionCaches.remove(existingKey)
            }
            if (subscriptionCaches.size > 24) subscriptionCaches.clear()
        }
        subscriptionCaches[key] = entry
    }

    private fun nextSubscriptionPageToken(root: JsonObject): String? {
        val raw = root.fieldStr("nextPageToken").trim()
        if (raw.isEmpty() || raw.length > 4096) return null
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return null
        return raw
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
        val info = fetchPlayer(room.roomId, includeMedia = true, auth = auth)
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

    private suspend fun resolveVideoId(url: String, auth: LiveAuth): String {
        val ref = parseOrReference(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return when (ref) {
            is Ref.Video -> ref.id
            is Ref.Channel -> resolveChannel(ref, auth)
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

    private suspend fun resolveChannel(ref: Ref.Channel, auth: LiveAuth): String {
        val base = "$ORIGIN/${ref.path}"
        val candidates = LinkedHashSet<String>()
        candidates.add(base)
        if (!base.trimEnd('/').endsWith("/live")) candidates.add(base.trimEnd('/') + "/live")
        var lastError: LiveException? = null
        for (candidate in candidates) {
            try {
                val finalUrl = ExtractHttp.expand(candidate, pageHeaders("", auth))
                val finalRef = parseRef(finalUrl)
                if (finalRef is Ref.Video) return finalRef.id
                val body = getText(finalUrl, pageHeaders("", auth))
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

    private suspend fun fetchPlayer(
        videoId: String,
        includeMedia: Boolean,
        auth: LiveAuth = LiveAuth.NONE
    ): Info {
        val id = normalizeVideoId(videoId) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val page = getText(videoUrl(id), pageHeaders(id, auth))
        val initialPlayer = embeddedObject(page, "ytInitialPlayerResponse")
        val initialData = embeddedObject(page, "ytInitialData")
        val apiKey = API_KEY_RE.find(page)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: FALLBACK_API_KEY
        val api = postJson(
            "$ORIGIN/youtubei/v1/player?key=" + encodeUrl(apiKey),
            playerBody(id),
            pageHeaders(id, auth) + mapOf("Accept" to "application/json", "Origin" to ORIGIN)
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

    internal fun pageHeaders(videoId: String, auth: LiveAuth = LiveAuth.NONE): Map<String, String> {
        val cookie = auth.cookieFor(key)
        return mapOf(
            "User-Agent" to UA,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
            "Cookie" to if (cookie == null) "SOCS=CAI" else "$cookie; SOCS=CAI",
            "Referer" to if (videoId.isEmpty()) "$ORIGIN/" else videoUrl(videoId)
        )
    }

    internal fun mediaHeaders(videoId: String): Map<String, String> = mapOf(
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
