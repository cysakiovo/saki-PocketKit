// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonArray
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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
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
 * 百度直播。
 *
 * Ported/adapted from pure_live lib/shared/platforms/baidulive/baidu_live_site.dart、
 * baidu_live_api.dart、baidu_live_link.dart @ 21a333f (AGPL-3.0)。
 *
 * - 房间页：`https://live.baidu.com/m/room/<roomId>`；也支持官网分享链接里的 `room_id`。
 * - 详情：`https://mbd.baidu.com/searchbox?cmd=371&action=star&service=bdbox&osname=pc&data=...`
 *   → `data["371"]` 里取 host/video/status/error_code 等。
 * - 列表：POST `https://tiebac.baidu.com/livefeed/feed`（表单参数 + md5(排序参数&secret) 签名）；
 *   第一页 currentCount 为空、refresh_index=1，续页必须带上一页的 session_id / refresh_index。
 * - 直播状态：status=0 直播、-1/1 预告、2/20 下播、3 回放；列表里的 live_status：1 直播、0 预告、2 下播、3 回放。
 * - 播放地址：`hls-live.bdstatic.com`、`*.liveshow.bdstatic.com`（https）、`flv-live.bdstatic.com`（参考实现强制降到
 *   http，因该域名证书不匹配）；路径必须含 roomId 且以 .m3u8/.flv 结尾。
 *
 * 匿名可用，无登录参数。
 */
object BaiduLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_BAIDU

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val WEB_ORIGIN = "https://live.baidu.com"
    private const val DETAIL_ORIGIN = "https://mbd.baidu.com"
    private const val DIRECTORY_ORIGIN = "https://tiebac.baidu.com"
    private const val FEED_PATH = "/livefeed/feed"
    private const val FEED_SECRET = "CtmXzYPtdE58nCCcvqM0ectyqW3N5rfY"
    private const val DIRECTORY_ITEM_HINT = 10
    private const val STATE_LIVE = 0
    private const val STATE_PREVIEW = 1
    private const val STATE_OFFLINE = 2
    private const val STATE_REPLAY = 3
    private const val STATE_UNKNOWN = -1
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    private val API_HEADERS = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "application/json, text/plain, */*",
        "Origin" to WEB_ORIGIN,
        "Referer" to "$WEB_ORIGIN/"
    )

    private val FORM_MEDIA = "application/x-www-form-urlencoded".toMediaType()
    private val ROOM_ID_RE = Regex("^[1-9][0-9]{5,19}$")
    private val TAB_RE = Regex("^[a-z][a-z0-9_]{0,31}$")
    private val TOKEN_RE = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val MEDIA_ID_RE = Regex("(?:^|_)([0-9]{1,20})(?:[-./]|$)")

    private data class BaiduCategory(val id: String, val name: String, val channelId: Int)

    private data class BaiduVariant(
        val id: String,
        val protocol: String,
        val resolution: Int,
        val codec: String,
        val urls: List<String>
    )

    private data class BaiduRoom(
        val roomId: String,
        val userId: String,
        val nick: String,
        val title: String,
        val avatar: String?,
        val cover: String?,
        val category: String,
        val currentViewers: Int?,
        val followers: Int?,
        val state: Int,
        val variants: List<BaiduVariant>,
        val blocked: Boolean,
        val paid: Boolean
    )

    private data class BaiduPage(
        val rooms: List<BaiduRoom>,
        val categories: List<BaiduCategory>,
        val sessionId: String,
        val refreshIndex: Int,
        val hasMore: Boolean
    )

    private data class BaiduDirectoryResult(val rooms: List<BaiduRoom>, val hasMore: Boolean)

    private class BaiduSequence {
        var sessionId: String = ""
        var refreshIndex: Int = 0
        var nextPage: Int = 1
        val seen: MutableSet<String> = HashSet()
    }

    private val fallbackCategories = listOf(
        BaiduCategory("rec", "推荐", 570),
        BaiduCategory("shopping", "购物", 574),
        BaiduCategory("finance", "财经", 611),
        BaiduCategory("health", "健康", 612),
        BaiduCategory("education", "教育", 613),
        BaiduCategory("news", "新闻", 575),
        BaiduCategory("leisure", "休闲", 616)
    )

    @Volatile
    private var categories: List<BaiduCategory> = fallbackCategories

    private val sequences = ConcurrentHashMap<String, BaiduSequence>()

    /** 列表页的匿名设备号；格式与参考实现一致，只用于请求参数。 */
    private val directoryDeviceId: String =
        "pc-" + System.currentTimeMillis().toString(36) + "purelivedev"

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "live.baidu.com")

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val roomId = parseRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toRoom(fetchDetail(roomId))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val roomId = parseRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchDetail(roomId)
        val room = toRoom(detail)
        val note = when {
            detail.state != STATE_LIVE -> LiveErrorCode.OFFLINE
            detail.paid -> LiveErrorCode.DRM
            detail.blocked || detail.variants.isEmpty() -> LiveErrorCode.EMPTY
            else -> null
        }
        if (note != null) return LiveSession(room, emptyList(), note)
        return LiveSession(room, streamsOf(detail, LiveQuality.ALL), null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val roomId = parseRoomId(room.roomId) ?: parseRoomId(room.sourceUrl) ?: return emptyList()
        val detail = fetchDetail(roomId)
        if (!playable(detail)) return emptyList()
        return detail.variants.map { LiveQuality(id = it.id, label = qualityLabel(it)) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = parseRoomId(room.roomId) ?: parseRoomId(room.sourceUrl) ?: return emptyList()
        val detail = fetchDetail(roomId)
        if (!playable(detail)) return emptyList()
        return streamsOf(detail, quality)
    }

    private fun playable(room: BaiduRoom): Boolean =
        room.state == STATE_LIVE && !room.paid && !room.blocked && room.variants.isNotEmpty()

    private fun streamsOf(room: BaiduRoom, quality: LiveQuality): List<LiveStream> {
        if (!playable(room)) return emptyList()
        val headers = mediaHeaders(room.roomId)
        val seen = HashSet<String>()
        val out = ArrayList<LiveStream>()
        for (variant in room.variants) {
            val label = qualityLabel(variant)
            if (!quality.isAll && quality.id != variant.id && quality.label != label) continue
            val mime = if (variant.protocol == "hls") LiveHttp.HLS_MIME else LiveHttp.FLV_MIME
            for (url in variant.urls) {
                if (!seen.add(url)) continue
                out.add(LiveStream(url = url, mimeType = mime, quality = label, headers = headers))
            }
        }
        return out
    }

    private fun toRoom(room: BaiduRoom): LiveRoom {
        val canPlay = playable(room)
        return LiveRoom(
            platform = key,
            roomId = room.roomId,
            title = room.title,
            anchor = room.nick,
            sourceUrl = watchUrl(room.roomId),
            coverUrl = room.cover,
            avatarUrl = room.avatar ?: room.cover,
            area = room.category.ifBlank { "百度直播" },
            online = if (room.state == STATE_LIVE) room.currentViewers?.toLong() else null,
            isLiving = room.state == STATE_LIVE,
            nativeQualities = if (canPlay) room.variants.map { qualityLabel(it) } else emptyList()
        )
    }

    private fun qualityLabel(variant: BaiduVariant): String {
        val protocol = variant.protocol.uppercase()
        val codec = variant.codec.uppercase()
        return if (variant.resolution > 0) {
            "$protocol ${variant.resolution}P $codec"
        } else {
            "$protocol $codec"
        }
    }

    /**
     * 详情：`/searchbox?cmd=371...`。`data["371"]` 的 error_code 为 0 才正常；
     * 1/4 视为房间不存在，其余按接口变化处理。
     */
    private suspend fun fetchDetail(roomId: String): BaiduRoom {
        val deviceId = "pc-" + System.currentTimeMillis().toString(36) + "baidulive"
        val shareTaskInfo = JsonObject().apply { addProperty("room_id", roomId) }
        val schemeParams = JsonObject().apply {
            addProperty("src_pre", "pc")
            addProperty("src_suf", "other")
            addProperty("bd_vid", "")
            addProperty("share_uid", "")
            addProperty("share_cuk", "")
            addProperty("share_ecid", "")
            addProperty("zb_tag", "")
            addProperty("shareTaskInfo", shareTaskInfo.toString())
            addProperty("share_from", "")
            addProperty("ext_params", "")
            addProperty("nid", "")
        }
        val payload = JsonObject().apply {
            add(
                "data",
                JsonObject().apply {
                    addProperty("room_id", roomId)
                    addProperty("device_id", deviceId)
                    addProperty("source_type", 0)
                }
            )
            addProperty("replay_slice", 0)
            addProperty("nid", "")
            add("schemeParams", schemeParams)
        }
        val url = "$DETAIL_ORIGIN/searchbox?cmd=371&action=star&service=bdbox&osname=pc" +
            "&data=${encodeUrl(payload.toString())}&ua=360_740_ANDROID_0&bd_vid=&uid=$deviceId" +
            "&_=${System.currentTimeMillis()}"
        val root = LiveHttp.json(url, API_HEADERS)
        if (intOf(root.get("errno")) != 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val command = data.fieldObj("371") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (command.size() == 0) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val error = intOf(command.get("error_code"))
        if (error != 0) {
            throw if (error == 1 || error == 4) {
                LiveException(LiveErrorCode.ROOM_MISSING, error ?: -1)
            } else {
                LiveException(LiveErrorCode.PLATFORM_CHANGED, error ?: -1)
            }
        }
        val shareUrl = command.fieldStr("share_url").trim()
        if (shareUrl.isNotEmpty()) {
            val sharedId = parseRoomId(shareUrl)
            if (sharedId != null && sharedId != roomId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val host = command.fieldObj("host") ?: JsonObject()
        val video = command.fieldObj("video") ?: JsonObject()
        if (host.size() == 0 && video.size() == 0) throw LiveException(LiveErrorCode.ROOM_MISSING)

        val state = detailState(intOf(command.get("status")))
        val nick = host.fieldStr("nick_name").trim().ifEmpty { host.fieldStr("name").trim() }
            .ifEmpty { "百度直播" }
        val title = video.fieldStr("title").trim().ifEmpty { nick }
        val cover = video.fieldObj("cover")
        val variants = if (state == STATE_LIVE) detailVariants(video, roomId) else emptyList()
        val forbidden = (intOf(command.get("is_forbidden_url")) ?: 0) > 0
        val banned = (intOf(command.get("ban_status")) ?: 0) > 0
        val paid = (intOf(command.get("has_pay_service")) ?: 0) > 0
        val blocked = forbidden || banned || ((state == STATE_LIVE || state == STATE_REPLAY) && variants.isEmpty())
        val viewers = if (state == STATE_LIVE) {
            intOf(command.get("online_users"))?.takeIf { it >= 0 }
        } else {
            null
        }
        return BaiduRoom(
            roomId = roomId,
            userId = host.fieldStr("uk").trim(),
            nick = nick,
            title = title,
            avatar = image(host.fieldObj("image")?.fieldStr("image_33").orEmpty()),
            cover = firstImage(cover, listOf("cover_100", "vertical_cover")),
            category = command.fieldStr("category").trim(),
            currentViewers = viewers,
            followers = (intOf(command.get("real_fans_num")) ?: intOf(host.get("fans")))?.takeIf { it >= 0 },
            state = state,
            variants = variants,
            blocked = blocked,
            paid = paid
        )
    }

    private fun detailState(status: Int?): Int = when (status) {
        0 -> STATE_LIVE
        -1, 1 -> STATE_PREVIEW
        2, 20 -> STATE_OFFLINE
        3 -> STATE_REPLAY
        else -> STATE_UNKNOWN
    }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val category = categories.firstOrNull() ?: fallbackCategories.first()
        val result = directory(category, page.coerceAtLeast(1))
        return LivePage(result.rooms.map { toCard(it) }, result.hasMore)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val areas = categories.map { LiveAreaItem(id = it.id, name = it.name, group = "百度直播", parentId = it.id) }
        return listOf(LiveAreaGroup(name = "百度直播", areas = areas))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val category = categories.firstOrNull { it.id == area.id } ?: return LivePage(emptyList(), false)
        val result = directory(category, page.coerceAtLeast(1))
        return LivePage(result.rooms.map { toCard(it) }, result.hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        // 参考实现只支持按 roomId / 分享链接定位房间，没有关键词搜索接口。
        val roomId = parseRoomId(keyword.trim()) ?: return LivePage(emptyList(), false)
        if (page.coerceAtLeast(1) != 1) return LivePage(emptyList(), false)
        val detail = try {
            fetchDetail(roomId)
        } catch (e: LiveException) {
            if (e.code == LiveErrorCode.ROOM_MISSING) return LivePage(emptyList(), false)
            throw e
        }
        return LivePage(listOf(cardFromDetail(detail)), false)
    }

    private fun toCard(room: BaiduRoom): LiveCard = LiveCard(
        platform = key,
        roomId = room.roomId,
        title = room.title,
        anchor = room.nick,
        sourceUrl = watchUrl(room.roomId),
        coverUrl = room.cover,
        avatarUrl = room.avatar ?: room.cover,
        area = room.category.ifBlank { "百度直播" },
        online = if (room.state == STATE_LIVE) room.currentViewers?.toLong() else null
    )

    private fun cardFromDetail(room: BaiduRoom): LiveCard = toCard(room)

    /**
     * 分页：参考实现把 session_id / refresh_index 保存在进程内，page 1 重置；
     * 非首页必须正好等于期望的 nextPage，否则返回空页。
     */
    private suspend fun directory(category: BaiduCategory, page: Int): BaiduDirectoryResult {
        if (page < 1) return BaiduDirectoryResult(emptyList(), false)
        val sequence: BaiduSequence
        if (page == 1) {
            if (sequences.size > 64) sequences.clear()
            sequence = BaiduSequence()
            sequences[category.id] = sequence
        } else {
            sequence = sequences[category.id] ?: return BaiduDirectoryResult(emptyList(), false)
            if (page != sequence.nextPage) return BaiduDirectoryResult(emptyList(), false)
        }
        val previousRefreshIndex = sequence.refreshIndex
        val refreshIndex = if (page == 1) 1 else sequence.refreshIndex + 1
        val result = fetchDirectory(page, category, sequence.sessionId, refreshIndex)
        if (result.categories.isNotEmpty()) categories = result.categories
        val fresh = ArrayList<BaiduRoom>()
        for (room in result.rooms) {
            if (sequence.seen.add(room.roomId)) fresh.add(room)
        }
        val advanced = page == 1 || result.refreshIndex > previousRefreshIndex
        val hasMore = result.hasMore && fresh.isNotEmpty() && advanced
        sequence.sessionId = result.sessionId
        sequence.refreshIndex = result.refreshIndex
        sequence.nextPage = if (hasMore) page + 1 else page
        return BaiduDirectoryResult(fresh, hasMore)
    }

    private suspend fun fetchDirectory(
        page: Int,
        category: BaiduCategory,
        sessionId: String,
        refreshIndex: Int
    ): BaiduPage {
        if (!TAB_RE.matches(category.id) || category.channelId < 1 || category.channelId > 100000) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        if (page > 1 && sessionId.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (sessionId.length > 128) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val first = page == 1
        val form = LinkedHashMap<String, String>()
        form["appname"] = "pclive"
        form["sid"] = ""
        form["ua"] = "320_480_pc_1.0_0"
        form["uid"] = directoryDeviceId
        form["timestamp"] = (System.currentTimeMillis() / 1000).toString()
        form["source"] = "pclive"
        form["resource"] = if (first) "banner,tab,feed" else "feed"
        form["scene"] = "pc_channel"
        form["session_id"] = if (first) "" else sessionId
        form["refresh_type"] = if (first) "0" else "1"
        form["refresh_index"] = refreshIndex.toString()
        form["tab"] = category.id
        form["channel_id"] = category.channelId.toString()
        form["sign"] = signFeedParameters(form)
        val text = postForm("$DIRECTORY_ORIGIN$FEED_PATH", form, API_HEADERS)
        return parseDirectoryJson(parseJson(text))
    }

    private fun parseDirectoryJson(root: JsonObject): BaiduPage {
        if (intOf(root.get("errno")) != 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val feed = data.fieldObj("feed") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (intOf(feed.get("inner_errno")) != 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val items = feed.fieldArr("items") ?: JsonArray()
        val seen = HashSet<String>()
        val rooms = ArrayList<BaiduRoom>()
        for (index in 0 until items.size()) {
            val item = items.objAt(index) ?: continue
            val room = directoryCard(item) ?: continue
            if (seen.add(room.roomId)) rooms.add(room)
        }
        val sessionId = feed.fieldStr("session_id").trim()
        val refreshIndex = intOf(feed.get("refresh_index"))?.takeIf { it >= 0 }
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (sessionId.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return BaiduPage(
            rooms = rooms,
            categories = parseCategories(data.fieldObj("tab")),
            sessionId = sessionId,
            refreshIndex = refreshIndex,
            hasMore = items.size() >= DIRECTORY_ITEM_HINT
        )
    }

    private fun parseCategories(tab: JsonObject?): List<BaiduCategory> {
        if (tab == null || tab.size() == 0) return emptyList()
        if (intOf(tab.get("inner_errno")) != 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val items = tab.fieldArr("items") ?: return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<BaiduCategory>()
        for (index in 0 until items.size()) {
            val item = items.objAt(index) ?: continue
            val id = item.fieldStr("type").trim().lowercase()
            val name = item.fieldStr("name").trim()
            val channelId = intOf(item.get("channel_id"))?.takeIf { it > 0 } ?: continue
            if (!TAB_RE.matches(id) || name.isEmpty() || !seen.add(id)) continue
            out.add(BaiduCategory(id = id, name = name, channelId = channelId))
        }
        return out
    }

    private fun directoryCard(item: JsonObject): BaiduRoom? {
        val roomId = parseRoomId(item.fieldStr("room_id")) ?: return null
        val host = item.fieldObj("host") ?: JsonObject()
        val state = directoryState(intOf(item.get("live_status")))
        val nick = host.fieldStr("name").trim().ifEmpty { "百度直播" }
        val title = item.fieldStr("title").trim().ifEmpty { nick }
        val category = item.fieldStr("live_tag").trim().ifEmpty {
            item.fieldObj("left_label")?.fieldStr("text").orEmpty().trim()
        }
        val viewers = if (state == STATE_LIVE) intOf(item.get("audience_count"))?.takeIf { it >= 0 } else null
        return BaiduRoom(
            roomId = roomId,
            userId = host.fieldStr("uk").trim(),
            nick = nick,
            title = title,
            avatar = image(host.fieldStr("avatar")),
            cover = image(item.fieldStr("cover")),
            category = category,
            currentViewers = viewers,
            followers = null,
            state = state,
            variants = emptyList(),
            blocked = false,
            paid = false
        )
    }

    private fun directoryState(liveStatus: Int?): Int = when (liveStatus) {
        1 -> STATE_LIVE
        0 -> STATE_PREVIEW
        2 -> STATE_OFFLINE
        3 -> STATE_REPLAY
        else -> STATE_UNKNOWN
    }

    /* ------------------------------------------------------------ 媒体地址 */

    private fun detailVariants(video: JsonObject, roomId: String): List<BaiduVariant> {
        val groups = LinkedHashMap<String, MutableVariant>()
        fun add(raw: String, protocol: String, resolution: Int, codec: String) {
            val url = validateMediaUri(raw, roomId, protocol) ?: return
            val id = "$protocol:$resolution:$codec"
            val bucket = groups.getOrPut(id) { MutableVariant(id, protocol, resolution, codec) }
            if (url !in bucket.urls) bucket.urls.add(url)
        }

        val clarity = video.fieldArr("url_clarity_list")
        if (clarity != null) {
            for (index in 0 until clarity.size()) {
                val item = clarity.objAt(index) ?: continue
                val resolution = intOf(item.get("resolution"))?.takeIf { it > 0 } ?: 0
                val urls = item.fieldObj("urls") ?: continue
                add(urls.fieldStr("avc_flv"), "flv", resolution, "avc")
                add(urls.fieldStr("flv"), "flv", resolution, "avc")
                add(urls.fieldStr("hls"), "hls", resolution, "avc")
                add(urls.fieldStr("hevc_flv"), "flv", resolution, "hevc")
            }
        }

        val urlList = video.fieldArr("url_list")
        if (urlList != null) {
            for (index in 0 until urlList.size()) {
                val item = urlList.objAt(index) ?: continue
                val resolution = intOf(item.get("resolution"))?.takeIf { it > 0 } ?: 0
                val urlRows = item.fieldArr("urls") ?: continue
                for (row in 0 until urlRows.size()) {
                    val urls = urlRows.objAt(row) ?: continue
                    add(urls.fieldStr("flv"), "flv", resolution, "avc")
                    add(urls.fieldStr("hls"), "hls", resolution, "avc")
                }
            }
        }

        val hls = video.fieldStr("live_hls_url").trim()
        add(hls, "hls", resolutionFor(hls, urlList), "avc")
        if (clarity == null || clarity.size() == 0) {
            add(video.fieldStr("live_flv_url"), "flv", 0, "avc")
            add(video.fieldStr("live_flv_url_origin"), "flv", 0, "avc")
        }
        add(video.fieldStr("hevc_url"), "flv", 0, "hevc")

        val out = groups.values
            .filter { it.urls.isNotEmpty() }
            .map { BaiduVariant(it.id, it.protocol, it.resolution, it.codec, it.urls.toList()) }
        return out.sortedWith(
            compareByDescending<BaiduVariant> { it.resolution }.thenBy { it.protocol }
        )
    }

    private class MutableVariant(
        val id: String,
        val protocol: String,
        val resolution: Int,
        val codec: String
    ) {
        val urls: MutableList<String> = ArrayList()
    }

    /**
     * 参考实现 `validateMediaUri`：
     * - `flv-live.bdstatic.com` 强制 http（https 证书不匹配）；
     * - 其它允许的 http 媒体升 https；
     * - 只认 `*.liveshow.bdstatic.com` / `hls-live.bdstatic.com` / `flv-live.bdstatic.com`；
     * - 路径需含 roomId（`_<id>-`、`_<id>.`、`_<id>/` 或结尾）。
     */
    private fun validateMediaUri(raw: String, roomId: String, protocol: String): String? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        var uri = runCatching { URI(text) }.getOrNull() ?: return null
        val originalHost = uri.host?.lowercase() ?: return null
        if (!allowedMediaHost(originalHost)) return null
        var scheme = uri.scheme?.lowercase() ?: return null
        if (originalHost == "flv-live.bdstatic.com" && scheme == "https") {
            text = "http://" + text.removePrefix("https://")
            uri = runCatching { URI(text) }.getOrNull() ?: return null
            scheme = "http"
        } else if (scheme == "http") {
            text = "https://" + text.removePrefix("http://")
            uri = runCatching { URI(text) }.getOrNull() ?: return null
            scheme = "https"
        }
        if (scheme != "https" && scheme != "http") return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != (if (scheme == "http") 80 else 443)) return null
        if (!allowedMediaHost(uri.host?.lowercase() ?: return null)) return null
        val path = uri.path.orEmpty()
        if (!path.startsWith("/live/")) return null
        val extension = if (protocol == "hls") ".m3u8" else ".flv"
        if (!path.lowercase().endsWith(extension)) return null
        // 参考实现：路径里要有 roomId（前后是边界字符）。这里直接复用其边界形式。
        val matched = MEDIA_ID_RE.findAll(path).any { it.groupValues[1] == roomId }
        if (!matched) return null
        return text
    }

    private fun resolutionFor(raw: String, urlList: JsonArray?): Int {
        if (raw.isEmpty() || urlList == null) return 0
        val candidate = runCatching { URI(raw) }.getOrNull() ?: return 0
        val name = candidate.path.orEmpty().substringAfterLast('/')
        if (name.isEmpty()) return 0
        for (index in 0 until urlList.size()) {
            val item = urlList.objAt(index) ?: continue
            val resolution = intOf(item.get("resolution"))?.takeIf { it > 0 } ?: continue
            val rows = item.fieldArr("urls") ?: continue
            for (row in 0 until rows.size()) {
                val hls = rows.objAt(row)?.fieldStr("hls").orEmpty()
                val other = runCatching { URI(hls) }.getOrNull()?.path.orEmpty().substringAfterLast('/')
                if (other == name) return resolution
            }
        }
        return 0
    }

    private fun allowedMediaHost(host: String): Boolean =
        host == "hls-live.bdstatic.com" ||
            host == "flv-live.bdstatic.com" ||
            host.endsWith(".liveshow.bdstatic.com")

    /* ------------------------------------------------------------ 图片 / 工具 */

    private fun image(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        if (!allowedImageHost(host)) return null
        return text
    }

    private fun allowedImageHost(host: String): Boolean =
        host == "bdstatic.com" || host.endsWith(".bdstatic.com") ||
            host == "bdimg.com" || host.endsWith(".bdimg.com") ||
            host == "bcebos.com" || host.endsWith(".bcebos.com")

    private fun firstImage(obj: JsonObject?, keys: List<String>): String? {
        if (obj == null) return null
        for (key in keys) {
            image(obj.fieldStr(key))?.let { return it }
        }
        return null
    }

    private fun signFeedParameters(parameters: Map<String, String>): String {
        val keys = parameters.keys.filter { it != "sign" }.sorted()
        val canonical = keys.joinToString("&") { "$it=${parameters[it]}" }
        return md5("$canonical&$FEED_SECRET")
    }

    private fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun parseJson(text: String): JsonObject = try {
        ExtractHttp.parseObject(text)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw LiveException(LiveErrorCode.NETWORK, cause = e)
    }

    private fun intOf(element: JsonElement?): Int? {
        if (element == null || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isNumber) return runCatching { primitive.asInt }.getOrNull()
        if (primitive.isString) return primitive.asString.trim().toIntOrNull()
        return null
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

    fun watchUrl(roomId: String): String = "$WEB_ORIGIN/m/room/$roomId"

    private fun mediaHeaders(roomId: String): Map<String, String> = mapOf(
        "User-Agent" to USER_AGENT,
        "Origin" to WEB_ORIGIN,
        "Referer" to watchUrl(roomId)
    )

    /**
     * 参考实现 BaiduLiveLink.parseRoomId：
     * 裸 roomId（6–20 位，首位非 0）；
     * `https://live.baidu.com/m/room/<id>`；
     * `.../m/media/pclive/pchome/live.html?room_id=<id>`；
     * `.../m/media/multipage/liveshow/index/<token>?room_id=<id>`。
     */
    fun parseRoomId(raw: String): String? {
        val text = raw.trim()
        if (ROOM_ID_RE.matches(text)) return text
        val candidate = if (text.contains("://")) text else LiveHttp.asUrl(text)
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val defaultPort = when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> return null
        }
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.host?.lowercase() != "live.baidu.com") return null
        if (uri.port != -1 && uri.port != defaultPort) return null
        if (!uri.fragment.isNullOrEmpty()) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size == 3 && segments[0] == "m" && segments[1] == "room" && ROOM_ID_RE.matches(segments[2])) {
            return segments[2]
        }
        val roomId = ExtractHttp.queryParam(candidate, "room_id")?.trim() ?: return null
        if (!ROOM_ID_RE.matches(roomId)) return null
        val path = "/" + segments.joinToString("/")
        if (path == "/m/media/pclive/pchome/live.html") return roomId
        if (segments.size == 6 &&
            segments.take(5).joinToString("/") == "m/media/multipage/liveshow/index" &&
            TOKEN_RE.matches(segments[5])
        ) {
            return roomId
        }
        return null
    }
}
