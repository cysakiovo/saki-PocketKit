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
import kotlinx.coroutines.CancellationException

/**
 * 斗鱼直播平台。
 *
 * 房间信息走 /betard/<rid>（需 Referer: https://www.douyu.com/<rid>）。
 * 播放地址走 /lapi/live/getH5PlayV1/<rid>：签名由 [DouyuSigner] 按纯参考移植的
 * getEncryption + MD5 迭代实现；按 multirates × cdnsWithName 拉取全部清晰度/线路。
 */
object DouyuLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_DOUYU

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.LOGIN,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val API_ROOM = "https://www.douyu.com/betard/"
    private const val DIRECTORY_URL = "https://www.douyu.com/directory/all"
    private const val LIST_URL = "https://www.douyu.com/gapi/rkc/directory/0_0/"
    private const val AREA_LIST_URL = "https://www.douyu.com/gapi/rkc/directory"
    private const val SEARCH_URL = "https://www.douyu.com/japi/search/api/searchShow"
    private const val AVATAR_BASE = "https://apic.douyucdn.cn/upload/"

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "douyu.com")

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        loadRoom(url)

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val room = loadRoom(url)
        return try {
            val playData = DouyuSigner.requestPlayData(room.roomId)
            val streams = DouyuSigner.resolveStreams(room.roomId, playData)
            LiveSession(room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
        } catch (e: LiveException) {
            LiveSession(room, emptyList(), e.code)
        }
    }

    private suspend fun loadRoom(url: String): LiveRoom {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val headers = ExtractHttp.headers(referer = "https://www.douyu.com/" + roomId)
        val root = LiveHttp.json(API_ROOM + roomId, headers)
        return parseBetard(root, roomId, url)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val playData = DouyuSigner.requestPlayData(room.roomId)
        return DouyuSigner.parseRates(playData).map { LiveQuality(it.rate.toString(), it.label) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val playData = DouyuSigner.requestPlayData(room.roomId)
        val onlyRate = if (quality.isAll) {
            null
        } else {
            DouyuSigner.parseRates(playData).firstOrNull {
                it.rate.toString() == quality.id || it.label == quality.label
            }
        }
        return DouyuSigner.resolveStreams(room.roomId, playData, onlyRate)
    }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val root = LiveHttp.json(LIST_URL + safePage, auth.headersFor(key, douyuHeaders()))
        return LivePage(parseDouyu(root), true)
    }

    private fun parseDouyu(root: JsonObject): List<LiveCard> {
        val data = root.fieldObj("data") ?: return emptyList()
        val list = data.fieldArr("rl") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                val roomId = item.fieldInt("rid", 0).takeIf { it > 0 }?.toString()
                    ?: item.fieldStr("rid").takeIf { it.isNotBlank() }
                    ?: continue
                val anchor = item.fieldStr("nn")
                val title = item.fieldStr("rn").ifBlank { anchor }
                val avatarPath = item.fieldStr("av")
                val cover = item.fieldStr("rs16").ifBlank { item.fieldStr("rs1") }.ifBlank { null }
                val area = item.fieldStr("c2name_display").ifBlank { item.fieldStr("c2name") }.ifBlank { null }
                add(
                    LiveCard(
                        platform = LiveHttp.PLATFORM_DOUYU,
                        roomId = roomId,
                        title = title,
                        anchor = anchor,
                        sourceUrl = roomUrl(roomId),
                        coverUrl = cover,
                        avatarUrl = avatarPath.takeIf { it.isNotBlank() }
                            ?.let { AVATAR_BASE + it.removePrefix("/") + "_big.jpg" },
                        area = area,
                        online = item.fieldLong("ol")
                    )
                )
            }
        }.distinctBy { it.roomId }
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        // 斗鱼的 getC2List JSON 接口实测恒返回空，唯一可用的分区树藏在 /directory/all 的 HTML 里
        val html = ExtractHttp.getText(DIRECTORY_URL, douyuHeaders())
        val arrayText = extractJsonArray(html, "\"cateList\":")
            ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val root = extract { ExtractHttp.parseObject("{\"list\":" + arrayText + "}") }
            ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val groups = root.fieldArr("list") ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val result = ArrayList<LiveAreaGroup>(groups.size())
        for (i in 0 until groups.size()) {
            val group = groups.objAt(i) ?: continue
            val groupName = group.fieldStr("cn1")
            val subs = group.fieldArr("list") ?: continue
            val areas = ArrayList<LiveAreaItem>(subs.size())
            for (j in 0 until subs.size()) {
                val sub = subs.objAt(j) ?: continue
                val cid1 = sub.stringOrEmpty("cid1")
                val cid2 = sub.stringOrEmpty("cid2")
                val name = sub.fieldStr("cn2")
                if (cid1.isEmpty() || cid2.isEmpty() || name.isEmpty()) continue
                areas.add(LiveAreaItem(id = cid2, name = name, group = groupName, parentId = cid1))
            }
            if (areas.isNotEmpty()) result.add(LiveAreaGroup(name = groupName, areas = areas))
        }
        if (result.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return result
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = SEARCH_URL + "?kw=" + encodeUrl(keyword) + "&page=" + safePage + "&pageSize=20"
        val root = LiveHttp.json(url, auth.headersFor(key, douyuSearchHeaders()))
        val error = root.fieldInt("error", -1)
        if (error != 0) throw LiveException(LiveErrorCode.SEARCH_BUSY)
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val list = data.fieldArr("relateShow") ?: data.fieldArr("list")
            ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val roomId = item.stringOrEmpty("rid").ifEmpty { item.stringOrEmpty("roomId") }
            if (roomId.isEmpty() || roomId == "0") continue
            val title = item.fieldStr("roomName").ifEmpty { item.fieldStr("rn") }
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_DOUYU,
                    roomId = roomId,
                    title = title,
                    anchor = item.fieldStr("nickName").ifEmpty { item.fieldStr("nn") },
                    sourceUrl = roomUrl(roomId),
                    coverUrl = secureUrl(item.fieldStr("roomSrc"))
                        ?: secureUrl(item.fieldStr("rs16"))
                        ?: secureUrl(item.fieldStr("avatar")),
                    area = item.fieldStr("cateName").ifEmpty { item.fieldStr("c2name") },
                    online = parseCnNumber(item.fieldStr("hot"))
                        ?: item.fieldLong("ol")
                )
            )
        }
        val totalPages = data.fieldInt("pgcnt", 0)
        val hasMore = if (totalPages > 0) safePage < totalPages else cards.size >= 20
        return LivePage(cards, hasMore)
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = AREA_LIST_URL + "/" + encodeUrl(area.parentId) + "_" + encodeUrl(area.id) + "/" + safePage
        val root = LiveHttp.json(url, douyuHeaders())
        if (root.fieldInt("code", 0) != 0) throw LiveException(LiveErrorCode.SEARCH_BUSY)
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val list = data.fieldArr("rl") ?: return LivePage(emptyList(), false)
        val filtered = ArrayList<JsonObject>(list.size())
        val fallback = ArrayList<JsonObject>(list.size())
        for (i in 0 until list.size()) {
            val room = list.objAt(i) ?: continue
            fallback.add(room)
            // 斗鱼这个接口不严格按 cid2 过滤（实测 1_1 里混着 270/6/3），客户端再筛一遍
            if (room.stringOrEmpty("cid2") == area.id) filtered.add(room)
        }
        val source = if (filtered.isNotEmpty()) filtered else fallback
        val cards = ArrayList<LiveCard>(source.size)
        for (room in source) {
            val roomId = room.stringOrEmpty("rid")
            if (roomId.isEmpty() || roomId == "0") continue
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_DOUYU,
                    roomId = roomId,
                    title = room.fieldStr("rn"),
                    anchor = room.fieldStr("nn"),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = douyuCover(room),
                    avatarUrl = douyuAvatar(room),
                    area = room.fieldStr("c2name_display").ifEmpty { room.fieldStr("c2name") },
                    online = room.fieldLong("ol")
                )
            )
        }
        val totalPages = data.fieldInt("pgcnt", 0)
        val hasMore = if (totalPages > 0) safePage < totalPages else cards.size >= 20
        return LivePage(cards, hasMore)
    }

    private fun douyuHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "https://www.douyu.com/directory/all")

    private fun douyuSearchHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "https://www.douyu.com/search/")

    private fun douyuCover(room: JsonObject): String? =
        secureUrl(room.fieldStr("rs16"))
            ?: secureUrl(room.fieldStr("rs1"))
            ?: secureUrl(room.fieldStr("av"))

    private fun douyuAvatar(room: JsonObject): String? {
        val avatar = room.fieldStr("av")
        if (avatar.isEmpty()) return null
        val full = if (avatar.startsWith("http")) avatar else AVATAR_BASE + avatar.removePrefix("/")
        return secureUrl(full)
    }

    /* ------------------------------------------------------------ 纯函数（测试用） */

    fun roomUrl(roomId: String): String = "https://www.douyu.com/$roomId"

    fun roomIdFromUrl(url: String): String? {
        val u = LiveHttp.asUrl(url)
        val fromQuery = ExtractHttp.queryParam(u, "rid")
        if (fromQuery != null && fromQuery.isNotEmpty() && fromQuery.all { it.isDigit() }) return fromQuery
        return LiveHttp.pathId(u)
    }

    fun parseBetard(root: JsonObject, roomId: String, sourceUrl: String): LiveRoom {
        val room = root.fieldObj("room") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val rates = ArrayList<String>()
        val multi = room.fieldArr("multirates")
        if (multi != null) {
            for (i in 0 until multi.size()) {
                val name = multi.objAt(i)?.fieldStr("name") ?: continue
                if (name.isNotBlank()) rates += name
            }
        }
        return LiveRoom(
            platform = LiveHttp.PLATFORM_DOUYU,
            roomId = roomId,
            title = room.fieldStr("room_name"),
            anchor = room.fieldStr("nickname"),
            sourceUrl = sourceUrl,
            coverUrl = room.fieldStr("rs1").ifBlank { null },
            online = room.fieldLong("online"),
            isLiving = room.fieldInt("show_status", 0) == 1,
            nativeQualities = rates
        )
    }

    /**
     * 纯函数：getH5PlayV1 的 JSON → 可播放流。
     * 阶段 1 接入签名后使用；当前保留解析供离线测试。
     */
    fun parseH5PlayV1(root: JsonObject): List<LiveStream> {
        if (root.fieldInt("error", -1) != 0) return emptyList()
        val data = root.fieldObj("data") ?: return emptyList()
        val out = ArrayList<LiveStream>()
        val direct = data.fieldStr("url")
        if (direct.startsWith("http")) out += streamOf(direct)
        val base = data.fieldStr("rtmp_url")
        val live = data.fieldStr("rtmp_live")
        if (base.startsWith("http") && live.isNotEmpty()) {
            out += streamOf(base.trimEnd('/') + "/" + live.trimStart('/'))
        }
        return out.distinctBy { it.url }
    }

    private fun streamOf(url: String): LiveStream {
        val hls = url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
            url.contains(".m3u8?", ignoreCase = true)
        return LiveStream(
            url = url,
            mimeType = if (hls) LiveHttp.HLS_MIME else LiveHttp.FLV_MIME,
            quality = "",
            headers = ExtractHttp.headers(referer = LiveHttp.DOUYU_REFERER)
        )
    }
}
