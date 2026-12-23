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
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * FC2 Live（live.fc2.com/<channelId>/）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/fc2live/fc2_api.dart,
 * fc2_link.dart, fc2_control_session.dart and fc2_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需登录：
 * - 目录：POST /contents/allchannellist.php（type=1）；
 * - 房间：POST /api/memberApi.php（channel/profile/user/streamid），返回 channel_data；
 * - 取流：POST /api/getControlServer.php 拿一次性 wss 与 orz，WebSocket 收到
 *   connect_complete 后发 get_hls_information，取 master_playlist 地址。**HLS 授权
 *   依赖这条 WebSocket 长连接存活**，所以本文件按参考的 control session 语义保留连接，
 *   并把 l_ortkn Cookie 交给播放器（LiveStream.headers）。
 *
 * 付费 / 票券 / 需登录 / 受限房间保留房间信息但不取流；不破解任何访问限制。
 * WebSocket 与播放地址接入无法在离线测试中验证，属未验证项（见交付报告）。
 */
object Fc2LivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_FC2

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://live.fc2.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 20
    private const val DIRECTORY_LIMIT = 1000
    private const val SESSION_TIMEOUT_MS = 20_000L
    private const val QUALITY_AUTO_LABEL = "自动"
    private const val QUALITY_AUTO_ID = "auto"

    private val CHANNEL_ID_RE = Regex("^[1-9][0-9]{0,11}$")
    private val LOCALES = setOf("en", "es", "de", "fr", "id", "ja", "ko", "pt", "ru", "th", "tw", "vi", "zh")
    private val ORZ_RE = Regex("^[A-Za-z0-9._~-]+$")
    private val TARGETS_RE = Regex("^[0-9]{1,3}(?:,[0-9]{1,3}){0,15}$")
    private val FC2_IMAGE_HOST_RE = Regex("(^|\\.)fc2\\.com$")

    private enum class Access { PUBLIC, PAID, LOGIN, UNPLAYABLE }

    private data class Fc2Room(
        val channelId: String,
        val userName: String,
        val title: String,
        val description: String,
        val cover: String?,
        val categoryId: Int,
        val categoryName: String,
        val viewers: Long?,
        val totalViewers: Long?,
        val isLive: Boolean,
        val isAdult: Boolean,
        val access: Access
    )

    private data class Member(val room: Fc2Room, val version: String)

    private data class Grant(val webSocket: String, val controlToken: String, val orz: String)

    private class Session(val master: String, val cookie: String, val socket: WebSocket)

    /** 参考实现同一生命周期语义：一个频道一条 control WebSocket。 */
    private val memberCache = ConcurrentHashMap<String, Member>()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val sessionLock = Any()

    private val wsClient: OkHttpClient by lazy {
        ExtractHttp.client.newBuilder()
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "live.fc2.com")

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        fetchMember(channelFromUrl(url)).room.toLiveRoom()

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val member = fetchMember(channelFromUrl(url))
        val room = member.room.toLiveRoom()
        if (!member.room.isLive) return LiveSession(room, emptyList(), LiveErrorCode.OFFLINE)
        if (member.room.access != Access.PUBLIC) {
            return LiveSession(room, emptyList(), LiveErrorCode.NEED_LOGIN)
        }
        return try {
            val session = openMaster(member)
            LiveSession(room, listOf(streamOf(member.room.channelId, session)), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            LiveSession(room, emptyList(), e.code)
        }
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        val channelId = channelFromUrl(room.roomId)
        val member = memberCache[channelId] ?: fetchMember(channelId)
        if (!member.room.isLive || member.room.access != Access.PUBLIC) return emptyList()
        return listOf(LiveQuality(QUALITY_AUTO_ID, QUALITY_AUTO_LABEL))
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!quality.isAll && quality.id != QUALITY_AUTO_ID && quality.label != QUALITY_AUTO_LABEL) {
            return emptyList()
        }
        if (!room.isLiving) return emptyList()
        val channelId = channelFromUrl(room.roomId)
        val member = memberCache[channelId] ?: fetchMember(channelId)
        if (!member.room.isLive) return emptyList()
        if (member.room.access != Access.PUBLIC) throw LiveException(LiveErrorCode.NEED_LOGIN)
        val session = openMaster(member)
        return listOf(streamOf(channelId, session))
    }

    private fun streamOf(channelId: String, session: Session): LiveStream = LiveStream(
        url = session.master,
        mimeType = LiveHttp.HLS_MIME,
        quality = QUALITY_AUTO_LABEL,
        headers = mediaHeaders(channelId) + ("Cookie" to session.cookie)
    )

    private suspend fun fetchMember(channelId: String): Member {
        val root = postForm(
            "/api/memberApi.php",
            linkedMapOf(
                "channel" to "1",
                "profile" to "1",
                "user" to "1",
                "streamid" to channelId
            )
        )
        if (root.fieldInt("status", -1) != 1) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val channel = data.fieldObj("channel_data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val profile = data.fieldObj("profile_data")
        val actual = parseChannelId(channel.stringOrEmpty("channelid"))
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (actual != channelId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val version = channel.fieldStr("version")
        if (version.length > 256) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val access = when {
            channel.fieldInt("is_limited", 0) != 0 -> Access.UNPLAYABLE
            channel.fieldInt("fee", 0) != 0 ||
                channel.fieldInt("ticketid", 0) != 0 ||
                channel.fieldInt("ticket_only", 0) != 0 -> Access.PAID
            channel.fieldInt("login_only", 0) != 0 -> Access.LOGIN
            else -> Access.PUBLIC
        }
        val categoryId = channel.fieldInt("category", 0).coerceIn(0, 99)
        val room = Fc2Room(
            channelId = channelId,
            userName = firstText(profile?.fieldStr("name"), channel.fieldStr("tname"), channelId),
            title = firstText(channel.fieldStr("title"), profile?.fieldStr("name"), channelId),
            description = channel.fieldStr("info"),
            cover = imageUrl(channel.fieldStr("image")),
            categoryId = categoryId,
            categoryName = channel.fieldStr("category_name").ifEmpty { categoryName(categoryId) },
            viewers = nonNegative(channel.fieldInt("count", -1)),
            totalViewers = nonNegative(channel.fieldInt("total", -1)),
            isLive = channel.fieldInt("is_publish", 0) == 1,
            isAdult = channel.fieldInt("adult", 0) == 1,
            access = access
        )
        val member = Member(room, version)
        synchronized(memberCache) {
            if (memberCache.size > 64) {
                memberCache.keys.firstOrNull { it != channelId }?.let(memberCache::remove)
            }
            memberCache[channelId] = member
        }
        return member
    }

    /* ------------------------------------------------------------ 列表 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val rooms = directory()
        val start = (safePage - 1) * PAGE_SIZE
        if (start >= rooms.size) return LivePage(emptyList(), false)
        val end = (start + PAGE_SIZE).coerceAtMost(rooms.size)
        val cards = rooms.subList(start, end).map { it.toCard() }
        return LivePage(cards, end < rooms.size)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val areas = listOf(
            LiveAreaItem(id = "all", name = "All", group = "FC2 Live"),
            LiveAreaItem(id = "1", name = "Idle Chat", group = "FC2 Live"),
            LiveAreaItem(id = "2", name = "Game / Work", group = "FC2 Live"),
            LiveAreaItem(id = "4", name = "Video", group = "FC2 Live"),
            LiveAreaItem(id = "9", name = "Audio", group = "FC2 Live"),
            LiveAreaItem(id = "5", name = "Other", group = "FC2 Live")
        )
        return listOf(LiveAreaGroup(name = "FC2 Live", areas = areas))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val categoryId = when (area.id) {
            "all" -> null
            "1", "2", "4", "5", "9" -> area.id.toInt()
            else -> return LivePage(emptyList(), false)
        }
        val rooms = directory().filter { categoryId == null || matchesCategory(it, categoryId) }
        val start = (safePage - 1) * PAGE_SIZE
        if (start >= rooms.size) return LivePage(emptyList(), false)
        val end = (start + PAGE_SIZE).coerceAtMost(rooms.size)
        return LivePage(rooms.subList(start, end).map { it.toCard() }, end < rooms.size)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val raw = keyword.trim()
        val safePage = page.coerceAtLeast(1)
        if (raw.isEmpty()) return LivePage(emptyList(), false)
        val exact = parseChannelId(raw)
        if (exact != null) {
            if (safePage != 1) return LivePage(emptyList(), false)
            return try {
                LivePage(listOf(fetchMember(exact).room.toCard()), false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        val query = raw.lowercase()
        val matches = directory().filter { room ->
            room.channelId.contains(query) ||
                room.userName.lowercase().contains(query) ||
                room.title.lowercase().contains(query) ||
                room.categoryName.lowercase().contains(query)
        }
        val start = (safePage - 1) * PAGE_SIZE
        if (start >= matches.size) return LivePage(emptyList(), false)
        val end = (start + PAGE_SIZE).coerceAtMost(matches.size)
        return LivePage(matches.subList(start, end).map { it.toCard() }, end < matches.size)
    }

    private suspend fun directory(): List<Fc2Room> {
        val root = postForm("/contents/allchannellist.php", emptyMap())
        return parseDirectory(root)
    }

    private fun parseDirectory(root: JsonObject): List<Fc2Room> {
        val time = root.fieldLong("time") ?: -1L
        if (time < 1L) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val rows = root.fieldArr("channel") ?: return emptyList()
        if (rows.size() > DIRECTORY_LIMIT) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val seen = HashSet<String>()
        val rooms = ArrayList<Fc2Room>()
        for (i in 0 until rows.size()) {
            val data = rows.objAt(i) ?: continue
            // Open chat / private two-shot entries are not public media rooms.
            if (data.fieldInt("type", -1) != 1) continue
            val id = parseChannelId(data.stringOrEmpty("id")) ?: continue
            if (!seen.add(id)) continue
            val access = when {
                data.fieldInt("pay", 0) != 0 || data.fieldInt("tid", 0) != 0 -> Access.PAID
                data.fieldInt("login", 0) != 0 -> Access.LOGIN
                else -> Access.PUBLIC
            }
            val categoryId = data.fieldInt("category", 0).coerceIn(0, 99)
            rooms.add(
                Fc2Room(
                    channelId = id,
                    userName = firstText(data.fieldStr("name"), id),
                    title = firstText(data.fieldStr("title"), data.fieldStr("name"), id),
                    description = "",
                    cover = imageUrl(data.fieldStr("image")),
                    categoryId = categoryId,
                    categoryName = categoryName(categoryId),
                    viewers = nonNegative(data.fieldInt("count", -1)),
                    totalViewers = nonNegative(data.fieldInt("total", -1)),
                    isLive = true,
                    isAdult = false,
                    access = access
                )
            )
        }
        return rooms
    }

    private fun Fc2Room.toCard(): LiveCard = LiveCard(
        platform = LiveHttp.PLATFORM_FC2,
        roomId = channelId,
        title = title,
        anchor = userName,
        sourceUrl = channelUrl(channelId),
        coverUrl = cover,
        area = categoryName,
        online = if (isLive) viewers else null
    )

    private fun Fc2Room.toLiveRoom(): LiveRoom = LiveRoom(
        platform = LiveHttp.PLATFORM_FC2,
        roomId = channelId,
        title = title,
        anchor = userName,
        sourceUrl = channelUrl(channelId),
        coverUrl = cover,
        area = categoryName,
        online = if (isLive) viewers else null,
        isLiving = isLive,
        nativeQualities = if (isLive && access == Access.PUBLIC) listOf(QUALITY_AUTO_ID) else emptyList()
    )

    /* ------------------------------------------------------------ 控制会话（取流） */

    private suspend fun openMaster(member: Member): Session {
        val channelId = member.room.channelId
        val grant = controlGrant(channelId, member.version)
        val endpoint = appendQuery(grant.webSocket, "control_token", grant.controlToken)
        val request = Request.Builder()
            .url(endpoint)
            .header("Origin", ORIGIN)
            .header("User-Agent", UA)
            .header("Cookie", "l_ortkn=${grant.orz}")
            .build()
        val result = CompletableDeferred<String>()
        val requested = AtomicBoolean(false)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = Unit

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 2 * 1024 * 1024) {
                    fail(result, LiveErrorCode.PLATFORM_CHANGED)
                    return
                }
                val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
                if (root == null) {
                    fail(result, LiveErrorCode.PLATFORM_CHANGED)
                    return
                }
                when (root.fieldStr("name")) {
                    "connect_complete" -> {
                        if (requested.compareAndSet(false, true)) {
                            webSocket.send("{\"name\":\"get_hls_information\",\"arguments\":{},\"id\":1}")
                        }
                    }
                    "_response_" -> {
                        if (root.fieldInt("id", -1) == 1 && !result.isCompleted) {
                            val master = parseHlsResponse(root, channelId)
                            if (master == null) {
                                result.completeExceptionally(LiveException(LiveErrorCode.PLATFORM_CHANGED))
                            } else {
                                result.complete(master)
                            }
                        }
                    }
                    "control_disconnection" -> fail(result, LiveErrorCode.NETWORK)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!result.isCompleted) {
                    result.completeExceptionally(LiveException(LiveErrorCode.NETWORK, cause = t))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (!result.isCompleted) {
                    result.completeExceptionally(LiveException(LiveErrorCode.NETWORK))
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!result.isCompleted) {
                    result.completeExceptionally(LiveException(LiveErrorCode.NETWORK))
                }
            }
        }
        val socket = wsClient.newWebSocket(request, listener)
        val master = try {
            withTimeout(SESSION_TIMEOUT_MS) { result.await() }
        } catch (e: TimeoutCancellationException) {
            socket.cancel()
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        } catch (e: CancellationException) {
            socket.cancel()
            throw e
        } catch (e: Exception) {
            socket.cancel()
            throw if (e is LiveException) e else LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        val session = Session(master = master, cookie = "l_ortkn=${grant.orz}", socket = socket)
        synchronized(sessionLock) {
            sessions.put(channelId, session)?.socket?.close(1000, null)
        }
        return session
    }

    private fun fail(result: CompletableDeferred<String>, code: LiveErrorCode) {
        if (!result.isCompleted) result.completeExceptionally(LiveException(code))
    }

    private suspend fun controlGrant(channelId: String, version: String): Grant {
        val root = postForm(
            "/api/getControlServer.php",
            linkedMapOf(
                "channel_id" to channelId,
                "mode" to "play",
                "orz" to "",
                "channel_version" to version,
                "client_version" to "2.1.0\n [1]",
                "client_type" to "pc",
                "client_app" to "browser_hls",
                "ipv6" to ""
            )
        )
        val status = root.fieldInt("status", -1)
        if (status != 0) throw LiveException(LiveErrorCode.NEED_LOGIN, detail = status)
        val rawUri = root.fieldStr("url")
        val token = root.fieldStr("control_token")
        val orz = root.fieldStr("orz_raw")
        if (rawUri.isEmpty() || rawUri.length > 2048) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (token.isEmpty() || token.length > 4096) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (!ORZ_RE.matches(orz) || orz.length > 256) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val uri = runCatching { URI(rawUri) }.getOrNull() ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (uri.scheme?.lowercase() != "wss") throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (!uri.userInfo.isNullOrEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val host = uri.host?.lowercase() ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (host != "live.fc2.com" && !host.endsWith(".live.fc2.com")) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        if (uri.path != "/control/channels/$channelId") throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (uri.rawQuery != null || uri.fragment != null) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return Grant(rawUri, token, orz)
    }

    /** 取 WebSocket `_response_` 里的 master playlist 地址；不合法返回 null。 */
    fun parseHlsResponse(root: JsonObject, expectedChannelId: String): String? {
        if (root.fieldStr("name") != "_response_" || root.fieldInt("id", -1) != 1) return null
        val arguments = root.fieldObj("arguments") ?: return null
        if (arguments.fieldInt("status", -1) != 0) return null
        val playlists = arguments.fieldArr("playlists") ?: return null
        for (i in 0 until playlists.size()) {
            val item = playlists.objAt(i) ?: continue
            if (item.fieldInt("mode", -1) != 0 || item.fieldInt("status", -1) != 0) continue
            return parseMasterUrl(item.fieldStr("url"), expectedChannelId)
        }
        return null
    }

    private fun parseMasterUrl(raw: String, channelId: String): String? {
        if (raw.isEmpty() || raw.length > 4096) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || uri.fragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "live.fc2.com" && !host.endsWith(".live.fc2.com")) return null
        if (uri.path != "/a/stream/$channelId/0/master_playlist") return null
        val pairs = uri.rawQuery?.split('&') ?: return null
        if (pairs.size != 3) return null
        val params = HashMap<String, String>()
        for (pair in pairs) {
            val key = runCatching { URLDecoder.decode(pair.substringBefore('='), "UTF-8") }.getOrNull() ?: return null
            val value = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull()
                ?: return null
            if (params.containsKey(key)) return null
            params[key] = value
        }
        val c = params["c"] ?: return null
        val d = params["d"] ?: return null
        val targets = params["targets"] ?: return null
        if (c.isEmpty() || c.length > 1024) return null
        if (d.isEmpty() || d.length > 1024) return null
        if (!TARGETS_RE.matches(targets)) return null
        if (params.size != 3) return null
        return uri.toString()
    }

    /* ------------------------------------------------------------ 请求 / 链接 */

    private suspend fun postForm(path: String, form: Map<String, String>): JsonObject {
        val body = form.entries.joinToString("&") { (key, value) -> encodeUrl(key) + "=" + encodeUrl(value) }
        return try {
            ExtractHttp.postForm(ORIGIN + path, body, requestHeaders())
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
    }

    private fun requestHeaders(): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, text/javascript, */*; q=0.01",
        "Accept-Language" to "ja,en-US;q=0.9,en;q=0.8",
        "Origin" to ORIGIN,
        "Referer" to "$ORIGIN/",
        "X-Requested-With" to "XMLHttpRequest"
    )

    private fun mediaHeaders(channelId: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Origin" to ORIGIN,
        "Referer" to channelUrl(channelId)
    )

    private fun appendQuery(url: String, key: String, value: String): String =
        url + (if (url.contains('?')) "&" else "?") + encodeUrl(key) + "=" + encodeUrl(value)

    fun channelUrl(channelId: String): String = "$ORIGIN/$channelId/"

    fun channelFromUrl(url: String): String =
        parseChannelId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)

    fun parseChannelId(raw: String): String? {
        val input = raw.trim()
        if (CHANNEL_ID_RE.matches(input)) return input
        val uri = runCatching { URI(input) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.host?.lowercase() != "live.fc2.com") return null
        if (uri.fragment != null) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size == 1 && CHANNEL_ID_RE.matches(segments[0])) return segments[0]
        if (segments.size == 2 && LOCALES.contains(segments[0].lowercase()) && CHANNEL_ID_RE.matches(segments[1])) {
            return segments[1]
        }
        return null
    }

    fun categoryName(category: Int): String = when (category) {
        1 -> "Idle Chat"
        2, 3 -> "Game / Work"
        4 -> "Video"
        5 -> "Other"
        9 -> "Audio"
        else -> "FC2 Live"
    }

    private fun matchesCategory(room: Fc2Room, category: Int): Boolean =
        room.categoryId == category || (category == 2 && room.categoryId == 3)

    private fun imageUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 8192) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || uri.fragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (!FC2_IMAGE_HOST_RE.containsMatchIn(host)) return null
        return uri.toString()
    }

    private fun nonNegative(value: Int): Long? = if (value >= 0) value.toLong() else null

    private fun firstText(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()
}
