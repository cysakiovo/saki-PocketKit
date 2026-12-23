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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI

/**
 * 映客直播平台。
 *
 * Ported/adapted from pure_live lib/shared/platforms/inke/inke_site.dart、
 * lib/shared/platforms/inke/inke_api.dart @ 21a333f (AGPL-3.0)。
 *
 * 匿名官网接口（https://webapi.busi.inke.cn/web/）：
 * - `Live_top_pc` / `Live_hot_pc` / `Live_channel_pc`：有限精选页，不是全站直播索引；
 *   每行带 uid、live_id、nick、portrait、stream_addr。
 * - `live_share_pc?uid=<uid>`：房间信息；error_code=1099999920 表示当前没有直播。
 * - 播放地址不单独提供，只能回到上面三个精选页按 uid + live_id 找到对应行，取 stream_addr；
 *   签名 query 原样保留，不合成 HLS、不改写地址。
 *
 * 房间身份是主播 UID（不是 broadcast id）；开播后 broadcast id 与播放地址都需重新获取。
 */
object InkeLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_INKE

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://www.inke.cn"
    private const val API_ORIGIN = "https://webapi.busi.inke.cn/web/"
    private const val PATH_TOP = "Live_top_pc"
    private const val PATH_HOT = "Live_hot_pc"
    private const val PATH_CHANNEL = "Live_channel_pc"
    private const val PATH_SHARE = "live_share_pc"
    private const val NO_BROADCAST = 1099999920
    private const val PAGE_SIZE = 30
    private const val FLV_HOST = "live-pull-ws.ikstatic.cn"

    /** 参考实现里 API 与播放共用这份头：Referer、Origin、UA 都要带。 */
    private val HEADERS = mapOf(
        "Referer" to "$ORIGIN/",
        "Origin" to ORIGIN,
        "User-Agent" to "Mozilla/5.0"
    )

    private val UID_RE = Regex("^[1-9][0-9]{0,17}$")
    private val TAB_KEY_RE = Regex("^[a-zA-Z0-9]{1,64}$")
    private val ROOM_HOSTS = setOf("inke.cn", "www.inke.cn", "inke.com", "www.inke.com")

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "inke.cn", "inke.com")

    /* ------------------------------------------------------------ 房间 / 线路 */

    private data class InkeDetail(
        val uid: String,
        val broadcastId: String,
        val title: String,
        val anchor: String,
        val cover: String?,
        val avatar: String?,
        val live: Boolean
    )

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val uid = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toRoom(loadDetail(uid) ?: offlineDetail(uid))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val uid = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = loadDetail(uid)
        if (detail == null) {
            return LiveSession(toRoom(offlineDetail(uid)), emptyList(), LiveErrorCode.OFFLINE)
        }
        val room = toRoom(detail)
        if (!detail.live) {
            return LiveSession(room, emptyList(), LiveErrorCode.OFFLINE)
        }
        val streams = try {
            mediaStreams(uid, detail.broadcastId)
        } catch (e: LiveException) {
            return LiveSession(room, emptyList(), e.code)
        }
        return LiveSession(room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        if (room.isLiving) room.nativeQualities.map { LiveQuality(it.lowercase(), it) } else emptyList()

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!quality.isAll && quality.id != "flv" && quality.label != "FLV") return emptyList()
        val uid = roomIdFromUrl(room.sourceUrl) ?: roomIdFromUrl(room.roomId) ?: return emptyList()
        val detail = loadDetail(uid) ?: return emptyList()
        if (!detail.live) return emptyList()
        return mediaStreams(uid, detail.broadcastId)
    }

    /** live_share_pc：返回 null 表示当前没有直播（error_code=1099999920）。 */
    private suspend fun loadDetail(uid: String): InkeDetail? {
        val data = apiData(PATH_SHARE, "?uid=$uid", allowNoBroadcast = true) ?: return null
        if (data.fieldStr("live_uid") != uid) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val media = data.fieldObj("media_info")
        val live = isLiveStatus(data)
        val nick = media?.fieldStr("nick").orEmpty().trim()
        if (live) {
            if (media?.fieldStr("inke_id") != uid) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            if (nick.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val broadcastId = data.fieldStr("liveid").trim()
        if (live && !UID_RE.matches(broadcastId)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return InkeDetail(
            uid = uid,
            broadcastId = if (live) broadcastId else "",
            title = data.fieldStr("live_name").trim().ifEmpty { nick }.ifEmpty { uid },
            anchor = nick,
            cover = picture(data.fieldStr("portrait")),
            avatar = picture(media?.fieldStr("portrait").orEmpty()),
            live = live
        )
    }

    private fun offlineDetail(uid: String): InkeDetail =
        InkeDetail(uid = uid, broadcastId = "", title = uid, anchor = "", cover = null, avatar = null, live = false)

    private fun toRoom(detail: InkeDetail): LiveRoom = LiveRoom(
        platform = key,
        roomId = detail.uid,
        title = detail.title.ifBlank { detail.uid },
        anchor = detail.anchor,
        sourceUrl = if (detail.live) roomUrl(detail.uid, detail.broadcastId) else roomUrl(detail.uid),
        coverUrl = detail.cover,
        avatarUrl = detail.avatar,
        isLiving = detail.live,
        nativeQualities = if (detail.live) listOf("FLV") else emptyList()
    )

    /** 在三个精选页里按 uid + live_id 找 stream_addr；找不到不猜地址。 */
    private suspend fun mediaUrls(uid: String, broadcastId: String): List<String> {
        val urls = LinkedHashSet<String>()
        for (path in listOf(PATH_TOP, PATH_HOT, PATH_CHANNEL)) {
            val data = apiData(path) ?: continue
            val groups: List<JsonArray> = when (path) {
                PATH_TOP -> listOfNotNull(data.fieldArr("list"))
                PATH_HOT -> {
                    val list = data.fieldObj("list") ?: continue
                    list.entrySet().mapNotNull { entry ->
                        if (entry.value.isJsonArray) entry.value.asJsonArray else null
                    }
                }
                else -> {
                    val list = data.fieldArr("list") ?: continue
                    (0 until list.size()).mapNotNull { index -> list.objAt(index)?.fieldArr("list") }
                }
            }
            for (rows in groups) {
                for (index in 0 until rows.size()) {
                    val row = rows.objAt(index) ?: continue
                    if (row.fieldStr("uid") != uid || row.fieldStr("live_id") != broadcastId) continue
                    val url = plainFlv(row.fieldStr("stream_addr"), broadcastId) ?: continue
                    urls.add(url)
                }
            }
            if (urls.isNotEmpty()) break
        }
        if (urls.isEmpty()) throw LiveException(LiveErrorCode.EMPTY)
        return urls.toList()
    }

    private suspend fun mediaStreams(uid: String, broadcastId: String): List<LiveStream> =
        mediaUrls(uid, broadcastId).map { url ->
            LiveStream(url = url, mimeType = LiveHttp.FLV_MIME, quality = "FLV", headers = HEADERS)
        }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        // 官网精选只有一页，不能自己编 offset 翻页。
        if (page.coerceAtLeast(1) > 1) return LivePage(emptyList(), false)
        val data = apiData(PATH_TOP) ?: return LivePage(emptyList(), false)
        return LivePage(rowsToCards(data.fieldArr("list")), false)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val data = apiData(PATH_CHANNEL) ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val groups = data.fieldArr("list") ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val seen = HashSet<String>()
        val areas = ArrayList<LiveAreaItem>()
        for (index in 0 until groups.size()) {
            val group = groups.objAt(index) ?: continue
            val tabKey = group.fieldStr("tab_key").trim()
            val name = group.fieldStr("channel_name").trim()
            if (!TAB_KEY_RE.matches(tabKey) || name.isEmpty() || !seen.add(tabKey)) continue
            if (group.fieldArr("list") == null) continue
            areas.add(LiveAreaItem(id = tabKey, name = name, group = "映客官网精选", parentId = tabKey))
        }
        if (areas.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return listOf(LiveAreaGroup(name = "映客官网精选", areas = areas))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        if (page.coerceAtLeast(1) > 1) return LivePage(emptyList(), false)
        val data = apiData(PATH_CHANNEL) ?: return LivePage(emptyList(), false)
        val groups = data.fieldArr("list") ?: return LivePage(emptyList(), false)
        for (index in 0 until groups.size()) {
            val group = groups.objAt(index) ?: continue
            if (group.fieldStr("tab_key") != area.id) continue
            return LivePage(rowsToCards(group.fieldArr("list")), false)
        }
        return LivePage(emptyList(), false)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val input = keyword.trim()
        if (input.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        if (safePage > 10000) return LivePage(emptyList(), false)

        // 直接输入 UID / 房间链接时按 UID 查详情；其它带协议头的输入不当昵称搜。
        val uid = roomIdFromUrl(input)
        if (uid != null) {
            if (safePage > 1) return LivePage(emptyList(), false)
            val detail = loadDetail(uid) ?: return LivePage(emptyList(), false)
            return LivePage(listOf(cardFromDetail(uid, detail)), false)
        }
        if (input.contains("://")) return LivePage(emptyList(), false)

        // 官网没有昵称搜索接口：只在两个有限的公开精选里本地过滤。
        val query = input.lowercase()
        val matches = LinkedHashMap<String, LiveCard>()
        addSearchRows(matches, apiData(PATH_TOP)?.fieldArr("list"), query)
        apiData(PATH_CHANNEL)?.fieldArr("list")?.let { groups ->
            for (index in 0 until groups.size()) {
                addSearchRows(matches, groups.objAt(index)?.fieldArr("list"), query)
            }
        }
        val all = matches.values.toList()
        val start = (safePage - 1) * PAGE_SIZE
        if (start >= all.size) return LivePage(emptyList(), false)
        val end = (start + PAGE_SIZE).coerceAtMost(all.size)
        return LivePage(all.subList(start, end), end < all.size)
    }

    /* ------------------------------------------------------------ 解析 */

    private suspend fun apiData(
        path: String,
        query: String = "",
        allowNoBroadcast: Boolean = false
    ): JsonObject? {
        val root = LiveHttp.json(API_ORIGIN + path + query, HEADERS)
        val code = root.fieldInt("error_code", -1)
        if (code == NO_BROADCAST && allowNoBroadcast) return null
        if (code != 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED, code)
        return root.fieldObj("data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
    }

    private fun rowsToCards(rows: JsonArray?): List<LiveCard> {
        val array = rows ?: return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<LiveCard>()
        for (index in 0 until array.size()) {
            val row = array.objAt(index) ?: continue
            val card = rowToCard(row) ?: continue
            if (seen.add(card.roomId)) out.add(card)
        }
        return out
    }

    private fun addSearchRows(target: MutableMap<String, LiveCard>, rows: JsonArray?, query: String) {
        val array = rows ?: return
        for (index in 0 until array.size()) {
            val row = array.objAt(index) ?: continue
            val nick = row.fieldStr("nick").trim()
            if (nick.isEmpty() || !nick.lowercase().contains(query)) continue
            val card = rowToCard(row) ?: continue
            target.putIfAbsent(card.roomId, card)
        }
    }

    private fun rowToCard(row: JsonObject): LiveCard? {
        val uid = row.fieldStr("uid").trim()
        val liveId = row.fieldStr("live_id").trim()
        val nick = row.fieldStr("nick").trim()
        if (!UID_RE.matches(uid) || !UID_RE.matches(liveId) || nick.isEmpty()) return null
        val picture = picture(row.fieldStr("portrait"))
        return LiveCard(
            platform = key,
            roomId = uid,
            title = nick,
            anchor = nick,
            sourceUrl = roomUrl(uid, liveId),
            coverUrl = picture,
            avatarUrl = picture
        )
    }

    private fun cardFromDetail(uid: String, detail: InkeDetail): LiveCard = LiveCard(
        platform = key,
        roomId = uid,
        title = if (detail.live) detail.title else uid,
        anchor = detail.anchor,
        sourceUrl = if (detail.live) roomUrl(uid, detail.broadcastId) else roomUrl(uid),
        coverUrl = detail.cover,
        avatarUrl = detail.avatar
    )

    private fun isLiveStatus(data: JsonObject): Boolean {
        val element = data.get("status") ?: return false
        if (!element.isJsonPrimitive) return false
        val text = runCatching { element.asString }.getOrNull()?.trim() ?: return false
        return text == "1" || text.equals("true", ignoreCase = true)
    }

    /** 参考实现只保留 host 为 live-pull-ws.ikstatic.cn、路径为 /live/<broadcastId>_t.flv 的签名 FLV。 */
    private fun plainFlv(raw: String, broadcastId: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "https" && uri.scheme != "http") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != 443 && uri.port != 80) return null
        if (!uri.host.equals(FLV_HOST, ignoreCase = true)) return null
        if (!uri.fragment.isNullOrEmpty()) return null
        if (uri.path != "/live/${broadcastId}_t.flv") return null
        return text
    }

    private fun picture(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "http" && uri.scheme != "https") return null
        if (uri.host.isNullOrEmpty() || !uri.userInfo.isNullOrEmpty()) return null
        return text
    }

    /* ------------------------------------------------------------ URL / 纯函数 */

    fun roomUrl(uid: String, broadcastId: String = ""): String =
        if (broadcastId.isBlank()) {
            "$ORIGIN/liveroom/index.html?uid=$uid"
        } else {
            "$ORIGIN/liveroom/index.html?uid=$uid&id=$broadcastId"
        }

    /**
     * 房间身份只认主播 UID：裸 UID 或 https://www.inke.cn/liveroom/index.html?uid=<uid>。
     * 参考实现要求路径、host、无 userInfo 与标准端口；其它输入一律当无效。
     */
    fun roomIdFromUrl(url: String): String? {
        val raw = url.trim()
        if (UID_RE.matches(raw)) return raw
        val uri = runCatching { URI(LiveHttp.asUrl(raw)) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val defaultPort = when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> return null
        }
        val host = uri.host?.lowercase() ?: return null
        if (host !in ROOM_HOSTS) return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != defaultPort) return null
        if (uri.path != "/liveroom/index.html") return null
        val uid = ExtractHttp.queryParam(uri.toString(), "uid")?.trim() ?: return null
        if (!UID_RE.matches(uid)) return null
        return uid
    }
}
