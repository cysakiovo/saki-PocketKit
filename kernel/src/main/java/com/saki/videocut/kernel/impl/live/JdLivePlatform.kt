// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonElement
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
import java.util.concurrent.ConcurrentHashMap

/**
 * 京东直播（JD Live）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/jdlive/jd_live_site.dart、
 * jd_live_api.dart、jd_live_link.dart @ 21a333f (AGPL-3.0)。
 *
 * - 房间页是 SPA：https://lives.jd.com/#/<liveId>；liveId 为 5–18 位数字。
 * - 详情：`https://api.m.jd.com/api?appid=h5-live&functionId=getImmediatePlayToM&t=<ms>&body={"liveId":"<id>"}`
 *   → `{code, subCode, data:{liveId, status, secret, h5VideoUrl, videoUrl}}`；
 *   status=1 直播、0 预告、2 下播、3 回放、10/11 暂停。
 * - 列表：`https://api.m.jd.com/api?appid=h5-live&functionId=liveListWithTabToM&v=<ms>&body={"tabId":1,"currentCount":"<n>","page":p,"timestamp":<ms>}`；
 *   第一页 currentCount=0，后续页必须带上一页响应的 currentCount，续页状态由本对象短期保存。
 * - 播放地址只认 `*.jdcloud.com` 的 https `/live/…m3u8|.flv`；HLS 与 FLV 同场时必须同流名。
 *   参考实现还要求 HLS 非空（只有 FLV 时按不可播放处理），这里保持一致。
 * - 参考实现会再拉一次 m3u8 做播放列表校验；这里没有做该二次校验（见报告）。
 *
 * 注意：当前环境访问 api.m.jd.com 返回 403（可能 IP/风控），端点行为未能在本机验证。
 */
object JdLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_JD

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val API_ORIGIN = "https://api.m.jd.com"
    private const val WEB_ORIGIN = "https://lives.jd.com"
    private const val PAGE_SIZE = 30
    private const val USER_AGENT =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"

    private val API_HEADERS = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "application/json, text/plain, */*",
        "Origin" to WEB_ORIGIN,
        "Referer" to "$WEB_ORIGIN/"
    )

    private val ID_RE = Regex("^[1-9][0-9]{4,17}$")
    private val ROUTE_RE = Regex("^/?([1-9][0-9]{4,17})(?:/(?:live|notice|closed|replay))?(?:\\?.*)?$")

    private data class JdDetail(
        val liveId: String,
        val live: Boolean,
        val hls: String?,
        val flv: String?
    )

    private data class JdInfo(
        val liveId: String,
        val authorId: String,
        val nick: String,
        val title: String,
        val avatar: String?,
        val cover: String?,
        val totalViews: Int?
    )

    private data class JdDirectoryResult(
        val rooms: List<JdInfo>,
        val nextCount: Int,
        val hasMore: Boolean
    )

    private class JdSequence(val timestamp: Long) {
        val counts: MutableMap<Int, Int> = HashMap<Int, Int>().apply { put(1, 0) }
    }

    /** 列表/搜索拿到的标题、封面等；详情接口本身不返回这些字段。 */
    private val known = ConcurrentHashMap<String, JdInfo>()
    private val sequences = ConcurrentHashMap<String, JdSequence>()

    override fun matches(url: String): Boolean = ExtractHttp.hostMatches(LiveHttp.asUrl(url), "lives.jd.com")

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val liveId = parseLiveId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toRoom(liveId, fetchDetail(liveId))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val liveId = parseLiveId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchDetail(liveId)
        val room = toRoom(liveId, detail)
        if (!detail.live) return LiveSession(room, emptyList(), LiveErrorCode.OFFLINE)
        if (detail.hls == null) return LiveSession(room, emptyList(), LiveErrorCode.EMPTY)
        val streams = streamsOf(liveId, detail, LiveQuality.ALL)
        return LiveSession(room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        if (room.isLiving) room.nativeQualities.map { LiveQuality(it.lowercase(), it) } else emptyList()

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val liveId = liveIdOf(room) ?: return emptyList()
        val detail = fetchDetail(liveId)
        return streamsOf(liveId, detail, quality)
    }

    private fun streamsOf(liveId: String, detail: JdDetail, quality: LiveQuality): List<LiveStream> {
        if (!detail.live) return emptyList()
        // 参考实现要求 HLS 存在；只有 FLV 时不认为可播放。
        val hls = detail.hls ?: return emptyList()
        val headers = mediaHeaders(liveId)
        val out = ArrayList<LiveStream>()
        if (quality.isAll || quality.id == "hls" || quality.label == "HLS") {
            out.add(LiveStream(url = hls, mimeType = LiveHttp.HLS_MIME, quality = "HLS", headers = headers))
        }
        val flv = detail.flv
        if (flv != null && (quality.isAll || quality.id == "flv" || quality.label == "FLV")) {
            out.add(LiveStream(url = flv, mimeType = LiveHttp.FLV_MIME, quality = "FLV", headers = headers))
        }
        return out
    }

    private fun toRoom(liveId: String, detail: JdDetail): LiveRoom {
        val info = known[liveId]
        val cover = info?.cover
        val playable = detail.live && detail.hls != null
        return LiveRoom(
            platform = key,
            roomId = liveId,
            title = info?.title?.trim()?.ifEmpty { null } ?: "京东直播",
            anchor = info?.nick.orEmpty(),
            sourceUrl = watchUrl(liveId),
            coverUrl = cover,
            avatarUrl = info?.avatar ?: cover,
            area = "京东直播",
            online = info?.totalViews?.toLong(),
            isLiving = detail.live,
            nativeQualities = if (playable) {
                buildList {
                    add("HLS")
                    if (detail.flv != null) add("FLV")
                }
            } else {
                emptyList()
            }
        )
    }

    private suspend fun fetchDetail(liveId: String): JdDetail {
        val body = "{\"liveId\":\"$liveId\"}"
        val url = "$API_ORIGIN/api?appid=h5-live&functionId=getImmediatePlayToM" +
            "&t=${System.currentTimeMillis()}&body=${encodeUrl(body)}"
        val root = LiveHttp.json(url, API_HEADERS)
        val data = responseData(root)
        if (data.fieldStr("liveId") != liveId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val live = intOf(data.get("status")) == 1
        val hls = mediaUri(data.fieldStr("h5VideoUrl"), ".m3u8")
        val flv = mediaUri(data.fieldStr("videoUrl"), ".flv")
        if (live && hls != null && flv != null && streamKey(hls) != streamKey(flv)) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        return JdDetail(liveId = liveId, live = live, hls = hls, flv = flv)
    }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val result = directoryPage("directory", page.coerceAtLeast(1))
        return LivePage(result.rooms.map { toCard(it) }, result.hasMore)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> = listOf(
        LiveAreaGroup(
            name = "京东直播",
            areas = listOf(
                LiveAreaItem(id = "featured", name = "推荐", group = "京东直播", parentId = "featured")
            )
        )
    )

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        if (area.id != "featured") return LivePage(emptyList(), false)
        return recommend(page, auth)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val raw = keyword.trim()
        val safePage = page.coerceAtLeast(1)
        if (raw.isEmpty() || safePage > 10000) return LivePage(emptyList(), false)

        val liveId = parseLiveId(raw)
        if (liveId != null) {
            if (safePage != 1) return LivePage(emptyList(), false)
            val detail = try {
                fetchDetail(liveId)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) return LivePage(emptyList(), false)
                throw e
            }
            return LivePage(listOf(cardFromDetail(liveId)), false)
        }

        // 参考实现没有独立的搜索接口：翻列表页再按 liveId / 主播 / 标题本地过滤。
        val query = raw.lowercase()
        val result = directoryPage("search:$query", safePage)
        val cards = result.rooms.asSequence()
            .filter { room ->
                room.liveId.contains(query) ||
                    room.authorId.contains(query) ||
                    room.nick.lowercase().contains(query) ||
                    room.title.lowercase().contains(query)
            }
            .take(PAGE_SIZE)
            .map { toCard(it) }
            .toList()
        return LivePage(cards, result.hasMore)
    }

    private suspend fun directoryPage(key: String, page: Int): JdDirectoryResult {
        if (page < 1) return JdDirectoryResult(emptyList(), 0, false)
        val sequence: JdSequence
        if (page == 1) {
            if (sequences.size > 64) sequences.clear()
            sequence = JdSequence(System.currentTimeMillis())
            sequences[key] = sequence
        } else {
            sequence = sequences[key] ?: return JdDirectoryResult(emptyList(), 0, false)
        }
        val count = sequence.counts[page] ?: return JdDirectoryResult(emptyList(), 0, false)
        val result = fetchDirectory(page, count, sequence.timestamp)
        synchronized(sequence) {
            if (result.hasMore) {
                sequence.counts[page + 1] = result.nextCount
            } else {
                sequence.counts.remove(page + 1)
            }
        }
        return result
    }

    private suspend fun fetchDirectory(page: Int, currentCount: Int, timestamp: Long): JdDirectoryResult {
        val body = "{\"tabId\":1,\"currentCount\":\"$currentCount\",\"page\":$page,\"timestamp\":$timestamp}"
        val url = "$API_ORIGIN/api?appid=h5-live&functionId=liveListWithTabToM" +
            "&v=${System.currentTimeMillis()}&body=${encodeUrl(body)}"
        val root = LiveHttp.json(url, API_HEADERS)
        val data = responseData(root)
        val list = data.fieldArr("list") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val seen = HashSet<String>()
        val rooms = ArrayList<JdInfo>()
        for (index in 0 until list.size()) {
            val card = list.objAt(index) ?: continue
            if (intOf(card.get("templateType")) != 1) continue
            val item = card.fieldObj("data") ?: continue
            val idText = item.fieldStr("id").trim()
            if (!ID_RE.matches(idText)) continue
            val liveId = item.fieldStr("liveId").trim().ifEmpty { idText }
            if (liveId != idText || !seen.add(liveId)) continue
            val title = item.fieldStr("title").trim().ifEmpty { "京东直播" }
            val nick = item.fieldStr("userName").trim().ifEmpty { "京东直播" }
            val avatar = image(item.fieldStr("userPic"))
            val cover = image(item.fieldStr("indexImage"))
            val views = intOf(item.get("pv"))?.takeIf { it >= 0 }
            val info = JdInfo(
                liveId = liveId,
                authorId = item.fieldStr("authorId").trim().takeIf { ID_RE.matches(it) }.orEmpty(),
                nick = nick,
                title = title,
                avatar = avatar,
                cover = cover,
                totalViews = views
            )
            rooms.add(info)
            remember(info)
        }
        val nextCount = intOf(data.get("currentCount"))?.takeIf { it >= 0 }
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return JdDirectoryResult(rooms = rooms, nextCount = nextCount, hasMore = rooms.size >= PAGE_SIZE)
    }

    private fun remember(info: JdInfo) {
        if (known.size > 500) known.clear()
        known[info.liveId] = info
    }

    private fun toCard(info: JdInfo): LiveCard = LiveCard(
        platform = key,
        roomId = info.liveId,
        title = info.title,
        anchor = info.nick,
        sourceUrl = watchUrl(info.liveId),
        coverUrl = info.cover,
        avatarUrl = info.avatar ?: info.cover,
        area = "京东直播",
        online = info.totalViews?.toLong()
    )

    private fun cardFromDetail(liveId: String): LiveCard {
        val info = known[liveId]
        val cover = info?.cover
        return LiveCard(
            platform = key,
            roomId = liveId,
            title = info?.title?.trim()?.ifEmpty { null } ?: "京东直播",
            anchor = info?.nick.orEmpty(),
            sourceUrl = watchUrl(liveId),
            coverUrl = cover,
            avatarUrl = info?.avatar ?: cover,
            area = "京东直播",
            online = info?.totalViews?.toLong()
        )
    }

    /* ------------------------------------------------------------ 解析工具 */

    private fun responseData(root: JsonObject): JsonObject {
        if (root.fieldStr("code") != "0") throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (root.fieldStr("subCode") != "0") throw LiveException(LiveErrorCode.ROOM_MISSING)
        return root.fieldObj("data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
    }

    private fun liveIdOf(room: LiveRoom): String? {
        val roomId = room.roomId.trim()
        if (ID_RE.matches(roomId)) return roomId
        return parseLiveId(room.sourceUrl)
    }

    /**
     * liveId 或 `https://lives.jd.com/#/<liveId>[/live|/notice|/closed|/replay]`。
     * 参考实现只认 lives.jd.com 的 URL，这里也只看 host；域名不符返回 null。
     */
    fun parseLiveId(raw: String): String? {
        val text = raw.trim()
        if (ID_RE.matches(text)) return text
        val candidate = if (text.contains("://")) text else LiveHttp.asUrl(text)
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.host?.lowercase() != "lives.jd.com") return null
        if (uri.port != -1 && uri.port != 80 && uri.port != 443) return null
        val fragment = uri.fragment ?: return null
        return ROUTE_RE.matchEntire(fragment)?.groupValues?.get(1)
    }

    fun watchUrl(liveId: String): String = "$WEB_ORIGIN/#/$liveId"

    private fun mediaHeaders(liveId: String): Map<String, String> = mapOf(
        "User-Agent" to USER_AGENT,
        "Origin" to WEB_ORIGIN,
        "Referer" to watchUrl(liveId)
    )

    /** 只认 `*.jdcloud.com` 的 https `/live/…m3u8|.flv`。 */
    private fun mediaUri(raw: String, extension: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 8192) return null
        if (Regex("[\\s\\x00-\\x1f]").containsMatchIn(text)) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "jdcloud.com" && !host.endsWith(".jdcloud.com")) return null
        if (uri.port != -1 && uri.port != 443) return null
        val path = uri.path.orEmpty()
        if (!path.startsWith("/live/")) return null
        if (!path.lowercase().endsWith(extension)) return null
        return text
    }

    private fun streamKey(raw: String): String {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return ""
        val name = uri.path.orEmpty().substringAfterLast('/')
        return name.replace(Regex("\\.(?:m3u8|flv)$", RegexOption.IGNORE_CASE), "")
    }

    private fun image(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "360buyimg.com" && !host.endsWith(".360buyimg.com")) return null
        return text
    }

    private fun intOf(element: JsonElement?): Int? {
        if (element == null || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isNumber) return runCatching { primitive.asInt }.getOrNull()
        if (primitive.isString) return primitive.asString.trim().toIntOrNull()
        return null
    }
}
