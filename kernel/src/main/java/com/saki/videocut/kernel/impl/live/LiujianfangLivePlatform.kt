// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonElement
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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * 六间房直播。
 *
 * Ported/adapted from pure_live lib/shared/platforms/sixroom/sixroom_site.dart、
 * sixroom_api.dart、sixroom_link.dart @ 21a333f (AGPL-3.0)。
 *
 * - 房间页：`https://v.6.cn/<roomId>`；房间号 2–12 位，主播 uid 2–13 位。
 * - 列表中首页 `https://v.6.cn/` 里嵌了整页数据：`window.__SMARTY_ALL_VARIABLES__ = {...}` 的
 *   `typeList`（JSON 字符串或数组），按 uid/rid 抠出主播；再按 `anchor_area` 本地分区、分页。
 * - 房间需要先拿到主播 uid（房间页里的 `rid: '<uid>', roomid: <roomId>`），再 POST 手机接口
 *   `https://v.6.cn/coop/mobile/index.php?padapi=coop-mobile-inroom.php`，表单
 *   `av=3.1&encpass=&logiuid=&project=v6iphone&rate=1&rid=&ruid=<uid>`。
 * - 播放地址只有 FLV：`https://wlive.6rooms.com/httpflv/<flvtitle>.flv`，其中 flvtitle 必须是
 *   `v<uid>-<liveId>` 或 `v<uid>-<liveId>-many`；wlive 会 302 到 CDN，播放器需跟随重定向。
 * - 昵称搜索是 SSR：`https://v.6.cn/search.php?type=use&key=<keyword>`。
 *
 * 匿名可用，无需登录；私密房（isPriveRoom）与黑屏房（blackScreenInfo.msg）不返回线路。
 */
object LiujianfangLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_LIUJIANFANG

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val WEB_ORIGIN = "https://v.6.cn"
    private const val MOBILE_ORIGIN = "https://ios.6.cn"
    private const val MEDIA_ORIGIN = "https://wlive.6rooms.com"
    private const val INROOM_PATH = "/coop/mobile/index.php?padapi=coop-mobile-inroom.php"
    private const val PAGE_SIZE = 30
    private const val DIRECTORY_CACHE_MS = 90_000L
    private const val STATE_LIVE = 0
    private const val STATE_OFFLINE = 1
    private const val STATE_RESTRICTED = 2
    private const val STATE_UNKNOWN = 3
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val MOBILE_USER_AGENT = "ios/7.830 (ios 17.0; ; iPhone 15 (A2846/A3089/A3090/A3092))"

    private val WEB_HEADERS = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.7",
        "Referer" to "$WEB_ORIGIN/"
    )

    private val MOBILE_HEADERS = mapOf(
        "User-Agent" to MOBILE_USER_AGENT,
        "Accept" to "application/json,text/plain,*/*",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.7",
        "Referer" to "$MOBILE_ORIGIN/?ver=8.0.3&build=4"
    )

    private val FORM_MEDIA = "application/x-www-form-urlencoded".toMediaType()
    private val ROOM_ID_RE = Regex("^[1-9][0-9]{1,11}$")
    private val USER_ID_RE = Regex("^[1-9][0-9]{1,12}$")
    private val REMIND_RE = Regex("class\\s*=\\s*[\"'][^\"']*\\bremind\\b", RegexOption.IGNORE_CASE)
    private val CANONICAL_TAG_RE = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val USER_ID_IN_PAGE_RE = Regex(
        "\\brid\\s*:\\s*['\"]([1-9][0-9]{1,12})['\"]\\s*,\\s*roomid\\s*:\\s*['\"]?([1-9][0-9]{1,11})['\"]?"
    )
    private val SEARCH_UL_RE = Regex(
        "<ul\\b[^>]*class\\s*=\\s*[\"'][^\"']*\\bsearch-user\\b[^\"']*[\"'][^>]*>(.*?)</ul>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val SEARCH_LI_RE = Regex(
        "<li\\b([^>]*)>(.*?)</li>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val ANCHOR_TAG_RE = Regex("<a\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val IMG_TAG_RE = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val ALIAS_RE = Regex(
        "class\\s*=\\s*[\"'][^\"']*\\balias\\b[^\"']*[\"'][^>]*>\\s*([^<]+)",
        RegexOption.IGNORE_CASE
    )
    private val LIVE_ICON_RE = Regex(
        "<i\\b[^>]*class\\s*=\\s*[\"'][^\"']*\\blive\\b[^\"']*[\"']",
        RegexOption.IGNORE_CASE
    )

    private data class Category(val id: String, val name: String, val area: String?)

    private data class Variant(
        val id: String,
        val protocol: String,
        val resolution: String,
        val bitrate: Int?,
        val urls: List<String>
    )

    private data class Room(
        val roomId: String,
        val userId: String,
        val liveId: String,
        val nick: String,
        val title: String,
        val avatar: String?,
        val cover: String?,
        val category: String,
        val popularity: Int?,
        val followers: Int?,
        val state: Int,
        val variants: List<Variant>,
        val privateRoom: Boolean = false,
        val blackScreen: Boolean = false
    )

    private data class DirectoryResult(val rooms: List<Room>, val hasMore: Boolean)

    private data class DirectoryCache(val fetchedAt: Long, val rooms: List<Room>)

    private val categories = listOf(
        Category("all", "全部", null),
        Category("song", "歌区", "歌区"),
        Category("dance", "舞区", "舞区"),
        Category("talk", "脱口秀", "脱口秀"),
        Category("face", "星颜", "星颜"),
        Category("party", "派对", "派对")
    )

    private val userIds = ConcurrentHashMap<String, String>()

    @Volatile
    private var directoryCache: DirectoryCache? = null

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "v.6.cn", "m.6.cn")

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val roomId = parseRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toRoom(fetchRoom(roomId))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val roomId = parseRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchRoom(roomId)
        val room = toRoom(detail)
        val note = when {
            detail.privateRoom -> LiveErrorCode.DRM
            detail.state != STATE_LIVE -> LiveErrorCode.OFFLINE
            detail.variants.isEmpty() -> LiveErrorCode.EMPTY
            else -> null
        }
        if (note != null) return LiveSession(room, emptyList(), note)
        return LiveSession(room, streamsOf(detail, LiveQuality.ALL), null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        val label = room.nativeQualities.firstOrNull() ?: return emptyList()
        // 参考实现只有一个 FLV 档位，id 固定为 flv:source。
        return listOf(LiveQuality(id = "flv:source", label = label))
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = parseRoomId(room.roomId) ?: parseRoomId(room.sourceUrl) ?: return emptyList()
        val detail = fetchRoom(roomId)
        return streamsOf(detail, quality)
    }

    private fun streamsOf(room: Room, quality: LiveQuality): List<LiveStream> {
        if (room.state != STATE_LIVE || room.privateRoom || room.blackScreen) return emptyList()
        val headers = mediaHeaders(room.roomId)
        val out = ArrayList<LiveStream>()
        for (variant in room.variants) {
            val label = qualityLabel(variant)
            if (!quality.isAll && quality.id != variant.id && quality.label != label) continue
            val mime = if (variant.protocol == "hls") LiveHttp.HLS_MIME else LiveHttp.FLV_MIME
            for (url in variant.urls) {
                out.add(LiveStream(url = url, mimeType = mime, quality = label, headers = headers))
            }
        }
        return out
    }

    private fun toRoom(room: Room): LiveRoom {
        val live = room.state == STATE_LIVE && !room.privateRoom && !room.blackScreen
        return LiveRoom(
            platform = key,
            roomId = room.roomId,
            title = room.title,
            anchor = room.nick,
            sourceUrl = watchUrl(room.roomId),
            coverUrl = room.cover,
            avatarUrl = room.avatar ?: room.cover,
            area = room.category.ifBlank { "六间房" },
            online = if (live) room.popularity?.toLong() else null,
            isLiving = live,
            nativeQualities = if (live && room.variants.isNotEmpty()) {
                room.variants.map { qualityLabel(it) }
            } else {
                emptyList()
            }
        )
    }

    private fun qualityLabel(variant: Variant): String {
        val details = ArrayList<String>()
        if (variant.resolution.isNotEmpty()) details.add(variant.resolution)
        variant.bitrate?.let { details.add("$it kbps") }
        return if (details.isEmpty()) "FLV" else "FLV · " + details.joinToString(" · ")
    }

    /**
     * 先拿主播 uid（目录/搜索里已有就复用，否则抓房间页），再 POST 手机 inroom 接口。
     * 参考实现不允许把房间号当 uid，也不缓存播放地址。
     */
    private suspend fun fetchRoom(roomId: String): Room {
        val uid = userIds[roomId] ?: fetchRoomUserId(roomId).also { rememberUser(roomId, it) }
        val form = linkedMapOf(
            "av" to "3.1",
            "encpass" to "",
            "logiuid" to "",
            "project" to "v6iphone",
            "rate" to "1",
            "rid" to "",
            "ruid" to uid
        )
        val body = postForm("$WEB_ORIGIN$INROOM_PATH", form, MOBILE_HEADERS)
        val room = parseRoomJson(body, roomId, uid)
        rememberUser(room.roomId, room.userId)
        return room
    }

    private suspend fun fetchRoomUserId(roomId: String): String {
        val html = fetchText("$WEB_ORIGIN/$roomId", WEB_HEADERS)
        val canonical = canonicalHref(html)
        if (parseRoomId(canonical.orEmpty()) != roomId) {
            if (REMIND_RE.containsMatchIn(html) || html.length < 4096) {
                throw LiveException(LiveErrorCode.ROOM_MISSING)
            }
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        for (match in USER_ID_IN_PAGE_RE.findAll(html)) {
            if (match.groupValues[2] == roomId) return match.groupValues[1]
        }
        throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
    }

    private fun rememberUser(roomId: String, userId: String) {
        if (userIds.size > 1000) userIds.clear()
        if (ROOM_ID_RE.matches(roomId) && USER_ID_RE.matches(userId)) userIds[roomId] = userId
    }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val result = directory(page.coerceAtLeast(1), "all")
        return LivePage(result.rooms.map { toCard(it) }, result.hasMore)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> = listOf(
        LiveAreaGroup(
            name = "六间房",
            areas = categories.map { LiveAreaItem(id = it.id, name = it.name, group = "六间房", parentId = it.id) }
        )
    )

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        if (categories.none { it.id == area.id }) return LivePage(emptyList(), false)
        val result = directory(page.coerceAtLeast(1), area.id)
        return LivePage(result.rooms.map { toCard(it) }, result.hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val raw = keyword.trim()
        val safePage = page.coerceAtLeast(1)
        if (raw.isEmpty()) return LivePage(emptyList(), false)

        val roomId = parseRoomId(raw)
        if (roomId != null) {
            if (safePage != 1) return LivePage(emptyList(), false)
            val room = try {
                fetchRoom(roomId)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) return LivePage(emptyList(), false)
                throw e
            }
            return LivePage(listOf(toCard(room)), false)
        }
        // 官网搜索没有翻页参数，参考实现也只取第一页。
        if (safePage != 1) return LivePage(emptyList(), false)
        val url = "$WEB_ORIGIN/search.php?type=use&key=${encodeUrl(raw)}"
        val html = fetchText(url, WEB_HEADERS)
        val rooms = parseSearchHtml(html)
        return LivePage(rooms.take(PAGE_SIZE).map { toCard(it) }, false)
    }

    private suspend fun directory(page: Int, categoryId: String): DirectoryResult {
        val category = categories.firstOrNull { it.id == categoryId }
            ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val safePage = page.coerceAtLeast(1)
        val all = loadDirectory(forceRefresh = safePage == 1 && categoryId == "all")
        val filtered = if (category.area == null) all else all.filter { it.category == category.area }
        val start = (safePage - 1) * PAGE_SIZE
        if (start >= filtered.size) return DirectoryResult(emptyList(), false)
        val end = (start + PAGE_SIZE).coerceAtMost(filtered.size)
        return DirectoryResult(filtered.subList(start, end), end < filtered.size)
    }

    /** 首页整页 JSON 很大，参考实现缓存 90 秒；首页首页重拉。 */
    private suspend fun loadDirectory(forceRefresh: Boolean): List<Room> {
        val cached = directoryCache
        if (!forceRefresh && cached != null) {
            val age = System.currentTimeMillis() - cached.fetchedAt
            if (age in 0 until DIRECTORY_CACHE_MS) return cached.rooms
        }
        val html = fetchText("$WEB_ORIGIN/", WEB_HEADERS)
        val rooms = parseDirectoryHtml(html)
        directoryCache = DirectoryCache(System.currentTimeMillis(), rooms)
        return rooms
    }

    /* ------------------------------------------------------------ 解析 */

    private fun parseDirectoryHtml(source: String): List<Room> {
        val marker = "window.__SMARTY_ALL_VARIABLES__ = "
        val markerAt = source.indexOf(marker)
        if (markerAt < 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val start = source.indexOf('{', markerAt + marker.length)
        if (start < 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val json = extractJsonObject(source, start) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val root = parseJson(json)
        val rawRooms = root.get("typeList")
        val array = when {
            rawRooms == null -> throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            rawRooms.isJsonArray -> rawRooms.asJsonArray
            rawRooms.isJsonPrimitive && rawRooms.asJsonPrimitive.isString -> {
                val parsed = runCatching { JsonParser.parseString(rawRooms.asString) }.getOrNull()
                if (parsed != null && parsed.isJsonArray) parsed.asJsonArray
                else throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            }
            else -> throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val seen = HashSet<String>()
        val rooms = ArrayList<Room>()
        for (index in 0 until array.size()) {
            val row = array.objAt(index) ?: continue
            val roomId = row.fieldStr("rid").trim()
            val userId = row.fieldStr("uid").trim()
            if (!ROOM_ID_RE.matches(roomId) || !USER_ID_RE.matches(userId)) continue
            if (!seen.add(roomId)) continue
            val nick = cleanText(row.fieldStr("username"), "六间房")
            val title = firstText(row.fieldStr("livetitle"), row.fieldStr("userMood"), nick).ifEmpty { "六间房" }
            val room = Room(
                roomId = roomId,
                userId = userId,
                liveId = firstText(row.fieldStr("liveid"), row.fieldStr("lid")),
                nick = nick,
                title = title,
                avatar = image(row.fieldStr("picuser")),
                cover = firstImage(
                    listOf(row.fieldStr("pospic"), row.fieldStr("pic"), row.fieldStr("pospic_sp"))
                ),
                category = cleanText(row.fieldStr("anchor_area")),
                popularity = intOf(row.get("count"))?.takeIf { it >= 0 },
                followers = null,
                state = STATE_LIVE,
                variants = emptyList()
            )
            rooms.add(room)
            rememberUser(roomId, userId)
        }
        if (rooms.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return rooms
    }

    private fun parseSearchHtml(source: String): List<Room> {
        if (!source.contains("page-search-user")) {
            if (REMIND_RE.containsMatchIn(source)) throw LiveException(LiveErrorCode.NEED_LOGIN)
            throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        }
        val listBlock = SEARCH_UL_RE.find(source)?.groupValues?.get(1)
            ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val seen = HashSet<String>()
        val rooms = ArrayList<Room>()
        for (match in SEARCH_LI_RE.findAll(listBlock)) {
            val liAttrs = match.groupValues[1]
            val body = match.groupValues[2]
            val userId = attr(liAttrs, "data-uid")?.trim().orEmpty()
            if (!USER_ID_RE.matches(userId)) continue
            val anchorTag = ANCHOR_TAG_RE.find(body)?.value ?: continue
            val anchorClass = attr(anchorTag, "class").orEmpty()
            if (anchorClass.split(Regex("\\s+")).none { it == "user-box" }) continue
            val href = attr(anchorTag, "href")?.trim().orEmpty()
            if (href.isEmpty()) continue
            val resolved = runCatching { URI("$WEB_ORIGIN/").resolve(href).toString() }.getOrNull() ?: continue
            val roomId = parseRoomId(resolved) ?: continue
            if (!seen.add(roomId)) continue
            val imgTag = IMG_TAG_RE.find(body)?.value
            val avatar = firstImage(
                listOf(attr(imgTag.orEmpty(), "data-src").orEmpty(), attr(imgTag.orEmpty(), "src").orEmpty())
            )
            val nick = cleanText(
                unescapeHtml(ALIAS_RE.find(body)?.groupValues?.get(1).orEmpty()),
                "六间房"
            )
            val live = LIVE_ICON_RE.containsMatchIn(body)
            val profile = runCatching { URI(resolved).path }
                .getOrNull().orEmpty().split('/').filter { it.isNotEmpty() }
                .firstOrNull()?.equals("profile", ignoreCase = true) == true
            val state = when {
                live -> STATE_LIVE
                profile -> STATE_OFFLINE
                else -> STATE_UNKNOWN
            }
            rooms.add(
                Room(
                    roomId = roomId,
                    userId = userId,
                    liveId = "",
                    nick = nick,
                    title = nick,
                    avatar = avatar,
                    cover = null,
                    category = "",
                    popularity = null,
                    followers = null,
                    state = state,
                    variants = emptyList()
                )
            )
            rememberUser(roomId, userId)
        }
        return rooms
    }

    private fun parseRoomJson(source: String, expectedRoomId: String, expectedUserId: String): Room {
        if (!ROOM_ID_RE.matches(expectedRoomId) || !USER_ID_RE.matches(expectedUserId)) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val root = parseJson(source)
        if (root.fieldStr("flag") != "001") throw LiveException(LiveErrorCode.NEED_LOGIN)
        val content = root.fieldObj("content") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val roomInfo = content.fieldObj("roominfo") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val liveInfo = content.fieldObj("liveinfo") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val params = content.fieldObj("roomParamInfo") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val actualRoomId = roomInfo.fieldStr("rid").trim()
        val actualUserId = roomInfo.fieldStr("id").trim().ifEmpty { params.fieldStr("uid").trim() }
        if (actualRoomId != expectedRoomId || actualUserId != expectedUserId) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val liveId = liveInfo.fieldStr("id").trim()
        val flvTitle = liveInfo.fieldStr("flvtitle").trim()
        val privateRoom = truthy(content.get("isPriveRoom"))
        val blackScreen = content.fieldObj("blackScreenInfo")?.fieldStr("msg").orEmpty().trim()
        val state = when {
            privateRoom || blackScreen.isNotEmpty() -> STATE_RESTRICTED
            liveId.isNotEmpty() && flvTitle.isNotEmpty() -> STATE_LIVE
            else -> STATE_OFFLINE
        }
        val nick = cleanText(roomInfo.fieldStr("alias"), "六间房")
        val title = firstText(liveInfo.fieldStr("title"), roomInfo.fieldStr("userMood"), nick).ifEmpty { "六间房" }
        val variants = ArrayList<Variant>()
        if (state == STATE_LIVE) {
            val url = mediaUri(expectedUserId, liveId, flvTitle)
            if (url != null) {
                val meta = streamMetadata(liveInfo, flvTitle)
                variants.add(
                    Variant(
                        id = "flv:source",
                        protocol = "flv",
                        resolution = meta?.fieldStr("resolution").orEmpty().trim(),
                        bitrate = intOf(meta?.get("videoBitrate")) ?: intOf(meta?.get("bitrate")),
                        urls = listOf(url)
                    )
                )
            }
        }
        return Room(
            roomId = expectedRoomId,
            userId = actualUserId,
            liveId = liveId,
            nick = nick,
            title = title,
            avatar = firstImage(listOf(roomInfo.fieldStr("headPicUrl"), roomInfo.fieldStr("picuser"))),
            cover = firstImage(
                listOf(
                    liveInfo.fieldStr("spredPic"),
                    liveInfo.fieldStr("pospic"),
                    liveInfo.fieldStr("largepic"),
                    liveInfo.fieldStr("pic")
                )
            ),
            category = firstText(roomInfo.fieldStr("anchor_area"), roomInfo.fieldStr("rtypename")),
            popularity = null,
            followers = intOf(params.get("fans_num"))?.takeIf { it >= 0 },
            state = state,
            variants = variants,
            privateRoom = privateRoom,
            blackScreen = blackScreen.isNotEmpty()
        )
    }

    /** liveinfo.content 的每个 lane 里 streamInfo[flvtitle] 带 resolution / videoBitrate。 */
    private fun streamMetadata(liveInfo: JsonObject, flvTitle: String): JsonObject? {
        val content = liveInfo.fieldObj("content") ?: return null
        for (entry in content.entrySet()) {
            val lane = if (entry.value.isJsonObject) entry.value.asJsonObject else continue
            val streamInfo = lane.fieldObj("streamInfo") ?: continue
            val exact = streamInfo.fieldObj(flvTitle) ?: continue
            return exact
        }
        return null
    }

    /** 只有 `v<uid>-<liveId>`（可带 -many）且指向 wlive.6rooms.com/httpflv 的地址才用。 */
    private fun mediaUri(userId: String, liveId: String, flvTitle: String): String? {
        if (!USER_ID_RE.matches(userId) || !USER_ID_RE.matches(liveId)) return null
        val pattern = Regex("^v${Regex.escape(userId)}-${Regex.escape(liveId)}(?:-many)?$")
        if (!pattern.matches(flvTitle)) return null
        val text = "$MEDIA_ORIGIN/httpflv/$flvTitle.flv"
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        if (!uri.host.equals("wlive.6rooms.com", ignoreCase = true)) return null
        if (!uri.userInfo.isNullOrEmpty() || uri.port != -1) return null
        if (!uri.query.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        if (uri.path != "/httpflv/$flvTitle.flv") return null
        return text
    }

    private fun toCard(room: Room): LiveCard = LiveCard(
        platform = key,
        roomId = room.roomId,
        title = room.title,
        anchor = room.nick,
        sourceUrl = watchUrl(room.roomId),
        coverUrl = room.cover,
        avatarUrl = room.avatar ?: room.cover,
        area = room.category.ifBlank { "六间房" },
        online = if (room.state == STATE_LIVE) room.popularity?.toLong() else null
    )

    /* ------------------------------------------------------------ 文本 / 图片 / HTTP */

    private fun cleanText(raw: String, fallback: String = ""): String {
        val value = raw.trim().replace(Regex("\\s+"), " ")
        return value.ifEmpty { fallback }
    }

    private fun firstText(vararg values: String): String {
        for (value in values) {
            val cleaned = cleanText(value)
            if (cleaned.isNotEmpty()) return cleaned
        }
        return ""
    }

    private fun attr(tag: String, name: String): String? =
        Regex("\\b${Regex.escape(name)}\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
            .find(tag)?.groupValues?.get(1)

    private fun canonicalHref(html: String): String? {
        for (match in CANONICAL_TAG_RE.findAll(html)) {
            val tag = match.value
            val rel = attr(tag, "rel") ?: continue
            if (rel.split(Regex("\\s+")).any { it.equals("canonical", ignoreCase = true) }) {
                return attr(tag, "href")
            }
        }
        return null
    }

    private fun image(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("//")) text = "https:$text"
        if (text.startsWith("http://")) text = "https://${text.substring(7)}"
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || uri.port != -1 || !uri.fragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "6.cn" && !host.endsWith(".6.cn") &&
            host != "6rooms.com" && !host.endsWith(".6rooms.com") &&
            host != "xiu123.cn" && !host.endsWith(".xiu123.cn")
        ) {
            return null
        }
        return text
    }

    private fun firstImage(values: List<String>): String? {
        for (value in values) {
            image(value)?.let { return it }
        }
        return null
    }

    private fun truthy(element: JsonElement?): Boolean {
        if (element == null || !element.isJsonPrimitive) return false
        val primitive = element.asJsonPrimitive
        if (primitive.isBoolean) return primitive.asBoolean
        if (primitive.isNumber) return runCatching { primitive.asInt }.getOrNull() == 1
        return primitive.isString && primitive.asString.trim() == "1"
    }

    private fun intOf(element: JsonElement?): Int? {
        if (element == null || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isNumber) return runCatching { primitive.asInt }.getOrNull()
        if (primitive.isString) return primitive.asString.trim().replace(",", "").toIntOrNull()
        return null
    }

    /** 从 start 处的 `{` 开始做带字符串/转义的括号配对（参考实现 _decodeEmbeddedRoot）。 */
    private fun extractJsonObject(source: String, start: Int): String? {
        var depth = 0
        var quoted = false
        var escaped = false
        for (index in start until source.length) {
            val ch = source[index]
            if (quoted) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    quoted = false
                }
                continue
            }
            when (ch) {
                '"' -> quoted = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(start, index + 1)
                }
            }
        }
        return null
    }

    private fun parseJson(text: String): JsonObject = try {
        ExtractHttp.parseObject(text)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw LiveException(LiveErrorCode.NETWORK, cause = e)
    }

    private suspend fun fetchText(url: String, headers: Map<String, String>): String = try {
        ExtractHttp.getText(url, headers)
    } catch (e: CancellationException) {
        throw e
    } catch (e: LiveException) {
        throw e
    } catch (e: Throwable) {
        throw LiveException(LiveErrorCode.NETWORK, cause = e)
    }

    private suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): String =
        suspendCancellableCoroutine { cont ->
            val body = form.entries.joinToString("&") { (key, value) ->
                encodeUrl(key) + "=" + encodeUrl(value)
            }
            val builder = Request.Builder().url(url).post(body.toRequestBody(FORM_MEDIA))
            headers.forEach { (key, value) -> builder.header(key, value) }
            builder.header("Content-Type", "application/x-www-form-urlencoded")
            val call = ExtractHttp.client.newCall(builder.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { result ->
                        if (!cont.isActive) return
                        if (result.code !in 200..299) {
                            cont.resumeWithException(statusException(result.code))
                        } else {
                            cont.resume(result.body?.string().orEmpty())
                        }
                    }
                }
            })
        }

    private fun statusException(code: Int): LiveException = when (code) {
        401, 403, 451 -> LiveException(LiveErrorCode.NEED_LOGIN, code)
        404, 410 -> LiveException(LiveErrorCode.ROOM_MISSING, code)
        429 -> LiveException(LiveErrorCode.SEARCH_BUSY, code)
        else -> LiveException(LiveErrorCode.NETWORK, code)
    }

    /* ------------------------------------------------------------ URL 解析 */

    fun watchUrl(roomId: String): String = "$WEB_ORIGIN/$roomId"

    private fun mediaHeaders(roomId: String): Map<String, String> = mapOf(
        "User-Agent" to MOBILE_USER_AGENT,
        "Origin" to WEB_ORIGIN,
        "Referer" to watchUrl(roomId)
    )

    /**
     * 房间号或 https://v.6.cn/<id> / https://v.6.cn/profile/<id>（也接受 m.6.cn）。
     */
    fun parseRoomId(raw: String): String? {
        val text = raw.trim()
        if (ROOM_ID_RE.matches(text)) return text
        val candidate = if (text.contains("://")) text else LiveHttp.asUrl(text)
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "v.6.cn" && host != "m.6.cn") return null
        if (uri.port != -1 && uri.port != 80 && uri.port != 443) return null
        if (!uri.fragment.isNullOrEmpty()) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size == 1 && ROOM_ID_RE.matches(segments[0])) return segments[0]
        if (segments.size == 2 && segments[0].equals("profile", ignoreCase = true) && ROOM_ID_RE.matches(segments[1])) {
            return segments[1]
        }
        return null
    }
}
