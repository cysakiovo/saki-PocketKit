// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonArray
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

/**
 * 猫耳 FM 直播（fm.missevan.com）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/missevan/missevan_api.dart and
 * missevan_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口：/api/v2/live/{id}、/api/v2/chatroom/open/list、/api/v2/chatroom/search、
 * /api/v2/meta/data。无登录、无签名。播放地址为 .bilivideo.com 的 FLV/HLS，统一升 https。
 */
object MaoyinLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_MAOYIN

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://fm.missevan.com"
    private const val API = "$ORIGIN/api/v2/"
    private const val PAGE_SIZE = 20
    private const val QUALITY_ID = "10000"
    private const val QUALITY_LABEL = "原画"
    private const val UA = "Mozilla/5.0"

    private val ROOM_ID_RE = Regex("^[1-9][0-9]{0,17}$")
    private val EXPIRES_RE = Regex("^[0-9]{10}$")
    private val TABS = setOf("catalog", "tag")

    private data class MaoyinRoom(
        val roomId: String,
        val title: String,
        val anchor: String,
        val cover: String?,
        val avatar: String?,
        val area: String?,
        val online: Long?,
        val live: Boolean,
        val streams: List<LiveStream> = emptyList()
    )

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "fm.missevan.com")

    private fun headers(): Map<String, String> =
        ExtractHttp.headers(referer = "$ORIGIN/", ua = UA, extra = mapOf("Origin" to ORIGIN))

    /* ------------------------------------------------------------ 网络请求 */

    private suspend fun getInfo(path: String, query: Map<String, String> = emptyMap()): JsonObject {
        val qs = query.entries.joinToString("&") { "${encodeUrl(it.key)}=${encodeUrl(it.value)}" }
        val url = API + path + if (qs.isEmpty()) "" else "?$qs"
        val root = LiveHttp.json(url, headers())
        val code = root.fieldInt("code", -1)
        if (code == 500030004) throw LiveException(LiveErrorCode.ROOM_MISSING, code)
        if (code != 0) throw LiveException(LiveErrorCode.UNKNOWN, code)
        return root.fieldObj("info") ?: JsonObject()
    }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val id = roomIdFromInput(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toLiveRoom(fetchDetail(id), canonicalUrl(id))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val id = roomIdFromInput(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchDetail(id)
        val streams = detail.streams
        val note = when {
            !detail.live -> null
            streams.isEmpty() -> LiveErrorCode.EMPTY
            else -> null
        }
        return LiveSession(toLiveRoom(detail, canonicalUrl(id)), streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(id = if (it == QUALITY_LABEL) QUALITY_ID else it, label = it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val all = fetchDetail(room.roomId).streams
        if (quality.isAll) return all
        val matches = quality.id == QUALITY_ID || quality.id == QUALITY_LABEL || quality.label == QUALITY_LABEL
        return if (matches) all else emptyList()
    }

    private suspend fun fetchDetail(input: String): MaoyinRoom {
        val id = roomIdFromInput(input) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val info = getInfo("live/$id")
        val row = info.fieldObj("room") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val base = parseRow(row) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (base.roomId != id) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val creator = info.fieldObj("creator")
        val avatar = creator?.fieldStr("iconurl")?.let { secureUrl(it) } ?: base.avatar
        val streams = if (base.live) parseDetailStreams(row) else emptyList()
        return base.copy(avatar = avatar, streams = streams)
    }

    private fun parseRow(row: JsonObject): MaoyinRoom? {
        val roomId = row.fieldStr("room_id").trim().takeIf { ROOM_ID_RE.matches(it) } ?: return null
        val open = row.fieldObj("status")?.fieldInt("open", -1) ?: -1
        val stats = row.fieldObj("statistics")
        val score = stats?.fieldLong("score")?.takeIf { it >= 0 }
            ?: stats?.fieldStr("score")?.toLongOrNull()?.takeIf { it >= 0 }
        return MaoyinRoom(
            roomId = roomId,
            title = row.fieldStr("name"),
            anchor = row.fieldStr("creator_username"),
            cover = secureUrl(row.fieldStr("cover_url")),
            avatar = secureUrl(row.fieldStr("creator_iconurl")),
            area = row.fieldStr("catalog_name").ifBlank { null },
            online = score,
            live = open == 1
        )
    }

    private fun parseDetailStreams(row: JsonObject): List<LiveStream> {
        val channel = row.fieldObj("channel") ?: return emptyList()
        val out = ArrayList<LiveStream>()
        mediaUrl(channel.fieldStr("flv_pull_url"), "flv")?.let { url ->
            out += LiveStream(url, LiveHttp.FLV_MIME, QUALITY_LABEL, playHeaders())
        }
        mediaUrl(channel.fieldStr("hls_pull_url"), "hls")?.let { url ->
            out += LiveStream(url, LiveHttp.HLS_MIME, QUALITY_LABEL, playHeaders())
        }
        return out.distinctBy { it.url }
    }

    private fun playHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "$ORIGIN/", ua = UA, extra = mapOf("Origin" to ORIGIN))

    /** 参考只接受 https（http 也升成 https）、.bilivideo.com 域名和对应后缀。 */
    private fun mediaUrl(raw: String, kind: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null || uri.rawFragment != null) return null
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return null
        val host = uri.host?.lowercase() ?: return null
        if (!host.endsWith(".bilivideo.com")) return null
        val path = uri.path ?: return null
        if (kind == "flv" && !path.endsWith(".flv")) return null
        if (kind == "hls" && !path.endsWith(".m3u8")) return null
        val expires = queryValues(value, "expires")
        if (expires.size > 1) return null
        if (expires.size == 1 && !EXPIRES_RE.matches(expires[0])) return null
        return if (scheme == "https") value else "https://" + value.substringAfter("://")
    }

    private fun queryValues(raw: String, name: String): List<String> {
        val query = runCatching { URI(raw).rawQuery }.getOrNull() ?: return emptyList()
        return query.split('&').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx > 0 && part.substring(0, idx) == name) part.substring(idx + 1) else null
        }
    }

    private fun toLiveRoom(room: MaoyinRoom, sourceUrl: String): LiveRoom = LiveRoom(
        platform = key,
        roomId = room.roomId,
        title = room.title.ifBlank { room.anchor },
        anchor = room.anchor,
        sourceUrl = sourceUrl,
        coverUrl = room.cover,
        area = room.area,
        online = room.online,
        isLiving = room.live,
        nativeQualities = if (room.live && room.streams.isNotEmpty()) listOf(QUALITY_LABEL) else emptyList()
    )

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val info = getInfo("chatroom/open/list", mapOf("p" to safePage.toString()))
        return parseDirectory(info, safePage)
    }

    private fun parseDirectory(info: JsonObject, page: Int): LivePage {
        val pagination = info.fieldObj("pagination")
        val maxPage = pagination?.fieldInt("maxpage", 0) ?: 0
        val rows = info.fieldArr("Datas") ?: JsonArray()
        val seen = HashSet<String>()
        val cards = ArrayList<LiveCard>()
        for (i in 0 until rows.size()) {
            val row = rows.objAt(i) ?: continue
            val room = parseRow(row) ?: continue
            if (!room.live) continue
            if (!seen.add(room.roomId)) continue
            cards += toCard(room)
        }
        return LivePage(cards, page < maxPage)
    }

    private fun toCard(room: MaoyinRoom): LiveCard = LiveCard(
        platform = key,
        roomId = room.roomId,
        title = room.title.ifBlank { room.anchor },
        anchor = room.anchor,
        sourceUrl = canonicalUrl(room.roomId),
        coverUrl = room.cover,
        avatarUrl = room.avatar,
        area = room.area,
        online = room.online
    )

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val info = getInfo("meta/data")
        val tabs = info.fieldArr("tabs") ?: return emptyList()
        val areas = ArrayList<LiveAreaItem>()
        val seen = HashSet<String>()
        for (i in 0 until tabs.size()) {
            val tab = tabs.objAt(i) ?: continue
            val type = tab.fieldStr("type")
            if (type !in TABS) continue
            val id = tab.fieldStr("${type}_id").ifBlank { tab.fieldInt("${type}_id", 0).toString() }
            val name = tab.fieldStr("name").trim()
            if (id.isBlank() || id == "0" || name.isEmpty()) continue
            val keyId = "$type:$id"
            if (!seen.add(keyId)) continue
            areas += LiveAreaItem(id = keyId, name = name, group = "", parentId = type)
        }
        if (areas.isEmpty()) return emptyList()
        return listOf(LiveAreaGroup(name = "猫耳 FM", areas = areas))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val type = area.parentId.ifBlank { area.id.substringBefore(':') }
        val id = area.id.substringAfter(':', area.id)
        if (type !in TABS || id.isBlank()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val info = getInfo("chatroom/open/list", mapOf("p" to safePage.toString(), "${type}_id" to id))
        return parseDirectory(info, safePage)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val raw = keyword.trim()
        if (raw.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        val directId = roomIdFromInput(raw)
        if (directId != null) {
            if (safePage != 1) return LivePage(emptyList(), false)
            return try {
                val room = fetchDetail(directId)
                LivePage(listOf(toCard(room)), false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        if (raw.contains("://")) return LivePage(emptyList(), false)
        if (raw.length > 100 || raw.any { it.code < 0x20 || it.code == 0x7f }) {
            throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        }
        val info = getInfo(
            "chatroom/search",
            mapOf("s" to raw, "p" to safePage.toString(), "page_size" to PAGE_SIZE.toString())
        )
        val pagination = info.fieldObj("pagination")
        val maxPage = pagination?.fieldInt("maxpage", 0) ?: 0
        val rows = info.fieldArr("data") ?: JsonArray()
        val seen = HashSet<String>()
        val cards = ArrayList<LiveCard>()
        for (i in 0 until rows.size()) {
            val row = rows.objAt(i) ?: continue
            val room = parseRow(row) ?: continue
            if (!seen.add(room.roomId)) continue
            cards += toCard(room)
        }
        return LivePage(cards, safePage < maxPage)
    }

    /* ------------------------------------------------------------ 纯函数 */

    private fun canonicalUrl(roomId: String): String = "$ORIGIN/live/$roomId"

    fun roomUrl(roomId: String): String = canonicalUrl(roomId)

    /** 数字房间号或 https://fm.missevan.com/live/{id}（可选尾斜杠）。 */
    private fun roomIdFromInput(input: String): String? {
        val raw = input.trim()
        if (ROOM_ID_RE.matches(raw)) return raw
        val uri = runCatching { URI(LiveHttp.asUrl(raw)) }.getOrNull() ?: return null
        if (uri.host?.lowercase() != "fm.missevan.com") return null
        if (uri.userInfo != null) return null
        if (uri.port != -1 && uri.port != 443 && uri.port != 80) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size != 2 || segments[0] != "live") return null
        return segments[1].takeIf { ROOM_ID_RE.matches(it) }
    }
}
