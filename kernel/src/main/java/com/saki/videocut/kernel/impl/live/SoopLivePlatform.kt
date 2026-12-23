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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * SOOP 直播（原 AfreecaTV，play.sooplive.co.kr/<bjid>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/soop/soop_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口（无需登录、无签名）：
 * - 房间：POST https://live.sooplive.co.kr/afreeca/player_live_api.php?bjid=<id>
 *   （表单：bid/bno/type=live/pwd/player_type=html5/stream_type=common/quality=HD/
 *   mode=landing/from_api=0/is_revive=false），CHANNEL.RESULT：1 直播、0 未开播、-2 封禁。
 * - 线路：CHANNEL.VIEWPRESET[].name + BNO/RMD/CDN；
 *   先 GET <RMD>/broad_stream_assign.html?return_type=<cdn 映射>&broad_key=<bno>-common-<quality>-hls
 *   取 view_url，再 POST 同上的 type=aid（quality=<quality>）取 CHANNEL.AID，拼成 view_url?aid=<AID>。
 * - 列表：live.sooplive.co.kr/api/main_broad_list_api.php；分区/搜索走 sch.sooplive.co.kr/api.php。
 * 只读公开接口；不碰密码/付费/订阅字段，不绕过登录墙。
 */
object SoopLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_SOOP

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.LOGIN,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://www.sooplive.co.kr"
    private const val PLAYER_API = "https://live.sooplive.co.kr/afreeca/player_live_api.php"
    private const val MAIN_LIST_API = "https://live.sooplive.co.kr/api/main_broad_list_api.php"
    private const val SEARCH_API = "https://sch.sooplive.co.kr/api.php"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/128.0.0.0 Safari/537.36"
    private const val PAGE_SIZE = 60
    private const val SEARCH_PAGE_SIZE = 30
    private const val AREA_PAGE_SIZE = 120

    private val RESERVED_PATH = setOf(
        "live", "category", "categories", "search", "ranking", "rank", "bj", "station", "tv", "login", "join"
    )

    private data class Preset(val id: String, val label: String, val bps: Long)

    private data class Detail(
        val room: LiveRoom,
        val presets: List<Preset>,
        val bno: String,
        val rmd: String,
        val cdn: String
    )

    /* ------------------------------------------------------------ 平台入口 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "sooplive.co.kr")

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom = fetchDetail(url).room

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val detail = fetchDetail(url)
        if (!detail.room.isLiving) {
            return LiveSession(detail.room, emptyList(), LiveErrorCode.OFFLINE)
        }
        val streams = streamsFor(detail, detail.presets)
        return LiveSession(detail.room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        return room.nativeQualities.map { LiveQuality(id = it, label = it) }
    }

    override suspend fun streams(
        room: LiveRoom,
        quality: LiveQuality,
        auth: LiveAuth
    ): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val detail = fetchDetail(roomUrl(room.roomId))
        if (!detail.room.isLiving) return emptyList()
        val presets = if (quality.isAll) {
            detail.presets
        } else {
            detail.presets.filter {
                it.id == quality.id || it.label == quality.label || it.label == quality.id
            }
        }
        return streamsFor(detail, presets)
    }

    /* ------------------------------------------------------------ 房间 / 线路 */

    private suspend fun fetchDetail(url: String): Detail {
        val bjid = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val channel = postPlayerApi(bjid, fields = playerFields(bjid))
        val result = channel.fieldInt("RESULT", 0)
        if (result != 1) {
            if (result == 0 || result == -2) {
                val room = LiveRoom(
                    platform = key,
                    roomId = bjid,
                    title = "",
                    anchor = "",
                    sourceUrl = roomUrl(bjid),
                    isLiving = false
                )
                return Detail(room, emptyList(), "", "", "")
            }
            throw LiveException(LiveErrorCode.ROOM_MISSING, result)
        }

        val roomId = channel.fieldStr("BJID").ifBlank { bjid }
        val bno = channel.fieldStr("BNO")
        val nick = unescapeHtml(channel.fieldStr("BJNICK"))
        val title = unescapeHtml(channel.fieldStr("TITLE"))
        val presets = parsePresets(channel.fieldArr("VIEWPRESET"))
        val bnoForCover = bno.ifBlank { channel.fieldStr("BNO") }
        val cover = if (bnoForCover.isBlank()) null else {
            secureUrl("https://liveimg.sooplive.co.kr/m/$bnoForCover?_t=${System.currentTimeMillis()}")
        }
        val avatar = if (roomId.length >= 2) {
            secureUrl("https://stimg.sooplive.co.kr/LOGO/${roomId.substring(0, 2)}/$roomId/$roomId.jpg")
        } else {
            null
        }
        val tags = channel.fieldArr("CATEGORY_TAGS")
        val area = tags?.takeIf { it.size() > 0 }?.get(0)?.takeIf { it.isJsonPrimitive }?.let { element ->
            runCatching { element.asString }.getOrNull()
        }
        val room = LiveRoom(
            platform = key,
            roomId = roomId,
            title = title,
            anchor = nick,
            sourceUrl = roomUrl(roomId),
            coverUrl = cover,
            area = area?.trim()?.takeIf { it.isNotEmpty() },
            online = parseOnlineViewers(channel),
            isLiving = true,
            nativeQualities = presets.map { it.label }
        )
        return Detail(room, presets, bno, channel.fieldStr("RMD"), channel.fieldStr("CDN"))
    }

    private suspend fun streamsFor(detail: Detail, presets: List<Preset>): List<LiveStream> {
        if (presets.isEmpty() || detail.bno.isBlank() || detail.rmd.isBlank()) return emptyList()
        val out = ArrayList<LiveStream>()
        val headers = streamHeaders()
        for (preset in presets) {
            val cdnUrl = getCdnUrl(detail, preset.id)
            val aid = getStreamAid(detail.room.roomId, detail.bno, preset.id)
            if (cdnUrl.isBlank() || aid.isBlank()) continue
            out.add(
                LiveStream(
                    url = "$cdnUrl?aid=$aid",
                    mimeType = LiveHttp.HLS_MIME,
                    quality = preset.label,
                    headers = headers
                )
            )
        }
        return out.distinctBy { it.url }
    }

    private suspend fun getCdnUrl(detail: Detail, quality: String): String {
        if (detail.rmd.isBlank() || detail.bno.isBlank()) return ""
        val returnType = when {
            detail.cdn.contains("gs_cdn") -> "gs_cdn_pc_web"
            detail.cdn.contains("lg_cdn") -> "lg_cdn_pc_web"
            else -> detail.cdn
        }
        val assign = detail.rmd.trimEnd('/') + "/broad_stream_assign.html"
        val url = assign +
            "?return_type=" + encodeUrl(returnType) +
            "&broad_key=" + encodeUrl("${detail.bno}-common-$quality-hls")
        val root = getJson(url, auth.headersFor(key, apiHeaders()))
        return root.fieldStr("view_url")
    }

    private suspend fun getStreamAid(roomId: String, bno: String, quality: String): String {
        val fields = listOf(
            "bid" to roomId,
            "bno" to bno,
            "type" to "aid",
            "pwd" to "",
            "player_type" to "html5",
            "stream_type" to "common",
            "quality" to quality,
            "mode" to "landing",
            "from_api" to "0",
            "is_revive" to "false"
        )
        val channel = postPlayerApi(roomId, fields)
        return channel.fieldStr("AID")
    }

    /* ------------------------------------------------------------ 列表 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = "$MAIN_LIST_API?selectType=action&selectValue=all&orderType=view_cnt" +
            "&pageNo=$safePage&lang=ko_KR"
        val root = getJson(url, auth.headersFor(key, apiHeaders()))
        val list = root.fieldArr("broad") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val roomId = item.fieldStr("user_id")
            if (roomId.isEmpty()) continue
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = roomId,
                    title = unescapeHtml(item.fieldStr("broad_title")),
                    anchor = unescapeHtml(item.fieldStr("user_nick")),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = secureUrl(item.fieldStr("broad_thumb")),
                    avatarUrl = avatarUrl(roomId),
                    area = item.fieldStr("category_name").ifBlank { null },
                    online = parseOnlineViewers(item)
                )
            )
        }
        val total = numberOrNull(root.get("total_cnt"))
        val hasMore = if (total != null) safePage * 60L < total else cards.size >= 60
        return LivePage(cards.distinctBy { it.roomId }, hasMore)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        val url = "$SEARCH_API?m=categoryList&szKeyword=&szOrder=view_cnt&nPageNo=1" +
            "&nListCnt=$AREA_PAGE_SIZE&nOffset=0&szPlatform=pc"
        val root = getJson(url, auth.headersFor(key, apiHeaders()))
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED)
        val list = data.fieldArr("list") ?: throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED)
        val items = ArrayList<LiveAreaItem>()
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val id = item.fieldStr("category_no").trim()
            val name = unescapeHtml(item.fieldStr("category_name"))
            if (id.isEmpty() || name.isEmpty()) continue
            items.add(LiveAreaItem(id = id, name = name, group = "热门"))
        }
        if (items.isEmpty()) throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED)
        return listOf(LiveAreaGroup(name = "热门", areas = items))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = "$SEARCH_API?m=categoryContentsList&szType=live&nPageNo=$safePage" +
            "&nListCnt=$PAGE_SIZE&szPlatform=pc&szOrder=view_cnt_desc&szCateNo=" + encodeUrl(area.id)
        val root = getJson(url, auth.headersFor(key, apiHeaders()))
        val data = root.fieldObj("data") ?: return LivePage(emptyList(), false)
        val list = data.fieldArr("list") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val roomId = item.fieldStr("user_id")
            if (roomId.isEmpty()) continue
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = roomId,
                    title = unescapeHtml(item.fieldStr("broad_title")),
                    anchor = unescapeHtml(item.fieldStr("user_nick")),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = secureUrl(item.fieldStr("thumbnail")),
                    avatarUrl = imageOrNull(item.fieldStr("user_profile_img")) ?: avatarUrl(roomId),
                    area = area.name,
                    online = parseOnlineViewers(item)
                )
            )
        }
        val hasMore = boolOf(data, "is_more") ?: (cards.size >= PAGE_SIZE)
        return LivePage(cards.distinctBy { it.roomId }, hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val query = keyword.trim()
        if (query.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        val url = "$SEARCH_API?l=DF&m=liveSearch&c=UTF-8&w=webk&isMobile=0&onlyParent=1" +
            "&szType=json&szOrder=score&szKeyword=" + encodeUrl(query) +
            "&nPageNo=$safePage&nListCnt=$SEARCH_PAGE_SIZE&tab=live&location=total_search" +
            "&isHashSearch=0&v=2.0"
        val root = getJson(url, auth.headersFor(key, apiHeaders()))
        val list = root.fieldArr("REAL_BROAD") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>()
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val roomId = item.fieldStr("user_id")
            if (roomId.isEmpty()) continue
            val area = unescapeHtml(
                item.fieldStr("broad_cate_name").ifBlank { item.fieldStr("standard_broad_cate_name") }
            )
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = roomId,
                    title = unescapeHtml(item.fieldStr("broad_title")),
                    anchor = unescapeHtml(item.fieldStr("user_nick")),
                    sourceUrl = roomUrl(roomId),
                    coverUrl = secureUrl(item.fieldStr("broad_img")),
                    avatarUrl = avatarUrl(roomId),
                    area = area.ifBlank { null },
                    online = parseOnlineViewers(item)
                )
            )
        }
        val hasMore = boolOf(root, "HAS_MORE_LIST") ?: (cards.size >= SEARCH_PAGE_SIZE)
        return LivePage(cards.distinctBy { it.roomId }, hasMore)
    }

    /* ------------------------------------------------------------ 表单 POST */

    private suspend fun postPlayerApi(roomId: String, fields: List<Pair<String, String>>): JsonObject {
        val url = "$PLAYER_API?bjid=" + encodeUrl(roomId)
        val text = postForm(url, fields, apiHeaders())
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw LiveException(LiveErrorCode.NETWORK)
        return root.fieldObj("CHANNEL") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
    }

    private fun playerFields(roomId: String): List<Pair<String, String>> = listOf(
        "bid" to roomId,
        "bno" to "",
        "type" to "live",
        "pwd" to "",
        "player_type" to "html5",
        "stream_type" to "common",
        "quality" to "HD",
        "mode" to "landing",
        "from_api" to "0",
        "is_revive" to "false"
    )

    private suspend fun postForm(
        url: String,
        fields: List<Pair<String, String>>,
        headers: Map<String, String>
    ): String = suspendCancellableCoroutine { cont ->
        val body = FormBody.Builder().apply {
            fields.forEach { (name, value) -> add(name, value) }
        }.build()
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        val call = ExtractHttp.client.newCall(builder.post(body).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(LiveException(LiveErrorCode.NETWORK, cause = e))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    if (!r.isSuccessful) {
                        if (cont.isActive) {
                            cont.resumeWithException(LiveException(LiveErrorCode.NETWORK, r.code))
                        }
                        return
                    }
                    val text = r.body?.string().orEmpty()
                    if (cont.isActive) cont.resume(text)
                }
            }
        })
    }

    /* ------------------------------------------------------------ 解析小工具 */

    private fun parsePresets(array: com.google.gson.JsonArray?): List<Preset> {
        if (array == null) return emptyList()
        val map = LinkedHashMap<String, Preset>()
        for (i in 0 until array.size()) {
            val item = array.objAt(i) ?: continue
            val name = item.fieldStr("name").trim()
            if (name.isEmpty() || name.equals("auto", ignoreCase = true)) continue
            val identity = name.lowercase()
            if (map.containsKey(identity)) continue
            val label = item.fieldStr("label").trim().ifBlank { qualityLabel(name) }
            val bps = numberOrNull(item.get("bps")) ?: 0L
            map[identity] = Preset(id = name, label = label, bps = bps)
        }
        return map.values.sortedWith(
            compareByDescending<Preset> { it.bps }.thenByDescending { qualityRank(it.id) }.thenBy { it.id }
        )
    }

    private fun qualityRank(raw: String): Int {
        val name = raw.lowercase().replace(Regex("[^a-z0-9]+"), "")
        return when (name) {
            "original", "origin", "source" -> 6
            "master", "uhd" -> 5
            "fullhd", "fhd" -> 4
            "hd" -> 3
            "sd", "normal" -> 2
            "low", "ld" -> 1
            else -> 0
        }
    }

    private fun qualityLabel(raw: String): String = when (raw.lowercase().replace(Regex("[^a-z0-9]+"), "")) {
        "original", "origin", "source" -> "原画"
        "master", "uhd" -> "蓝光"
        "fullhd", "fhd" -> "超清"
        "hd" -> "高清"
        "sd", "normal" -> "标清"
        "low", "ld" -> "流畅"
        "auto" -> "自动"
        else -> raw
    }

    /** SOOP 把 PC/移动观众拆开返回，优先 total_view_cnt，没有就把两个明确字段相加。 */
    fun parseOnlineViewers(room: JsonObject): Long? {
        var explicitZero: Long? = null
        for (name in listOf("total_view_cnt", "view_cnt", "VIEW_CNT")) {
            val value = numberOrNull(room.get(name)) ?: continue
            if (value > 0) return value
            if (explicitZero == null) explicitZero = 0L
        }
        val pairs = listOf(
            "pc_view_cnt" to "mobile_view_cnt",
            "current_view_cnt" to "m_current_view_cnt"
        )
        for ((leftName, rightName) in pairs) {
            val left = numberOrNull(room.get(leftName))
            val right = numberOrNull(room.get(rightName))
            if (left == null && right == null) continue
            val total = (left ?: 0L) + (right ?: 0L)
            if (total > 0) return total
            if (explicitZero == null) explicitZero = 0L
        }
        return explicitZero
    }

    private fun numberOrNull(element: com.google.gson.JsonElement?): Long? {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return null
        val text = runCatching { element.asString }.getOrNull()?.trim() ?: return null
        if (text.isEmpty()) return null
        return text.replace(",", "").replace("，", "").toLongOrNull()
    }

    private fun boolOf(obj: JsonObject, name: String): Boolean? {
        val element = obj.get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isBoolean) return runCatching { primitive.asBoolean }.getOrNull()
        val text = runCatching { primitive.asString }.getOrNull()?.trim()?.lowercase() ?: return null
        return when (text) {
            "true", "1", "y", "yes" -> true
            "false", "0", "n", "no" -> false
            else -> null
        }
    }

    private fun roomIdFromUrl(url: String): String? {
        val uri = runCatching { URI(LiveHttp.asUrl(url)) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "sooplive.co.kr" && !host.endsWith(".sooplive.co.kr")) return null
        val segment = uri.path.orEmpty().split('/').firstOrNull { it.isNotBlank() } ?: return null
        val id = runCatching { java.net.URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment).trim()
        if (id.isEmpty() || id.length > 50) return null
        if (id.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' }) return null
        if (id.lowercase() in RESERVED_PATH) return null
        return id
    }

    private fun roomUrl(roomId: String): String = "https://play.sooplive.co.kr/$roomId"

    private fun avatarUrl(roomId: String): String? {
        if (roomId.length < 2) return null
        return secureUrl("https://stimg.sooplive.co.kr/LOGO/${roomId.substring(0, 2)}/$roomId/m/$roomId.webp")
    }

    private fun imageOrNull(raw: String): String? = secureUrl(raw)

    private suspend fun getJson(url: String, headers: Map<String, String>): JsonObject =
        try {
            LiveHttp.json(url, headers)
        } catch (e: LiveException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }

    private fun apiHeaders(): Map<String, String> = mapOf(
        "Accept" to "*/*",
        "Origin" to ORIGIN,
        "Referer" to "$ORIGIN/",
        "User-Agent" to UA
    )

    private fun streamHeaders(): Map<String, String> = mapOf(
        "Origin" to ORIGIN,
        "Referer" to "$ORIGIN/",
        "User-Agent" to UA
    )
}
