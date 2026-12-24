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
import kotlinx.coroutines.CancellationException

/**
 * 虎牙直播平台。
 *
 * 接口：https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=<数字房间号>&showSecret=1
 * 坑 1：UA 必须是 iPhone 微信内置浏览器（LiveHttp.HUYA_UA），普通桌面 UA 拿到的是空壳。
 * 坑 2：roomid 只认数字 profileRoom（如 441195），把语聊 vanity 名塞进去会返回 422。
 * 坑 3：接口给的 HLS 线路实测 403，FLV 线路 302 后 200 可拉流，所以 FLV 排前面。
 */
object HuyaLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_HUYA

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.LOGIN,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val API_PROFILE = "https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid="
    private const val HOME_URL = "https://www.huya.com/"
    private const val LIST_URL = "https://www.huya.com/cache.php?m=LiveList&do=getLiveListByPage&tagAll=0"
    private const val SEARCH_URL = "https://www.huya.com/search?keyword="

    private val GAME_LINK_RE = Regex("https://www\\.huya\\.com/g/([0-9]+)\"[^>]*>([^<]{1,20})</a>")
    private val SEARCH_ROOM_RE = Regex("https://www\\.huya\\.com/([0-9]{4,})")
    private val SEARCH_TITLE_RE = Regex("class=\"title[^\"]*\"[^>]*?title=\"([^\"]*)\"")
    private val SEARCH_NICK_RE = Regex("class=\"nick\"[^>]*?title=\"([^\"]*)\"")
    private val SEARCH_COVER_RE = Regex("<img[^>]+?(?:data-original|src)=\"(https?://[^\"]+)\"")
    private val SEARCH_AREA_RE = Regex("href=\"https://www\\.huya\\.com/g/([0-9]+)\"[^>]*?title=\"([^\"]*)\"")
    private val SEARCH_ONLINE_RE = Regex("class=\"js-num\"[^>]*?>([^<]+)<")

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "huya.com")

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        loadProfile(url).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession = loadProfile(url)

    private suspend fun loadProfile(url: String): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.HUYA_NUMERIC)
        val root = LiveHttp.json(API_PROFILE + roomId + "&showSecret=1", liveHeaders())
        return parseProfileRoom(root, roomId, url)
    }

    private fun liveHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER, ua = LiveHttp.HUYA_UA)

    /**
     * 网页 HTML（首页分区、搜索结果）必须用桌面 UA：微信 UA 会被跳去手机版（链接变成
     * //m.huya.com/g/...，搜索页也不再返回 SSR 卡片）。房间 / 推荐 / 分区列表等 JSON 接口
     * 仍用 liveHeaders() 的微信 UA。
     */
    private fun webHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER, ua = ExtractHttp.BROWSER_UA)

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(it, it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val all = loadProfile(room.sourceUrl).streams
        if (quality.isAll) return all
        return all.filter { it.quality == quality.label || it.quality == quality.id }
    }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val root = LiveHttp.json(LIST_URL + "&page=" + safePage, auth.headersFor(key, liveHeaders()))
        return LivePage(parseHuya(root), true)
    }

    private fun parseHuya(root: JsonObject): List<LiveCard> {
        val data = root.fieldObj("data") ?: return emptyList()
        val list = data.fieldArr("datas") ?: data.fieldArr("liveList") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                val roomId = item.fieldStr("profileRoom").takeIf { it.isNotBlank() }
                    ?: item.fieldInt("profileRoom", 0).takeIf { it > 0 }?.toString()
                    ?: continue
                val anchor = item.fieldStr("nick")
                val roomName = item.fieldStr("roomName")
                val title = roomName.ifBlank { anchor }
                val cover = item.fieldStr("screenshot").ifBlank { null }?.toSecureUrl()
                val online = item.fieldLong("totalCount") ?: item.fieldStr("totalCount").toLongOrNull()
                add(
                    LiveCard(
                        platform = LiveHttp.PLATFORM_HUYA,
                        roomId = roomId,
                        title = title,
                        anchor = anchor,
                        sourceUrl = roomUrl(roomId),
                        coverUrl = cover,
                        avatarUrl = item.fieldStr("avatar180").ifBlank { null },
                        area = item.fieldStr("gameFullName").ifBlank { null },
                        online = online
                    )
                )
            }
        }.distinctBy { it.roomId }
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val html = ExtractHttp.getText(HOME_URL, webHeaders())
        return parseAreas(html)
    }

    /** 从桌面版首页 HTML 里取游戏分区链接；没有匹配时抛 SEARCH_GENERIC（保持原有错误码）。 */
    internal fun parseAreas(html: String): List<LiveAreaGroup> {
        val seen = HashSet<String>()
        val areas = ArrayList<LiveAreaItem>()
        for (match in GAME_LINK_RE.findAll(html)) {
            val gameId = match.groupValues[1]
            val name = match.groupValues[2].trim()
            if (gameId.isEmpty() || name.isEmpty()) continue
            if (!seen.add(gameId)) continue
            areas.add(LiveAreaItem(id = gameId, name = name, group = "", parentId = gameId))
            if (areas.size >= 30) break
        }
        if (areas.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return listOf(LiveAreaGroup(name = "", areas = areas))
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        // 虎牙没有公开 JSON 搜索接口，走桌面版 SSR 页面解析；page 参数无效，只取第一页
        val html = ExtractHttp.getText(SEARCH_URL + encodeUrl(keyword), auth.headersFor(key, webHeaders()))
        return parseSearch(html)
    }

    internal fun parseSearch(html: String): LivePage {
        val chunks = html.split("class=\"game-live-item\"")
        val cards = ArrayList<LiveCard>(chunks.size)
        val seen = HashSet<String>()
        for (index in 1 until chunks.size) {
            val chunk = chunks[index].take(6000)
            val roomId = SEARCH_ROOM_RE.find(chunk)?.groupValues?.get(1) ?: continue
            if (!seen.add(roomId)) continue
            val title = SEARCH_TITLE_RE.find(chunk)?.groupValues?.get(1) ?: ""
            val anchor = SEARCH_NICK_RE.find(chunk)?.groupValues?.get(1) ?: ""
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_HUYA,
                    roomId = roomId,
                    title = unescapeHtml(title),
                    anchor = unescapeHtml(anchor),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = SEARCH_COVER_RE.find(chunk)?.groupValues?.get(1),
                    area = unescapeHtml(SEARCH_AREA_RE.find(chunk)?.groupValues?.get(2) ?: ""),
                    online = parseCnNumber(SEARCH_ONLINE_RE.find(chunk)?.groupValues?.get(1) ?: "")
                )
            )
        }
        return LivePage(cards, false)
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = LIST_URL + "&page=" + safePage + "&gameId=" + encodeUrl(area.id)
        val root = LiveHttp.json(url, liveHeaders())
        if (root.fieldInt("status", 0) != 200) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val list = data.fieldArr("datas") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val room = list.objAt(i) ?: continue
            val roomId = room.stringOrEmpty("profileRoom")
            if (roomId.isEmpty() || roomId == "0") continue
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_HUYA,
                    roomId = roomId,
                    title = room.fieldStr("roomName"),
                    anchor = room.fieldStr("nick"),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = secureUrl(room.fieldStr("screenshot")),
                    avatarUrl = secureUrl(room.fieldStr("avatar180")),
                    area = room.fieldStr("gameFullName").ifEmpty { room.fieldStr("gameHostName") },
                    online = room.fieldLong("totalCount")
                )
            )
        }
        val totalPages = data.fieldInt("totalPage", 0)
        val hasMore = if (totalPages > 0) safePage < totalPages else cards.size >= 100
        return LivePage(cards, hasMore)
    }

    /* ------------------------------------------------------------ 纯函数（测试用） */

    fun roomUrl(roomId: String): String = "https://www.huya.com/$roomId"

    fun roomIdFromUrl(url: String): String? = LiveHttp.pathId(url)

    fun parseProfileRoom(root: JsonObject, roomId: String, sourceUrl: String): LiveSession {
        val status = root.fieldInt("status", 0)
        if (status != 200) throw LiveException(LiveErrorCode.ROOM_MISSING, status)
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val liveData = data.fieldObj("liveData")
        val profileInfo = data.fieldObj("profileInfo")
        val living = data.fieldStr("liveStatus") == "ON" || data.fieldStr("realLiveStatus") == "ON"
        val room = LiveRoom(
            platform = LiveHttp.PLATFORM_HUYA,
            roomId = roomId,
            title = liveData.fieldStr("roomName").ifBlank { liveData.fieldStr("introduction") },
            anchor = profileInfo.fieldStr("nick"),
            sourceUrl = sourceUrl,
            coverUrl = liveData.fieldStr("avatar180").ifBlank { profileInfo.fieldStr("avatar180") }.ifBlank { null },
            area = liveData.fieldStr("sGameFullName").ifBlank { null },
            online = liveData.fieldLong("lTotalCount"),
            isLiving = living,
            nativeQualities = rateNames(data)
        )
        return LiveSession(room, parseStreams(data), null)
    }

    fun parseStreams(data: JsonObject): List<LiveStream> {
        val stream = data.fieldObj("stream") ?: return emptyList()
        val bestRate = rateNames(data).firstOrNull() ?: ""
        val out = ArrayList<LiveStream>()
        out += linesOf(stream.fieldObj("flv")?.fieldArr("multiLine"), LiveHttp.FLV_MIME, bestRate)
        out += linesOf(stream.fieldObj("hls")?.fieldArr("multiLine"), LiveHttp.HLS_MIME, bestRate)
        return out.distinctBy { it.url }
    }

    fun rateNames(data: JsonObject): List<String> {
        val out = ArrayList<String>()
        val stream = data.fieldObj("stream") ?: return out
        val keys = listOf("flv", "hls")
        for (key in keys) {
            val arr = stream.fieldObj(key)?.fieldArr("rateArray") ?: continue
            for (i in 0 until arr.size()) {
                val name = arr.objAt(i)?.fieldStr("sDisplayName") ?: continue
                if (name.isNotBlank() && name !in out) out += name
            }
        }
        return out
    }

    private fun linesOf(arr: JsonArray?, mime: String, rate: String): List<LiveStream> {
        if (arr == null) return emptyList()
        val out = ArrayList<LiveStream>()
        for (i in 0 until arr.size()) {
            val line = arr.objAt(i) ?: continue
            val url = line.fieldStr("url")
            if (!url.startsWith("http")) continue
            val cdn = line.fieldStr("cdnType")
            val label = listOf(rate, cdn).filter { it.isNotBlank() }.joinToString(" · ")
            out += LiveStream(
                url = url,
                mimeType = mime,
                quality = label,
                headers = ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER)
            )
        }
        return out
    }
}
