// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonElement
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
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException

/**
 * LiveMe（www.liveme.com/livehot/streaming/<shortId>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/liveme/liveme_api.dart,
 * liveme_link.dart, liveme_signer.dart and liveme_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需账号：
 * - 目录：GET lvapi.liveme.com/live/featurelist（countryCode=GLOBAL）；
 * - 房间：uid_vid_by_short_id → user/getinfo → 带 LM 页面签名的 live/queryinfosimple；
 * - 搜索：live.liveme.com/search/searchKeyword；
 * - 线路：queryinfosimple 的 video_info 给出 source-flv / smooth-flv / hls 直链。
 * 请求签名（lm-s-sign）按参考实现复现官方网页端的 MD5 规则，全部是公开接口参数签名，
 * 不涉及付费/私密房间：ispvt=1 或 livebptype=7 的房间只返回房间信息、不取流。
 * 目录与搜索的直链字符串经 host 白名单过滤后统一升为 https。
 */
object LivemeLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_LIVEME

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://www.liveme.com"
    private const val API_ORIGIN = "https://live.liveme.com"
    private const val DIRECTORY_ORIGIN = "https://lvapi.liveme.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 20
    private const val SEARCH_PAGE_SIZE = 20

    private val SHORT_ID_RE = Regex("^[1-9][0-9]{4,11}$")
    private val LONG_ID_RE = Regex("^[1-9][0-9]{12,23}$")
    private val LOCALE_RE = Regex("^[a-z]{2}(?:-[a-z]{2,4})?$", RegexOption.IGNORE_CASE)
    private val COUNTRY_RE = Regex("^[A-Z]{2}$")

    private enum class RoomState { LIVE, OFFLINE, UNKNOWN }

    private data class QualityStream(
        val id: String,
        val label: String,
        val protocol: String,
        val urls: List<String>
    )

    private data class Profile(
        val shortId: String,
        val userId: String,
        val nickname: String,
        val avatar: String,
        val cover: String,
        val bio: String,
        val countryCode: String,
        val followers: Long?
    )

    private data class RoomData(
        val shortId: String,
        val userId: String,
        val videoId: String,
        val nickname: String,
        val title: String,
        val avatar: String,
        val cover: String,
        val bio: String,
        val countryCode: String,
        val followers: Long?,
        val currentViewers: Long?,
        val totalViewers: Long?,
        val heat: Long?,
        val likes: Long?,
        val state: RoomState,
        val isPrivate: Boolean,
        val isPaid: Boolean,
        val streams: List<QualityStream>
    ) {
        val playable: Boolean get() = state == RoomState.LIVE && !isPrivate && !isPaid
    }

    private data class Detail(val room: LiveRoom, val data: RoomData)

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "liveme.com")

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        fetchDetail(shortIdFromUrl(url), includeMedia = false).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val detail = fetchDetail(shortIdFromUrl(url), includeMedia = true)
        val data = detail.data
        if (data.state != RoomState.LIVE) {
            val note = if (data.state == RoomState.OFFLINE) LiveErrorCode.OFFLINE else LiveErrorCode.EMPTY
            return LiveSession(detail.room, emptyList(), note)
        }
        if (data.isPrivate || data.isPaid) return LiveSession(detail.room, emptyList(), LiveErrorCode.NEED_LOGIN)
        val streams = streamsOf(data)
        return LiveSession(detail.room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val shortId = normalizeShortId(room.roomId) ?: return emptyList()
        val data = fetchDetail(shortId, includeMedia = true).data
        if (!data.playable) return emptyList()
        return data.streams.map { LiveQuality(id = it.id, label = it.label) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val shortId = normalizeShortId(room.roomId) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val data = fetchDetail(shortId, includeMedia = true).data
        if (data.state != RoomState.LIVE) return emptyList()
        if (data.isPrivate || data.isPaid) throw LiveException(LiveErrorCode.NEED_LOGIN)
        val all = streamsOf(data)
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private fun streamsOf(data: RoomData): List<LiveStream> {
        val out = ArrayList<LiveStream>()
        val headers = mediaHeaders(data.shortId)
        for (quality in data.streams) {
            val mime = if (quality.protocol == "flv") LiveHttp.FLV_MIME else LiveHttp.HLS_MIME
            for (url in quality.urls) {
                out.add(
                    LiveStream(
                        url = url,
                        mimeType = mime,
                        quality = quality.label,
                        headers = headers
                    )
                )
            }
        }
        return out.distinctBy { it.url }
    }

    private suspend fun fetchDetail(shortId: String, includeMedia: Boolean): Detail {
        val (userId, videoId) = mapping(shortId)
        val profile = profile(userId)
        if (profile.shortId != shortId) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val data = if (videoId.isEmpty()) {
            profile.toOfflineRoom()
        } else {
            val video = video(videoId, shortId, includeMedia, expectedVideoId = videoId)
            if (video.userId != profile.userId) throw LiveException(LiveErrorCode.ROOM_MISSING)
            video.mergeProfile(profile)
        }
        return Detail(data.toRoom(), data)
    }

    private suspend fun mapping(shortId: String): Pair<String, String> {
        val query = guestQuery()
        query["short_id"] = shortId
        val root = apiJson(
            "$API_ORIGIN/liveme_ent/v1/user/uid_vid_by_short_id?" + buildQuery(query),
            requestHeaders(shortId)
        )
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val userId = normalizeLongId(data.stringOrEmpty("uid"))
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val rawVideo = data.stringOrEmpty("vid").trim()
        val videoId = when {
            rawVideo.isEmpty() || rawVideo == "0" -> ""
            else -> normalizeLongId(rawVideo) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        return userId to videoId
    }

    private suspend fun profile(userId: String): Profile {
        val query = guestQuery()
        query["userid"] = userId
        val root = apiJson("$API_ORIGIN/user/getinfo?" + buildQuery(query), requestHeaders())
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val user = data.fieldObj("user") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val info = user.fieldObj("user_info") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val actual = normalizeLongId(
            firstText(
                info.stringOrEmpty("uid"),
                info.stringOrEmpty("userid"),
                info.stringOrEmpty("cm_openid")
            )
        ) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (actual != userId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val shortId = normalizeShortId(info.stringOrEmpty("short_id"))
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val counts = user.fieldObj("count_info")
        return Profile(
            shortId = shortId,
            userId = actual,
            nickname = firstText(info.fieldStr("nickname"), info.fieldStr("uname"), shortId),
            avatar = imageUrl(info.fieldStr("big_face").ifEmpty { info.fieldStr("face") }),
            cover = imageUrl(info.fieldStr("big_cover").ifEmpty { info.fieldStr("cover") }),
            bio = info.fieldStr("usign").trim(),
            countryCode = countryCode(info.fieldStr("countryCode")),
            followers = counts?.let { it.fieldLong("follower_count") }?.takeIf { it >= 0 }
        )
    }

    private suspend fun video(
        videoId: String,
        expectedShortId: String?,
        includeMedia: Boolean,
        expectedVideoId: String?
    ): RoomData {
        val query = linkedMapOf(
            "alias" to "liveme",
            "tongdun_black_box" to "1",
            "os" to "web"
        )
        val body = linkedMapOf(
            "_time" to System.currentTimeMillis().toString(),
            "thirdchannel" to "6",
            "videoid" to videoId,
            "area" to "en",
            "vali" to signerVali()
        )
        val (fields, signature) = sign(query, body)
        val headers = LinkedHashMap(requestHeaders(expectedShortId))
        headers["lm-s-sign"] = signature
        val root = apiPost(
            "$API_ORIGIN/live/queryinfosimple?" + buildQuery(query),
            buildQuery(fields),
            headers
        )
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val video = data.fieldObj("video_info") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val user = data.fieldObj("user_info") ?: JsonObject()
        return videoRoom(video, user, includeMedia, expectedShortId, expectedVideoId)
    }

    private fun videoRoom(
        video: JsonObject,
        user: JsonObject,
        includeMedia: Boolean,
        expectedShortId: String?,
        expectedVideoId: String?
    ): RoomData {
        val shortId = normalizeShortId(
            firstText(video.stringOrEmpty("ushortid"), user.stringOrEmpty("short_id"))
        ) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val userId = normalizeLongId(
            firstText(
                video.stringOrEmpty("userid"),
                user.stringOrEmpty("userid"),
                user.stringOrEmpty("uid")
            )
        ) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val rawVideoId = video.stringOrEmpty("vid").ifEmpty { video.stringOrEmpty("vdoid") }.trim()
        val actualVideoId = if (rawVideoId.isEmpty()) {
            ""
        } else {
            normalizeLongId(rawVideoId) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        if (expectedShortId != null && shortId != expectedShortId) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        if (expectedVideoId != null && actualVideoId != expectedVideoId) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val isPrivate = video.fieldInt("ispvt", 0) == 1
        val isPaid = video.fieldInt("livebptype", 0) == 7 || isPaidLabel(video.get("hot_label_v2"))
        val online = video.fieldInt("online", -1)
        val status = video.fieldInt("status", -1)
        val roomState = video.fieldInt("roomstate", -1)
        val state = when {
            online == 1 && status == 0 && roomState == 0 -> RoomState.LIVE
            online == 0 || (status >= 0 && status != 0) || (roomState >= 0 && roomState != 0) -> RoomState.OFFLINE
            else -> RoomState.UNKNOWN
        }
        val live = state == RoomState.LIVE
        val nickname = firstText(
            video.fieldStr("uname"),
            user.fieldStr("uname"),
            user.fieldStr("nickname"),
            shortId
        )
        val title = video.fieldStr("title").trim()
        return RoomData(
            shortId = shortId,
            userId = userId,
            videoId = actualVideoId,
            nickname = nickname,
            title = title.ifEmpty { nickname },
            avatar = imageUrl(
                video.fieldStr("uface").ifEmpty { user.fieldStr("face") }
            ),
            cover = imageUrl(
                video.fieldStr("videocapture").ifEmpty { video.fieldStr("smallcover") }
            ),
            bio = firstText(user.fieldStr("desc"), user.fieldStr("usign")),
            countryCode = countryCode(
                firstText(
                    video.fieldStr("countryCode"),
                    video.fieldStr("country_code"),
                    user.fieldStr("countryCode")
                )
            ),
            followers = null,
            currentViewers = if (live) nonNegative(video.fieldLong("playnumber")) else null,
            totalViewers = if (live) nonNegative(video.fieldLong("watchnumber")) else null,
            heat = if (live) nonNegative(video.fieldLong("heat")) else null,
            likes = nonNegative(video.fieldLong("likenum")),
            state = state,
            isPrivate = isPrivate,
            isPaid = isPaid,
            streams = if (live && !isPrivate && !isPaid && includeMedia) parseStreams(video) else emptyList()
        )
    }

    private fun parseStreams(video: JsonObject): List<QualityStream> {
        val out = ArrayList<QualityStream>()
        fun add(id: String, protocol: String, label: String, values: List<JsonElement?>) {
            val urls = LinkedHashSet<String>()
            for (value in values) {
                val collected = ArrayList<String>()
                flattenUrls(value, 0, collected)
                for (raw in collected) {
                    mediaUri(raw, protocol)?.let(urls::add)
                }
            }
            if (urls.isNotEmpty()) out.add(QualityStream(id, label, protocol, urls.toList()))
        }
        add(
            "source-flv", "flv", "Source · FLV",
            listOf(video.get("videosource"), video.get("videosourcemore"))
        )
        add(
            "smooth-flv", "flv", "Smooth · FLV",
            listOf(video.get("smallsource"), video.get("smallsourcemore"))
        )
        add("hls", "hls", "HLS", listOf(video.get("hlsvideosource")))
        return out
    }

    private fun flattenUrls(value: JsonElement?, depth: Int, out: MutableList<String>) {
        if (value == null || value.isJsonNull || depth > 3) return
        if (value.isJsonPrimitive) {
            if (!value.asJsonPrimitive.isString) return
            val text = value.asString.trim()
            if (text.startsWith("http://") || text.startsWith("https://")) {
                out.add(text)
                return
            }
            if (text.length <= 131072 && (text.startsWith("[") || text.startsWith("{"))) {
                val parsed = runCatching { JsonParser.parseString(text) }.getOrNull()
                flattenUrls(parsed, depth + 1, out)
            }
            return
        }
        if (value.isJsonArray) {
            val array = value.asJsonArray
            if (array.size() > 32) return
            for (item in array) flattenUrls(item, depth + 1, out)
            return
        }
        if (value.isJsonObject) {
            val obj = value.asJsonObject
            if (obj.size() > 32) return
            for ((_, item) in obj.entrySet()) flattenUrls(item, depth + 1, out)
        }
    }

    private fun mediaUri(raw: String, protocol: String): String? {
        if (raw.isEmpty() || raw.length > 65536) return null
        if (raw.any { it.isWhitespace() || it.code < 0x20 }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || uri.fragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (!trustedMediaHost(host)) return null
        val path = uri.path.orEmpty().lowercase()
        if (protocol == "flv" && !path.endsWith(".flv")) return null
        if (protocol == "hls" && !path.endsWith(".m3u8")) return null
        if (scheme == "https") return uri.toString()
        return "https" + uri.toString().substring(uri.scheme.orEmpty().length)
    }

    private fun trustedMediaHost(host: String): Boolean =
        host == "linkv.fun" || host.endsWith(".linkv.fun") ||
            host == "emolm.com" || host.endsWith(".emolm.com") ||
            host == "liveme.com" || host.endsWith(".liveme.com")

    private fun trustedImageHost(host: String): Boolean =
        host == "esxscloud.com" || host.endsWith(".esxscloud.com") ||
            host == "liveme.com" || host.endsWith(".liveme.com") ||
            host == "linkv.fun" || host.endsWith(".linkv.fun")

    /* ------------------------------------------------------------ 列表 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = "$DIRECTORY_ORIGIN/live/featurelist?countryCode=GLOBAL&page_index=$safePage" +
            "&page_size=$PAGE_SIZE&pid=3&posid=3002&h5=1"
        val root = apiJson(url, requestHeaders())
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val rows = data.fieldArr("video_info") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        val seen = HashSet<String>()
        for (i in 0 until rows.size()) {
            val video = rows.objAt(i) ?: continue
            val shortValue = video.get("ushortid")
            if (shortValue == null || shortValue.isJsonNull) continue
            val roomData = try {
                videoRoom(video, JsonObject(), includeMedia = false, expectedShortId = null, expectedVideoId = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                continue
            }
            if (!seen.add(roomData.shortId)) continue
            cards.add(roomData.toCard())
        }
        val hasMore = data.fieldInt("next_page", 0) == 1
        return LivePage(cards, hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val raw = keyword.trim()
        val safePage = page.coerceAtLeast(1)
        if (raw.isEmpty() || raw.length > 256) return LivePage(emptyList(), false)
        val link = parseLink(raw)
        val directShort = if (link == null) normalizeShortId(raw) else null
        val direct = link != null || directShort != null
        if (direct) {
            if (safePage != 1) return LivePage(emptyList(), false)
            return try {
                val shortId = if (directShort != null) {
                    directShort
                } else {
                    val resolved = link!!
                    when (resolved.kind) {
                        LinkKind.SHORT -> resolved.id
                        LinkKind.USER -> profile(resolved.id).shortId
                        LinkKind.VIDEO -> video(
                            resolved.id,
                            expectedShortId = null,
                            includeMedia = false,
                            expectedVideoId = resolved.id
                        ).shortId
                    }
                }
                val data = fetchDetail(shortId, includeMedia = false).data
                LivePage(listOf(data.toCard()), false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        val query = guestQuery()
        query["type"] = "1"
        query["page"] = safePage.toString()
        query["pageSize"] = SEARCH_PAGE_SIZE.toString()
        query["keyword"] = raw
        query["tuid"] = ""
        query["uid"] = ""
        query["token"] = ""
        query["androidid"] = ""
        val root = apiJson("$API_ORIGIN/search/searchKeyword?" + buildQuery(query), requestHeaders())
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val rows = data.fieldArr("data_info") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        val seen = HashSet<String>()
        for (i in 0 until rows.size()) {
            val row = rows.objAt(i) ?: continue
            val shortId = normalizeShortId(row.stringOrEmpty("short_id")) ?: continue
            if (!seen.add(shortId)) continue
            val nickname = firstText(row.fieldStr("nickname"), row.fieldStr("uname"), shortId)
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_LIVEME,
                    roomId = shortId,
                    title = nickname,
                    anchor = nickname,
                    sourceUrl = roomUrl(shortId),
                    avatarUrl = imageUrl(row.fieldStr("face")),
                    area = countryCode(row.fieldStr("countryCode")).ifEmpty { null }
                )
            )
        }
        return LivePage(cards, rows.size() >= SEARCH_PAGE_SIZE)
    }

    /* ------------------------------------------------------------ 解析 / 签名 */

    private fun RoomData.toRoom(): LiveRoom = LiveRoom(
        platform = LiveHttp.PLATFORM_LIVEME,
        roomId = shortId,
        title = title,
        anchor = nickname,
        sourceUrl = roomUrl(shortId),
        coverUrl = cover.ifEmpty { null },
        area = countryCode.ifEmpty { null },
        online = currentViewers ?: heat,
        isLiving = state == RoomState.LIVE,
        nativeQualities = if (playable) streams.map { it.label } else emptyList()
    )

    private fun RoomData.toCard(): LiveCard = LiveCard(
        platform = LiveHttp.PLATFORM_LIVEME,
        roomId = shortId,
        title = title,
        anchor = nickname,
        sourceUrl = roomUrl(shortId),
        coverUrl = cover.ifEmpty { null },
        avatarUrl = avatar.ifEmpty { null },
        area = countryCode.ifEmpty { null },
        online = currentViewers ?: heat
    )

    private fun Profile.toOfflineRoom(): RoomData = RoomData(
        shortId = shortId,
        userId = userId,
        videoId = "",
        nickname = nickname,
        title = nickname,
        avatar = avatar,
        cover = cover,
        bio = bio,
        countryCode = countryCode,
        followers = followers,
        currentViewers = null,
        totalViewers = null,
        heat = null,
        likes = null,
        state = RoomState.OFFLINE,
        isPrivate = false,
        isPaid = false,
        streams = emptyList()
    )

    private fun RoomData.mergeProfile(profile: Profile): RoomData = copy(
        nickname = nickname.ifEmpty { profile.nickname },
        title = title.ifEmpty { profile.nickname },
        avatar = avatar.ifEmpty { profile.avatar },
        cover = cover.ifEmpty { profile.cover },
        bio = bio.ifEmpty { profile.bio },
        countryCode = countryCode.ifEmpty { profile.countryCode },
        followers = profile.followers
    )

    private fun isPaidLabel(element: JsonElement?): Boolean {
        if (element == null || element.isJsonNull) return false
        val text = when {
            element.isJsonObject -> element.asJsonObject.fieldStr("text").trim()
            element.isJsonPrimitive -> element.asString.trim()
            else -> return false
        }
        if (text.isEmpty()) return false
        if (text.startsWith("{")) {
            val nested = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            return nested?.fieldStr("text").orEmpty().trim().equals("paid broadcast", ignoreCase = true)
        }
        return text.equals("paid broadcast", ignoreCase = true)
    }

    private fun normalizeShortId(raw: String): String? {
        val value = raw.trim()
        return value.takeIf { SHORT_ID_RE.matches(it) }
    }

    private fun normalizeLongId(raw: String): String? {
        val value = raw.trim()
        return value.takeIf { LONG_ID_RE.matches(it) }
    }

    private fun firstText(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    private fun countryCode(raw: String): String {
        val value = raw.trim().uppercase()
        return if (COUNTRY_RE.matches(value)) value else ""
    }

    private fun nonNegative(value: Long?): Long? = value?.takeIf { it >= 0L }

    private fun imageUrl(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 8192) return ""
        val uri = runCatching { URI(value) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return ""
        if (!uri.userInfo.isNullOrEmpty() || uri.fragment != null) return ""
        val host = uri.host?.lowercase() ?: return ""
        if (!trustedImageHost(host)) return ""
        return if (scheme == "https") uri.toString()
        else "https" + uri.toString().substring(uri.scheme.orEmpty().length)
    }

    /* ------------------------------------------------------------ 链接 */

    enum class LinkKind { SHORT, USER, VIDEO }

    data class Link(val kind: LinkKind, val id: String)

    fun parseLink(raw: String): Link? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "liveme.com" && host != "www.liveme.com") return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        val tail = if (LOCALE_RE.matches(segments[0])) segments.drop(1) else segments
        if (tail.size == 3 &&
            tail[0].equals("livehot", ignoreCase = true) &&
            tail[1].equals("streaming", ignoreCase = true)
        ) {
            val id = normalizeShortId(tail[2]) ?: return null
            return Link(LinkKind.SHORT, id)
        }
        if (tail.size == 2 && tail[0].equals("u", ignoreCase = true)) {
            val id = normalizeLongId(tail[1]) ?: return null
            return Link(LinkKind.USER, id)
        }
        if (tail.size == 2 && tail[0].equals("v", ignoreCase = true)) {
            val id = normalizeLongId(tail[1]) ?: return null
            return Link(LinkKind.VIDEO, id)
        }
        if (tail.size == 4 &&
            tail[0].equals("m", ignoreCase = true) &&
            tail[1].equals("v", ignoreCase = true) &&
            tail[3].equals("index.html", ignoreCase = true)
        ) {
            val id = normalizeLongId(tail[2]) ?: return null
            return Link(LinkKind.VIDEO, id)
        }
        return null
    }

    fun shortIdFromUrl(raw: String): String =
        parseDurableRoomId(raw) ?: throw LiveException(LiveErrorCode.URL_INVALID)

    fun parseDurableRoomId(raw: String): String? {
        val link = parseLink(raw)
        if (link != null) return if (link.kind == LinkKind.SHORT) link.id else null
        return normalizeShortId(raw)
    }

    fun roomUrl(shortId: String): String = "$ORIGIN/livehot/streaming/$shortId"

    /* ------------------------------------------------------------ 请求 / 签名 */

    private fun guestQuery(includeTime: Boolean = true): LinkedHashMap<String, String> {
        val query = LinkedHashMap<String, String>()
        query["alias"] = "liveme"
        query["tongdun_black_box"] = "1"
        query["os"] = "web"
        if (includeTime) query["_time"] = System.currentTimeMillis().toString()
        query["h5"] = "1"
        query["thirdchannel"] = "6"
        return query
    }

    private fun requestHeaders(shortId: String? = null): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "en-US,en;q=0.9",
        "Origin" to ORIGIN,
        "Referer" to if (shortId == null) "$ORIGIN/livehot" else roomUrl(shortId)
    )

    private fun mediaHeaders(shortId: String): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Origin" to ORIGIN,
        "Referer" to roomUrl(shortId)
    )

    private fun buildQuery(params: Map<String, String>): String =
        params.entries.joinToString("&") { (key, value) -> encodeUrl(key) + "=" + encodeUrl(value) }

    private suspend fun apiJson(url: String, headers: Map<String, String>): JsonObject =
        parseApiRoot(LiveHttp.json(url, headers))

    private suspend fun apiPost(url: String, form: String, headers: Map<String, String>): JsonObject = try {
        parseApiRoot(ExtractHttp.postForm(url, form, headers))
    } catch (e: CancellationException) {
        throw e
    } catch (e: LiveException) {
        throw e
    } catch (e: Exception) {
        throw LiveException(LiveErrorCode.NETWORK, cause = e)
    }

    private fun parseApiRoot(root: JsonObject): JsonObject {
        val status = root.fieldInt("status", -1)
        if (status == 200) return root
        val code = when (status) {
            400, 404 -> LiveErrorCode.ROOM_MISSING
            401, 403 -> LiveErrorCode.NEED_LOGIN
            420, 429, 500, 502, 503, 504 -> LiveErrorCode.NETWORK
            else -> LiveErrorCode.PLATFORM_CHANGED
        }
        throw LiveException(code, detail = status)
    }

    /* ------------------------------------------------------------ 页面签名 */

    private const val CLIENT_ID = "LM6000101139961122666757"
    private const val SIGN_SECRET = "dd46dbb442b6e4ba817d6347d2ddf493"
    private const val VALI_ALPHABET = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678"

    private val signCounter = AtomicInteger(0)
    private val secureRandom = SecureRandom()

    private fun sign(
        query: Map<String, String>,
        body: Map<String, String>
    ): Pair<Map<String, String>, String> {
        val timestamp = System.currentTimeMillis().toString() + (signCounter.getAndIncrement() % 10000)
        val fields = LinkedHashMap<String, String>()
        fields.putAll(body)
        fields["lm_s_id"] = CLIENT_ID
        fields["lm_s_ts"] = timestamp
        fields["lm_s_str"] = md5Hex(timestamp)
        fields["lm_s_ver"] = "1"
        fields["h5"] = "1"
        val all = LinkedHashMap<String, String>()
        all.putAll(query)
        all.putAll(fields)
        val input = StringBuilder()
        for (key in all.keys.sorted()) {
            input.append(key).append(all[key])
        }
        input.append(CLIENT_ID).append(timestamp).append(SIGN_SECRET)
        return fields to md5Hex(input.toString())
    }

    private fun signerVali(): String =
        randomText(4) + "l" + randomText(4) + "m" + randomText(5)

    private fun randomText(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) { sb.append(VALI_ALPHABET[secureRandom.nextInt(VALI_ALPHABET.length)]) }
        return sb.toString()
    }

    private fun md5Hex(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            sb.append(hex[value ushr 4]).append(hex[value and 0x0f])
        }
        return sb.toString()
    }
}
