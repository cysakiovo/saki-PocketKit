// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonElement
import com.google.gson.JsonObject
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
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * PandaTV 韩国站（pandalive.co.kr）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/pandalive/pandalive_api.dart,
 * pandalive_link.dart and pandalive_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需登录：
 * - 目录：POST api.pandalive.co.kr/v1/live/index（offset/limit/orderBy=hot）；
 * - 房间：POST /v1/member/bj（userId/info=media fanGrade）；
 * - 取流：POST /v1/live/play（action=watch）→ PlayList.hls3|hls2|hls 里的 master，
 *   再 GET master 解析 #EXT-X-STREAM-INF 各档（AWS IVS，*.live-video.net）；
 * - 搜索：/v1/live/index（orderBy=user&searchVal）＋ /v1/live/bj_list；两路分页。
 * 密码 / 成人 / 受限房间只给房间信息，不取流（NEED_LOGIN）；
 * 各接口都带 pandalive Origin/Referer。
 */
object PandaTvLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_PANDATV

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://www.pandalive.co.kr"
    private const val API_ORIGIN = "https://api.pandalive.co.kr"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 30
    private const val SEARCH_PAGE_SIZE = 20
    private const val MAX_MANIFEST = 1024 * 1024
    private const val HOST_PANDALIVE = "pandalive.co.kr"

    private val USER_ID_RE = Regex("^[A-Za-z0-9_]{1,64}(?:@[A-Za-z0-9_]{2,16})?$")
    private val RESOLUTION_RE = Regex("^[1-9][0-9]{1,4}x([1-9][0-9]{1,4})$")
    private val ATTRIBUTE_RE = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
    private val SCHEME_RE = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    private enum class State { LIVE, OFFLINE, UNKNOWN }

    private enum class Access { PUBLIC, ADULT, PASSWORD, RESTRICTED }

    private data class RoomData(
        val userId: String,
        val userIndex: Int,
        val nickname: String,
        val title: String,
        val avatar: String?,
        val cover: String?,
        val introduction: String,
        val category: String,
        val followers: Long?,
        val onlineViewers: Long?,
        val state: State,
        val access: Access,
        val isRerun: Boolean,
        val streams: List<LiveStream>
    ) {
        val playable: Boolean get() = state == State.LIVE && access == Access.PUBLIC

        fun toRoom(): LiveRoom = LiveRoom(
            platform = LiveHttp.PLATFORM_PANDATV,
            roomId = userId,
            title = title,
            anchor = nickname,
            sourceUrl = roomUrl(userId),
            coverUrl = cover,
            area = category.ifEmpty { null },
            online = if (state == State.LIVE) onlineViewers else null,
            isLiving = state == State.LIVE,
            nativeQualities = if (playable) streams.map { it.quality }.distinct() else emptyList()
        )

        fun toCard(): LiveCard = LiveCard(
            platform = LiveHttp.PLATFORM_PANDATV,
            roomId = userId,
            title = title,
            anchor = nickname,
            sourceUrl = roomUrl(userId),
            coverUrl = cover,
            avatarUrl = avatar,
            area = category.ifEmpty { null },
            online = if (state == State.LIVE) onlineViewers else null
        )
    }

    private data class Detail(
        val room: LiveRoom,
        val data: RoomData,
        val note: LiveErrorCode? = null
    )

    private data class Paged<T>(val rows: List<T>, val hasMore: Boolean)

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), HOST_PANDALIVE)

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        fetchRoom(userIdFromUrl(url), withPlay = false).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val detail = fetchRoom(userIdFromUrl(url), withPlay = true)
        if (detail.note != null) return LiveSession(detail.room, emptyList(), detail.note)
        val data = detail.data
        if (data.state != State.LIVE) {
            val note = if (data.state == State.OFFLINE) LiveErrorCode.OFFLINE else LiveErrorCode.EMPTY
            return LiveSession(detail.room, emptyList(), note)
        }
        if (data.access != Access.PUBLIC) return LiveSession(detail.room, emptyList(), LiveErrorCode.NEED_LOGIN)
        return LiveSession(detail.room, data.streams, if (data.streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val detail = fetchRoom(userIdFromUrl(room.roomId), withPlay = true)
        if (detail.note != null || !detail.data.playable) return emptyList()
        return detail.data.streams.distinctBy { it.quality }.map { LiveQuality(id = it.quality, label = it.quality) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val detail = fetchRoom(userIdFromUrl(room.roomId), withPlay = true)
        if (detail.note != null) throw LiveException(detail.note)
        val data = detail.data
        if (data.state != State.LIVE) return emptyList()
        if (data.access != Access.PUBLIC) throw LiveException(LiveErrorCode.NEED_LOGIN)
        if (quality.isAll) return data.streams
        return data.streams.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private suspend fun fetchRoom(userId: String, withPlay: Boolean): Detail {
        val userIdValue = normalizeUserId(userId) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val member = postForm(
            "/v1/member/bj",
            linkedMapOf("userId" to userIdValue, "info" to "media fanGrade"),
            roomUrl(userIdValue)
        )
        if (jsonBool(member, "result") != true) {
            val message = member.fieldStr("message")
            if (message.contains("유저 정보가 없습니다")) throw LiveException(LiveErrorCode.ROOM_MISSING)
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val profile = member.fieldObj("bjInfo") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val profileId = normalizeUserId(profile.fieldStr("id"))
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (!profileId.equals(userIdValue, ignoreCase = true)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val profileIndex = positiveInt(profile.get("idx")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)

        val mediaElement = member.get("media")
        if (mediaElement == null || mediaElement.isJsonNull) {
            val data = profileRoom(userIdValue, profileIndex, profile)
            return Detail(data.toRoom(), data)
        }
        if (!mediaElement.isJsonObject) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val media = mediaElement.asJsonObject
        validateMediaIdentity(media, userIdValue, profileIndex)
        val isLive = jsonBool(media, "isLive")
        // 未开播时不做 /v1/live/play，直接按资料页返回。
        if (isLive != true) {
            val data = profileRoom(userIdValue, profileIndex, profile)
            return Detail(data.toRoom(), data)
        }
        val base = mediaRoom(userIdValue, profileIndex, profile, media, Access.PUBLIC, emptyList())
        if (!withPlay) return Detail(base.toRoom(), base)

        val play = postForm(
            "/v1/live/play",
            linkedMapOf(
                "action" to "watch",
                "userId" to userIdValue,
                "password" to "",
                "shareLinkType" to ""
            ),
            roomUrl(userIdValue)
        )
        if (jsonBool(play, "result") != true) {
            val code = play.fieldObj("errorData")?.fieldStr("code").orEmpty()
            if (code == "castEnd") {
                val offline = profileRoom(userIdValue, profileIndex, profile)
                return Detail(offline.toRoom(), offline)
            }
            val access = when (code) {
                "needAdult" -> Access.ADULT
                "needPassword", "password" -> Access.PASSWORD
                else -> Access.RESTRICTED
            }
            val restricted = mediaRoom(userIdValue, profileIndex, profile, media, access, emptyList())
            return Detail(restricted.toRoom(), restricted, LiveErrorCode.NEED_LOGIN)
        }
        val playMedia = play.fieldObj("media") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        validateMediaIdentity(playMedia, userIdValue, profileIndex)
        if (jsonBool(playMedia, "isLive") != true) {
            val offline = profileRoom(userIdValue, profileIndex, profile)
            return Detail(offline.toRoom(), offline)
        }
        val playlist = play.fieldObj("PlayList")
            ?: return restrictedDetail(userIdValue, profileIndex, profile, playMedia)
        val master = firstMaster(playlist)
        if (master == null) return restrictedDetail(userIdValue, profileIndex, profile, playMedia)
        val manifest = try {
            ExtractHttp.getText(master, mediaHeaders(userIdValue))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = mediaRoom(userIdValue, profileIndex, profile, playMedia, Access.PUBLIC, emptyList())
            return Detail(failed.toRoom(), failed, LiveErrorCode.NETWORK)
        }
        val streams = try {
            parseManifest(master, manifest, userIdValue)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            return restrictedDetail(userIdValue, profileIndex, profile, playMedia, e.code)
        }
        val data = mediaRoom(userIdValue, profileIndex, profile, playMedia, Access.PUBLIC, streams)
        if (streams.isEmpty()) return Detail(data.toRoom(), data, LiveErrorCode.EMPTY)
        return Detail(data.toRoom(), data)
    }

    private fun restrictedDetail(
        userId: String,
        profileIndex: Int,
        profile: JsonObject,
        media: JsonObject,
        note: LiveErrorCode = LiveErrorCode.PLATFORM_CHANGED
    ): Detail {
        val data = mediaRoom(userId, profileIndex, profile, media, Access.PUBLIC, emptyList())
        return Detail(data.toRoom(), data, note)
    }

    /* ------------------------------------------------------------ 目录 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val size = PAGE_SIZE
        val offset = (safePage - 1) * size
        val root = postForm(
            "/v1/live/index",
            linkedMapOf(
                "offset" to offset.toString(),
                "limit" to size.toString(),
                "orderBy" to "hot"
            ),
            "$ORIGIN/live"
        )
        requireSuccess(root)
        val paged = pagedRows(root, safePage, size)
        val cards = ArrayList<LiveCard>()
        for (row in paged.rows) {
            val card = try {
                parseCard(row).toCard()
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                continue
            }
            if (cards.none { it.roomId.equals(card.roomId, ignoreCase = true) }) cards.add(card)
        }
        return LivePage(cards, paged.hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val query = keyword.trim()
        val safePage = page.coerceAtLeast(1)
        val hasScheme = SCHEME_RE.containsMatchIn(query)
        val parsedUrl = parsePandaUrl(query)
        if (parsedUrl != null) {
            if (safePage != 1) return LivePage(emptyList(), false)
            return try {
                LivePage(listOf(fetchRoom(parsedUrl, withPlay = false).room.toCard()), false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        if (hasScheme) return LivePage(emptyList(), false)
        if (query.length < 2 || query.length > 100 || query.any { it.code < 0x20 }) {
            return LivePage(emptyList(), false)
        }
        val exactId = normalizeUserId(query)
        if (safePage == 1 && exactId != null) {
            try {
                val data = fetchRoom(exactId, withPlay = false).data
                return LivePage(listOf(data.toCard()), false)
            } catch (e: LiveException) {
                if (e.code != LiveErrorCode.ROOM_MISSING) throw e
            }
        }
        if (safePage > 1000) return LivePage(emptyList(), false)

        val liveSize = if (SEARCH_PAGE_SIZE > 1) (SEARCH_PAGE_SIZE + 1) / 2 else 0
        val bjSize = SEARCH_PAGE_SIZE - liveSize
        var bj: Paged<RoomData>? = null
        var live: Paged<RoomData>? = null
        var bjError: Throwable? = null
        var liveError: Throwable? = null
        if (bjSize > 0) {
            try {
                bj = searchBj(query, safePage, bjSize)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                bjError = e
            }
        }
        if (liveSize > 0) {
            try {
                live = searchLive(query, safePage, liveSize)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                liveError = e
            }
        }
        if (live == null && bj == null) {
            val error = liveError ?: bjError ?: return LivePage(emptyList(), false)
            throw if (error is LiveException) error else LiveException(LiveErrorCode.NETWORK, cause = error)
        }
        val seen = HashSet<String>()
        val cards = ArrayList<LiveCard>()
        for (room in live?.rows.orEmpty()) {
            if (seen.add(room.userId.lowercase())) cards.add(room.toCard())
        }
        for (room in bj?.rows.orEmpty()) {
            if (seen.add(room.userId.lowercase())) cards.add(room.toCard())
        }
        if (cards.isEmpty() && (liveError != null || bjError != null)) {
            val error = liveError ?: bjError ?: return LivePage(emptyList(), false)
            throw if (error is LiveException) error else LiveException(LiveErrorCode.NETWORK, cause = error)
        }
        return LivePage(cards, (live?.hasMore == true) || (bj?.hasMore == true))
    }

    private suspend fun searchLive(keyword: String, page: Int, size: Int): Paged<RoomData> {
        val offset = (page - 1) * size
        val root = postForm(
            "/v1/live/index",
            linkedMapOf(
                "offset" to offset.toString(),
                "limit" to size.toString(),
                "orderBy" to "user",
                "searchVal" to keyword
            ),
            "$ORIGIN/search/live?text=${encodeUrl(keyword)}"
        )
        requireSuccess(root)
        val paged = pagedRows(root, page, size)
        val rooms = ArrayList<RoomData>()
        for (row in paged.rows) {
            val room = try {
                parseCard(row)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                continue
            }
            rooms.add(room)
        }
        return Paged(rooms, paged.hasMore)
    }

    private suspend fun searchBj(keyword: String, page: Int, size: Int): Paged<RoomData> {
        val offset = (page - 1) * size
        val root = postForm(
            "/v1/live/bj_list",
            linkedMapOf(
                "offset" to offset.toString(),
                "limit" to size.toString(),
                "searchVal" to keyword
            ),
            "$ORIGIN/search/bj?text=${encodeUrl(keyword)}"
        )
        requireSuccess(root)
        val paged = pagedRows(root, page, size)
        val rooms = ArrayList<RoomData>()
        for (row in paged.rows) {
            if (jsonBool(row, "blockService") == true) continue
            val room = try {
                parseSearchProfile(row)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                continue
            }
            rooms.add(room)
        }
        return Paged(rooms, paged.hasMore)
    }

    /* ------------------------------------------------------------ 解析 */

    private fun parseCard(data: JsonObject): RoomData {
        val userId = normalizeUserId(data.fieldStr("userId")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val userIndex = positiveInt(data.get("userIdx")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (jsonBool(data, "isLive") != true) throw LiveException(LiveErrorCode.OFFLINE)
        val nickname = textOrThrow(data.fieldStr("userNick"))
        val title = data.fieldStr("title").trim().ifEmpty { nickname }
        return RoomData(
            userId = userId,
            userIndex = userIndex,
            nickname = nickname,
            title = title,
            avatar = imageUrl(data.fieldStr("userImg")),
            cover = imageUrl(firstText(data.fieldStr("thumbUrl"), data.fieldStr("ivsThumbnail"))),
            introduction = "",
            category = data.fieldStr("category").trim(),
            followers = nonNegative(data.fieldLong("fanCnt")),
            onlineViewers = nonNegative(data.fieldLong("user")),
            state = State.LIVE,
            access = when {
                jsonBool(data, "isAdult") == true -> Access.ADULT
                jsonBool(data, "isPw") == true -> Access.PASSWORD
                else -> Access.PUBLIC
            },
            isRerun = isRerun(data),
            streams = emptyList()
        )
    }

    private fun parseSearchProfile(profile: JsonObject): RoomData {
        val userId = normalizeUserId(profile.fieldStr("userId")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val userIndex = positiveInt(profile.get("userIdx")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val nickname = textOrThrow(profile.fieldStr("userNick"))
        val avatar = imageUrl(profile.fieldStr("thumbUrl"))
        val mediaElement = profile.get("media")
        if (mediaElement == null || mediaElement.isJsonNull) {
            return RoomData(
                userId = userId,
                userIndex = userIndex,
                nickname = nickname,
                title = nickname,
                avatar = avatar,
                cover = null,
                introduction = "",
                category = "",
                followers = null,
                onlineViewers = null,
                state = State.OFFLINE,
                access = Access.PUBLIC,
                isRerun = false,
                streams = emptyList()
            )
        }
        if (!mediaElement.isJsonObject) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val media = mediaElement.asJsonObject
        validateMediaIdentity(media, userId, userIndex)
        val live = jsonBool(media, "isLive")
        return RoomData(
            userId = userId,
            userIndex = userIndex,
            nickname = nickname,
            title = firstText(media.fieldStr("title"), nickname),
            avatar = avatar ?: imageUrl(media.fieldStr("userImg")),
            cover = imageUrl(
                firstText(media.fieldStr("thumbUrl"), media.fieldStr("ivsThumbnail"))
            ),
            introduction = "",
            category = media.fieldStr("category").trim(),
            followers = nonNegative(media.fieldLong("fanCnt")),
            onlineViewers = if (live == true) nonNegative(media.fieldLong("user")) else null,
            state = when (live) {
                true -> State.LIVE
                false -> State.OFFLINE
                null -> State.UNKNOWN
            },
            access = when {
                jsonBool(media, "isAdult") == true -> Access.ADULT
                jsonBool(media, "isPw") == true -> Access.PASSWORD
                else -> Access.PUBLIC
            },
            isRerun = isRerun(media),
            streams = emptyList()
        )
    }

    private fun profileRoom(userId: String, userIndex: Int, profile: JsonObject): RoomData {
        val nickname = firstText(profile.fieldStr("nick"), userId)
        return RoomData(
            userId = userId,
            userIndex = userIndex,
            nickname = nickname,
            title = firstText(profile.fieldStr("channelTitle"), nickname),
            avatar = imageUrl(profile.fieldStr("thumbUrl")),
            cover = imageUrl(profile.fieldStr("channelBannerUrl")),
            introduction = profile.fieldStr("channelDesc").trim(),
            category = "",
            followers = nonNegative(profile.fieldLong("fanCnt")),
            onlineViewers = null,
            state = State.OFFLINE,
            access = Access.PUBLIC,
            isRerun = false,
            streams = emptyList()
        )
    }

    private fun mediaRoom(
        userId: String,
        userIndex: Int,
        profile: JsonObject,
        media: JsonObject,
        access: Access,
        streams: List<LiveStream>
    ): RoomData {
        val nickname = firstText(media.fieldStr("userNick"), profile.fieldStr("nick"), userId)
        val live = access == Access.PUBLIC && stateOf(media) == State.LIVE
        return RoomData(
            userId = userId,
            userIndex = userIndex,
            nickname = nickname,
            title = firstText(media.fieldStr("title"), profile.fieldStr("channelTitle"), nickname),
            avatar = imageUrl(firstText(media.fieldStr("userImg"), profile.fieldStr("thumbUrl"))),
            cover = imageUrl(
                firstText(
                    media.fieldStr("thumbUrl"),
                    media.fieldStr("ivsThumbnail"),
                    profile.fieldStr("channelBannerUrl")
                )
            ),
            introduction = profile.fieldStr("channelDesc").trim(),
            category = media.fieldStr("category").trim(),
            followers = nonNegative(media.fieldLong("fanCnt") ?: profile.fieldLong("fanCnt")),
            onlineViewers = if (live) nonNegative(media.fieldLong("user")) else null,
            state = stateOf(media),
            access = access,
            isRerun = isRerun(media),
            streams = streams
        )
    }

    private fun stateOf(media: JsonObject): State = when (jsonBool(media, "isLive")) {
        true -> State.LIVE
        false -> State.OFFLINE
        null -> State.UNKNOWN
    }

    private fun validateMediaIdentity(media: JsonObject, userId: String, userIndex: Int) {
        val responseId = normalizeUserId(media.fieldStr("userId")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (!responseId.equals(userId, ignoreCase = true)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val responseIndex = positiveInt(media.get("userIdx")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (responseIndex != userIndex) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
    }

    private fun isRerun(media: JsonObject): Boolean =
        media.fieldStr("onAirType") == "rec" || media.fieldStr("liveType") == "rec"

    private fun pagedRows(root: JsonObject, page: Int, size: Int): Paged<JsonObject> {
        val offset = (page - 1) * size
        val paging = root.fieldObj("page") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (paging.fieldInt("offset", -1) != offset ||
            paging.fieldInt("limit", -1) != size ||
            paging.fieldInt("page", -1) != page
        ) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val total = paging.fieldLong("total") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val rows = root.fieldArr("list") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (rows.size() > 64) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val items = ArrayList<JsonObject>(rows.size())
        for (i in 0 until rows.size()) {
            rows.objAt(i)?.let(items::add)
        }
        return Paged(items, offset + items.size < total)
    }

    private fun requireSuccess(root: JsonObject) {
        if (jsonBool(root, "result") != true) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
    }

    /* ------------------------------------------------------------ HLS 解析 */

    private fun firstMaster(playlist: JsonObject): String? {
        for (key in listOf("hls3", "hls2", "hls")) {
            val items = playlist.fieldArr(key) ?: continue
            for (i in 0 until items.size()) {
                val item = items.objAt(i) ?: continue
                val raw = item.fieldStr("url")
                if (raw.isEmpty()) continue
                return mediaUri(raw)
            }
        }
        return null
    }

    fun parseManifest(master: String, content: String, userId: String): List<LiveStream> {
        if (content.length > MAX_MANIFEST || !content.trimStart().startsWith("#EXTM3U")) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val lines = content.lines()
        val out = ArrayList<LiveStream>()
        val ids = HashSet<String>()
        var index = 0
        while (index < lines.size) {
            val line = lines[index].trim()
            if (!line.startsWith("#EXT-X-STREAM-INF:")) {
                index += 1
                continue
            }
            val attributes = parseAttributes(line.substring("#EXT-X-STREAM-INF:".length))
            var next = index + 1
            while (next < lines.size && lines[next].trim().isEmpty()) next += 1
            if (next >= lines.size) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val uriLine = lines[next].trim()
            if (uriLine.startsWith("#")) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val resolution = attributes["RESOLUTION"] ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val match = RESOLUTION_RE.matchEntire(resolution) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val height = match.groupValues[1].toInt()
            val frameRate = attributes["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0
            val bandwidth = attributes["BANDWIDTH"]?.toIntOrNull() ?: 0
            if (frameRate < 0.0 || frameRate > 240.0 || bandwidth < 0) {
                throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            }
            val resolved = runCatching { URI(master).resolve(uriLine) }.getOrNull()
                ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val url = mediaUri(resolved.toString()) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val fps = when {
                frameRate >= 50.0 -> "60"
                frameRate >= 25.0 -> "30"
                else -> ""
            }
            val baseId = "${height}p$fps"
            val quality = if (ids.add(baseId)) baseId else "${baseId}_${out.size + 1}"
            out.add(
                LiveStream(
                    url = url,
                    mimeType = LiveHttp.HLS_MIME,
                    quality = quality,
                    headers = mediaHeaders(userId)
                )
            )
            index = next + 1
        }
        return out.sortedWith(
            compareByDescending<LiveStream> { qualityHeight(it.quality) }
                .thenByDescending { qualityFps(it.quality) }
        )
    }

    private fun qualityHeight(quality: String): Int =
        quality.substringBefore('p').toIntOrNull() ?: 0

    private fun qualityFps(quality: String): Int =
        quality.substringAfter('p', "").substringBefore('_').toIntOrNull() ?: 0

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

    private fun mediaUri(raw: String): String? {
        if (raw.isEmpty() || raw.length > 65536) return null
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || uri.fragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (!host.endsWith(".live-video.net")) return null
        if (!uri.path.orEmpty().lowercase().endsWith(".m3u8")) return null
        return uri.toString()
    }

    /* ------------------------------------------------------------ 请求 / 链接 / 小工具 */

    private suspend fun postForm(path: String, form: Map<String, String>, referer: String): JsonObject {
        val body = form.entries.joinToString("&") { (key, value) -> encodeUrl(key) + "=" + encodeUrl(value) }
        return try {
            ExtractHttp.postForm(API_ORIGIN + path, body, requestHeaders(referer))
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
    }

    private fun requestHeaders(referer: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "ko-KR,ko;q=0.9,en;q=0.8",
        "Origin" to ORIGIN,
        "Referer" to referer
    )

    private fun mediaHeaders(userId: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Origin" to ORIGIN,
        "Referer" to roomUrl(userId)
    )

    fun roomUrl(userId: String): String = "$ORIGIN/live/play/$userId"

    fun userIdFromUrl(raw: String): String =
        parsePandaUrl(raw) ?: normalizeUserId(raw) ?: throw LiveException(LiveErrorCode.URL_INVALID)

    fun parsePandaUrl(raw: String): String? {
        val value = raw.trim()
        if (value.length > 8192 || value.any { it.code <= 0x20 || it.code == 0x7f }) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.fragment != null) return null
        if (uri.port != -1 && uri.port != (if (scheme == "https") 443 else 80)) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "pandalive.co.kr" && host != "www.pandalive.co.kr" && host != "m.pandalive.co.kr") {
            return null
        }
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size == 3 &&
            segments[0].equals("live", ignoreCase = true) &&
            segments[1].equals("play", ignoreCase = true)
        ) {
            return normalizeUserId(segments[2])
        }
        if (segments.size == 2 && segments[0].equals("channel", ignoreCase = true)) {
            return normalizeUserId(segments[1])
        }
        if (segments.size == 3 &&
            segments[0].equals("channel", ignoreCase = true) &&
            segments[2].equals("home", ignoreCase = true)
        ) {
            return normalizeUserId(segments[1])
        }
        return null
    }

    fun normalizeUserId(raw: String): String? {
        val value = raw.trim()
        return value.takeIf { USER_ID_RE.matches(it) }
    }

    private fun positiveInt(element: JsonElement?): Int? {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return null
        val value = element.asString.trim().toIntOrNull() ?: return null
        return value.takeIf { it > 0 }
    }

    private fun jsonBool(obj: JsonObject, name: String): Boolean? {
        val element = obj.get(name) ?: return null
        if (!element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isBoolean) return primitive.asBoolean
        if (primitive.isString) {
            return when (primitive.asString.trim().lowercase()) {
                "true", "y", "1" -> true
                "false", "n", "0" -> false
                else -> null
            }
        }
        return if (primitive.isNumber) primitive.asInt != 0 else null
    }

    private fun textOrThrow(value: String): String {
        val text = value.trim()
        if (text.isEmpty() || text.length > 8192) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return text
    }

    private fun firstText(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    private fun nonNegative(value: Long?): Long? = value?.takeIf { it >= 0L }

    private fun imageUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != HOST_PANDALIVE && !host.endsWith(".$HOST_PANDALIVE")) return null
        return uri.toString()
    }
}
