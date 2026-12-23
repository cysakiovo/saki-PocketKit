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
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * 抖音直播平台（key: douyin）。
 *
 * Ported from pure_live @ 21a333f (AGPL-3.0):
 *  - lib/shared/platforms/douyin/douyin_site.dart
 *  - lib/shared/platforms/douyin/douyin_search.dart
 *  - lib/shared/platforms/douyin/douyin_audience.dart
 *  - lib/shared/platforms/douyin/douyin_utils.dart
 *  - lib/shared/platforms/douyin/abogus.dart（签名实现见同包 DouyinSign.kt）
 *
 * 匿名可用性（2026-12-23 本机实测，仅带 live.douyin.com 下发的 ttwid cookie）：
 *  - 房间：匿名 GET `webcast/room/web/enter/`，query 末尾用 a_bogus 签名，返回 status_code=0、
 *    `data.data[0]`（status=2 在播 / 4 未播）与 `stream_url`；不带签名返回 10011，不带 cookie 返回
 *    风控 HTML，因此 [anonCookie] 的匿名 ttwid 与 [DouyinSign] 缺一不可。
 *  - 线路：`stream_url.live_core_sdk_data.pull_data.stream_data`（JSON 字符串）+ `flv_pull_url` /
 *    `hls_pull_url_map`，按参考的 sdk_key 规则合并去重（ao 纯音频档剔除）。
 *  - 广场：`webcast/feed/` 匿名可用，无需签名。
 *  - 分区：首页 HTML 里 `categoryData` 提取分区树；`webcast/web/partition/detail/room/v2/` 带
 *    a_bogus 签名匿名可用。
 *  - 搜索：参考里优先的 `aweme/v1/web/live/search/`、`general/search/stream/` 匿名返回
 *    2483「请先登录，再继续搜索吧」，所以按参考的第三兜底 `webcast/web/partition/search/`
 *    （按分区名匹配）实现；关键词命中不了分区名时结果为空。未声明 NEED_LOGIN，因为匿名路径可用。
 *  - 短链：v.douyin.com 用 [ExtractHttp.expand] 跟 302（移动 UA），未拿到真实直播短链样例，未实测。
 *
 * 线路 URL：接口默认给 http://pull-*.douyinliving.com；App 的明文白名单不含这些域，故统一升 https
 * （实测 HLS 206、FLV 302→https 落点 200）。若以后要回退 http，需要 Lead 在
 * app/cleartext-hosts.txt 加 `*.douyinliving.com`（本文件不改共享配置）。
 */
object DouyinLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_DOUYIN

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.LOGIN,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val HOME_URL = "https://live.douyin.com/"
    private const val REFERER = "https://live.douyin.com"
    private const val API_ROOM_ENTER = "https://live.douyin.com/webcast/room/web/enter/"
    private const val API_REFLOW = "https://webcast.amemv.com/webcast/room/reflow/info/"
    private const val API_FEED = "https://live.douyin.com/webcast/feed/"
    private const val API_PARTITION_SEARCH = "https://live.douyin.com/webcast/web/partition/search/"
    private const val API_PARTITION_ROOMS = "https://live.douyin.com/webcast/web/partition/detail/room/v2/"

    /** 参考 DouyinSearch.userAgent（搜索 / 分区接口的请求头 UA；签名内部仍用 DouyinSign.USER_AGENT） */
    private const val SEARCH_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private const val PAGE_SIZE = 15
    private const val COOKIE_TTL_MS = 10 * 60 * 1000L
    private const val FEED_AREA_FALLBACK = "热门推荐"

    @Volatile
    private var cookieCache: Pair<Long, String>? = null

    private val LIVE_PATH_ID_RE = Regex("""/(?:share/live|webcast/reflow|webcast/room)/(\d{5,})""")
    private val HTML_WEB_RID_RE = Regex("""live\.douyin\.com/(\d{5,16})""")
    private val HTML_ROOM_ID_RE = Regex("(?:room_id|roomId|id_str)\"?\\s*:\\s*\"?(\\d{16,})")
    private val CJK_RE = Regex("[\\u3400-\\u9fff]")
    private val NON_ALNUM_RE = Regex("[^a-z0-9]+")
    private val SPACE_RE = Regex("\\s+")

    /* ------------------------------------------------------------ 平台接口 */

    override fun matches(url: String): Boolean {
        val u = LiveHttp.asUrl(url)
        val host = ExtractHttp.hostOf(u)
        return when (host) {
            "live.douyin.com", "v.douyin.com" -> true
            "webcast.amemv.com" -> u.contains("/webcast/reflow/") || u.contains("/webcast/room/")
            "www.iesdouyin.com", "iesdouyin.com", "m.douyin.com" -> u.contains("/share/live/")
            else -> false
        }
    }

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom = load(url).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession = load(url)

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        if (room.isLiving) room.nativeQualities.map { LiveQuality(it, it) } else emptyList()

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val all = fetchStreams(room)
        if (quality.isAll) return all
        val id = quality.id.trim()
        val label = quality.label.trim()
        return all.filter { stream ->
            (id.isNotEmpty() && stream.quality.equals(id, ignoreCase = true)) ||
                (label.isNotEmpty() && stream.quality == label)
        }
    }

    private suspend fun load(url: String): LiveSession {
        val id = resolveRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return if (id.length <= 16) fetchByWebRid(id) else fetchByRoomId(id)
    }

    private suspend fun fetchStreams(room: LiveRoom): List<LiveStream> {
        val id = room.roomId
        if (id.isEmpty()) return emptyList()
        return if (id.length <= 16) fetchByWebRid(id).streams else fetchByRoomId(id).streams
    }

    /* ------------------------------------------------------------ 匿名 cookie */

    /**
     * 参考 getRequestHeaders：先取匿名 ttwid（+ UIFID_TEMP）。只有 ttwid 是房间接口必需的，
     * 两个都拿不到时仍继续发请求（大概率被风控，由错误码兜底）。
     */
    private suspend fun anonCookie(): String {
        val now = System.currentTimeMillis()
        val cached = cookieCache
        if (cached != null && now - cached.first < COOKIE_TTL_MS && cached.second.isNotEmpty()) return cached.second
        val value = fetchAnonCookie()
        if (value.isNotEmpty()) cookieCache = now to value
        return value
    }

    private suspend fun fetchAnonCookie(): String = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(HOME_URL + "?from_nav=1")
                .header("Referer", REFERER)
                .header("User-Agent", DouyinSign.USER_AGENT)
                .header("Accept", "*/*")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .build()
            ExtractHttp.client.newCall(request).execute().use { response ->
                val pairs = ArrayList<String>(2)
                for (line in response.headers("Set-Cookie")) {
                    val pair = line.substringBefore(';').trim()
                    if (pair.startsWith("ttwid=") || pair.startsWith("UIFID_TEMP=")) {
                        if (pair !in pairs) pairs.add(pair)
                    }
                }
                pairs.joinToString("; ")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ""
        }
    }

    /* ------------------------------------------------------------ 房间 */

    private suspend fun fetchByWebRid(webRid: String): LiveSession {
        val url = DouyinSign.buildRequestUrl(
            API_ROOM_ENTER,
            mapOf(
                "app_name" to "douyin_web",
                "enter_from" to "web_live",
                "live_id" to "1",
                "web_rid" to webRid,
                "is_need_double_stream" to "false"
            )
        )
        val root = apiJson(url, liveHeaders(anonCookie()))
        return parseRoomEnter(root, webRid, roomUrl(webRid))
    }

    private suspend fun fetchByRoomId(roomId: String): LiveSession {
        val url = API_REFLOW + "?type_id=0&live_id=1&room_id=" + encodeUrl(roomId) +
            "&sec_user_id=&version_code=99.99.99&app_id=6383"
        val root = apiJson(url, liveHeaders(anonCookie()))
        val statusCode = root.fieldInt("status_code", -1)
        if (statusCode != 0) throw LiveException(LiveErrorCode.ROOM_MISSING, detail = statusCode)
        val roomData = root.fieldObj("data")?.fieldObj("room") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val status = roomData.fieldInt("status", 0)
        val ownerWebRid = roomData.fieldObj("owner").fieldStr("web_rid").trim()
        // 参考 getRoomDetailByRoomId：status==4 时用 owner.web_rid 回落到 WebRid 的 enter 接口
        if (status == 4 && ownerWebRid.isNotEmpty()) return fetchByWebRid(ownerWebRid)
        return parseReflow(root, roomId)
    }

    /**
     * 解析 webcast/room/web/enter/ 的响应（参考 douyin_site.dart 的 _getRoomDetailByWebRidApi）。
     * 纯函数，供单测直接喂样本。
     */
    fun parseRoomEnter(root: JsonObject, webRid: String, sourceUrl: String): LiveSession {
        val statusCode = root.fieldInt("status_code", -1)
        if (statusCode != 0) throw LiveException(LiveErrorCode.ROOM_MISSING, detail = statusCode)
        val payload = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val roomData = payload.fieldArr("data")?.objAt(0) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val user = payload.fieldObj("user")
        val owner = roomData.fieldObj("owner")
        val status = roomData.fieldInt("status", 0)
        val living = status == 2
        val streams = if (living) parseStreams(roomData.fieldObj("stream_url")) else emptyList()
        val room = LiveRoom(
            platform = LiveHttp.PLATFORM_DOUYIN,
            roomId = webRid,
            title = roomData.fieldStr("title").ifBlank { user.fieldStr("nickname") },
            anchor = owner.fieldStr("nickname").ifBlank { user.fieldStr("nickname") },
            sourceUrl = sourceUrl.ifBlank { roomUrl(webRid) },
            coverUrl = if (living) imageUrl(roomData.get("cover")) else null,
            area = detailArea(roomData, payload.get("partition_road_map")),
            online = if (living) audienceOf(roomData) else null,
            isLiving = living,
            nativeQualities = streams.map { it.quality }.distinct()
        )
        val note = when {
            streams.isNotEmpty() -> null
            !living -> LiveErrorCode.OFFLINE
            else -> LiveErrorCode.EMPTY
        }
        return LiveSession(room, streams, note)
    }

    /**
     * 解析 webcast/room/reflow/info/ 的响应（参考 douyin_site.dart 的 getRoomDetailByRoomId）。
     * roomId 为 19 位内部房间号；优先用 owner.web_rid 作为对外 roomId。
     * status==4 回落 enter 接口的路径在 [fetchByRoomId] 里处理。
     */
    fun parseReflow(root: JsonObject, roomId: String): LiveSession {
        val statusCode = root.fieldInt("status_code", -1)
        if (statusCode != 0) throw LiveException(LiveErrorCode.ROOM_MISSING, detail = statusCode)
        val payload = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val roomData = payload.fieldObj("room") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val owner = roomData.fieldObj("owner")
        val user = payload.fieldObj("user")
        val ownerWebRid = owner.fieldStr("web_rid").trim()
        val status = roomData.fieldInt("status", 0)
        val living = status == 2
        val streams = if (living) parseStreams(roomData.fieldObj("stream_url")) else emptyList()
        val actualId = ownerWebRid.ifEmpty { roomId }
        val room = LiveRoom(
            platform = LiveHttp.PLATFORM_DOUYIN,
            roomId = actualId,
            title = roomData.fieldStr("title").ifBlank { user.fieldStr("nickname") },
            anchor = owner.fieldStr("nickname").ifBlank { user.fieldStr("nickname") },
            sourceUrl = roomUrl(actualId),
            coverUrl = if (living) imageUrl(roomData.get("cover")) else null,
            area = detailArea(roomData, null),
            online = if (living) audienceOf(roomData) else null,
            isLiving = living,
            nativeQualities = streams.map { it.quality }.distinct()
        )
        val note = when {
            streams.isNotEmpty() -> null
            !living -> LiveErrorCode.OFFLINE
            else -> LiveErrorCode.EMPTY
        }
        return LiveSession(room, streams, note)
    }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        // 参考 getRecommendRooms 不带分页参数，接口固定返回一页；page>1 返回空避免重复卡片。
        if (page > 1) return LivePage(emptyList(), false)
        val url = API_FEED +
            "?aid=6383&app_name=douyin_web&need_map=1&is_draw=1&inner_from_drawer=0" +
            "&enter_source=web_homepage_hot_web_live_card&source_key=web_homepage_hot_web_live_card"
        val root = apiJson(url, liveHeaders(accountCookie(auth)))
        return LivePage(parseFeed(root), false)
    }

    /** 解析 webcast/feed/（参考 parseRecommendRooms，兼容 data 为列表与 data.data 两种形态）。 */
    fun parseFeed(root: JsonObject): List<LiveCard> {
        val statusCode = root.fieldInt("status_code", 0)
        if (statusCode != 0) throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED, detail = statusCode)
        val dataEl = root.get("data") ?: return emptyList()
        val rawRooms: JsonArray = when {
            dataEl.isJsonArray -> dataEl.asJsonArray
            dataEl.isJsonObject -> dataEl.asJsonObject.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: return emptyList()
            else -> return emptyList()
        }
        val cards = ArrayList<LiveCard>(rawRooms.size())
        val seen = HashSet<String>()
        for (i in 0 until rawRooms.size()) {
            val envelope = rawRooms.objAt(i) ?: continue
            val embedded = embeddedMap(envelope.get("data"))
            val nestedRoom = envelope.fieldObj("room")
            val room = listOfNotNull(embedded, nestedRoom, envelope).firstOrNull { looksLikeRoom(it) } ?: continue
            val owner = room.fieldObj("owner") ?: envelope.fieldObj("owner") ?: JsonObject()
            val roomId = firstText(
                listOf(
                    envelope.fieldStr("web_rid"),
                    owner.fieldStr("web_rid"),
                    room.fieldStr("web_rid"),
                    room.fieldStr("id_str"),
                    room.fieldStr("id")
                )
            )
            if (roomId.isEmpty() || !seen.add(roomId)) continue
            val anchor = firstText(listOf(owner.fieldStr("nickname"), envelope.fieldStr("nickname")))
            val title = firstText(listOf(room.fieldStr("title"), envelope.fieldStr("title"), anchor))
            val cover = imageUrl(room.get("cover")) ?: imageUrl(envelope.get("cover"))
            val avatar = imageUrl(owner.get("avatar_thumb"))
                ?: imageUrl(owner.get("avatar_large"))
                ?: imageUrl(envelope.get("avatar_thumb"))
            val area = feedArea(envelope, room).takeIf { it.isNotEmpty() }
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_DOUYIN,
                    roomId = roomId,
                    title = title.ifEmpty { anchor },
                    anchor = anchor,
                    sourceUrl = roomUrl(roomId),
                    coverUrl = cover,
                    avatarUrl = avatar,
                    area = area,
                    online = audienceOf(room) ?: audienceOf(envelope)
                )
            )
        }
        return cards
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val cookie = accountCookie(auth)
        val html = try {
            ExtractHttp.getText(HOME_URL + "?from_nav=1", htmlHeaders(cookie))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        val data = extractCategoryData(html) ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val groups = parseAreas(data)
        if (groups.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return groups
    }

    /**
     * 从首页 HTML 的 Next.js 数据串里抠出 categoryData 那段 JSON（参考 extractCategoryDataJson）。
     */
    fun extractCategoryData(html: String): JsonObject? {
        // 参考是 Dart raw string，匹配的是 HTML 里带反斜杠的转义形式（\"pathname\": ...）
        val marker = """{\"pathname\":\"/\",\"categoryData\":"""
        val start = html.indexOf(marker)
        if (start < 0) return null
        var depth = 0
        var started = false
        var end = -1
        for (i in start until html.length) {
            val ch = html[i]
            if (ch == '{') {
                depth++
                started = true
            } else if (ch == '}') {
                depth--
            }
            if (started && depth == 0) {
                end = i + 1
                break
            }
        }
        if (end < 0) return null
        val raw = html.substring(start, end).replace("\\\"", "\"").replace("\\\\", "\\")
        return extract { ExtractHttp.parseObject(raw) }
    }

    /** 解析 categoryData → 分区组（参考 getCategores；父分区自身也作为可选分区放第一位）。 */
    fun parseAreas(data: JsonObject): List<LiveAreaGroup> {
        val cats = data.fieldArr("categoryData") ?: return emptyList()
        val groups = ArrayList<LiveAreaGroup>()
        for (i in 0 until cats.size()) {
            val cat = cats.objAt(i) ?: continue
            val partition = cat.fieldObj("partition") ?: continue
            val idStr = partition.fieldStr("id_str").trim()
            val type = partition.fieldStr("type").trim()
            val name = partition.fieldStr("title").trim()
            if (idStr.isEmpty() || type.isEmpty() || name.isEmpty()) continue
            val groupId = "$idStr,$type"
            val areas = ArrayList<LiveAreaItem>()
            areas.add(LiveAreaItem(id = groupId, name = name, group = name, parentId = groupId))
            val subs = cat.fieldArr("sub_partition")
            if (subs != null) {
                for (j in 0 until subs.size()) {
                    val sub = subs.objAt(j)?.fieldObj("partition") ?: continue
                    val subId = sub.fieldStr("id_str").trim()
                    val subType = sub.fieldStr("type").trim()
                    val subName = sub.fieldStr("title").trim()
                    if (subId.isEmpty() || subType.isEmpty() || subName.isEmpty()) continue
                    areas.add(
                        LiveAreaItem(
                            id = "$subId,$subType",
                            name = subName,
                            group = name,
                            parentId = groupId
                        )
                    )
                }
            }
            groups.add(LiveAreaGroup(name = name, areas = areas))
        }
        return groups
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val (partition, partitionType) = parseAreaId(area) ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val safePage = page.coerceAtLeast(1)
        val root = fetchPartitionRooms(partition, partitionType, safePage, PAGE_SIZE, accountCookie(auth))
        val cards = parsePartitionCards(root)
        return LivePage(cards, cards.size >= PAGE_SIZE)
    }

    /**
     * 关键词搜索。参考里优先的 aweme live/search 与 general/search 匿名返回 2483（请先登录），
     * 走参考的第三兜底：partition/search 找分区，再取分区下的房间（最多前 3 个分区）。
     */
    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val kw = keyword.trim()
        if (kw.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        val cookie = accountCookie(auth)
        val url = API_PARTITION_SEARCH + "?keyword=" + encodeUrl(kw) + "&aid=6383"
        val root = apiJson(url, searchHeaders(kw, cookie))
        val results = root.fieldObj("data")?.fieldArr("SearchResult") ?: return LivePage(emptyList(), false)
        val merged = LinkedHashMap<String, LiveCard>()
        val maxPartitions = minOf(results.size(), 3)
        for (i in 0 until maxPartitions) {
            val item = results.objAt(i) ?: continue
            val partition = item.fieldObj("partition") ?: continue
            val partitionId = partition.fieldStr("id_str").trim()
            val partitionType = partition.fieldStr("type").trim()
            val partitionName = partition.fieldStr("title").trim()
            if (partitionId.isEmpty() || partitionType.isEmpty()) continue
            try {
                val roomsRoot = fetchPartitionRooms(partitionId, partitionType, safePage, PAGE_SIZE, cookie)
                val cards = parsePartitionCards(roomsRoot)
                for (card in cards) {
                    if (merged.containsKey(card.roomId)) continue
                    merged[card.roomId] = if (card.area.isNullOrBlank()) {
                        card.copy(area = partitionName.ifEmpty { kw })
                    } else {
                        card
                    }
                    if (merged.size >= PAGE_SIZE) return LivePage(merged.values.toList(), true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                // 单个分区失败继续试后面的分区（参考逐分区 try/catch）
            }
        }
        val cards = merged.values.toList()
        return LivePage(cards, cards.size >= PAGE_SIZE)
    }

    private suspend fun fetchPartitionRooms(
        partition: String,
        partitionType: String,
        page: Int,
        count: Int,
        cookie: String
    ): JsonObject {
        val params = linkedMapOf(
            "aid" to "6383",
            "app_name" to "douyin_web",
            "live_id" to "1",
            "device_platform" to "web",
            "language" to "zh-CN",
            "browser_language" to "zh-CN",
            "browser_platform" to "Win32",
            "browser_name" to "Chrome",
            "browser_version" to "120.0.0.0",
            "partition" to partition,
            "partition_type" to partitionType,
            "count" to count.toString(),
            "offset" to ((page - 1) * count).toString(),
            "cookie_enabled" to "true",
            "screen_width" to "1920",
            "screen_height" to "1080"
        )
        val url = DouyinSign.buildRequestUrl(API_PARTITION_ROOMS, params)
        return apiJson(url, partitionRoomHeaders(cookie))
    }

    /** 解析 webcast/web/partition/detail/room/v2/ 的房间列表（参考 _getPartitionRooms）。 */
    fun parsePartitionCards(root: JsonObject): List<LiveCard> {
        val statusCode = root.fieldInt("status_code", -1)
        if (statusCode != 0) throw LiveException(LiveErrorCode.SEARCH_GENERIC, detail = statusCode)
        val data = root.fieldObj("data") ?: return emptyList()
        val list = data.fieldArr("data") ?: return emptyList()
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val room = item.fieldObj("room") ?: continue
            val owner = room.fieldObj("owner") ?: JsonObject()
            val roomId = firstText(
                listOf(
                    item.fieldStr("web_rid"),
                    owner.fieldStr("web_rid"),
                    room.fieldStr("id_str"),
                    room.fieldStr("id")
                )
            )
            if (roomId.isEmpty() || roomId == "0") continue
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_DOUYIN,
                    roomId = roomId,
                    title = room.fieldStr("title").ifBlank { owner.fieldStr("nickname") },
                    anchor = owner.fieldStr("nickname"),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = imageUrl(room.get("cover")),
                    avatarUrl = imageUrl(owner.get("avatar_thumb")) ?: imageUrl(owner.get("avatar_large")),
                    area = item.fieldStr("tag_name").trim().takeIf { it.isNotEmpty() },
                    online = audienceOf(room) ?: audienceOf(item)
                )
            )
        }
        return cards
    }

    private fun parseAreaId(area: LiveAreaItem): Pair<String, String>? {
        val raw = area.id.trim()
        val comma = raw.indexOf(',')
        if (comma <= 0) return null
        val partition = raw.substring(0, comma).trim()
        val type = raw.substring(comma + 1).trim()
        if (partition.isEmpty() || type.isEmpty()) return null
        return partition to type
    }

    /* ------------------------------------------------------------ 线路 */

    /** 解析后的一个清晰度：id 为 sdk_key 小写，label 为可读名，urls 为该档的线路（已升 https）。 */
    data class DouyinQuality(
        val id: String,
        val label: String,
        val urls: List<String>,
        val sort: Int
    )

    /**
     * 按参考 parseStreamQualities 的 sdk_key 合并规则解析 stream_url：
     * options.qualities + stream_data.data + flv_pull_url + hls_pull_url_map 按 key 合并（不按位置），
     * 剔除纯音频档（ao / only_audio=1），按质量排序后按 URL 集合去重（去掉 FULL_HD1/uhd 这类别名）。
     */
    fun parseQualities(streamUrl: JsonObject?): List<DouyinQuality> {
        if (streamUrl == null) return emptyList()
        val pullData = streamUrl.fieldObj("live_core_sdk_data")?.fieldObj("pull_data")
        val optionArr = pullData?.fieldObj("options")?.fieldArr("qualities")
        val flvMap = streamUrl.fieldObj("flv_pull_url") ?: JsonObject()
        val hlsMap = streamUrl.fieldObj("hls_pull_url_map") ?: JsonObject()
        val resolutionNames = streamUrl.fieldObj("resolution_name") ?: JsonObject()
        val streamData = streamDataOf(pullData)

        val descriptors = LinkedHashMap<String, JsonObject>()
        if (optionArr != null) {
            for (i in 0 until optionArr.size()) {
                val option = optionArr.objAt(i) ?: continue
                val key = option.fieldStr("sdk_key").trim().lowercase()
                if (key.isNotEmpty() && !descriptors.containsKey(key)) descriptors[key] = option
            }
        }
        val keys = LinkedHashSet<String>()
        streamData?.keySet()?.forEach { if (it.isNotEmpty()) keys.add(it.lowercase()) }
        flvMap.keySet().forEach { if (it.isNotEmpty()) keys.add(it.lowercase()) }
        hlsMap.keySet().forEach { if (it.isNotEmpty()) keys.add(it.lowercase()) }
        for (key in keys) {
            if (key.isNotEmpty() && !descriptors.containsKey(key)) {
                descriptors[key] = JsonObject().apply { addProperty("sdk_key", key) }
            }
        }

        val out = ArrayList<DouyinQuality>(descriptors.size)
        for ((lowerKey, descriptor) in descriptors) {
            val urls = ArrayList<String>(4)
            val main = streamData?.let { ciElement(it, lowerKey) }
                ?.takeIf { it.isJsonObject }?.asJsonObject?.fieldObj("main")
            if (main != null) {
                addPlayableUrl(urls, main.fieldStr("flv"))
                addPlayableUrl(urls, main.fieldStr("hls"))
            }
            addPlayableUrl(urls, ciString(flvMap, lowerKey))
            addPlayableUrl(urls, ciString(hlsMap, lowerKey))
            if (urls.isEmpty()) continue
            if (isAudioOnlyVariant(lowerKey, urls)) continue

            val sdkKey = descriptor.fieldStr("sdk_key").trim().ifEmpty { lowerKey }
            val configuredName = descriptor.fieldStr("name").trim()
            val resolutionName = ciString(resolutionNames, lowerKey).trim()
            val rawLabel = configuredName.ifEmpty { resolutionName.ifEmpty { sdkKey } }
            val label = normalizeQualityLabel(rawLabel, sdkKey)
            val sdkParams = sdkParamsOf(main?.get("sdk_params"))
            val bitRate = descriptor.fieldStr("v_bit_rate").trim().toIntOrNull()
                ?: sdkParams?.fieldStr("vbitrate")?.trim()?.toIntOrNull()
            val level = descriptor.fieldStr("level").trim().toIntOrNull() ?: 0
            val knownRank = qualityRank(sdkKey)
            // 参考：v_bit_rate 是流属性不是质量层级；sdk_key / level 决定排序，bitrate 仅兜底。
            val sort = when {
                knownRank > 0 -> knownRank
                level > 0 -> level * 1_000_000
                else -> bitRate ?: 0
            }
            out.add(DouyinQuality(id = lowerKey, label = label, urls = urls, sort = sort))
        }
        out.sortWith(compareByDescending<DouyinQuality> { it.sort }.thenBy { it.id })
        val seen = HashSet<String>()
        return out.filter { q -> seen.add(q.urls.sorted().joinToString("\u0000")) }
    }

    /** 全部清晰度 → 扁平线路（高质量在前，同档 HLS 在前、FLV 在后）。 */
    fun parseStreams(streamUrl: JsonObject?): List<LiveStream> {
        val qualities = parseQualities(streamUrl)
        val out = ArrayList<LiveStream>()
        for (q in qualities) {
            for (url in q.urls) {
                if (isHlsUrl(url)) out.add(streamOf(url, LiveHttp.HLS_MIME, q.label))
            }
            for (url in q.urls) {
                if (!isHlsUrl(url)) out.add(streamOf(url, LiveHttp.FLV_MIME, q.label))
            }
        }
        return out.distinctBy { it.url }
    }

    private fun streamOf(url: String, mime: String, quality: String): LiveStream = LiveStream(
        url = url,
        mimeType = mime,
        quality = quality,
        headers = ExtractHttp.headers(referer = REFERER, ua = DouyinSign.USER_AGENT)
    )

    private fun isHlsUrl(url: String): Boolean =
        url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
            url.contains(".m3u8?", ignoreCase = true)

    private fun streamDataOf(pullData: JsonObject?): JsonObject? {
        val raw = pullData?.get("stream_data") ?: return null
        if (raw.isJsonObject) return raw.asJsonObject.fieldObj("data")
        if (!raw.isJsonPrimitive) return null
        val text = runCatching { raw.asString }.getOrDefault("").trim()
        if (!text.startsWith("{")) return null
        val decoded = extract { ExtractHttp.parseObject(text) } ?: return null
        return decoded.fieldObj("data")
    }

    private fun sdkParamsOf(raw: JsonElement?): JsonObject? {
        if (raw == null || raw.isJsonNull) return null
        if (raw.isJsonObject) return raw.asJsonObject
        if (!raw.isJsonPrimitive) return null
        val text = runCatching { raw.asString }.getOrDefault("").trim()
        if (!text.startsWith("{")) return null
        return extract { ExtractHttp.parseObject(text) }
    }

    private fun ciElement(obj: JsonObject, key: String): JsonElement? {
        obj.get(key)?.let { return it }
        for ((k, v) in obj.entrySet()) {
            if (k.equals(key, ignoreCase = true)) return v
        }
        return null
    }

    private fun ciString(obj: JsonObject, key: String): String {
        val element = ciElement(obj, key) ?: return ""
        if (!element.isJsonPrimitive) return ""
        return runCatching { element.asString }.getOrDefault("")
    }

    private fun addPlayableUrl(urls: MutableList<String>, raw: String) {
        val url = raw.trim()
        if (url.isEmpty()) return
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return
        val secure = url.toSecureUrl()
        if (secure !in urls) urls.add(secure)
    }

    private fun isAudioOnlyVariant(key: String, urls: List<String>): Boolean {
        val token = NON_ALNUM_RE.replace(key.lowercase(), "")
        if (token == "ao" || token == "audio" || token == "audioonly") return true
        if (urls.isEmpty()) return false
        return urls.all { url ->
            val value = ExtractHttp.queryParam(url, "only_audio")?.lowercase()
            value == "1" || value == "true"
        }
    }

    private fun qualityRank(key: String): Int = when (key.uppercase()) {
        "ORIGION", "ORIGIN" -> 6_000_000
        "FULL_HD1", "UHD" -> 5_000_000
        "HD1", "HD" -> 4_000_000
        "SD2", "SD" -> 3_000_000
        "SD1", "LD" -> 2_000_000
        "MD" -> 1_000_000
        else -> 0
    }

    /**
     * 参考 LiveQualityLabel.normalize 的抖音分支：可读名保留（含中文）；ASCII 档位码映射成中文。
     */
    fun normalizeQualityLabel(raw: String, key: String): String {
        val name = SPACE_RE.replace(raw.trim(), " ")
        if (name.isNotEmpty() && CJK_RE.containsMatchIn(name)) return name
        val token = NON_ALNUM_RE.replace((if (name.isNotEmpty()) name else key).lowercase(), "")
        val mapped = douyinTokenLabel(token)
            ?: douyinTokenLabel(NON_ALNUM_RE.replace(key.lowercase(), ""))
            ?: if (token == "auto") "自动" else if (token == "default") "默认" else null
        if (mapped != null) return mapped
        return if (name.isNotEmpty()) name else key
    }

    private fun douyinTokenLabel(token: String): String? = when (token) {
        "origin", "origion", "original", "source" -> "原画"
        "fullhd", "fullhd1", "uhd", "uhd1", "blue", "bluray", "blueray" -> "蓝光"
        "fhd", "hd", "hd1" -> "超清"
        "sd", "sd2" -> "高清"
        "ld", "sd1" -> "标清"
        "md" -> "流畅"
        else -> null
    }

    /* ------------------------------------------------------------ 链接与字段工具 */

    /** 直播间标准地址（与 LiveSourceRegistry.roomUrlTemplate 一致）。 */
    fun roomUrl(roomId: String): String = "https://live.douyin.com/$roomId"

    /**
     * 从 URL 里取房间标识：live.douyin.com/<web_rid>、iesdouyin /share/live/<id>、
     * webcast.amemv.com /webcast/reflow/<id>、或 query 里的 web_rid。纯函数，不联网。
     * 返回值长度 ≤ 16 视为 web_rid（走 enter 接口），更长视为内部 room_id（走 reflow 接口）。
     */
    fun roomIdFromUrl(url: String): String? {
        val u = LiveHttp.asUrl(url)
        val webRidParam = ExtractHttp.queryParam(u, "web_rid")?.trim().orEmpty()
        if (webRidParam.isNotEmpty() && webRidParam.length <= 16 && webRidParam.all { it.isDigit() }) {
            return webRidParam
        }
        if (ExtractHttp.hostOf(u) == "live.douyin.com") {
            LiveHttp.pathId(u)?.let { return it }
        }
        val match = LIVE_PATH_ID_RE.find(u) ?: return null
        return match.groupValues[1]
    }

    private suspend fun resolveRoomId(url: String): String? {
        val input = LiveHttp.asUrl(url)
        roomIdFromUrl(input)?.let { return it }
        if (ExtractHttp.hostOf(input) != "v.douyin.com") return null
        // 短链：移动 UA 跟 302；落到落地页时再从 HTML 里找一次。未拿到真实直播短链样例，未实测。
        val expanded = try {
            ExtractHttp.expand(input, ExtractHttp.headers(referer = REFERER + "/", ua = ExtractHttp.MOBILE_UA))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            input
        }
        roomIdFromUrl(expanded)?.let { return it }
        val html = try {
            ExtractHttp.getText(
                expanded,
                ExtractHttp.headers(referer = REFERER, ua = ExtractHttp.MOBILE_UA, cookie = anonCookie())
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return null
        }
        HTML_WEB_RID_RE.find(html)?.groupValues?.get(1)?.let { return it }
        HTML_ROOM_ID_RE.find(html)?.groupValues?.get(1)?.let { return it }
        return null
    }

    private fun imageUrl(element: JsonElement?): String? {
        if (element == null || element.isJsonNull) return null
        if (element.isJsonPrimitive) {
            val text = runCatching { element.asString }.getOrDefault("").trim()
            return secureUrl(text)
        }
        if (element.isJsonArray) {
            for (item in element.asJsonArray) imageUrl(item)?.let { return it }
            return null
        }
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val list = obj.get("url_list")
        if (list != null && list.isJsonArray) {
            for (item in list.asJsonArray) imageUrl(item)?.let { return it }
        }
        return imageUrl(obj.get("url"))
    }

    private fun embeddedMap(element: JsonElement?): JsonObject? {
        if (element == null || element.isJsonNull) return null
        if (element.isJsonObject) return element.asJsonObject
        if (!element.isJsonPrimitive) return null
        val text = runCatching { element.asString }.getOrDefault("")
        if (!text.trimStart().startsWith("{")) return null
        return extract { ExtractHttp.parseObject(text) }
    }

    private fun looksLikeRoom(obj: JsonObject): Boolean =
        obj.get("owner")?.isJsonObject == true ||
            obj.get("title") != null ||
            obj.get("id_str") != null ||
            obj.get("stream_url")?.isJsonObject == true

    private fun firstText(candidates: List<String>): String {
        for (value in candidates) {
            val text = value.trim()
            if (text.isNotEmpty() && text != "null") return text
        }
        return ""
    }

    /** 参考 _detailArea：game_tag_name → partition_road_map.sub_partition.partition.title → partition.title。 */
    private fun detailArea(room: JsonObject, roadMap: JsonElement?): String? {
        val gameName = room.fieldObj("game_data")?.fieldObj("game_tag_info")?.fieldStr("game_tag_name")?.trim().orEmpty()
        if (gameName.isNotEmpty()) return gameName
        if (roadMap != null && roadMap.isJsonObject) {
            val obj = roadMap.asJsonObject
            partitionTitle(obj.get("sub_partition"))?.let { return it }
            partitionTitle(obj)?.let { return it }
        }
        return null
    }

    /** 参考 _douyinFeedArea：tag_name → partition_road_map / tags 列表 → 「热门推荐」。 */
    private fun feedArea(envelope: JsonObject, room: JsonObject): String {
        val direct = firstText(listOf(room.fieldStr("tag_name"), envelope.fieldStr("tag_name")))
        if (direct.isNotEmpty()) return direct
        for (source in listOf(room.get("partition_road_map"), envelope.get("tags"))) {
            if (source == null || !source.isJsonArray) continue
            for (item in source.asJsonArray) {
                if (!item.isJsonObject) continue
                val tag = item.asJsonObject
                val text = firstText(
                    listOf(
                        tag.fieldStr("title"),
                        tag.fieldStr("name"),
                        tag.fieldStr("tag_name")
                    )
                )
                if (text.isNotEmpty()) return text
            }
        }
        return FEED_AREA_FALLBACK
    }

    private fun partitionTitle(node: JsonElement?): String? {
        if (node == null || node.isJsonNull) return null
        if (node.isJsonArray) {
            for (item in node.asJsonArray) partitionTitle(item)?.let { return it }
            return null
        }
        if (!node.isJsonObject) return null
        val obj = node.asJsonObject
        val partition = obj.fieldObj("partition")
        val title = partition?.fieldStr("title")?.trim().orEmpty()
        if (title.isNotEmpty()) return title
        val direct = obj.fieldStr("title").trim()
        if (direct.isNotEmpty()) return direct
        val name = obj.fieldStr("name").trim()
        if (name.isNotEmpty()) return name
        return null
    }

    /**
     * 参考 douyinOnlineViewers / douyinTotalViewers：优先在线观众数字，其次把「10万+」这类文案换算成数。
     * 实测 room_view_stats.display_value 是并发在线人数（剔除 total_user 累计值）。
     */
    private fun audienceOf(room: JsonObject): Long? {
        val viewStats = room.fieldObj("room_view_stats")
        val stats = room.fieldObj("stats")
        val numeric = listOf(
            viewStats?.fieldLong("display_value"),
            room.fieldLong("user_count"),
            room.fieldLong("online_user_count"),
            room.fieldLong("online_user_for_anchor"),
            viewStats?.fieldLong("user_count"),
            viewStats?.fieldLong("online_user_count"),
            viewStats?.fieldLong("online_user_for_anchor"),
            stats?.fieldLong("user_count"),
            stats?.fieldLong("online_user_count"),
            stats?.fieldLong("online_user_for_anchor")
        )
        for (value in numeric) if (value != null && value > 0L) return value
        val texts = listOf(
            room.fieldStr("user_count"),
            room.fieldStr("user_count_str"),
            room.fieldStr("online_user_count"),
            viewStats?.fieldStr("display_value"),
            viewStats?.fieldStr("total_user_str"),
            stats?.fieldStr("total_user_str"),
            stats?.fieldStr("user_count_str"),
            stats?.fieldStr("total_user")
        )
        for (text in texts.filterNotNull()) parseAudience(text)?.let { return it }
        return null
    }

    private fun parseAudience(raw: String): Long? {
        val text = raw.trim().replace(",", "").replace("，", "")
        if (text.isEmpty()) return null
        val match = Regex("""(\d+(?:\.\d+)?)\s*(万|亿)?""").find(text) ?: return null
        val number = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = when (match.groupValues[2]) {
            "万" -> 10_000.0
            "亿" -> 100_000_000.0
            else -> 1.0
        }
        val value = (number * unit).toLong()
        return value.takeIf { it > 0L }
    }

    /* ------------------------------------------------------------ 请求头与 JSON 工具 */

    /** 有账号 Cookie 时优先用它，否则退回匿名 ttwid。 */
    private suspend fun accountCookie(auth: LiveAuth): String =
        auth.cookieFor(key) ?: anonCookie()

    private fun liveHeaders(cookie: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Referer"] = REFERER
        headers["User-Agent"] = DouyinSign.USER_AGENT
        headers["Accept"] = "application/json, text/plain, */*"
        headers["Accept-Language"] = "zh-CN,zh;q=0.9"
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    private fun htmlHeaders(cookie: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Referer"] = REFERER
        headers["User-Agent"] = DouyinSign.USER_AGENT
        headers["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        headers["Accept-Language"] = "zh-CN,zh;q=0.9,en;q=0.8"
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    /** 参考 DouyinSearch._getHeaders(keyword)（含 www.douyin.com 的 Referer / Origin 与 Sec-Fetch-*）。 */
    private fun searchHeaders(keyword: String, cookie: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = SEARCH_UA
        headers["Accept"] = "application/json, text/plain, */*"
        headers["Accept-Language"] = "zh-CN,zh;q=0.9"
        headers["Referer"] = "https://www.douyin.com/search/" + encodeUrl(keyword) + "?source=switch_tab&type=live"
        headers["Origin"] = "https://www.douyin.com"
        headers["Sec-Fetch-Dest"] = "empty"
        headers["Sec-Fetch-Mode"] = "cors"
        headers["Sec-Fetch-Site"] = "same-origin"
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    /** 参考 DouyinSearch._getHeaders('')：分区房间列表请求头（空关键词）。 */
    private fun partitionRoomHeaders(cookie: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = SEARCH_UA
        headers["Accept"] = "application/json, text/plain, */*"
        headers["Accept-Language"] = "zh-CN,zh;q=0.9"
        headers["Referer"] = "https://www.douyin.com/search/?source=switch_tab&type=live"
        headers["Origin"] = "https://www.douyin.com"
        headers["Sec-Fetch-Dest"] = "empty"
        headers["Sec-Fetch-Mode"] = "cors"
        headers["Sec-Fetch-Site"] = "same-origin"
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    private suspend fun apiJson(url: String, headers: Map<String, String>): JsonObject {
        val text = try {
            ExtractHttp.getText(url, headers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        return try {
            ExtractHttp.parseObject(text)
        } catch (e: Throwable) {
            // 签名失效 / cookie 被风控时接口常回 HTML 或空串
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED, cause = e)
        }
    }
}
