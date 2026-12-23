// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.extract.ExtractHttp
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * YY 直播（www.yy.com/<roomId>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/yy/yy_site.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口：
 * - 房间信息 GET https://www.yy.com/api/liveInfoDetail/<sid>/<sid>/0（cid/sid 都是房间号）
 * - 推荐 GET https://www.yy.com/more/page.action?page=&pageSize=&biz=other&subBiz=idx&moduleId=-1
 * - 搜索 GET https://www.yy.com/apiSearch/doSearch.json?q=&t=120&n=
 * - 取流优先 POST https://stream-manager.yy.com/v3/channel/streams（text/plain JSON body，
 *   gear 为清晰度 id），部分官方频道会被 ErrAuthNotPass 拒绝；参考实现在失败/无档位时改用
 *   移动端 HLS：GET https://interface.yy.com/hls/new/get/<cid>/<sid>/<rate>?source=wapyy&callback=
 *   （rate 1200/4000）。本实现完整保留这条降级链。
 * 分区目录（categoryTabs + 每个分区落地页的 pageInfo）未移植，因此不声明 AREA。
 */
object YyLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_YY

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.LOGIN,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val HOME_URL = "https://www.yy.com"
    private const val API_LIVE_DETAIL = "$HOME_URL/api/liveInfoDetail"
    private const val API_MORE_PAGE = "$HOME_URL/more/page.action"
    private const val API_SEARCH = "$HOME_URL/apiSearch/doSearch.json"
    private const val API_STREAM_MANAGER = "https://stream-manager.yy.com/v3/channel/streams"
    private const val API_MOBILE_HLS = "https://interface.yy.com/hls/new/get"

    private const val STREAM_SDK_VERSION = "5.23.0-beta.2"
    private const val MOBILE_HLS_PREFIX = "mobile-hls:"
    private val MOBILE_HLS_RATES = listOf("1200", "4000")

    private const val PAGE_SIZE = 30
    private const val SEARCH_HAS_MORE_SIZE = 10
    private const val LIVE_TITLE_SUFFIX = "正在直播"

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/128.0.0.0 Safari/537.36"

    private const val WAP_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

    private const val WAP_REFERER = "https://wap.yy.com/mobileweb"

    private val TEXT_MEDIA = "text/plain;charset=UTF-8".toMediaType()

    /** 参考 presetBizAreaNames（动态 biz → 分区名映射来自未移植的分区接口）。 */
    private val PRESET_BIZ_AREA_NAMES: Map<String, String> = mapOf(
        "sing" to "音乐",
        "talk" to "脱口秀",
        "dance" to "舞蹈",
        "red" to "户外",
        "pretty" to "颜值",
        "mc" to "喊麦",
        "sport" to "体育",
        "car" to "二次元",
        "game" to "王者荣耀",
        "zonghe" to "综合"
    )

    private data class YyChannel(val cid: String, val sid: String)

    private data class YyQuality(
        val name: String,
        val id: String,
        val sort: Int,
        val mobileRate: String?
    )

    private data class YyDetail(
        val room: LiveRoom,
        val channel: YyChannel,
        val hasData: Boolean
    )

    /* ------------------------------------------------------------ 地址识别 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "yy.com")

    fun roomUrl(roomId: String): String = "$HOME_URL/$roomId"

    /** 参考 externalRoomTarget 只接受纯数字房间号（www.yy.com/<数字>）。 */
    fun roomIdFromUrl(url: String): String? {
        val path = runCatching { URI(LiveHttp.asUrl(url)).path }.getOrNull() ?: return null
        val id = path.split('/').firstOrNull { it.isNotBlank() } ?: return null
        return id.takeIf { it.isNotEmpty() && it.all { ch -> ch.isDigit() } }
    }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return fetchDetail(roomId, url).room
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val detail = fetchDetail(roomId, url)
        val qualities = if (detail.hasData) fetchQualities(detail.channel) else emptyList()
        val streams = if (detail.hasData) flatten(detail.channel, qualities, LiveQuality.ALL) else emptyList()
        val room = detail.room.copy(nativeQualities = qualities.map { it.name }.distinct())
        val note = when {
            streams.isNotEmpty() -> null
            !room.isLiving -> LiveErrorCode.OFFLINE
            else -> LiveErrorCode.EMPTY
        }
        return LiveSession(room, streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        val roomId = resolveRoomId(room)
        val detail = fetchDetail(roomId, room.sourceUrl)
        if (!detail.hasData) return emptyList()
        return fetchQualities(detail.channel).map { LiveQuality(id = it.id, label = it.name) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = resolveRoomId(room)
        val detail = fetchDetail(roomId, room.sourceUrl)
        if (!detail.hasData) return emptyList()
        val qualities = fetchQualities(detail.channel)
        return flatten(detail.channel, qualities, quality)
    }

    private fun resolveRoomId(room: LiveRoom): String {
        val fromRoom = room.roomId.trim().takeIf { it.isNotEmpty() && it.all { ch -> ch.isDigit() } }
        return fromRoom ?: roomIdFromUrl(room.sourceUrl) ?: throw LiveException(LiveErrorCode.URL_INVALID)
    }

    private suspend fun fetchDetail(roomId: String, sourceUrl: String): YyDetail {
        val root = LiveHttp.json("$API_LIVE_DETAIL/$roomId/$roomId/0", getHeaders())
        val resultCode = optInt(root, "resultCode")
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (resultCode != 0) throw LiveException(LiveErrorCode.ROOM_MISSING, resultCode)
        val rawItem = root.get("data")
        if (rawItem == null || rawItem.isJsonNull || !rawItem.isJsonObject) {
            return YyDetail(
                room = LiveRoom(
                    platform = key,
                    roomId = roomId,
                    title = "",
                    anchor = "",
                    sourceUrl = sourceUrl,
                    isLiving = false
                ),
                channel = YyChannel(roomId, roomId),
                hasData = false
            )
        }
        val item = rawItem.asJsonObject
        val topSid = optInt(item, "sid") ?: roomId.toIntOrNull() ?: 0
        val subSid = optInt(item, "ssid") ?: topSid
        val channel = YyChannel(cid = topSid.toString(), sid = subSid.toString())
        val nick = item.fieldStr("name")
        val users = item.fieldStr("users")
        val room = LiveRoom(
            platform = key,
            roomId = item.fieldStr("sid").trim().ifEmpty { roomId },
            title = stripLiveSuffix(item.fieldStr("desc")),
            anchor = nick,
            sourceUrl = sourceUrl,
            coverUrl = secureUrl(item.fieldStr("thumb2")),
            area = areaNameForBiz(item.fieldStr("biz")),
            online = parseCount(users),
            isLiving = true
        )
        return YyDetail(room, channel, hasData = true)
    }

    private suspend fun resolveUrls(channel: YyChannel, quality: YyQuality): List<String> {
        if (quality.mobileRate != null) {
            val url = mobileHlsUrl(channel, quality.mobileRate) ?: return emptyList()
            return listOf(url)
        }
        val direct = try {
            parsePlayUrls(streamManager(channel, quality.id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (direct.isNotEmpty()) return direct
        // 参考 getPlayUrls：StreamManager 失败时按档位退到移动端 HLS 1200/4000。
        val fallbackRate = if (quality.sort >= 2000) MOBILE_HLS_RATES.last() else MOBILE_HLS_RATES.first()
        val fallback = mobileHlsUrl(channel, fallbackRate) ?: return emptyList()
        return listOf(fallback)
    }

    private suspend fun flatten(channel: YyChannel, qualities: List<YyQuality>, quality: LiveQuality): List<LiveStream> {
        val selected = if (quality.isAll) {
            qualities
        } else {
            qualities.filter {
                it.name == quality.label || it.name == quality.id || it.id == quality.id
            }
        }
        val out = ArrayList<LiveStream>()
        val seen = HashSet<String>()
        for (entry in selected) {
            for (url in resolveUrls(channel, entry)) {
                if (!seen.add(url)) continue
                val mime = if (entry.mobileRate != null) LiveHttp.HLS_MIME else streamMime(url)
                out.add(
                    LiveStream(
                        url = url,
                        mimeType = mime,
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
        return when {
            clean.endsWith(".m3u8") -> LiveHttp.HLS_MIME
            clean.endsWith(".flv") -> LiveHttp.FLV_MIME
            else -> LiveHttp.FLV_MIME
        }
    }

    private fun playHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = "$HOME_URL/", ua = UA)

    /* ------------------------------------------------------------ StreamManager */

    private suspend fun streamManager(channel: YyChannel, qn: String): JsonObject {
        val sequence = System.currentTimeMillis()
        val gear = qn.trim().toIntOrNull() ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val body = streamBody(channel, gear, sequence)
        // 参考 getLiveStreamObj：query 里的 cid 与 sid 都是 subSid；body 的 cidstr/sidstr 亦然。
        val url = "$API_STREAM_MANAGER?uid=0&cid=${encodeUrl(channel.sid)}&sid=${encodeUrl(channel.sid)}" +
            "&appid=0&sequence=$sequence&encode=json"
        val headers = getHeaders().toMutableMap()
        headers["Content-Type"] = "text/plain;charset=UTF-8"
        headers["Referer"] = "$HOME_URL/${channel.cid}/${channel.sid}"
        val text = postText(url, body.toString(), headers)
        return runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
    }

    private fun streamBody(channel: YyChannel, gear: Int, sequence: Long): JsonObject {
        val root = JsonObject()
        val head = JsonObject().apply {
            addProperty("seq", sequence)
            addProperty("appidstr", "0")
            addProperty("bidstr", "121")
            addProperty("cidstr", channel.sid)
            addProperty("sidstr", channel.sid)
            addProperty("uid64", 0)
            addProperty("client_type", 108)
            addProperty("client_ver", STREAM_SDK_VERSION)
            addProperty("stream_sys_ver", 1)
            addProperty("app", "yylive_web")
            addProperty("playersdk_ver", STREAM_SDK_VERSION)
            addProperty("thundersdk_ver", "0")
            addProperty("streamsdk_ver", STREAM_SDK_VERSION)
        }
        root.add("head", head)
        val client = JsonObject().apply {
            addProperty("client", "web")
            addProperty("model", "web0")
            addProperty("cpu", "")
            addProperty("graphics_card", "")
            addProperty("os", "chrome")
            addProperty("osversion", "128.0.0.0")
            addProperty("vsdk_version", "")
            addProperty("app_identify", "")
            addProperty("app_version", "")
            addProperty("business", "")
            addProperty("width", "1366")
            addProperty("height", "768")
            addProperty("scale", "")
            addProperty("client_type", 8)
            addProperty("h265", 0)
        }
        root.add("client_attribute", client)
        val avp = JsonObject().apply {
            addProperty("version", 1)
            addProperty("client_type", 8)
            addProperty("service_type", 0)
            addProperty("imsi", 0)
            addProperty("send_time", sequence / 1000)
            addProperty("line_seq", -1)
            addProperty("gear", gear)
            addProperty("ssl", 1)
            addProperty("stream_format", 0)
        }
        root.add("avp_parameter", avp)
        return root
    }

    private fun parsePlayQualities(payload: JsonObject?): List<YyQuality> {
        val streams = payload?.fieldObj("channel_stream_info")?.fieldArr("streams")
            ?: return emptyList()
        val records = ArrayList<Triple<String, String, Int>>()
        val seenGears = HashSet<String>()
        for (i in 0 until streams.size()) {
            val stream = streams.objAt(i) ?: continue
            val jsonText = stream.fieldStr("json").trim()
            if (jsonText.isEmpty()) continue
            val decoded = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull()
                ?: continue
            val gearInfo = decoded.fieldObj("gear_info") ?: continue
            val name = gearInfo.fieldStr("name").trim()
            val gear = gearInfo.fieldStr("gear").trim()
            val rate = optInt(decoded, "rate") ?: 0
            if (name.isEmpty() || gear.isEmpty() || !seenGears.add(gear)) continue
            records.add(Triple(name, gear, rate))
        }
        val nameCounts = HashMap<String, Int>()
        for (record in records) {
            nameCounts[record.first] = (nameCounts[record.first] ?: 0) + 1
        }
        val qualities = records.map { record ->
            val rawLabel = if (nameCounts[record.first] == 1) {
                record.first
            } else {
                "${record.first} · ${record.second}"
            }
            YyQuality(
                name = yyQualityLabel(rawLabel),
                id = record.second,
                sort = record.third,
                mobileRate = null
            )
        }
        return qualities.sortedByDescending { it.sort }
    }

    private fun parsePlayUrls(payload: JsonObject): List<String> {
        val lineAddr = payload.fieldObj("avp_info_res")?.fieldObj("stream_line_addr")
            ?: return emptyList()
        val urls = ArrayList<String>()
        for ((_, value) in lineAddr.entrySet()) {
            if (value == null || !value.isJsonObject) continue
            val cdnInfo = value.asJsonObject.fieldObj("cdn_info") ?: continue
            var url = cdnInfo.fieldStr("url").trim()
            if (url.isEmpty()) continue
            if (url.startsWith("//")) url = "https:$url"
            if (isHttpUrl(url) && !urls.contains(url)) urls.add(url)
        }
        return urls
    }

    /* ------------------------------------------------------------ 移动端 HLS 降级 */

    private suspend fun fetchQualities(channel: YyChannel): List<YyQuality> {
        val fromStreamManager = try {
            parsePlayQualities(streamManager(channel, "1"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (fromStreamManager.isNotEmpty()) return fromStreamManager
        return mobileHlsQualities(channel)
    }

    private suspend fun mobileHlsQualities(channel: YyChannel): List<YyQuality> {
        val responses = ArrayList<Pair<String, JsonObject?>>(MOBILE_HLS_RATES.size)
        for (rate in MOBILE_HLS_RATES) {
            val payload = try {
                mobileHlsPayload(channel, rate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            responses.add(rate to payload)
        }
        val byStream = LinkedHashMap<String, YyQuality>()
        for ((rate, payload) in responses) {
            if (payload == null) continue
            val width = optInt(payload, "width") ?: 0
            val height = optInt(payload, "height") ?: 0
            val shortEdge = if (width > 0 && height > 0) minOf(width, height) else 0
            val streamKey = payload.fieldStr("video").trim()
            val identity = if (streamKey.isNotEmpty()) streamKey else "${width}x$height"
            val rateInt = rate.toIntOrNull() ?: 0
            val tier = if (rate == MOBILE_HLS_RATES.first()) "流畅" else "高清"
            val resolution = if (shortEdge > 0) " · ${shortEdge}p" else ""
            byStream[identity] = YyQuality(
                name = "$tier$resolution",
                id = "$MOBILE_HLS_PREFIX$rate",
                sort = rateInt,
                mobileRate = rate
            )
        }
        return byStream.values.sortedByDescending { it.sort }
    }

    private suspend fun mobileHlsPayload(channel: YyChannel, rate: String): JsonObject? {
        val url = "$API_MOBILE_HLS/${channel.cid}/${channel.sid}/$rate?source=wapyy&callback="
        val headers = getHeaders().toMutableMap()
        headers["Referer"] = "$WAP_REFERER/${channel.cid}/${channel.sid}"
        headers["User-Agent"] = WAP_UA
        val text = getTextOrThrow(url, headers)
        return parseMobileHlsPayload(text)
    }

    private suspend fun mobileHlsUrl(channel: YyChannel, rate: String): String? {
        val payload = mobileHlsPayload(channel, rate) ?: return null
        val url = payload.fieldStr("hls").trim()
        return url.takeIf { isHttpUrl(it) }
    }

    private fun parseMobileHlsPayload(payload: String): JsonObject? {
        val source = payload.trim()
        val jsonStart = source.indexOf('{')
        val jsonEnd = source.lastIndexOf('}')
        if (jsonStart < 0 || jsonEnd < jsonStart) return null
        val value = runCatching {
            JsonParser.parseString(source.substring(jsonStart, jsonEnd + 1)).asJsonObject
        }.getOrNull() ?: return null
        val code = optInt(value, "code") ?: return null
        if (code != 0) return null
        val url = value.fieldStr("hls").trim()
        return if (isHttpUrl(url)) value else null
    }

    /* ------------------------------------------------------------ 推荐 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = "$API_MORE_PAGE?page=$safePage&pageSize=$PAGE_SIZE&biz=other&subBiz=idx&moduleId=-1"
        val root = LiveHttp.json(url, auth.headersFor(key, getHeaders()))
        val list = root.fieldObj("data")?.fieldArr("data") ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(list.size())
        for (i in 0 until list.size()) {
            val item = list.objAt(i) ?: continue
            val sid = item.fieldStr("sid").trim()
            if (sid.isEmpty() || sid == "null") continue
            val nick = item.fieldStr("name")
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = sid,
                    title = stripLiveSuffix(item.fieldStr("desc")).ifBlank { nick },
                    anchor = nick,
                    sourceUrl = roomUrl(sid),
                    coverUrl = secureUrl(item.fieldStr("thumb2")),
                    avatarUrl = secureUrl(item.fieldStr("avatar")),
                    area = areaNameForBiz(item.fieldStr("biz")),
                    online = parseCount(item.fieldStr("users"))
                )
            )
        }
        return LivePage(cards.distinctBy { it.roomId }, list.size() >= PAGE_SIZE)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val url = "$API_SEARCH?q=${encodeUrl(keyword)}&t=120&n=$safePage"
        val root = LiveHttp.json(url, auth.headersFor(key, getHeaders()))
        val docs = root.fieldObj("data")
            ?.fieldObj("searchResult")
            ?.fieldObj("response")
            ?.fieldObj("120")
            ?.fieldArr("docs")
            ?: return LivePage(emptyList(), false)
        val cards = ArrayList<LiveCard>(docs.size())
        for (i in 0 until docs.size()) {
            val item = docs.objAt(i) ?: continue
            val sid = item.fieldStr("sid").trim()
            if (sid.isEmpty() || sid == "null") continue
            val nick = item.fieldStr("name")
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = sid,
                    title = stripLiveSuffix(item.fieldStr("channelName")).ifBlank { nick },
                    anchor = nick,
                    sourceUrl = roomUrl(sid),
                    coverUrl = secureUrl(item.fieldStr("posterurl")),
                    avatarUrl = secureUrl(item.fieldStr("headurl")),
                    area = areaNameForBiz(item.fieldStr("biz")),
                    online = parseCount(item.fieldStr("users"))
                )
            )
        }
        // 参考搜索结果未暴露总条数，服务端每页约 10 条；hasMore 按此估算（未联网核实）。
        return LivePage(cards.distinctBy { it.roomId }, docs.size() >= SEARCH_HAS_MORE_SIZE)
    }

    /* ------------------------------------------------------------ 请求头与 HTTP */

    private fun getHeaders(): Map<String, String> = ExtractHttp.headers(
        referer = "$HOME_URL/",
        ua = UA,
        extra = mapOf(
            "Accept" to "*/*",
            "Origin" to HOME_URL,
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-site"
        )
    )

    private suspend fun getTextOrThrow(url: String, headers: Map<String, String>): String =
        try {
            ExtractHttp.getText(url, headers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }

    private suspend fun postText(url: String, body: String, headers: Map<String, String>): String =
        suspendCancellableCoroutine { cont ->
            val builder = Request.Builder().url(url)
            headers.forEach { (name, value) -> builder.header(name, value) }
            val call = ExtractHttp.client.newCall(builder.post(body.toRequestBody(TEXT_MEDIA)).build())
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

    /* ------------------------------------------------------------ 小工具 */

    private fun stripLiveSuffix(raw: String): String {
        if (!raw.endsWith(LIVE_TITLE_SUFFIX)) return raw
        return raw.substring(0, raw.length - LIVE_TITLE_SUFFIX.length).trim()
    }

    private fun areaNameForBiz(biz: String): String? {
        val value = biz.trim()
        if (value.isEmpty()) return null
        return PRESET_BIZ_AREA_NAMES[value] ?: value
    }

    private fun yyQualityLabel(raw: String): String {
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

    private fun parseCount(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return text.toLongOrNull() ?: parseCnNumber(text)
    }

    private fun optInt(obj: JsonObject?, name: String): Int? {
        val element = obj?.get(name) ?: return null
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

    private fun isHttpUrl(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.isAbsolute && !uri.host.isNullOrEmpty()
    }
}
