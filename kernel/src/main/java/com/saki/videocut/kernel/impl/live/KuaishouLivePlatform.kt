// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonElement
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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 快手直播（live.kuaishou.com/u/<authorId>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/kuaishou/kuaishou_site.dart
 * and kuaishou_danmaku.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开页面：GET https://live.kuaishou.com/u/<id>，HTML 内嵌
 * `window.__INITIAL_STATE__`；playUrls 在 liveroom.playList[0].liveStream.playUrls。
 * 房间页会下发 did 等 Set-Cookie，参考实现先用 CookieJar 预热页面再带 Cookie 请求；
 * 这里同样预热并缓存 Cookie 30 分钟（不移植 log-sdk 上报，那是纯埋点）。
 * 播放地址是页面给出的 CDN 直链，不破解、不伪造。
 */
object KuaishouLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_KUAISHOU

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val HOME_URL = "https://live.kuaishou.com"
    private const val PAGE_PREFIX = "$HOME_URL/u/"
    private const val CATEGORY_URL = "$HOME_URL/live_api/category/data"
    private const val GAMEBOARD_URL = "$HOME_URL/live_api/gameboard/list"
    private const val NONGAMEBOARD_URL = "$HOME_URL/live_api/non-gameboard/list"
    private const val HOME_LIST_URL = "$HOME_URL/live_api/home/list"
    private const val SEARCH_AUTHOR_URL = "$HOME_URL/live_api/search/author"

    private const val CATEGORY_PAGE_SIZE = 30
    private const val CATEGORY_ROOM_PAGE_SIZE = 20
    private const val SEARCH_PAGE_SIZE = 30
    private const val SESSION_TTL_MS = 30 * 60 * 1000L

    private const val UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/107.0.0.0 Safari/537.36"

    private const val HTML_ACCEPT =
        "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,image/apng,*/*;q=0.8," +
            "application/signed-exchange;v=b3"

    /** 参考实现的固定一级分区（getCategores）。 */
    private val TOP_CATEGORIES: List<Pair<String, String>> = listOf(
        "1" to "热门",
        "2" to "网游",
        "3" to "单机",
        "4" to "手游",
        "5" to "棋牌",
        "6" to "娱乐",
        "7" to "综合",
        "8" to "文化"
    )

    private val IMAGE_EXTENSIONS: Set<String> = setOf(
        "svgz", "pjp", "png", "ico", "avif", "tiff", "tif", "jfif",
        "svg", "xbm", "pjpeg", "webp", "jpg", "jpeg", "bmp", "gif"
    )

    private val INITIAL_STATE_RE = Regex("""window\.__INITIAL_STATE__=(.*?);""")
    private val INITIAL_STATE_DOTALL_RE =
        Regex("""window\.__INITIAL_STATE__=(.*?);""", RegexOption.DOT_MATCHES_ALL)

    @Volatile
    private var sessionCookie: String = ""

    @Volatile
    private var sessionAt: Long = 0L

    private data class KsSet(val suffix: String, val codecRank: Int, val descriptor: JsonObject)

    private data class KsQuality(
        val name: String,
        val sort: Int,
        val codecRank: Int,
        val urls: MutableList<String> = ArrayList()
    )

    /* ------------------------------------------------------------ 地址识别 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "live.kuaishou.com")

    fun roomUrl(roomId: String): String = PAGE_PREFIX + roomId

    /** https://live.kuaishou.com/u/<id>（也容忍无协议头写法与分享文案）。 */
    fun roomIdFromUrl(url: String): String? {
        val raw = url.trim()
        if (raw.isEmpty()) return null
        val target = ExtractHttp.firstUrl(raw) ?: raw
        val path = runCatching { URI(LiveHttp.asUrl(target)).path }.getOrNull() ?: return null
        val segments = path.split('/').filter { it.isNotBlank() }
        if (segments.size < 2 || !segments[0].equals("u", ignoreCase = true)) return null
        return sanitizeRoomId(segments[1])
    }

    private fun sanitizeRoomId(value: String): String? {
        val id = value.trim()
        if (id.isEmpty() || id == "." || id == "..") return null
        if (id.any { it.isWhitespace() || it.code < 0x20 || it in "/\\?#%" }) return null
        return id
    }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return loadRoom(roomId, url).first
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val (room, qualities) = loadRoom(roomId, url)
        val streams = flatten(qualities, LiveQuality.ALL)
        val note = when {
            streams.isNotEmpty() -> null
            !room.isLiving -> LiveErrorCode.OFFLINE
            else -> LiveErrorCode.EMPTY
        }
        return LiveSession(room, streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(id = it, label = it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = room.roomId.ifBlank { roomIdFromUrl(room.sourceUrl) ?: "" }
        if (roomId.isEmpty()) throw LiveException(LiveErrorCode.URL_INVALID)
        val (_, qualities) = loadRoom(roomId, room.sourceUrl)
        return flatten(qualities, quality)
    }

    private suspend fun loadRoom(roomId: String, sourceUrl: String): Pair<LiveRoom, List<KsQuality>> {
        val pageUrl = roomUrl(roomId)
        val cookie = ensureSession(pageUrl)
        val html = fetchPage(pageUrl, roomHeaders(cookie.ifEmpty { null })).first
        val root = parseInitialState(html) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val playList = root.fieldObj("liveroom")?.fieldArr("playList")
        if (playList == null || playList.size() == 0) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val item = playList.objAt(0) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)

        val liveStream = item.fieldObj("liveStream") ?: JsonObject()
        val author = item.fieldObj("author") ?: JsonObject()
        val gameInfo = item.fieldObj("gameInfo") ?: JsonObject()
        val living = isLiveValue(item.get("isLiving"))
        val authorId = author.fieldStr("id").trim().ifEmpty { roomId }
        val description = author.fieldStr("description").replace("\n", " ")
        val qualities = parsePlayQualities(liveStream.get("playUrls"))
        val watching = parseCount(textOf(gameInfo.get("watchingCount")))
        val room = LiveRoom(
            platform = key,
            roomId = authorId,
            title = description.ifBlank { author.fieldStr("name") },
            anchor = author.fieldStr("name"),
            sourceUrl = sourceUrl,
            coverUrl = ksImage(liveStream.fieldStr("poster")),
            avatarUrl = secureUrl(author.fieldStr("avatar")),
            area = gameInfo.fieldStr("name").ifBlank { null },
            online = if (living) watching else 0L,
            isLiving = living,
            nativeQualities = qualities.map { it.name }.distinct()
        )
        return room to qualities
    }

    /**
     * 参考 `_loadRoom`：先 GET 一次房间页拿 Set-Cookie（did 等），再带 Cookie 请求页面；
     * Cookie 缓存 30 分钟，与参考 `_sessionLifetime` 一致。
     */
    private suspend fun ensureSession(url: String): String {
        val now = System.currentTimeMillis()
        val cached = sessionCookie
        if (cached.isNotEmpty() && now - sessionAt < SESSION_TTL_MS) return cached
        val cookie = fetchPage(url, roomHeaders(null)).second
        if (cookie.isNotEmpty()) {
            sessionCookie = cookie
            sessionAt = now
        }
        return cookie
    }

    private suspend fun fetchPage(url: String, headers: Map<String, String>): Pair<String, String> =
        suspendCancellableCoroutine { cont ->
            val builder = Request.Builder().url(url)
            headers.forEach { (name, value) -> builder.header(name, value) }
            val call = ExtractHttp.client.newCall(builder.get().build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(LiveException(LiveErrorCode.NETWORK, cause = e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        val code = r.code
                        if (code == 404 || code == 410) {
                            if (cont.isActive) {
                                cont.resumeWithException(LiveException(LiveErrorCode.ROOM_MISSING, code))
                            }
                            return
                        }
                        if (!r.isSuccessful) {
                            if (cont.isActive) {
                                cont.resumeWithException(LiveException(LiveErrorCode.NETWORK, code))
                            }
                            return
                        }
                        val body = r.body?.string().orEmpty()
                        val cookie = r.headers.values("Set-Cookie")
                            .mapNotNull { raw ->
                                val pair = raw.substringBefore(';').trim()
                                pair.takeIf {
                                    it.isNotEmpty() && it.contains('=') && !it.startsWith("=")
                                }
                            }
                            .distinct()
                            .joinToString("; ")
                        if (cont.isActive) cont.resume(body to cookie)
                    }
                }
            })
        }

    /* ------------------------------------------------------------ 解析 */

    private fun parseInitialState(html: String): JsonObject? {
        val raw = INITIAL_STATE_RE.find(html)?.groupValues?.getOrNull(1)
            ?: INITIAL_STATE_DOTALL_RE.find(html)?.groupValues?.getOrNull(1)
            ?: return null
        return runCatching { JsonParser.parseString(raw.replace("undefined", "null")).asJsonObject }
            .getOrNull()
    }

    /**
     * 参考 `parsePlayQualities`：兼容 `{h264: ..., hevc: ...}` 与
     * `[adaptationSet 描述符]` 两种 playUrls 形状；同一清晰度的多条 CDN 合并去重；
     * h264/avc 在前、hevc/h265 标 “· H.265”，组内按 level/bitrate 降序。
     */
    private fun parsePlayQualities(raw: JsonElement?): List<KsQuality> {
        if (raw == null || raw.isJsonNull) return emptyList()
        val descriptors = ArrayList<JsonObject>()
        if (raw.isJsonArray) {
            val arr = raw.asJsonArray
            for (i in 0 until arr.size()) {
                arr.objAt(i)?.let { descriptors.add(it) }
            }
        } else if (raw.isJsonObject) {
            descriptors.add(raw.asJsonObject)
        }
        val merged = LinkedHashMap<String, KsQuality>()
        for (descriptor in descriptors) {
            val sets = ArrayList<KsSet>()
            for (codec in listOf("h264", "avc")) {
                val candidate = descriptor.get(codec)?.takeIf { it.isJsonObject }?.asJsonObject
                if (candidate != null && representationsOf(candidate).isNotEmpty()) {
                    sets.add(KsSet("", 0, candidate))
                    break
                }
            }
            for (codec in listOf("hevc", "h265")) {
                val candidate = descriptor.get(codec)?.takeIf { it.isJsonObject }?.asJsonObject
                if (candidate != null && representationsOf(candidate).isNotEmpty()) {
                    sets.add(KsSet(" · H.265", 1, candidate))
                    break
                }
            }
            if (sets.isEmpty()) sets.add(KsSet("", 0, descriptor))
            for (set in sets) {
                for (representation in representationsOf(set.descriptor)) {
                    val url = representation.fieldStr("url").trim()
                    if (!isHttpUrl(url)) continue
                    val sort = optInt(representation, "level")
                        ?: optInt(representation, "bitrate")
                        ?: 0
                    val rawName = representation.fieldStr("name").trim()
                        .ifEmpty { representation.fieldStr("shortName").trim() }
                        .ifEmpty { representation.fieldStr("qualityType").trim() }
                        .ifEmpty { "清晰度 $sort" }
                    val name = normalizeQualityLabel(
                        if (set.suffix.isEmpty()) rawName else rawName + set.suffix
                    )
                    val key = name + "\u0000" + sort
                    val existing = merged[key]
                    if (existing == null) {
                        val quality = KsQuality(name = name, sort = sort, codecRank = set.codecRank)
                        quality.urls.add(url)
                        merged[key] = quality
                    } else if (!existing.urls.contains(url)) {
                        existing.urls.add(url)
                    }
                }
            }
        }
        val result = merged.values.toMutableList()
        result.sortWith(compareBy<KsQuality> { it.codecRank }.thenByDescending { it.sort })
        return result
    }

    /**
     * 参考 LiveQualityLabel.normalize(platform: kuaishou) 的通用档位映射：
     * 中文原样保留，英文档位名映射成中文，其余保留原值。
     */
    private fun normalizeQualityLabel(raw: String): String {
        val value = raw.trim().replace(Regex("\\s+"), " ")
        if (value.isEmpty()) return "默认"
        if (value.any { it.code in 0x3400..0x9fff }) return value
        val token = value.lowercase().replace(Regex("[^a-z0-9]+"), "")
        return when (token) {
            "original", "origin", "origion", "source" -> "原画"
            "blue", "bluray", "blueray" -> "蓝光"
            "uhd", "super", "superhd", "fullhd", "fhd" -> "超清"
            "hd", "high" -> "高清"
            "sd", "standard", "medium" -> "标清"
            "low", "ld", "smooth", "fluent" -> "流畅"
            "auto" -> "自动"
            "default" -> "默认"
            else -> value
        }
    }

    private fun representationsOf(descriptor: JsonObject): List<JsonObject> {
        val adaptation = descriptor.get("adaptationSet")?.takeIf { it.isJsonObject }?.asJsonObject
        val repsCandidate = if (adaptation != null) {
            adaptation.fieldArr("representation")
        } else {
            descriptor.fieldArr("representation")
        }
        val reps = repsCandidate ?: return emptyList()
        val out = ArrayList<JsonObject>(reps.size())
        for (i in 0 until reps.size()) {
            reps.objAt(i)?.let { out.add(it) }
        }
        return out
    }

    private fun flatten(qualities: List<KsQuality>, quality: LiveQuality): List<LiveStream> {
        val selected = if (quality.isAll) {
            qualities
        } else {
            qualities.filter { it.name == quality.label || it.name == quality.id }
        }
        val out = ArrayList<LiveStream>()
        val seen = HashSet<String>()
        for (entry in selected) {
            for (url in entry.urls) {
                if (!seen.add(url)) continue
                out.add(
                    LiveStream(
                        url = url,
                        mimeType = streamMime(url),
                        quality = entry.name,
                        headers = playHeaders()
                    )
                )
            }
        }
        return out
    }

    private fun streamMime(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').lowercase()
        return if (clean.endsWith(".flv")) LiveHttp.FLV_MIME else LiveHttp.HLS_MIME
    }

    private fun playHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "$HOME_URL/", ua = UA)

    /* ------------------------------------------------------------ 推荐 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        // 参考 home/list 不接收 page，只返回一页；hasMore 固定 false。
        val root = LiveHttp.json(HOME_LIST_URL, roomHeaders(null))
        val groups = root.fieldObj("data")?.fieldArr("list") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        for (i in 0 until groups.size()) {
            val group = groups.objAt(i) ?: continue
            val gameLives = group.fieldArr("gameLiveInfo") ?: continue
            for (j in 0 until gameLives.size()) {
                val gameLive = gameLives.objAt(j) ?: continue
                val infos = gameLive.fieldArr("liveInfo") ?: continue
                for (k in 0 until infos.size()) {
                    val info = infos.objAt(k) ?: continue
                    val author = info.fieldObj("author") ?: continue
                    val roomId = author.fieldStr("id").trim()
                    if (roomId.isEmpty()) continue
                    val anchor = author.fieldStr("name")
                    val description = author.fieldStr("description").replace("\n", " ")
                    val gameInfo = info.fieldObj("gameInfo")
                    cards.add(
                        LiveCard(
                            platform = key,
                            roomId = roomId,
                            title = description.ifBlank { anchor },
                            anchor = anchor,
                            sourceUrl = roomUrl(roomId),
                            coverUrl = ksImage(gameInfo.fieldStr("poster")),
                            avatarUrl = secureUrl(author.fieldStr("avatar")),
                            area = gameInfo.fieldStr("name").ifBlank { null },
                            online = parseCount(textOf(info.get("watchingCount")))
                        )
                    )
                }
            }
        }
        return LivePage(cards.distinctBy { it.roomId }, false)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        // 参考 getCategores：固定 8 个一级分区，再按 type 拉子分区（这里只取第一页 size=30）。
        val groups = ArrayList<LiveAreaGroup>()
        var lastError: LiveException? = null
        for ((type, groupName) in TOP_CATEGORIES) {
            try {
                val url = "$CATEGORY_URL?type=$type&page=1&size=$CATEGORY_PAGE_SIZE"
                val root = LiveHttp.json(url, roomHeaders(null))
                val list = root.fieldObj("data")?.fieldArr("list") ?: continue
                val areas = ArrayList<LiveAreaItem>(list.size())
                for (i in 0 until list.size()) {
                    val item = list.objAt(i) ?: continue
                    val id = item.fieldStr("id").trim()
                    val name = item.fieldStr("name").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    areas.add(LiveAreaItem(id = id, name = name, group = groupName, parentId = type))
                }
                if (areas.isNotEmpty()) groups.add(LiveAreaGroup(name = groupName, areas = areas))
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                lastError = e
            }
        }
        if (groups.isEmpty()) throw lastError ?: LiveException(LiveErrorCode.SEARCH_GENERIC)
        return groups
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        // 参考：子分区 id 长度 < 7 走 gameboard，其余走 non-gameboard。
        val api = if (area.id.length < 7) GAMEBOARD_URL else NONGAMEBOARD_URL
        val url = "$api?filterType=0&pageSize=$CATEGORY_ROOM_PAGE_SIZE" +
            "&gameId=${encodeUrl(area.id)}&page=$safePage"
        val root = LiveHttp.json(url, roomHeaders(null))
        val list = root.fieldObj("data")?.fieldArr("list") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val author = item.fieldObj("author") ?: continue
            val roomId = author.fieldStr("id").trim()
            if (roomId.isEmpty()) continue
            val anchor = author.fieldStr("name")
            val gameInfo = item.fieldObj("gameInfo")
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = roomId,
                    title = item.fieldStr("caption").ifBlank { anchor },
                    anchor = anchor,
                    sourceUrl = roomUrl(roomId),
                    coverUrl = ksImage(item.fieldStr("poster")),
                    avatarUrl = secureUrl(author.fieldStr("avatar")),
                    area = gameInfo.fieldStr("name").ifBlank { null },
                    online = parseCount(textOf(item.get("watchingCount")))
                )
            )
        }
        return LivePage(cards.distinctBy { it.roomId }, list.size() >= CATEGORY_ROOM_PAGE_SIZE)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val encoded = encodeUrl(keyword)
        val url = "$SEARCH_AUTHOR_URL?keyword=$encoded&page=$safePage&lssid="
        // 参考 searchRooms：Author 搜索公开，Referer 带搜索页。
        val headers = roomHeaders(null) + ("Referer" to "$HOME_URL/search?keyword=$encoded")
        val root = LiveHttp.json(url, headers)
        val list = root.fieldObj("data")?.fieldArr("list") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val author = list.objAt(i) ?: continue
            val id = author.fieldStr("id").trim()
            if (id.isEmpty()) continue
            val name = author.fieldStr("name")
            val avatar = secureUrl(author.fieldStr("avatar"))
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = id,
                    title = name.ifBlank { id },
                    anchor = name,
                    sourceUrl = roomUrl(id),
                    coverUrl = avatar,
                    avatarUrl = avatar
                )
            )
        }
        return LivePage(
            cards = cards.take(SEARCH_PAGE_SIZE),
            hasMore = list.size() >= SEARCH_PAGE_SIZE
        )
    }

    /* ------------------------------------------------------------ 请求头与小工具 */

    private fun roomHeaders(cookie: String?): Map<String, String> = ExtractHttp.headers(
        ua = UA,
        cookie = cookie,
        extra = mapOf(
            "Accept" to HTML_ACCEPT,
            "Connection" to "keep-alive",
            "sec-ch-ua" to "Google Chrome;v=107, Chromium;v=107, Not=A?Brand;v=24",
            "sec-ch-ua-platform" to "macOS",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "same-origin",
            "Sec-Fetch-User" to "?1"
        )
    )

    private fun ksImage(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val base = value.substringBefore('?')
        val query = value.substringAfter('?', "")
        val ext = base.substringAfterLast('.', "").lowercase()
        val full = if (ext in IMAGE_EXTENSIONS) {
            value
        } else {
            base + ".jpg" + (if (query.isNotEmpty()) "?$query" else "")
        }
        return secureUrl(full)
    }

    private fun isHttpUrl(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.isAbsolute && !uri.host.isNullOrEmpty()
    }

    private fun isLiveValue(element: JsonElement?): Boolean {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return false
        val primitive = element.asJsonPrimitive
        if (primitive.isBoolean) return primitive.asBoolean
        val normalized = runCatching { primitive.asString }.getOrDefault("").trim().lowercase()
        return normalized == "1" || normalized == "true" || normalized == "live"
    }

    private fun textOf(element: JsonElement?): String {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return ""
        return runCatching { element.asString }.getOrDefault("")
    }

    private fun optInt(obj: JsonObject, name: String): Int? {
        val element = obj.get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching {
            val primitive = element.asJsonPrimitive
            if (primitive.isNumber) {
                primitive.asNumber.toInt()
            } else {
                val text = primitive.asString.trim()
                text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
            }
        }.getOrNull()
    }

    private fun parseCount(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return text.toLongOrNull() ?: parseCnNumber(text)
    }
}
