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
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * SHOWROOM 直播平台（日本）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/showroom/showroom_api.dart,
 * showroom_site.dart and showroom_link.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口，无需登录：
 * - 列表快照：GET https://www.showroom-live.com/api/live/onlives（所有 genre 的当前直播，
 *   一次性快照；本地分页 30 条）。
 * - 房间：/api/room/profile?room_id=<数字>、/api/live/live_info?room_id=<数字>。
 *   链接里的 room_url_key 先用 /api/room/status?room_url_key=<key> 换成数字 room_id。
 * - 线路：/api/live/streaming_url?room_id=<数字>&abr_available=1，
 *   只取 type=hls / hls_all 的条目（webrtc 播放器不支持）。
 * - 分区：onlives 的 genre；搜索：在同一个已直播快照上本地过滤（参考实现如此）。
 *
 * 图片与流地址只接受 showroom-live.com / showroom-txlive.com 子域，且必须 https。
 */
object ShowroomLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_SHOWROOM

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://www.showroom-live.com"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 30

    private val HEADERS: Map<String, String> = ExtractHttp.headers(
        referer = "$ORIGIN/",
        ua = USER_AGENT,
        extra = mapOf("Accept" to "application/json, text/plain, */*")
    )

    private val MEDIA_HEADERS: Map<String, String> = ExtractHttp.headers(
        referer = "$ORIGIN/",
        ua = USER_AGENT
    )

    private val ROOM_ID_RE = Regex("^[1-9][0-9]{0,18}$")
    private val SLUG_RE = Regex("^[A-Za-z0-9_-]{1,128}$")
    private val RESERVED_SLUGS = setOf(
        "api", "room", "event", "ranking", "search", "login", "register", "mypage", "premium_live"
    )

    private data class ShowroomLive(
        val roomId: Long,
        val roomUrlKey: String,
        val name: String,
        val cover: String?,
        val genreId: Int,
        val genreName: String,
        val followers: Long?,
        val viewers: Long?,
        val telop: String
    )

    private data class ShowroomGenre(
        val id: Int,
        val name: String,
        val lives: List<ShowroomLive>
    )

    private data class ShowroomProfile(
        val roomId: Long,
        val roomUrlKey: String,
        val name: String,
        val cover: String?,
        val genreName: String,
        val followers: Long?,
        val viewers: Long?,
        val description: String
    )

    private data class ShowroomStream(
        val id: Int,
        val type: String,
        val label: String,
        val quality: Int,
        val url: String
    )

    private fun JsonObject?.longField(name: String): Long? =
        this?.fieldLong(name) ?: this?.stringOrEmpty(name)?.trim()?.toLongOrNull()

    private fun JsonObject?.intField(name: String): Int? = this?.longField(name)?.toInt()

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "showroom-live.com")

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val reference = roomReference(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val roomId = resolveRoomId(reference)
        val profile = profile(roomId)
        val live = isLive(roomId)
        return LiveRoom(
            platform = key,
            roomId = profile.roomId.toString(),
            title = profile.name,
            anchor = profile.name,
            sourceUrl = roomUrl(profile.roomUrlKey),
            coverUrl = profile.cover,
            area = profile.genreName.ifBlank { null },
            online = if (live) profile.viewers else null,
            isLiving = live
        )
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val reference = roomReference(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val roomId = resolveRoomId(reference)
        val profile = profile(roomId)
        val live = isLive(roomId)
        val room = LiveRoom(
            platform = key,
            roomId = profile.roomId.toString(),
            title = profile.name,
            anchor = profile.name,
            sourceUrl = roomUrl(profile.roomUrlKey),
            coverUrl = profile.cover,
            area = profile.genreName.ifBlank { null },
            online = if (live) profile.viewers else null,
            isLiving = live
        )
        if (!live) return LiveSession(room, emptyList(), LiveErrorCode.OFFLINE)
        val streams = try {
            fetchStreams(profile.roomId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            return LiveSession(room, emptyList(), e.code)
        }
        return LiveSession(room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val roomId = room.roomId.toLongOrNull()?.takeIf { it > 0L } ?: return emptyList()
        if (!room.isLiving) return emptyList()
        return fetchStreams(roomId)
            .map { it.quality }
            .distinct()
            .map { LiveQuality(id = it, label = it) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = room.roomId.toLongOrNull()?.takeIf { it > 0L } ?: return emptyList()
        if (!room.isLiving) return emptyList()
        val all = fetchStreams(roomId)
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private suspend fun resolveRoomId(reference: String): Long {
        val numeric = reference.trim().toLongOrNull()
        if (numeric != null && numeric > 0L) return numeric
        val key = reference.trim()
        if (!SLUG_RE.matches(key)) throw LiveException(LiveErrorCode.URL_INVALID)
        val data = apiJson("/api/room/status", "room_url_key=" + encodeUrl(key))
        return data.longField("room_id")?.takeIf { it > 0L }
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
    }

    private suspend fun profile(roomId: Long): ShowroomProfile {
        val data = apiJson("/api/room/profile", "room_id=$roomId")
        val actual = data.longField("room_id") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (actual != roomId) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val key = slug(data.fieldStr("room_url_key")) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val name = data.fieldStr("main_name").ifBlank {
            data.fieldStr("room_name").ifBlank { key }
        }
        return ShowroomProfile(
            roomId = actual,
            roomUrlKey = key,
            name = name,
            cover = image(data.fieldStr("image_square").ifBlank { data.fieldStr("image") }),
            genreName = data.fieldStr("genre_name"),
            followers = data.longField("follower_num")?.takeIf { it >= 0L },
            viewers = data.longField("view_num")?.takeIf { it >= 0L },
            description = data.fieldStr("description")
        )
    }

    private suspend fun isLive(roomId: Long): Boolean {
        val data = apiJson("/api/live/live_info", "room_id=$roomId")
        val actual = data.longField("room_id") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (actual != roomId) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val status = data.intField("live_status") ?: return false
        return status == 2
    }

    private suspend fun fetchStreams(roomId: Long): List<LiveStream> {
        if (roomId <= 0L) return emptyList()
        val data = apiJson("/api/live/streaming_url", "room_id=$roomId&abr_available=1")
        val list = data.fieldArr("streaming_url_list") ?: return emptyList()
        val streams = ArrayList<ShowroomStream>()
        val seen = HashSet<String>()
        for (i in 0 until list.size()) {
            val row = list.objAt(i) ?: continue
            val type = row.fieldStr("type").trim()
            if (type != "hls" && type != "hls_all") continue
            val url = mediaUrl(row.fieldStr("url")) ?: continue
            if (!seen.add(url)) continue
            streams.add(
                ShowroomStream(
                    id = row.intField("id") ?: 0,
                    type = type,
                    label = row.fieldStr("label").trim(),
                    quality = row.intField("quality") ?: 0,
                    url = url
                )
            )
        }
        return streams
            .sortedWith(compareByDescending<ShowroomStream> { sortRank(it) }.thenBy { it.id })
            .map {
                LiveStream(
                    url = it.url,
                    mimeType = LiveHttp.HLS_MIME,
                    quality = qualityLabel(it),
                    headers = MEDIA_HEADERS
                )
            }
            .distinctBy { it.url }
    }

    private fun sortRank(stream: ShowroomStream): Int =
        if (stream.type == "hls_all") 2000 else stream.quality

    private fun qualityLabel(stream: ShowroomStream): String = when {
        stream.type == "hls_all" -> "Auto"
        stream.quality >= 1000 -> "Original"
        stream.quality >= 200 -> "Medium"
        else -> "Low"
    }

    /* ------------------------------------------------------------ 列表 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val catalog = catalog()
        val popular = popularLives(catalog)
        return pageOf(popular, safePage) { liveCard(it) }
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val query = keyword.trim().lowercase()
        if (query.isEmpty()) return LivePage(emptyList(), false)
        val catalog = catalog()
        val matches = uniqueLives(catalog).filter { live ->
            live.roomId.toString() == query ||
                live.roomUrlKey.lowercase() == query ||
                live.name.lowercase().contains(query) ||
                live.telop.lowercase().contains(query) ||
                live.genreName.lowercase().contains(query)
        }
        return pageOf(matches, safePage) { liveCard(it) }
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val genres = catalog()
        val items = genres.mapIndexedNotNull { index, genre ->
            val name = genre.name.ifBlank { if (genre.id == 0) "Popularity" else "Genre ${genre.id}" }
            LiveAreaItem(id = genre.id.toString(), name = name, group = "SHOWROOM", parentId = index.toString())
        }
        return if (items.isEmpty()) emptyList() else listOf(LiveAreaGroup(name = "SHOWROOM", areas = items))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val genreId = area.id.toIntOrNull() ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val catalog = catalog()
        val genre = catalog.firstOrNull { it.id == genreId } ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return pageOf(genre.lives, page.coerceAtLeast(1)) { liveCard(it) }
    }

    private suspend fun catalog(): List<ShowroomGenre> {
        val root = try {
            apiJson("/api/live/onlives", "")
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED, cause = e)
        }
        val groups = root.fieldArr("onlives") ?: throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED)
        val genres = ArrayList<ShowroomGenre>()
        val seenGenres = HashSet<Int>()
        for (i in 0 until groups.size()) {
            val group = groups.objAt(i) ?: continue
            val genreId = group.intField("genre_id") ?: continue
            if (!seenGenres.add(genreId)) continue
            val genreName = group.fieldStr("genre_name")
            val livesArr = group.fieldArr("lives")
            val lives = ArrayList<ShowroomLive>()
            if (livesArr != null) {
                for (j in 0 until livesArr.size()) {
                    val row = livesArr.objAt(j) ?: continue
                    // 空 genre 会用 cell_type 的消息格代替直播间，跳过。
                    if (row.get("room_id") == null && row.get("cell_type") != null) continue
                    liveOf(row)?.let { lives.add(it) }
                }
            }
            genres.add(ShowroomGenre(id = genreId, name = genreName, lives = lives))
        }
        if (genres.isEmpty()) throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED)
        return genres
    }

    private fun liveOf(row: JsonObject): ShowroomLive? {
        val roomId = row.longField("room_id")?.takeIf { it > 0L } ?: return null
        val key = slug(row.fieldStr("room_url_key")) ?: return null
        val name = row.fieldStr("main_name").ifBlank { row.fieldStr("room_name") }.ifBlank { key }
        return ShowroomLive(
            roomId = roomId,
            roomUrlKey = key,
            name = name,
            cover = image(row.fieldStr("image_square").ifBlank { row.fieldStr("image") }),
            genreId = row.intField("genre_id") ?: 0,
            genreName = row.fieldStr("genre_name"),
            followers = row.longField("follower_num")?.takeIf { it >= 0L },
            viewers = row.longField("view_num")?.takeIf { it >= 0L },
            telop = row.fieldStr("telop")
        )
    }

    private fun popularLives(catalog: List<ShowroomGenre>): List<ShowroomLive> =
        catalog.firstOrNull { it.id == 0 }?.lives ?: uniqueLives(catalog)

    private fun uniqueLives(catalog: List<ShowroomGenre>): List<ShowroomLive> {
        val seen = HashSet<Long>()
        val result = ArrayList<ShowroomLive>()
        for (genre in catalog) {
            for (live in genre.lives) {
                if (seen.add(live.roomId)) result.add(live)
            }
        }
        return result
    }

    private fun liveCard(live: ShowroomLive): LiveCard = LiveCard(
        platform = key,
        roomId = live.roomId.toString(),
        title = live.telop.ifBlank { live.name },
        anchor = live.name,
        sourceUrl = roomUrl(live.roomUrlKey),
        coverUrl = live.cover,
        avatarUrl = live.cover,
        area = live.genreName.ifBlank { null },
        online = live.viewers
    )

    private fun <T> pageOf(
        values: List<T>,
        page: Int,
        card: (T) -> LiveCard
    ): LivePage {
        val start = (page - 1) * PAGE_SIZE
        if (start >= values.size) return LivePage(emptyList(), false)
        val end = (start + PAGE_SIZE).coerceAtMost(values.size)
        return LivePage(values.subList(start, end).map(card), end < values.size)
    }

    private suspend fun apiJson(path: String, query: String): JsonObject {
        val url = ORIGIN + path + if (query.isEmpty()) "" else "?$query"
        return LiveHttp.json(url, HEADERS)
    }

    /* ------------------------------------------------------------ 解析与纯函数 */

    private fun trustedHost(host: String): Boolean =
        host == "showroom-live.com" || host.endsWith(".showroom-live.com") ||
            host == "showroom-txlive.com" || host.endsWith(".showroom-txlive.com")

    private fun image(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || !value.startsWith("https://")) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.userInfo.isNullOrEmpty() || uri.host.isNullOrEmpty()) return null
        return value.takeIf { trustedHost(uri.host.lowercase()) }
    }

    private fun mediaUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 8192 || !value.startsWith("https://")) return null
        if (value.any { it.isWhitespace() || it.code < 0x20 }) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (!trustedHost(host)) return null
        return value
    }

    private fun slug(raw: String): String? {
        val value = raw.trim()
        if (!SLUG_RE.matches(value) || value.lowercase() in RESERVED_SLUGS) return null
        return value
    }

    fun roomUrl(roomUrlKey: String): String = "$ORIGIN/r/$roomUrlKey"

    /** 链接 → 数字 room_id 或 room_url_key（两种都可交给 resolveRoomId）。 */
    fun roomReference(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (ROOM_ID_RE.matches(text)) return text
        if (!text.contains("://")) {
            return slug(text)
        }
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "showroom-live.com" && !host.endsWith(".showroom-live.com")) return null
        val segments = (uri.path ?: "").split('/').filter { it.isNotEmpty() }
        if (segments.size == 2 && segments[0] == "room" && segments[1] == "profile") {
            val roomId = ExtractHttp.queryParam(text, "room_id")?.trim() ?: return null
            return roomId.takeIf { ROOM_ID_RE.matches(it) }
        }
        if (segments.size == 2 && segments[0] == "r") return slug(segments[1])
        if (segments.size == 1) return slug(segments[0])
        return null
    }
}
