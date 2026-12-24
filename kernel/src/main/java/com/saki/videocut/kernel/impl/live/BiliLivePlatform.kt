package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.bili.BiliException
import com.saki.videocut.bili.BiliHttp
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

/**
 * 哔哩哔哩直播平台。
 *
 * 取流三步：room_init → getRoomBaseInfo → getRoomPlayInfo。
 * 登录态：App 既有扫码登录写入的 SESSDATA 只通过 [BiliHttp] 发往 B 站域名
 * （host 白名单 + 仅 https 由 BiliHttp 的拦截器落实），播放直链与 CDN 请求不带。
 */
object BiliLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_BILIBILI

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY,
        LiveCapability.LOGIN
    )

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; SM-G991B Build/TP1A.220624.014) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private const val API_INIT = "https://api.live.bilibili.com/room/v1/Room/room_init?id="
    private const val API_BASE =
        "https://api.live.bilibili.com/xlive/web-room/v1/index/getRoomBaseInfo?req_biz=web_room_componet&room_ids="
    private const val API_PLAY =
        "https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo?room_id="
    private const val PLAY_TAIL = "&protocol=0,1&format=0,1&codec=0&qn=10000&platform=web&ptype=8&dolby=5"
    private const val LIST_URL =
        "https://api.live.bilibili.com/xlive/web-interface/v1/second/getList" +
            "?platform=web&parent_area_id=0&area_id=0&sort_type=&page="
    private const val RECOMMEND_URL =
        "https://api.live.bilibili.com/room/v1/room/get_user_recommend?page="
    private const val PAGE_SIZE = 30
    private const val AREA_URL = "https://api.live.bilibili.com/room/v1/Area/getList?parent_id=0"
    private const val SEARCH_URL =
        "https://api.bilibili.com/x/web-interface/search/type?search_type=live_room"

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "bilibili.com")

    /* ------------------------------------------------------------ 直播取流 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val shortId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val headers = ExtractHttp.headers(referer = LiveHttp.BILI_REFERER)
        val roomId = parseRoomInit(LiveHttp.json(API_INIT + shortId, headers))
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val base = LiveHttp.json(API_BASE + roomId, headers)
        return parseRoomBaseInfo(base, roomId, url)
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val room = room(url, auth)
        val streams = try {
            fetchStreams(room.roomId, auth)
        } catch (e: LiveException) {
            return LiveSession(room, emptyList(), e.code)
        }
        return LiveSession(room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(it, it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val all = fetchStreams(room.roomId, auth)
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    private suspend fun fetchStreams(roomId: String, auth: LiveAuth): List<LiveStream> {
        val headers = ExtractHttp.headers(referer = LiveHttp.BILI_REFERER)
        val url = API_PLAY + roomId + PLAY_TAIL
        val text = try {
            BiliHttp.getJson(listOf(url), headers, auth.sessdataOrNull)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BiliException) {
            val code = if (e.code == -1) LiveErrorCode.NETWORK else LiveErrorCode.BILI_API
            throw LiveException(code, e.code, e)
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        return parsePlayInfo(text)
    }

    /* ------------------------------------------------------------ 广场推荐 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        // 已登录时先取「用户推荐」：返回结构与推荐位接口一致，带 SESSDATA 时按账号个性化。
        if (!auth.sessdataOrNull.isNullOrEmpty()) {
            val personal = try {
                parseBiliRecommend(
                    biliAuthedJson(RECOMMEND_URL + safePage + "&page_size=" + PAGE_SIZE, auth)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }
            if (personal.isNotEmpty()) return LivePage(personal, true)
        }

        val primary = try {
            Result.success(parseBiliList(biliAuthedJson(LIST_URL + safePage, auth)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
        val primaryCards = primary.getOrNull().orEmpty()
        if (primaryCards.isNotEmpty()) return LivePage(primaryCards, true)

        // 未登录或用户推荐为空时用推荐位兜底；主接口被风控（-352）或返回空也走这里
        val fallback = try {
            Result.success(
                parseBiliRecommend(
                    biliAuthedJson(RECOMMEND_URL + safePage + "&page_size=" + PAGE_SIZE, auth)
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
        val fallbackCards = fallback.getOrNull().orEmpty()
        if (fallbackCards.isNotEmpty()) return LivePage(fallbackCards, true)
        val error = primary.exceptionOrNull() ?: fallback.exceptionOrNull()
        if (error is LiveException) throw error
        throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED, cause = error)
    }

    /**
     * 带 SESSDATA 的 B 站公开列表请求：登录后主接口为空时会落到 get_user_recommend，
     * 对应用户自己的推荐位；SESSDATA 仍只经 BiliHttp 的 host 白名单与 https-only 拦截器。
     */
    private suspend fun biliAuthedJson(url: String, auth: LiveAuth): JsonObject {
        val headers = ExtractHttp.headers(referer = LiveHttp.BILI_REFERER)
        val text = BiliHttp.getJson(listOf(url), headers, auth.sessdataOrNull)
        return JsonParser.parseString(text).asJsonObject
    }

    private fun parseBiliList(root: JsonObject): List<LiveCard> {
        val data = root.fieldObj("data") ?: return emptyList()
        val list = data.fieldArr("list") ?: data.fieldArr("room_list") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                biliCard(item)?.let { add(it) }
            }
        }.distinctBy { it.roomId }
    }

    private fun parseBiliRecommend(root: JsonObject): List<LiveCard> {
        val list = root.fieldArr("data") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                biliCard(item)?.let { add(it) }
            }
        }.distinctBy { it.roomId }
    }

    private fun biliCard(item: JsonObject): LiveCard? {
        val roomId = item.fieldInt("roomid", 0).takeIf { it > 0 }?.toString()
            ?: item.fieldStr("roomid").takeIf { it.isNotBlank() }
            ?: return null
        val anchor = item.fieldStr("uname")
        val title = item.fieldStr("title").ifBlank { anchor }
        val cover = item.fieldStr("cover").ifBlank { item.fieldStr("user_cover") }.ifBlank { null }
        val avatar = item.fieldStr("face").ifBlank { null }
        val area = item.fieldStr("area_name").ifBlank {
            item.fieldStr("area_v2_name").ifBlank { item.fieldStr("areaName") }
        }.ifBlank { null }
        return LiveCard(
            platform = LiveHttp.PLATFORM_BILIBILI,
            roomId = roomId,
            title = title,
            anchor = anchor,
            sourceUrl = roomUrl(roomId),
            coverUrl = cover,
            avatarUrl = avatar,
            area = area,
            online = item.fieldLong("online")
        )
    }

    /* ------------------------------------------------------------ 分区与搜索 */

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val root = LiveHttp.json(AREA_URL, biliLiveHeaders())
        if (root.fieldInt("code", -1) != 0) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val groups = root.fieldArr("data") ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val result = ArrayList<LiveAreaGroup>(groups.size())
        for (i in 0 until groups.size()) {
            val group = groups.objAt(i) ?: continue
            val groupId = group.stringOrEmpty("id")
            val groupName = group.fieldStr("name")
            val subs = group.fieldArr("list") ?: continue
            val areas = ArrayList<LiveAreaItem>(subs.size())
            for (j in 0 until subs.size()) {
                val sub = subs.objAt(j) ?: continue
                val areaId = sub.stringOrEmpty("id")
                val areaName = sub.fieldStr("name")
                if (areaId.isEmpty() || areaName.isEmpty()) continue
                areas.add(
                    LiveAreaItem(id = areaId, name = areaName, group = groupName, parentId = groupId)
                )
            }
            if (areas.isNotEmpty()) result.add(LiveAreaGroup(name = groupName, areas = areas))
        }
        if (result.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return result
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = SEARCH_URL + "&keyword=" + encodeUrl(keyword) + "&page=" + safePage
        val root = LiveHttp.json(url, biliSearchHeaders())
        if (root.fieldInt("code", -1) != 0) throw LiveException(LiveErrorCode.SEARCH_BUSY)
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val list = data.fieldArr("result") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val roomId = item.stringOrEmpty("roomid")
            if (roomId.isEmpty() || roomId == "0") continue
            val title = stripTags(item.fieldStr("title"))
            if (title.isEmpty()) continue
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_BILIBILI,
                    roomId = roomId,
                    title = title,
                    anchor = item.fieldStr("uname"),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = secureUrl(item.fieldStr("cover"))
                        ?: secureUrl(item.fieldStr("user_cover"))
                        ?: secureUrl(item.fieldStr("pic")),
                    avatarUrl = secureUrl(item.fieldStr("uface")),
                    area = stripTags(item.fieldStr("cate_name")),
                    online = item.fieldLong("online")
                )
            )
        }
        val totalPages = data.fieldInt("numPages", 0)
        val hasMore = if (totalPages > 0) safePage < totalPages else cards.size >= 20
        return LivePage(cards, hasMore)
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = "https://api.live.bilibili.com/xlive/web-interface/v1/second/getList?platform=web" +
            "&parent_area_id=" + encodeUrl(area.parentId) +
            "&area_id=" + encodeUrl(area.id) + "&page=" + safePage
        val root = try {
            LiveHttp.json(url, biliLiveHeaders())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 该端点在桌面/机房 IP 上会被风控（实测 {"code":-352}），退化成分区名关键词检索
            return search(area.name, safePage, auth)
        }
        if (root.fieldInt("code", -1) != 0) return search(area.name, safePage, auth)
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val list = data.fieldArr("list") ?: data.fieldArr("room_list")
            ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val room = list.objAt(i) ?: continue
            val roomId = room.stringOrEmpty("roomid")
            if (roomId.isEmpty() || roomId == "0") continue
            val title = room.fieldStr("title")
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_BILIBILI,
                    roomId = roomId,
                    title = title,
                    anchor = room.fieldStr("uname"),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = secureUrl(room.fieldStr("cover"))
                        ?: secureUrl(room.fieldStr("user_cover"))
                        ?: secureUrl(room.fieldStr("system_cover")),
                    avatarUrl = secureUrl(room.fieldStr("face")),
                    area = room.fieldStr("area_name").ifEmpty { room.fieldStr("area_v2_name") },
                    online = room.fieldLong("online")
                )
            )
        }
        val flag = data.fieldInt("has_more", -1)
        val hasMore = if (flag >= 0) flag == 1 else list.size() >= 20
        return LivePage(cards, hasMore)
    }

    private fun biliLiveHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = LiveHttp.BILI_REFERER, ua = MOBILE_UA)

    /** 搜索接口实测：带 Referer: https://search.bilibili.com/ 会被风控打成 412，这里刻意不给 referer。 */
    private fun biliSearchHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = null, ua = MOBILE_UA)

    /* ------------------------------------------------------------ 纯函数（测试用） */

    fun roomUrl(roomId: String): String = "https://live.bilibili.com/$roomId"

    /** 链接 → 房间号（live.bilibili.com/5440、/h5/5440、/blanc/5440 都能取到）。 */
    fun roomIdFromUrl(url: String): String? {
        val afterHost = url.substringAfter("://", url)
        val path = afterHost.substringBefore('?').substringBefore('#').substringAfter('/', "")
        val segments = path.split('/').filter { it.isNotBlank() }
        segments.lastOrNull { segment -> segment.all { it.isDigit() } }?.let { return it }
        for (i in segments.indices.reversed()) {
            val digits = segments[i].filter { it.isDigit() }
            if (digits.isNotEmpty()) return digits
        }
        return null
    }

    fun parseRoomInit(root: JsonObject): String? {
        if (root.fieldInt("code", -1) != 0) return null
        val data = root.fieldObj("data") ?: return null
        val roomId = data.fieldLong("room_id") ?: return null
        return if (roomId > 0L) roomId.toString() else null
    }

    fun parseRoomBaseInfo(root: JsonObject, roomId: String, sourceUrl: String): LiveRoom {
        if (root.fieldInt("code", -1) != 0) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val item = root.fieldObj("data")?.fieldObj("by_room_ids")?.fieldObj(roomId)
            ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val status = item.fieldInt("live_status", 0)
        return LiveRoom(
            platform = LiveHttp.PLATFORM_BILIBILI,
            roomId = roomId,
            title = item.fieldStr("title"),
            anchor = item.fieldStr("uname"),
            sourceUrl = sourceUrl,
            coverUrl = item.fieldStr("cover").ifBlank { null },
            area = item.fieldStr("area_name").ifBlank { null },
            online = item.fieldLong("online"),
            isLiving = status == 1
        )
    }

    fun parsePlayInfo(text: String): List<LiveStream> {
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw LiveException(LiveErrorCode.BILI_API)
        if (root.fieldInt("code", -1) != 0) {
            throw LiveException(LiveErrorCode.BILI_API, root.fieldInt("code", -1))
        }
        return streamsOf(root)
    }

    private fun parsePlayInfoObj(root: JsonObject): List<LiveStream> {
        if (root.fieldInt("code", -1) != 0) return emptyList()
        return streamsOf(root)
    }

    private fun streamsOf(root: JsonObject): List<LiveStream> {
        val playurl = root.fieldObj("data")
            ?.fieldObj("playurl_info")
            ?.fieldObj("playurl") ?: return emptyList()

        val qnDesc = HashMap<Int, String>()
        val descArr = playurl.fieldArr("g_qn_desc")
        if (descArr != null) {
            for (i in 0 until descArr.size()) {
                val item = descArr.objAt(i) ?: continue
                qnDesc[item.fieldInt("qn", 0)] = item.fieldStr("desc")
            }
        }

        val out = ArrayList<LiveStream>()
        val streamArr = playurl.fieldArr("stream") ?: return emptyList()
        for (i in 0 until streamArr.size()) {
            val stream = streamArr.objAt(i) ?: continue
            val protocol = stream.fieldStr("protocol_name")
            val formatArr = stream.fieldArr("format") ?: continue
            for (f in 0 until formatArr.size()) {
                val format = formatArr.objAt(f) ?: continue
                val formatName = format.fieldStr("format_name")
                val mime = if (formatName == "ts" || protocol == "http_hls") LiveHttp.HLS_MIME else LiveHttp.FLV_MIME
                val codecArr = format.fieldArr("codec") ?: continue
                for (c in 0 until codecArr.size()) {
                    val codec = codecArr.objAt(c) ?: continue
                    val baseUrl = codec.fieldStr("base_url")
                    if (baseUrl.isEmpty()) continue
                    val qn = codec.fieldInt("current_qn", 0)
                    val quality = qnDesc[qn]?.takeIf { it.isNotBlank() } ?: qn.toString()
                    val urlArr = codec.fieldArr("url_info") ?: continue
                    for (u in 0 until urlArr.size()) {
                        val info = urlArr.objAt(u) ?: continue
                        val host = info.fieldStr("host")
                        if (host.isEmpty()) continue
                        out += LiveStream(
                            url = host + baseUrl + info.fieldStr("extra"),
                            mimeType = mime,
                            quality = quality,
                            headers = ExtractHttp.headers(referer = LiveHttp.BILI_REFERER)
                        )
                    }
                }
            }
        }
        val sorted = out.sortedBy { if (it.isHls) 0 else 1 }
        return sorted.distinctBy { it.url }
    }
}
