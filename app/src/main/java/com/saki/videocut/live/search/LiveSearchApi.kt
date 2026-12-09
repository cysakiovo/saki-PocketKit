package com.saki.videocut.live.search

import com.google.gson.JsonObject
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import com.saki.videocut.R
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveCard
import com.saki.videocut.live.LiveCatalog
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.fieldArr
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt

/**
 * 直播间检索的网络层。
 *
 * 只对三个 A 档、且确实有公开检索能力的平台开放（B 站 / 斗鱼 / 虎牙）；
 * 其余 31 个 B 档源 [com.saki.videocut.live.source.LiveTier.B] playable=false 且没有公开接口，
 * [supports] 直接返回 false，调用方据此走「该平台暂不支持搜索」提示，一个请求都不发。
 *
 * 各端点的实测结论见 docs/handoff/H-live-search.md，这里只留必要的注释。
 */
object LiveSearchApi {

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; SM-G991B Build/TP1A.220624.014) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private const val BILI_AREA_URL = "https://api.live.bilibili.com/room/v1/Area/getList?parent_id=0"
    private const val BILI_ROOM_URL =
        "https://api.live.bilibili.com/xlive/web-interface/v1/second/getList?platform=web"
    private const val BILI_SEARCH_URL =
        "https://api.bilibili.com/x/web-interface/search/type?search_type=live_room"
    private const val DOUYU_DIRECTORY_URL = "https://www.douyu.com/directory/all"
    private const val DOUYU_LIST_URL = "https://www.douyu.com/gapi/rkc/directory"
    private const val DOUYU_SEARCH_URL = "https://www.douyu.com/japi/search/api/searchShow"
    private const val HUYA_HOME_URL = "https://www.huya.com/"
    private const val HUYA_LIST_URL =
        "https://www.huya.com/cache.php?m=LiveList&do=getLiveListByPage&tagAll=0"
    private const val HUYA_SEARCH_URL = "https://www.huya.com/search?keyword="

    /** 该平台是否支持检索。 */
    fun supports(platform: String): Boolean = when (platform) {
        LiveHttp.PLATFORM_BILIBILI, LiveHttp.PLATFORM_DOUYU, LiveHttp.PLATFORM_HUYA -> true
        else -> false
    }

    /** 该平台是否有「分区」入口（三个平台都有）。 */
    fun supportsAreas(platform: String): Boolean = supports(platform)

    // ------------------------------------------------------------------ 分区列表

    suspend fun loadAreas(platform: String): List<LiveAreaGroup> = when (platform) {
        LiveHttp.PLATFORM_BILIBILI -> bilibiliAreas()
        LiveHttp.PLATFORM_DOUYU -> douyuAreas()
        LiveHttp.PLATFORM_HUYA -> huyaAreas()
        else -> emptyList()
    }

    private suspend fun bilibiliAreas(): List<LiveAreaGroup> {
        val root = LiveHttp.json(BILI_AREA_URL, biliLiveHeaders())
        if (root.fieldInt("code", -1) != 0) throw LiveException(R.string.live_search_error_generic)
        val groups = root.fieldArr("data") ?: throw LiveException(R.string.live_search_error_generic)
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
                    LiveAreaItem(
                        id = areaId,
                        name = areaName,
                        group = groupName,
                        parentId = groupId
                    )
                )
            }
            if (areas.isNotEmpty()) result.add(LiveAreaGroup(name = groupName, areas = areas))
        }
        if (result.isEmpty()) throw LiveException(R.string.live_search_error_generic)
        return result
    }

    private suspend fun douyuAreas(): List<LiveAreaGroup> {
        // 斗鱼的 getC2List JSON 接口实测恒返回空，唯一可用的分区树藏在 /directory/all 的 HTML 里
        val html = ExtractHttp.getText(DOUYU_DIRECTORY_URL, douyuHeaders())
        val arrayText = extractJsonArray(html, "\"cateList\":")
            ?: throw LiveException(R.string.live_search_error_generic)
        val root = extract { ExtractHttp.parseObject("{\"list\":" + arrayText + "}") }
            ?: throw LiveException(R.string.live_search_error_generic)
        val groups = root.fieldArr("list") ?: throw LiveException(R.string.live_search_error_generic)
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
                areas.add(
                    LiveAreaItem(id = cid2, name = name, group = groupName, parentId = cid1)
                )
            }
            if (areas.isNotEmpty()) result.add(LiveAreaGroup(name = groupName, areas = areas))
        }
        if (result.isEmpty()) throw LiveException(R.string.live_search_error_generic)
        return result
    }

    private suspend fun huyaAreas(): List<LiveAreaGroup> {
        // 虎牙没有公开的分区 JSON：首页 HTML 里的 /g/<gameId> 链接是唯一稳定的清单（16 个）
        val html = ExtractHttp.getText(HUYA_HOME_URL, huyaHeaders())
        val seen = HashSet<String>()
        val areas = ArrayList<LiveAreaItem>()
        for (match in HUYA_GAME_LINK_RE.findAll(html)) {
            val gameId = match.groupValues[1]
            val name = match.groupValues[2].trim()
            if (gameId.isEmpty() || name.isEmpty()) continue
            if (!seen.add(gameId)) continue
            areas.add(LiveAreaItem(id = gameId, name = name, group = "", parentId = gameId))
            if (areas.size >= 30) break
        }
        if (areas.isEmpty()) throw LiveException(R.string.live_search_error_generic)
        return listOf(LiveAreaGroup(name = "", areas = areas))
    }

    // ------------------------------------------------------------------ 检索

    suspend fun search(platform: String, target: LiveSearchTarget, page: Int): LiveSearchPage {
        val safePage = if (page < 1) 1 else page
        return when (target) {
            is LiveSearchTarget.Keyword -> when (platform) {
                LiveHttp.PLATFORM_BILIBILI -> bilibiliKeyword(target.keyword, safePage)
                LiveHttp.PLATFORM_DOUYU -> douyuKeyword(target.keyword, safePage)
                LiveHttp.PLATFORM_HUYA -> huyaKeyword(target.keyword)
                else -> throw LiveException(R.string.live_search_unsupported)
            }

            is LiveSearchTarget.Area -> when (platform) {
                LiveHttp.PLATFORM_BILIBILI -> bilibiliAreaRooms(target.item, safePage)
                LiveHttp.PLATFORM_DOUYU -> douyuAreaRooms(target.item, safePage)
                LiveHttp.PLATFORM_HUYA -> huyaAreaRooms(target.item, safePage)
                else -> throw LiveException(R.string.live_search_unsupported)
            }
        }
    }

    // ---------- B 站

    private suspend fun bilibiliKeyword(keyword: String, page: Int): LiveSearchPage {
        val url = BILI_SEARCH_URL + "&keyword=" + encode(keyword) + "&page=" + page
        val root = LiveHttp.json(url, biliSearchHeaders())
        if (root.fieldInt("code", -1) != 0) throw LiveException(R.string.live_search_error_busy)
        val data = root.fieldObj("data") ?: return LiveSearchPage(emptyList(), false)
        val list = data.fieldArr("result") ?: return LiveSearchPage(emptyList(), false)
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
                    sourceUrl = LiveCatalog.sourceUrl(LiveHttp.PLATFORM_BILIBILI, roomId),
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
        val hasMore = if (totalPages > 0) page < totalPages else cards.size >= 20
        return LiveSearchPage(cards, hasMore)
    }

    private suspend fun bilibiliAreaRooms(item: LiveAreaItem, page: Int): LiveSearchPage {
        val url = BILI_ROOM_URL + "&parent_area_id=" + encode(item.parentId) +
            "&area_id=" + encode(item.id) + "&page=" + page
        val root = try {
            LiveHttp.json(url, biliLiveHeaders())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 该端点在桌面/机房 IP 上会被风控（实测 {"code":-352}），退化成分区名关键词检索
            return bilibiliKeyword(item.name, page)
        }
        if (root.fieldInt("code", -1) != 0) return bilibiliKeyword(item.name, page)
        val data = root.fieldObj("data") ?: return LiveSearchPage(emptyList(), false)
        val list = data.fieldArr("list") ?: data.fieldArr("room_list")
            ?: return LiveSearchPage(emptyList(), false)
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
                    sourceUrl = LiveCatalog.sourceUrl(LiveHttp.PLATFORM_BILIBILI, roomId),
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
        return LiveSearchPage(cards, hasMore)
    }

    // ---------- 斗鱼

    private suspend fun douyuKeyword(keyword: String, page: Int): LiveSearchPage {
        val url = DOUYU_SEARCH_URL + "?kw=" + encode(keyword) + "&page=" + page + "&pageSize=20"
        val root = LiveHttp.json(url, douyuSearchHeaders())
        val error = root.fieldInt("error", -1)
        if (error != 0) throw LiveException(R.string.live_search_error_busy)
        val data = root.fieldObj("data") ?: return LiveSearchPage(emptyList(), false)
        val list = data.fieldArr("relateShow") ?: data.fieldArr("list")
            ?: return LiveSearchPage(emptyList(), false)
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
                    sourceUrl = LiveCatalog.sourceUrl(LiveHttp.PLATFORM_DOUYU, roomId),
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
        val hasMore = if (totalPages > 0) page < totalPages else cards.size >= 20
        return LiveSearchPage(cards, hasMore)
    }

    private suspend fun douyuAreaRooms(item: LiveAreaItem, page: Int): LiveSearchPage {
        val url = DOUYU_LIST_URL + "/" + encode(item.parentId) + "_" + encode(item.id) + "/" + page
        val root = LiveHttp.json(url, douyuHeaders())
        if (root.fieldInt("code", 0) != 0) throw LiveException(R.string.live_search_error_busy)
        val data = root.fieldObj("data") ?: return LiveSearchPage(emptyList(), false)
        val list = data.fieldArr("rl") ?: return LiveSearchPage(emptyList(), false)
        val filtered = ArrayList<JsonObject>(list.size())
        val fallback = ArrayList<JsonObject>(list.size())
        for (i in 0 until list.size()) {
            val room = list.objAt(i) ?: continue
            fallback.add(room)
            // 斗鱼这个接口不严格按 cid2 过滤（实测 1_1 里混着 270/6/3），客户端再筛一遍更干净
            if (room.stringOrEmpty("cid2") == item.id) filtered.add(room)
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
                    sourceUrl = LiveCatalog.sourceUrl(LiveHttp.PLATFORM_DOUYU, roomId),
                    coverUrl = douyuCover(room),
                    avatarUrl = douyuAvatar(room),
                    area = room.fieldStr("c2name_display").ifEmpty { room.fieldStr("c2name") },
                    online = room.fieldLong("ol")
                )
            )
        }
        val totalPages = data.fieldInt("pgcnt", 0)
        val hasMore = if (totalPages > 0) page < totalPages else cards.size >= 20
        return LiveSearchPage(cards, hasMore)
    }

    // ---------- 虎牙

    private suspend fun huyaKeyword(keyword: String): LiveSearchPage {
        // 虎牙没有公开 JSON 搜索接口，走 SSR 页面解析；实测 page 参数无效，只取第一页，故 hasMore 恒为 false
        val html = ExtractHttp.getText(HUYA_SEARCH_URL + encode(keyword), huyaHeaders())
        val chunks = html.split("class=\"game-live-item\"")
        val cards = ArrayList<LiveCard>(chunks.size)
        val seen = HashSet<String>()
        for (index in 1 until chunks.size) {
            val chunk = chunks[index].take(6000)
            val roomId = HUYA_ROOM_RE.find(chunk)?.groupValues?.get(1) ?: continue
            if (!seen.add(roomId)) continue
            val title = HUYA_TITLE_RE.find(chunk)?.groupValues?.get(1) ?: ""
            val anchor = HUYA_NICK_RE.find(chunk)?.groupValues?.get(1) ?: ""
            cards.add(
                LiveCard(
                    platform = LiveHttp.PLATFORM_HUYA,
                    roomId = roomId,
                    title = unescapeHtml(title),
                    anchor = unescapeHtml(anchor),
                    sourceUrl = LiveCatalog.sourceUrl(LiveHttp.PLATFORM_HUYA, roomId),
                    coverUrl = HUYA_COVER_RE.find(chunk)?.groupValues?.get(1),
                    area = unescapeHtml(HUYA_AREA_RE.find(chunk)?.groupValues?.get(2) ?: ""),
                    online = parseCnNumber(HUYA_ONLINE_RE.find(chunk)?.groupValues?.get(1) ?: "")
                )
            )
        }
        return LiveSearchPage(cards, false)
    }

    private suspend fun huyaAreaRooms(item: LiveAreaItem, page: Int): LiveSearchPage {
        val url = HUYA_LIST_URL + "&page=" + page + "&gameId=" + encode(item.id)
        val root = LiveHttp.json(url, huyaHeaders())
        if (root.fieldInt("status", 0) != 200) throw LiveException(R.string.live_search_error_generic)
        val data = root.fieldObj("data") ?: return LiveSearchPage(emptyList(), false)
        val list = data.fieldArr("datas") ?: return LiveSearchPage(emptyList(), false)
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
                    sourceUrl = LiveCatalog.sourceUrl(LiveHttp.PLATFORM_HUYA, roomId),
                    coverUrl = secureUrl(room.fieldStr("screenshot")),
                    avatarUrl = secureUrl(room.fieldStr("avatar180")),
                    area = room.fieldStr("gameFullName").ifEmpty { room.fieldStr("gameHostName") },
                    online = room.fieldLong("totalCount")
                )
            )
        }
        val totalPages = data.fieldInt("totalPage", 0)
        val hasMore = if (totalPages > 0) page < totalPages else cards.size >= 100
        return LiveSearchPage(cards, hasMore)
    }

    // ------------------------------------------------------------------ headers

    private fun biliLiveHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = LiveHttp.BILI_REFERER, ua = MOBILE_UA)

    /**
     * 搜索接口实测：带 Referer: https://search.bilibili.com/ 会被风控打成 412，
     * 不带 Referer + 移动端 UA 稳定 200，所以这里刻意不给 referer。
     */
    private fun biliSearchHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = null, ua = MOBILE_UA)

    private fun douyuHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "https://www.douyu.com/directory/all")

    private fun douyuSearchHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "https://www.douyu.com/search/")

    private fun huyaHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER, ua = LiveHttp.HUYA_UA)

    // ------------------------------------------------------------------ 工具

    private val EM_TAG_RE = Regex("<[^>]+>")
    private val HUYA_GAME_LINK_RE =
        Regex("https://www\\.huya\\.com/g/([0-9]+)\"[^>]*>([^<]{1,20})</a>")
    private val HUYA_ROOM_RE = Regex("https://www\\.huya\\.com/([0-9]{4,})")
    private val HUYA_TITLE_RE = Regex("class=\"title[^\"]*\"[^>]*?title=\"([^\"]*)\"")
    private val HUYA_NICK_RE = Regex("class=\"nick\"[^>]*?title=\"([^\"]*)\"")
    private val HUYA_COVER_RE = Regex("<img[^>]+?(?:data-original|src)=\"(https?://[^\"]+)\"")
    private val HUYA_AREA_RE = Regex("href=\"https://www\\.huya\\.com/g/([0-9]+)\"[^>]*?title=\"([^\"]*)\"")
    private val HUYA_ONLINE_RE = Regex("class=\"js-num\"[^>]*?>([^<]+)<")

    private fun encode(value: String): String =
        runCatching { URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)

    private fun stripTags(value: String): String =
        unescapeHtml(EM_TAG_RE.replace(value, "")).trim()

    private fun unescapeHtml(value: String): String = value
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")

    /** 协议相对 / http 的图片统一升成 https，[com.saki.videocut.live.RemoteImage] 只吃 https。 */
    private fun secureUrl(raw: String): String? {
        val value = raw.trim()
        return when {
            value.isEmpty() -> null
            value.startsWith("//") -> "https:" + value
            value.startsWith("http://") -> "https://" + value.removePrefix("http://")
            value.startsWith("https://") -> value
            else -> null
        }
    }

    private fun douyuCover(room: JsonObject): String? =
        secureUrl(room.fieldStr("rs16"))
            ?: secureUrl(room.fieldStr("rs1"))
            ?: secureUrl(room.fieldStr("av"))

    private fun douyuAvatar(room: JsonObject): String? {
        val avatar = room.fieldStr("av")
        if (avatar.isEmpty()) return null
        val full = if (avatar.startsWith("http")) avatar else "https://apic.douyucdn.cn/upload/" + avatar
        return secureUrl(full)
    }

    /** 17.7万 / 1.2亿 / 3288 这种中文计数。 */
    private fun parseCnNumber(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val unit = when {
            text.endsWith("亿") -> 100000000L
            text.endsWith("万") -> 10000L
            else -> 1L
        }
        val number = text.removeSuffix("亿").removeSuffix("万").trim()
        val value = number.toDoubleOrNull() ?: return null
        return (value * unit).toLong()
    }

    /**
     * 从 HTML 里按标记位置抠一段括号平衡的 JSON 数组。
     * 斗鱼 /directory/all 里的 cateList 没有独立接口，只能这样取。
     */
    private fun extractJsonArray(text: String, marker: String): String? {
        val start = text.indexOf(marker)
        if (start < 0) return null
        val open = text.indexOf('[', start + marker.length)
        if (open < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        var index = open
        while (index < text.length) {
            val ch = text[index]
            if (escaped) {
                escaped = false
            } else if (inString && ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                inString = !inString
            } else if (!inString && ch == '[') {
                depth += 1
            } else if (!inString && ch == ']') {
                depth -= 1
                if (depth == 0) return text.substring(open, index + 1)
            }
            index += 1
        }
        return null
    }

    /** Gson 的 JsonPrimitive 对数字调 asString 也能拿到文本，省得每种类型写一遍。 */
    private fun JsonObject?.stringOrEmpty(name: String): String {
        val element = this?.get(name) ?: return ""
        if (!element.isJsonPrimitive) return ""
        return runCatching { element.asString }.getOrDefault("")
    }

    private fun <T> extract(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
