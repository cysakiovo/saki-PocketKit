// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException

/**
 * 酷狗直播（fanxing.kugou.com）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/kugoulive/kugou_live_api.dart,
 * kugou_live_site.dart and kugou_live_link.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开网页接口：
 * - 首页 /pcindex/category/{id} 解析分类；
 * - /mfanxing-home/h5/cdn/room/index/list[_v4]、/pt_search/pcsearch/v1/type_all.jsonp；
 * - /roomcen/room/web/cdn/getEnterRoomInfo 房间信息；
 * - /video/pc/live/pull/mutiline/streamaddr 多线取流（返回带 txSecret/token 的 FLV/HLS 地址）。
 * 无登录、无签名；播放直链带时效参数，按需每次重新取。
 */
object KugouLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_KUGOU

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val WEB_ORIGIN = "https://fanxing.kugou.com"
    private const val API_ORIGIN = "https://fx1.service.kugou.com"
    private const val ROOM_ORIGIN = "https://service2.fanxing.kugou.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val DEFAULT_CATEGORY = "8000"
    private const val PAGE_SIZE = 30
    private const val SERVER_PAGE_SIZE = 20
    private const val AREA_NAME = "酷狗直播"

    private val ROOM_ID_RE = Regex("^[1-9][0-9]{2,10}$")
    private val CATEGORY_ID_RE = Regex("^[0-9]{1,8}$")
    private val CATEGORY_RE = Regex(
        """href=["'](?:https://fanxing\.kugou\.com)?/pcindex/category/(\d{1,8})[^"']*["'][^>]*title=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val CALLBACK_RE = Regex("^[A-Za-z_$][A-Za-z0-9_$.]*$")
    private val TX_TIME_RE = Regex("^[0-9A-Fa-f]{8,16}$")
    private val PERSONAL_ROUTES = setOf("3001", "3009", "3014", "3015")

    private data class KCategory(val id: String, val name: String)

    private enum class KState { LIVE, OFFLINE, UNKNOWN }

    private data class KVar(
        val id: String,
        val protocol: String,
        val rate: Int,
        val codec: Int,
        val layout: Int,
        val urls: List<String>
    ) {
        val label: String get() = "${protocol.uppercase()} $rate"
    }

    private data class KRoom(
        val roomId: String,
        val userId: String,
        val kugouId: String,
        val nick: String,
        val title: String,
        val notice: String,
        val avatar: String?,
        val cover: String?,
        val currentViewers: Long?,
        val followers: Long?,
        val popularity: Long?,
        val state: KState,
        val variants: List<KVar> = emptyList()
    )

    private val FALLBACK_CATEGORIES = listOf(
        KCategory("8000", "推荐"),
        KCategory("100001", "一起玩"),
        KCategory("100002", "音乐"),
        KCategory("31050", "高清"),
        KCategory("7024", "舞蹈"),
        KCategory("1009", "颜值"),
        KCategory("1001", "新秀"),
        KCategory("3007", "酷次元"),
        KCategory("7041", "搞笑"),
        KCategory("31", "国风"),
        KCategory("6201", "游戏女神"),
        KCategory("6007", "王者荣耀"),
        KCategory("6004", "和平精英"),
        KCategory("6003", "网游竞技")
    )

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "fanxing.kugou.com", "mfanxing.kugou.com")

    private fun apiHeaders(): Map<String, String> = ExtractHttp.headers(
        referer = "$WEB_ORIGIN/",
        ua = UA,
        extra = mapOf(
            "Accept" to "application/json, text/plain, */*",
            "Origin" to WEB_ORIGIN
        )
    )

    private fun mediaHeaders(roomId: String): Map<String, String> = ExtractHttp.headers(
        referer = watchUrl(roomId),
        ua = UA,
        extra = mapOf("Origin" to WEB_ORIGIN)
    )

    /* ------------------------------------------------------------ 网络请求 */

    private suspend fun getData(url: String): JsonObject {
        val root = LiveHttp.json(url, apiHeaders())
        val code = root.fieldInt("code", -1)
        if (code != 0) throw LiveException(LiveErrorCode.UNKNOWN, code)
        return root.fieldObj("data") ?: throw LiveException(LiveErrorCode.UNKNOWN)
    }

    private fun query(base: String, params: List<Pair<String, String>>): String =
        base + "?" + params.joinToString("&") { "${encodeUrl(it.first)}=${encodeUrl(it.second)}" }

    private suspend fun fetchCategories(): List<KCategory> {
        val body = try {
            ExtractHttp.getText("$WEB_ORIGIN/", apiHeaders())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return FALLBACK_CATEGORIES
        }
        val out = ArrayList<KCategory>()
        val seen = HashSet<String>()
        for (match in CATEGORY_RE.findAll(body)) {
            val id = match.groupValues[1]
            val name = unescapeHtml(match.groupValues[2]).trim()
            if (id in PERSONAL_ROUTES || name.isEmpty() || !seen.add(id)) continue
            out += KCategory(id, name)
        }
        return out.ifEmpty { FALLBACK_CATEGORIES }
    }

    private suspend fun fetchDirectory(page: Int, categoryId: String): LivePage {
        if (page < 1 || page > 10000 || !CATEGORY_ID_RE.matches(categoryId)) {
            throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        }
        val recommend = categoryId == DEFAULT_CATEGORY
        val params = buildList {
            add("pid" to "0")
            add("kugouId" to "0")
            add("doubleLiveFirst" to "1")
            add("sysVersion" to "0")
            add("platform" to "7")
            add("device" to "PureLive-Web")
            add("channel" to "0")
            add("version" to "99999")
            add("longitude" to "0")
            add("latitude" to "0")
            add("appid" to "1010")
            add("liveTypeFilter" to "0")
            add("isNew" to "0")
            add("entranceType" to "0")
            add("uiMode" to "0")
            add("page" to page.toString())
            if (!recommend) add("cid" to categoryId)
        }
        val path = if (recommend) {
            "/mfanxing-home/h5/cdn/room/index/list"
        } else {
            "/mfanxing-home/h5/cdn/room/index/list_v4"
        }
        val data = getData(query(API_ORIGIN + path, params))
        val list = data.fieldArr("list")
        val seen = HashSet<String>()
        val cards = ArrayList<LiveCard>()
        if (list != null) {
            for (i in 0 until list.size()) {
                val wrapper = list.objAt(i) ?: continue
                val raw = if (wrapper.fieldStr("uiType") == "star") {
                    wrapper.fieldObj("data") ?: continue
                } else {
                    wrapper
                }
                val room = parseCard(raw) ?: continue
                if (!seen.add(room.roomId)) continue
                cards += toCard(room)
            }
        }
        return LivePage(cards, truthy(data.get("hasNextPage")))
    }

    private suspend fun fetchSearch(keyword: String): List<KRoom> {
        val query = keyword.trim()
        if (query.isEmpty() || query.length > 100) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val callback = "pureLive${System.currentTimeMillis()}"
        val url = query(
            "$API_ORIGIN/pt_search/pcsearch/v1/type_all.jsonp",
            listOf(
                "keywords" to query,
                "nums" to "200,0,0,0",
                "callback" to callback
            )
        )
        val body = ExtractHttp.getText(url, apiHeaders())
        return parseSearchJsonp(body, callback)
    }

    private fun parseSearchJsonp(body: String, callback: String?): List<KRoom> {
        val text = body.trim()
        val open = text.indexOf('(')
        val close = text.lastIndexOf(')')
        if (open <= 0 || close <= open) throw LiveException(LiveErrorCode.UNKNOWN)
        if (text.substring(close + 1).trim().replace(";", "").isNotEmpty()) {
            throw LiveException(LiveErrorCode.UNKNOWN)
        }
        val actual = text.substring(0, open).trim()
        if (!CALLBACK_RE.matches(actual) || (callback != null && actual != callback)) {
            throw LiveException(LiveErrorCode.UNKNOWN)
        }
        val root = runCatching {
            JsonParser.parseString(text.substring(open + 1, close)).asJsonObject
        }.getOrNull() ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val code = firstInt(root, listOf("status", "code"))
        if (code != null && code != 0 && code != 1) throw LiveException(LiveErrorCode.UNKNOWN, code)
        val anchor = root.fieldObj("data")?.fieldObj("anchor") ?: return emptyList()
        val list = anchor.fieldArr("list") ?: return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<KRoom>()
        for (i in 0 until list.size()) {
            val raw = list.objAt(i) ?: continue
            val room = parseCard(raw) ?: continue
            if (!seen.add(room.roomId)) continue
            out += room
        }
        return out
    }

    private suspend fun fetchRoom(input: String, includeMedia: Boolean): KRoom {
        val id = parseRoomId(input) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val data = getData(query("$ROOM_ORIGIN/roomcen/room/web/cdn/getEnterRoomInfo", listOf("roomId" to id)))
        val normal = data.fieldObj("normalRoomInfo")
        if (normal == null ||
            (normal.fieldStr("nickName").isEmpty() && normal.fieldStr("kugouId").isEmpty())
        ) {
            throw LiveException(LiveErrorCode.ROOM_MISSING)
        }
        val liveType = data.fieldInt("liveType", 0)
        val session = data.fieldStr("liveSessionId")
        val state = when {
            liveType == -1 -> KState.OFFLINE
            session.isNotEmpty() -> KState.LIVE
            else -> KState.UNKNOWN
        }
        val nick = normal.fieldStr("nickName").ifBlank { "Kugou Live" }
        val notice = firstText(normal.fieldStr("publicMesg"), normal.fieldStr("privateMesg"))
        val viewers = normal.fieldLong("fansCount")?.takeIf { it >= 0 }
        var variants: List<KVar> = emptyList()
        if (includeMedia && state == KState.LIVE) {
            variants = try {
                fetchMedia(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                emptyList()
            }
        }
        return KRoom(
            roomId = id,
            userId = normal.fieldStr("userId"),
            kugouId = normal.fieldStr("kugouId"),
            nick = nick,
            title = "",
            notice = notice,
            avatar = imageUrl(normal.fieldStr("userLogo")),
            cover = imageUrl(normal.fieldStr("imgPath")),
            currentViewers = null,
            followers = viewers,
            popularity = null,
            state = state,
            variants = variants
        )
    }

    private suspend fun fetchMedia(roomId: String): List<KVar> {
        val url = query(
            "$API_ORIGIN/video/pc/live/pull/mutiline/streamaddr",
            listOf(
                "std_rid" to roomId,
                "std_plat" to "7",
                "std_kid" to "0",
                "streamType" to "1-2-4-5-8",
                "ua" to "fx-flash",
                "targetLiveTypes" to "1-5-6",
                "version" to "1000",
                "supportEncryptMode" to "1",
                "appid" to "1010",
                "_" to System.currentTimeMillis().toString()
            )
        )
        val data = getData(url)
        if (data.fieldStr("roomId") != roomId || data.fieldInt("status", -1) != 1) {
            throw LiveException(LiveErrorCode.EMPTY)
        }
        return parseMediaJson(data, roomId)
    }

    private fun parseMediaJson(data: JsonObject, roomId: String): List<KVar> {
        val grouped = LinkedHashMap<String, Triple<String, Int, MutableList<String>>>()
        val lines = data.fieldArr("lines") ?: return emptyList()
        for (i in 0 until lines.size()) {
            val line = lines.objAt(i) ?: continue
            val profiles = line.fieldArr("streamProfiles") ?: continue
            for (j in 0 until profiles.size()) {
                val profile = profiles.objAt(j) ?: continue
                val rate = profile.fieldInt("rate", 0)
                val codec = profile.fieldInt("codec", 0)
                val layout = profile.fieldInt("layout", 0)
                for (source in listOf("httpsFlv" to "flv", "httpsHls" to "hls")) {
                    val protocol = source.second
                    val key = "$protocol:$rate:$codec:$layout"
                    val bucket = grouped.getOrPut(key) {
                        Triple(protocol, rate, ArrayList<String>())
                    }
                    val urls = profile.fieldArr(source.first) ?: continue
                    for (k in 0 until urls.size()) {
                        val raw = primitiveText(urls.get(k))
                        val valid = validateMediaUri(raw, roomId, protocol) ?: continue
                        if (valid !in bucket.third) bucket.third.add(valid)
                    }
                }
            }
        }
        return grouped.entries
            .filter { it.value.third.isNotEmpty() }
            .map { entry ->
                val protocol = entry.value.first
                val rate = entry.value.second
                val parts = entry.key.split(':')
                KVar(
                    id = entry.key,
                    protocol = protocol,
                    rate = rate,
                    codec = parts.getOrNull(2)?.toIntOrNull() ?: 0,
                    layout = parts.getOrNull(3)?.toIntOrNull() ?: 0,
                    urls = entry.value.third.toList()
                )
            }
            .sortedByDescending { it.rate }
    }

    private fun validateMediaUri(raw: String, roomId: String, protocol: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.userInfo != null || uri.rawFragment != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "liveplay.live.kugou.com" && !host.endsWith(".liveplay.live.kugou.com")) return null
        val path = uri.path ?: return null
        if (!path.startsWith("/live/")) return null
        if (protocol == "hls" && !path.lowercase().endsWith(".m3u8")) return null
        if (protocol == "flv" && !path.lowercase().endsWith(".flv")) return null
        val query = queryMap(uri.rawQuery)
        if (query["txSecret"].isNullOrEmpty()) return null
        if (!TX_TIME_RE.matches(query["txTime"].orEmpty())) return null
        val token = query["token"].orEmpty()
        if (!token.startsWith("0-$roomId-")) return null
        return value
    }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        toRoom(fetchRoom(url, includeMedia = false))

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val room = fetchRoom(url, includeMedia = true)
        val streams = streamsOf(room)
        val note = if (room.state == KState.LIVE && streams.isEmpty()) LiveErrorCode.EMPTY else null
        return LiveSession(toRoom(room), streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(id = it, label = it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val fresh = fetchRoom(room.roomId, includeMedia = true)
        if (quality.isAll) return streamsOf(fresh)
        val variants = fresh.variants.filter { it.id == quality.id || it.label == quality.label || it.label == quality.id }
        return variants.flatMap { variantStreams(fresh.roomId, it) }.distinctBy { it.url }
    }

    private fun streamsOf(room: KRoom): List<LiveStream> =
        room.variants.flatMap { variantStreams(room.roomId, it) }.distinctBy { it.url }

    private fun variantStreams(roomId: String, variant: KVar): List<LiveStream> = variant.urls.map { url ->
        LiveStream(
            url = url,
            mimeType = if (variant.protocol == "hls") LiveHttp.HLS_MIME else LiveHttp.FLV_MIME,
            quality = variant.label,
            headers = mediaHeaders(roomId)
        )
    }

    private fun toRoom(room: KRoom): LiveRoom = LiveRoom(
        platform = key,
        roomId = room.roomId,
        title = room.title.ifBlank { room.nick },
        anchor = room.nick,
        sourceUrl = watchUrl(room.roomId),
        coverUrl = room.cover,
        area = AREA_NAME,
        online = room.currentViewers ?: room.popularity,
        isLiving = room.state == KState.LIVE,
        nativeQualities = room.variants.map { it.label }.distinct()
    )

    private fun toCard(room: KRoom): LiveCard = LiveCard(
        platform = key,
        roomId = room.roomId,
        title = room.title.ifBlank { room.nick },
        anchor = room.nick,
        sourceUrl = watchUrl(room.roomId),
        coverUrl = room.cover,
        avatarUrl = room.avatar,
        area = AREA_NAME,
        online = room.currentViewers ?: room.popularity
    )

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage =
        fetchDirectory(page.coerceAtLeast(1), DEFAULT_CATEGORY)

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val categories = fetchCategories()
        if (categories.isEmpty()) return emptyList()
        return listOf(
            LiveAreaGroup(
                name = AREA_NAME,
                areas = categories.map { LiveAreaItem(id = it.id, name = it.name, group = AREA_NAME) }
            )
        )
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val id = area.id.trim()
        if (!CATEGORY_ID_RE.matches(id)) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return fetchDirectory(page.coerceAtLeast(1), id)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val raw = keyword.trim()
        if (raw.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        val directId = parseRoomId(raw)
        if (directId != null) {
            if (safePage != 1) return LivePage(emptyList(), false)
            return try {
                LivePage(listOf(toCard(fetchRoom(directId, includeMedia = false))), false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        val rooms = fetchSearch(raw)
        val start = (safePage - 1) * PAGE_SIZE
        if (start >= rooms.size) return LivePage(emptyList(), false)
        val slice = rooms.drop(start).take(PAGE_SIZE)
        return LivePage(slice.map { toCard(it) }, start + PAGE_SIZE < rooms.size)
    }

    /* ------------------------------------------------------------ 纯函数 */

    fun roomUrl(roomId: String): String = watchUrl(roomId)

    private fun watchUrl(roomId: String): String = "$WEB_ORIGIN/$roomId"

    private fun parseRoomId(input: String): String? {
        val raw = input.trim()
        if (ROOM_ID_RE.matches(raw)) return raw
        val uri = runCatching { URI(LiveHttp.asUrl(raw)) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        if (uri.rawFragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "fanxing.kugou.com" && host != "mfanxing.kugou.com") return null
        if (uri.port != -1 && uri.port != (if (scheme == "https") 443 else 80)) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size == 1 && ROOM_ID_RE.matches(segments[0])) return segments[0]
        if (segments.isEmpty()) {
            val queryId = queryMap(uri.rawQuery)["roomId"]?.trim()
            if (queryId != null && ROOM_ID_RE.matches(queryId)) return queryId
        }
        return null
    }

    private fun parseCard(raw: JsonObject): KRoom? {
        val roomId = raw.fieldStr("roomId").trim().takeIf { ROOM_ID_RE.matches(it) } ?: return null
        val live = firstInt(raw, listOf("liveStatus", "status", "liveType"))
        val state = when {
            live != null && live > 0 -> KState.LIVE
            live == 0 || live == -1 -> KState.OFFLINE
            else -> KState.UNKNOWN
        }
        val nick = raw.fieldStr("nickName").ifBlank { "Kugou Live" }
        val title = firstText(
            raw.fieldStr("label"),
            raw.fieldStr("topicContent"),
            raw.fieldStr("performContent"),
            nick
        ).ifBlank { "Kugou Live" }
        val avatarRaw = raw.fieldStr("userLogo").ifBlank { raw.fieldStr("logo") }
        val coverRaw = raw.fieldStr("imgPath").ifBlank { raw.fieldStr("imagePath") }
        return KRoom(
            roomId = roomId,
            userId = raw.fieldStr("userId"),
            kugouId = raw.fieldStr("kugouId"),
            nick = nick,
            title = title,
            notice = "",
            avatar = imageUrl(avatarRaw),
            cover = imageUrl(coverRaw),
            currentViewers = firstLong(raw, listOf("viewerNum", "getViewerNum"))?.takeIf { it >= 0 },
            followers = raw.fieldLong("fansCount")?.takeIf { it >= 0 },
            popularity = raw.fieldLong("hot")?.takeIf { it >= 0 },
            state = state
        )
    }

    private fun queryMap(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        for (part in rawQuery.split('&')) {
            val idx = part.indexOf('=')
            val key = if (idx >= 0) part.substring(0, idx) else part
            val value = if (idx >= 0) part.substring(idx + 1) else ""
            val decodedKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
            val decodedValue = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            out[decodedKey] = decodedValue
        }
        return out
    }

    private fun imageUrl(raw: String): String? {
        var value = raw.trim()
        if (value.isEmpty() || value == "null") return null
        value = value.replace("/v2/fxuserlogo//v2/fxuserlogo/", "/v2/fxuserlogo/")
        if (value.startsWith("//")) value = "https:$value"
        if (value.startsWith("/")) value = "https://p3.fx.kgimg.com$value"
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.userInfo != null) return null
        if (uri.port != -1 && uri.port != 80 && uri.port != 443) return null
        val host = uri.host?.lowercase() ?: return null
        val allowed = host == "kgimg.com" || host.endsWith(".kgimg.com") ||
            host == "kugou.com" || host.endsWith(".kugou.com")
        if (!allowed) return null
        val scheme = uri.scheme?.lowercase()
        return when (scheme) {
            "https" -> value
            "http" -> "https://" + value.substringAfter("://")
            else -> null
        }
    }

    private fun primitiveText(element: com.google.gson.JsonElement?): String {
        if (element == null || !element.isJsonPrimitive) return ""
        return runCatching { element.asString }.getOrDefault("")
    }

    private fun truthy(element: com.google.gson.JsonElement?): Boolean {
        if (element == null || !element.isJsonPrimitive) return false
        val primitive = element.asJsonPrimitive
        return runCatching {
            if (primitive.isBoolean) primitive.asBoolean else primitive.asString == "1" || primitive.asString == "true"
        }.getOrDefault(false)
    }

    private fun firstInt(obj: JsonObject, keys: List<String>): Int? {
        for (key in keys) {
            val element = obj.get(key) ?: continue
            if (!element.isJsonPrimitive) continue
            val value = runCatching { element.asInt }.getOrNull() ?: continue
            return value
        }
        return null
    }

    private fun firstLong(obj: JsonObject, keys: List<String>): Long? {
        for (key in keys) {
            val element = obj.get(key) ?: continue
            if (!element.isJsonPrimitive) continue
            val value = runCatching { element.asLong }.getOrNull() ?: continue
            return value
        }
        return null
    }

    private fun firstText(vararg values: String): String = values.firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()
}
