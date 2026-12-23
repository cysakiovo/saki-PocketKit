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
import java.security.SecureRandom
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
 * AcFun 直播（live.acfun.cn/live/<authorId>）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/acfun/acfun_api.dart,
 * acfun_site.dart and acfun_directory.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口：
 * - 房间信息 GET https://live.acfun.cn/api/live/info?authorId=<id>
 * - 分区目录 GET https://live.acfun.cn/api/channel/list?count=&pcursor=&filters=
 * - 播放：先用一次性匿名访客登录 POST https://id.app.acfun.cn/rest/app/visitor/login
 *   （表单 sid=acfun.api.visitor，Cookie _did=web_<16位随机>），再
 *   POST https://api.kuaishouzt.com/rest/zt/live/web/startPlay?...（表单 authorId=&pullStreamType=FLV，result 必须为 1）；
 *   清晰度取 data.videoPlayRes.liveAdaptiveManifest。
 * 匿名作者搜索（BigPipe HTML）未移植，因此不声明 SEARCH；付费专场（paidShowUuid）
 * 在未购买时直接返回无线路 + NEED_LOGIN，不尝试绕过。
 */
object AcfunLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_ACFUN

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://live.acfun.cn"
    private const val REFERER = "$ORIGIN/"
    private const val API_LIVE_INFO = "$ORIGIN/api/live/info"
    private const val API_CHANNEL_LIST = "$ORIGIN/api/channel/list"
    private const val LOGIN_URL = "https://id.app.acfun.cn/rest/app/visitor/login"
    private const val PLAYBACK_URL = "https://api.kuaishouzt.com/rest/zt/live/web/startPlay"

    private const val DIR_COUNT = 30
    private const val ALL_FILTER_ID = 0
    private const val VISITOR_TTL_MS = 5 * 60 * 1000L

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/140.0.0.0 Safari/537.36"

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    private val AUTHOR_ID_RE = Regex("^[1-9][0-9]{0,19}$")
    private val FORM_MEDIA = "application/x-www-form-urlencoded".toMediaType()
    private val RANDOM = SecureRandom()

    private data class Visitor(
        val did: String,
        val userId: String,
        val token: String,
        val security: String,
        val expiresAt: Long
    )

    private class MutableAcQuality(
        val label: String,
        var rank: Int,
        val urls: LinkedHashSet<String>
    )

    private data class AcQuality(
        val id: String,
        val label: String,
        val rank: Int,
        val urls: List<String>
    )

    private data class AcPlayback(
        val liveId: String,
        val qualities: List<AcQuality>,
        val tickets: List<String>,
        val enterRoomAttach: String
    )

    private data class AcRoom(
        val room: LiveRoom,
        val liveId: String,
        val paidLocked: Boolean
    )

    private data class DirectoryParsed(
        val cards: List<LiveCard>,
        val nextCursor: String?,
        val categories: List<LiveAreaItem>
    )

    private data class DirSequence(
        val cursors: MutableMap<Int, String> = HashMap(),
        var lastPage: Int? = null
    )

    private val directorySequences = HashMap<String, DirSequence>()
    private val directoryLock = Any()

    @Volatile
    private var visitor: Visitor? = null

    /* ------------------------------------------------------------ 地址识别 */

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "live.acfun.cn")

    fun roomUrl(roomId: String): String = "$ORIGIN/live/$roomId"

    /** https://live.acfun.cn/live/<authorId>（也容忍 /<authorId> 与分享文案）。 */
    fun roomIdFromUrl(url: String): String? {
        val raw = url.trim()
        if (raw.isEmpty()) return null
        val target = ExtractHttp.firstUrl(raw) ?: raw
        val uri = runCatching { URI(LiveHttp.asUrl(target)) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "live.acfun.cn" && !host.endsWith(".live.acfun.cn")) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        val candidateRaw = when {
            segments.size >= 2 && segments[0].equals("live", ignoreCase = true) -> segments[1]
            segments.isNotEmpty() -> segments.last()
            else -> ExtractHttp.queryParam(uri.toString(), "authorId")
        }
        val candidate = candidateRaw ?: return null
        return candidate.takeIf { AUTHOR_ID_RE.matches(it) }
    }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return fetchRoomInfo(roomId, url).room
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val info = fetchRoomInfo(roomId, url)
        if (!info.room.isLiving) return LiveSession(info.room, emptyList(), LiveErrorCode.OFFLINE)
        if (info.paidLocked) return LiveSession(info.room, emptyList(), LiveErrorCode.NEED_LOGIN)
        val playback = fetchPlayback(roomId)
        val streams = flatten(playback, LiveQuality.ALL)
        val room = info.room.copy(nativeQualities = playback.qualities.map { it.label }.distinct())
        return LiveSession(room, streams, if (streams.isEmpty()) LiveErrorCode.EMPTY else null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (room.nativeQualities.isNotEmpty()) {
            return room.nativeQualities.map { LiveQuality(id = it, label = it) }
        }
        val roomId = resolveRoomId(room)
        val info = fetchRoomInfo(roomId, room.sourceUrl)
        if (!info.room.isLiving || info.paidLocked) return emptyList()
        return fetchPlayback(roomId).qualities.map { LiveQuality(id = it.id, label = it.label) }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val roomId = resolveRoomId(room)
        val info = fetchRoomInfo(roomId, room.sourceUrl)
        if (!info.room.isLiving || info.paidLocked) return emptyList()
        return flatten(fetchPlayback(roomId), quality)
    }

    private fun resolveRoomId(room: LiveRoom): String {
        val fromRoom = room.roomId.trim().takeIf { AUTHOR_ID_RE.matches(it) }
        return fromRoom ?: roomIdFromUrl(room.sourceUrl) ?: throw LiveException(LiveErrorCode.URL_INVALID)
    }

    private suspend fun fetchRoomInfo(roomId: String, sourceUrl: String): AcRoom {
        if (!AUTHOR_ID_RE.matches(roomId)) throw LiveException(LiveErrorCode.URL_INVALID)
        val text = getTextOrThrow("$API_LIVE_INFO?authorId=${encodeUrl(roomId)}", playHeaders())
        val data = parseJsonObject(text) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val result = optInt(data, "result") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (result != 0) throw LiveException(LiveErrorCode.ROOM_MISSING, result)
        val user = data.fieldObj("user") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val name = user.fieldStr("name").trim()
        if (data.fieldStr("authorId").trim() != roomId ||
            user.fieldStr("id").trim() != roomId ||
            name.isEmpty()
        ) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val liveId = data.fieldStr("liveId").trim()
        val streamName = data.fieldStr("streamName").trim()
        if (liveId.isEmpty() != streamName.isEmpty()) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val live = liveId.isNotEmpty()
        val paidShowUuid = data.fieldStr("paidShowUuid").trim()
        val bought = isTrue(data.get("paidShowUserBuyStatus"))
        val paidLocked = live && paidShowUuid.isNotEmpty() && !bought
        val count = optLong(data, "onlineCount")
        val covers = data.get("coverUrls")?.takeIf { it.isJsonArray }?.asJsonArray
        val cover = if (covers != null && covers.size() > 0) {
            imageUrl(primitiveText(covers.get(0)))
        } else {
            null
        }
        val room = LiveRoom(
            platform = key,
            roomId = roomId,
            title = data.fieldStr("title"),
            anchor = name,
            sourceUrl = sourceUrl,
            coverUrl = cover,
            avatarUrl = imageUrl(user.fieldStr("headUrl")),
            area = data.fieldObj("type")?.fieldStr("name")?.ifBlank { null },
            online = if (count != null && count >= 0) count else null,
            isLiving = live
        )
        return AcRoom(room, liveId, paidLocked)
    }

    /* ------------------------------------------------------------ 匿名访客与播放 */

    private suspend fun visitorSession(): Visitor {
        val now = System.currentTimeMillis()
        val cached = visitor
        if (cached != null && now < cached.expiresAt) return cached
        return loginVisitor()
    }

    private suspend fun loginVisitor(): Visitor {
        val did = "web_" + randomAlpha(16)
        val headers = playHeaders().toMutableMap()
        headers["Cookie"] = "_did=$did;"
        val text = postFormText(LOGIN_URL, mapOf("sid" to "acfun.api.visitor"), headers)
        val data = parseJsonObject(text) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val result = optInt(data, "result") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (result != 0) throw LiveException(LiveErrorCode.NEED_LOGIN, result)
        val userId = data.fieldStr("userId").trim()
        if (!AUTHOR_ID_RE.matches(userId)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val token = data.fieldStr("acfun.api.visitor_st").trim()
        if (token.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val session = Visitor(
            did = did,
            userId = userId,
            token = token,
            security = data.fieldStr("acSecurity").trim(),
            expiresAt = System.currentTimeMillis() + VISITOR_TTL_MS
        )
        visitor = session
        return session
    }

    private suspend fun fetchPlayback(authorId: String): AcPlayback {
        val session = visitorSession()
        val query = listOf(
            "subBiz" to "mainApp",
            "kpn" to "ACFUN_APP",
            "kpf" to "PC_WEB",
            "userId" to session.userId,
            "did" to session.did,
            "acfun.api.visitor_st" to session.token
        ).joinToString("&") { (name, value) -> encodeUrl(name) + "=" + encodeUrl(value) }
        val text = postFormText(
            "$PLAYBACK_URL?$query",
            mapOf("authorId" to authorId, "pullStreamType" to "FLV"),
            playHeaders()
        )
        val data = parseJsonObject(text) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val result = optInt(data, "result") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (result != 1) {
            // 参考：startPlay 失败时清掉缓存的访客会话，下次重新登录。
            visitor = null
            throw LiveException(LiveErrorCode.UNKNOWN, result)
        }
        val payload = asJsonObject(data.get("data")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val liveId = payload.fieldStr("liveId").trim()
        if (liveId.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val tickets = ArrayList<String>()
        val rawTickets = payload.get("availableTickets")
        if (rawTickets != null && rawTickets.isJsonArray) {
            val arr = rawTickets.asJsonArray
            for (i in 0 until arr.size()) {
                val entry = arr.get(i)
                if (entry == null || entry.isJsonNull || !entry.isJsonPrimitive) continue
                val primitive = entry.asJsonPrimitive
                if (!primitive.isString) continue
                val value = primitive.asString.trim()
                if (value.isNotEmpty()) tickets.add(value)
            }
        }
        val qualities = parsePlaybackQualities(payload.get("videoPlayRes"))
        return AcPlayback(
            liveId = liveId,
            qualities = qualities,
            tickets = tickets,
            enterRoomAttach = payload.fieldStr("enterRoomAttach")
        )
    }

    /**
     * 参考 AcfunApi.parseQualities：隐藏轨道跳过；同一 qualityType 合并 URL 取最大 rank；
     * 已知 level 排在未知 level 前，未知组按 bitrate 排；label 为空时按类型映射中文。
     */
    private fun parsePlaybackQualities(raw: JsonElement?): List<AcQuality> {
        val wrapper = asJsonObject(raw) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val manifests = wrapper.fieldArr("liveAdaptiveManifest")
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val merged = LinkedHashMap<String, MutableAcQuality>()
        for (i in 0 until manifests.size()) {
            val manifest = manifests.objAt(i) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val adaptation = manifest.fieldObj("adaptationSet")
                ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val representations = adaptation.fieldArr("representation")
                ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            for (j in 0 until representations.size()) {
                val item = representations.objAt(j) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                if (isTrue(item.get("hidden"))) continue
                val url = item.fieldStr("url").trim()
                if (!isHttpUrl(url)) continue
                val type = item.fieldStr("qualityType").trim()
                val idNumber = optLong(item, "id")
                val id = when {
                    type.isNotEmpty() -> type
                    idNumber != null -> "id:$idNumber"
                    else -> throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                }
                val name = item.fieldStr("name").trim()
                val label = if (name.isNotEmpty()) {
                    name
                } else {
                    when (type) {
                        "STANDARD" -> "高清"
                        "HIGH" -> "超清"
                        "SUPER" -> "蓝光"
                        "BLUE_RAY" -> "高码率"
                        else -> "画质 $id"
                    }
                }
                val level = optLong(item, "level")
                val bitrate = optLong(item, "bitrate") ?: 0L
                val rank = if (level != null && level >= 0) {
                    1000000 + level.coerceIn(0, 999999).toInt()
                } else {
                    bitrate.coerceIn(0, 999999).toInt()
                }
                val existing = merged[id]
                if (existing == null) {
                    merged[id] = MutableAcQuality(label = label, rank = rank, urls = linkedSetOf(url))
                } else {
                    existing.rank = maxOf(existing.rank, rank)
                    existing.urls.add(url)
                }
            }
        }
        if (merged.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return merged.entries.map { entry ->
            val quality = entry.value
            AcQuality(
                id = entry.key,
                label = quality.label,
                rank = quality.rank,
                urls = quality.urls.toList()
            )
        }.sortedWith(compareByDescending<AcQuality> { it.rank }.thenBy { it.id })
    }

    private fun flatten(playback: AcPlayback, quality: LiveQuality): List<LiveStream> {
        val selected = if (quality.isAll) {
            playback.qualities
        } else {
            playback.qualities.filter { it.label == quality.label || it.id == quality.id }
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
                        quality = entry.label,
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
            // startPlay 明确请求 pullStreamType=FLV；无扩展名时按 FLV 处理。
            else -> LiveHttp.FLV_MIME
        }
    }

    /* ------------------------------------------------------------ 目录 / 分区 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage =
        directoryPage(page.coerceAtLeast(1), DIR_COUNT, filters = null)

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> {
        // 参考注释：这套元数据读取不能重置正在使用的目录分页序列。
        val parsed = parseDirectory(fetchDirectoryRaw(cursor = "", count = 1, filters = null))
        if (parsed.categories.isEmpty()) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        return listOf(LiveAreaGroup(name = "", areas = parsed.categories))
    }

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val type = area.parentId.trim().toIntOrNull() ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val id = area.id.trim().toIntOrNull() ?: throw LiveException(LiveErrorCode.URL_INVALID)
        if (type < 0 || id < 0) throw LiveException(LiveErrorCode.URL_INVALID)
        val filters = if (id == ALL_FILTER_ID) null else encodeFilter(type, id)
        return directoryPage(page.coerceAtLeast(1), DIR_COUNT, filters)
    }

    private fun encodeFilter(type: Int, id: Int): String =
        "[{\"filterType\":$type,\"filterId\":$id}]"

    private suspend fun directoryPage(page: Int, count: Int, filters: String?): LivePage {
        val key = "$count|${filters.orEmpty()}"
        var sequence: DirSequence? = null
        var cursor: String? = null
        synchronized(directoryLock) {
            var seq = directorySequences[key]
            if (page == 1 || seq == null) {
                seq = DirSequence()
                seq.cursors[1] = ""
                directorySequences[key] = seq
            }
            val lastPage = seq.lastPage
            if (lastPage != null && page > lastPage) {
                return LivePage(emptyList(), false)
            }
            sequence = seq
            cursor = seq.cursors[page]
        }
        val seq = sequence ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val startCursor = cursor ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val parsed = parseDirectory(fetchDirectoryRaw(startCursor, count, filters))
        val next = parsed.nextCursor
        var hasMore = false
        synchronized(directoryLock) {
            if (directorySequences[key] === seq) {
                if (next == null) {
                    seq.lastPage = page
                } else {
                    val cycle = next == startCursor ||
                        seq.cursors.entries.any { it.key <= page && it.value == next }
                    if (cycle) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                    seq.cursors[page + 1] = next
                }
            }
            hasMore = next != null
        }
        return LivePage(parsed.cards, hasMore)
    }

    private suspend fun fetchDirectoryRaw(cursor: String, count: Int, filters: String?): JsonObject {
        val url = buildString {
            append(API_CHANNEL_LIST)
            append("?count=").append(count.coerceIn(1, 60))
            append("&pcursor=").append(encodeUrl(cursor))
            if (filters != null) append("&filters=").append(encodeUrl(filters))
        }
        return LiveHttp.json(url, playHeaders())
    }

    private fun parseDirectory(root: JsonObject): DirectoryParsed {
        val data = root.fieldObj("channelListData") ?: root
        val result = optInt(data, "result") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (result != 0) throw LiveException(LiveErrorCode.PLAZA_LOAD_FAILED, result)
        val liveList = data.get("liveList")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val cursorEl = data.get("pcursor") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val cursorPrimitive = cursorEl.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (!cursorPrimitive.isString && !cursorPrimitive.isNumber) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val cursorText = cursorPrimitive.asString.trim()
        val nextCursor = if (cursorText.isEmpty() || cursorText == "no_more") null else cursorText
        val cards = ArrayList<LiveCard>(liveList.size())
        for (i in 0 until liveList.size()) {
            val item = liveList.objAt(i) ?: continue
            directoryCard(item)?.let { cards.add(it) }
        }
        val channelFilters = root.get("channelFilters")
        val categories = if (channelFilters != null && !channelFilters.isJsonNull) {
            parseCategories(channelFilters)
        } else {
            emptyList()
        }
        return DirectoryParsed(cards, nextCursor, categories)
    }

    private fun parseCategories(raw: JsonElement?): List<LiveAreaItem> {
        val wrapper = asJsonObject(raw) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val groups = wrapper.get("liveChannelDisplayFilters")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val result = LinkedHashMap<String, LiveAreaItem>()
        for (i in 0 until groups.size()) {
            val group = groups.objAt(i) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val filters = group.get("displayFilters")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            for (j in 0 until filters.size()) {
                val filter = filters.objAt(j) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                val type = optInt(filter, "filterType") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                val id = optInt(filter, "filterId") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                val name = filter.fieldStr("name").trim()
                if (type < 0 || id < 0 || name.isEmpty()) {
                    throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
                }
                if (id == ALL_FILTER_ID) continue
                val key = "$type:$id"
                if (!result.containsKey(key)) {
                    result[key] = LiveAreaItem(
                        id = id.toString(),
                        name = name,
                        group = "",
                        parentId = type.toString()
                    )
                }
            }
        }
        return result.values.toList()
    }

    /**
     * 目录项与房间详情共用同一校验：authorId 与 user.id 一致、user.name 非空、
     * liveId 与 streamName 同时为空或同时非空。目录项不要求带 result（参考手动补 0）。
     */
    private fun directoryCard(item: JsonObject): LiveCard? {
        val roomId = item.fieldStr("authorId").trim().takeIf { AUTHOR_ID_RE.matches(it) } ?: return null
        val user = item.fieldObj("user") ?: return null
        val name = user.fieldStr("name").trim()
        if (name.isEmpty() || user.fieldStr("id").trim() != roomId) return null
        val liveId = item.fieldStr("liveId").trim()
        val streamName = item.fieldStr("streamName").trim()
        if (liveId.isEmpty() != streamName.isEmpty()) return null
        val covers = item.get("coverUrls")?.takeIf { it.isJsonArray }?.asJsonArray
        val cover = if (covers != null && covers.size() > 0) {
            imageUrl(primitiveText(covers.get(0)))
        } else {
            null
        }
        val count = optLong(item, "onlineCount")
        return LiveCard(
            platform = key,
            roomId = roomId,
            title = item.fieldStr("title").ifBlank { name },
            anchor = name,
            sourceUrl = roomUrl(roomId),
            coverUrl = cover,
            avatarUrl = imageUrl(user.fieldStr("headUrl")),
            area = item.fieldObj("type")?.fieldStr("name")?.ifBlank { null },
            online = if (count != null && count >= 0) count else null
        )
    }

    /* ------------------------------------------------------------ 请求头与 HTTP */

    private fun playHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = REFERER, ua = USER_AGENT)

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

    private suspend fun postFormText(
        url: String,
        fields: Map<String, String>,
        headers: Map<String, String>
    ): String = suspendCancellableCoroutine { cont ->
        val body = fields.entries.joinToString("&") { (name, value) ->
            encodeUrl(name) + "=" + encodeUrl(value)
        }
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        val call = ExtractHttp.client.newCall(
            builder.post(body.toRequestBody(FORM_MEDIA)).build()
        )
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

    private fun randomAlpha(length: Int): String {
        val builder = StringBuilder(length)
        repeat(length) { builder.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]) }
        return builder.toString()
    }

    private fun parseJsonObject(text: String): JsonObject? =
        runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()

    /** 兼容 JSON 字符串再包一层的字段（参考 object() 对 String 会 jsonDecode）。 */
    private fun asJsonObject(element: JsonElement?): JsonObject? {
        if (element == null || element.isJsonNull) return null
        if (element.isJsonObject) return element.asJsonObject
        if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
            return runCatching { JsonParser.parseString(element.asString).asJsonObject }.getOrNull()
        }
        return null
    }

    private fun isTrue(element: JsonElement?): Boolean {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return false
        val primitive = element.asJsonPrimitive
        return primitive.isBoolean && primitive.asBoolean
    }

    private fun primitiveText(element: JsonElement?): String {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return ""
        return runCatching { element.asString }.getOrDefault("").trim()
    }

    private fun optInt(obj: JsonObject?, name: String): Int? {
        val value = optLong(obj, name) ?: return null
        return value.toInt()
    }

    private fun optLong(obj: JsonObject?, name: String): Long? {
        val element = obj?.get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching {
            val primitive = element.asJsonPrimitive
            if (primitive.isNumber) {
                primitive.asLong
            } else {
                val text = primitive.asString.trim()
                text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong()
            }
        }.getOrNull()
    }

    private fun imageUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val normalized = if (value.startsWith("//")) "https:$value" else value
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) return null
        return secureUrl(normalized)
    }

    private fun isHttpUrl(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val userInfo = uri.userInfo
        if (userInfo != null && userInfo.isNotEmpty()) return false
        return uri.isAbsolute && !uri.host.isNullOrEmpty()
    }
}
