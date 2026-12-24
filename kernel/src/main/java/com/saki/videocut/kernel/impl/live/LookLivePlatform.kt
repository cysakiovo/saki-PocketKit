// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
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
import okio.ByteString
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import java.net.URLDecoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * LOOK 直播（look.163.com/live?id=...）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/looklive/look_live_api.dart,
 * look_live_site.dart and look_live_link.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开网页接口：POST https://api.look.163.com/weapi/...，请求体为纯 AES-CBC + RSA
 * 的 params/encSecKey 表单（公开浏览器端加密，不是账号签名）。
 * 参考目录只覆盖官方推荐（视频 / 语音各一页 20 条），搜索是对当前推荐快照的本地过滤；
 * 播放地址来自 *.live.126.net（HLS / FLV），带平台头 Origin / Referer。
 */
object LookLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_LOOK

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://look.163.com"
    private const val API_ORIGIN = "https://api.look.163.com"
    private const val DIR_VIDEO = "/weapi/livestream/homepage/recommend"
    private const val DIR_AUDIO = "/weapi/livestream/listen/homepage/recommend/list"
    private const val ROOM_PATH = "/weapi/livestream/room/get/v3"
    private const val SERVER_PAGE_SIZE = 20
    private const val PAGE_SIZE = 30
    private const val AREA_NAME = "LOOK 直播"

    private const val NONCE = "0CoJUm6Qyw8W8jud"
    private const val SECRET_KEY = "0123456789abcdef"
    private const val AES_IV = "0102030405060708"
    private const val RSA_PUBLIC_KEY = "010001"
    private const val RSA_MODULUS =
        "00e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629ec" +
            "4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424d813" +
            "cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7"

    private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private val ROOM_ID_RE = Regex("^[1-9][0-9]{1,17}$")
    private val IDENTIFIER_RE = Regex("^[1-9][0-9]{0,18}$")
    private val LIVE_HOST_RE = Regex("^[a-z0-9-]+\\.live\\.126\\.net$")
    private val HLS_PATH_RE = Regex("^/live/[a-f0-9]{32}/playlist\\.m3u8$")
    private val FLV_PATH_RE = Regex("^/live/[a-f0-9]{32}\\.flv$")

    private enum class LookKind(val id: String, val label: String) {
        VIDEO("video", "视频直播"),
        AUDIO("audio", "语音直播")
    }

    private enum class LookState { LIVE, OFFLINE, BANNED, UNKNOWN }

    private data class LookVariant(val id: String, val protocol: String, val url: String) {
        val label: String get() = protocol.uppercase()
        val mimeType: String get() = if (protocol == "hls") LiveHttp.HLS_MIME else LiveHttp.FLV_MIME
    }

    private data class LookRoom(
        val roomId: String,
        val title: String,
        val nick: String,
        val avatar: String?,
        val cover: String?,
        val kind: LookKind,
        val streamType: Int?,
        val state: LookState,
        val popularity: Long?,
        val currentViewers: Long?,
        val variants: List<LookVariant>
    )

    private data class LookDirectoryPage(val rooms: List<LookRoom>, val hasMore: Boolean)

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "look.163.com")

    /* ------------------------------------------------------------ 请求加密 */

    private fun aes(value: String, key: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(AES_IV.toByteArray(Charsets.UTF_8))
        )
        // 用 OkHttp 自带的 okio Base64，不依赖 android.util.Base64，纯 JVM 单测/巡检也能跑。
        return ByteString.of(*cipher.doFinal(value.toByteArray(Charsets.UTF_8))).base64()
    }

    private fun encryptPayload(payload: JsonObject): Map<String, String> {
        val first = aes(payload.toString(), NONCE)
        val params = aes(first, SECRET_KEY)
        val reversedHex = SECRET_KEY.toByteArray(Charsets.UTF_8)
            .reversedArray()
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        val encrypted = BigInteger(reversedHex, 16)
            .modPow(BigInteger(RSA_PUBLIC_KEY, 16), BigInteger(RSA_MODULUS, 16))
            .toString(16)
            .padStart(256, '0')
        val form = LinkedHashMap<String, String>()
        form["params"] = params
        form["encSecKey"] = encrypted
        return form
    }

    /* ------------------------------------------------------------ 网络请求 */

    private suspend fun postForm(path: String, payload: JsonObject): JsonObject {
        val form = encryptPayload(payload)
        val body = form.entries.joinToString("&") { "${encodeUrl(it.key)}=${encodeUrl(it.value)}" }
        val request = Request.Builder()
            .url(API_ORIGIN + path)
            .post(body.toRequestBody(FORM_MEDIA))
            .header("Accept", "application/json, text/plain, */*")
            .header("Origin", ORIGIN)
            .header("Referer", "$ORIGIN/")
            .header("User-Agent", "Mozilla/5.0")
            .build()
        val (status, text) = try {
            httpPost(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }
        if (status != 200) {
            val code = when (status) {
                401, 403 -> LiveErrorCode.NEED_LOGIN
                404 -> LiveErrorCode.ROOM_MISSING
                429 -> LiveErrorCode.NETWORK
                else -> LiveErrorCode.NETWORK
            }
            throw LiveException(code, status)
        }
        val root = runCatching { ExtractHttp.parseObject(text) }.getOrNull()
            ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val code = root.fieldInt("code", -1)
        if (code == 404) throw LiveException(LiveErrorCode.ROOM_MISSING, code)
        if (code == 424 || code == 520 || code == 522 || code == 555) {
            throw LiveException(LiveErrorCode.REGION_BLOCKED, code)
        }
        if (code != 200) throw LiveException(LiveErrorCode.UNKNOWN, code)
        return root.fieldObj("data") ?: JsonObject()
    }

    private suspend fun httpPost(request: Request): Pair<Int, String> =
        suspendCancellableCoroutine { cont ->
            val call = ExtractHttp.client.newCall(request)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        val text = runCatching { r.body?.string().orEmpty() }.getOrDefault("")
                        if (cont.isActive) cont.resume(r.code to text)
                    }
                }
            })
        }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val id = parseRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return toRoom(fetchDetail(id))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val id = parseRoomId(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val room = fetchDetail(id)
        val streams = streamsOf(room)
        val note = when {
            room.state == LookState.BANNED -> LiveErrorCode.REGION_BLOCKED
            room.state == LookState.OFFLINE -> LiveErrorCode.OFFLINE
            room.state == LookState.UNKNOWN -> LiveErrorCode.UNKNOWN
            room.state == LookState.LIVE && streams.isEmpty() ->
                if (room.streamType == 50) LiveErrorCode.NEED_LOGIN else LiveErrorCode.EMPTY
            else -> null
        }
        return LiveSession(toRoom(room), streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(id = it, label = it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!room.isLiving) return emptyList()
        val fresh = fetchDetail(room.roomId)
        val all = streamsOf(fresh)
        if (quality.isAll) return all
        return all.filter { it.quality == quality.id || it.quality == quality.label }
    }

    private fun streamsOf(room: LookRoom): List<LiveStream> {
        if (room.state != LookState.LIVE) return emptyList()
        return room.variants.map { variant ->
            LiveStream(
                url = variant.url,
                mimeType = variant.mimeType,
                quality = variant.label,
                headers = mediaHeaders(room.roomId)
            )
        }.distinctBy { it.url }
    }

    private fun toRoom(room: LookRoom): LiveRoom = LiveRoom(
        platform = key,
        roomId = room.roomId,
        title = room.title.ifBlank { room.nick },
        anchor = room.nick,
        sourceUrl = watchUrl(room.roomId),
        coverUrl = room.cover,
        area = room.kind.label,
        online = room.currentViewers ?: room.popularity,
        isLiving = room.state == LookState.LIVE,
        nativeQualities = room.variants.map { it.label }.distinct()
    )

    private fun toCard(room: LookRoom): LiveCard = LiveCard(
        platform = key,
        roomId = room.roomId,
        title = room.title.ifBlank { room.nick },
        anchor = room.nick,
        sourceUrl = watchUrl(room.roomId),
        coverUrl = room.cover,
        avatarUrl = room.avatar,
        area = room.kind.label,
        online = room.currentViewers ?: room.popularity
    )

    private suspend fun fetchDetail(roomId: String): LookRoom {
        if (!ROOM_ID_RE.matches(roomId)) throw LiveException(LiveErrorCode.URL_INVALID)
        val payload = JsonObject().apply { addProperty("liveRoomNo", roomId) }
        val data = postForm(ROOM_PATH, payload)
        val anchor = data.fieldObj("anchor") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val returnedId = identifier(anchor.get("liveRoomNo")) ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        if (returnedId != roomId) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val info = data.fieldObj("roomInfo") ?: throw LiveException(LiveErrorCode.ROOM_MISSING)
        val liveType = info.fieldInt("liveType", -1)
        if (liveType != 1 && liveType != 2) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val kind = if (liveType == 2) LookKind.AUDIO else LookKind.VIDEO
        val state = when (data.fieldInt("liveStatus", 0)) {
            1 -> LookState.LIVE
            0, -1, -2 -> LookState.OFFLINE
            -10, -4 -> LookState.BANNED
            else -> LookState.UNKNOWN
        }
        val variants = if (state == LookState.LIVE) parseVariants(info.fieldObj("liveUrl")) else emptyList()
        val streamTypeElement = info.get("liveStreamType")
        val streamType = if (streamTypeElement != null && streamTypeElement.isJsonPrimitive) {
            runCatching { streamTypeElement.asInt }.getOrNull()
        } else {
            null
        }
        return LookRoom(
            roomId = roomId,
            title = info.fieldStr("title"),
            nick = anchor.fieldStr("nickName"),
            avatar = picture(anchor.fieldStr("avatarUrl")),
            cover = picture(info.fieldStr("liveCoverUrl")),
            kind = kind,
            streamType = streamType,
            state = state,
            popularity = null,
            currentViewers = null,
            variants = variants
        )
    }

    /* ------------------------------------------------------------ 推荐 / 分区 / 搜索 */

    private suspend fun fetchDirectory(kind: LookKind, page: Int): LookDirectoryPage {
        if (page < 1 || page > 10000) throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val payload = JsonObject().apply {
            addProperty("offset", (page - 1) * SERVER_PAGE_SIZE)
            addProperty("limit", SERVER_PAGE_SIZE)
        }
        val data = postForm(if (kind == LookKind.AUDIO) DIR_AUDIO else DIR_VIDEO, payload)
        // 实测当前夜间时段视频接口返回 itemList:null / hasMore:false；空目录按空页处理。
        val rows = data.fieldArr("itemList") ?: JsonArray()
        val hasMore = data.get("hasMore")?.takeIf { it.isJsonPrimitive }?.let {
            runCatching { it.asBoolean }.getOrNull()
        } ?: false
        val seen = HashSet<String>()
        val rooms = ArrayList<LookRoom>()
        for (i in 0 until rows.size()) {
            val item = rows.objAt(i) ?: continue
            if (item.fieldInt("type", -1) != 1) continue
            val live = item.fieldObj("liveData") ?: continue
            val liveType = live.fieldInt("liveType", -1)
            if (liveType != 1 && liveType != 2) continue
            val actualKind = if (liveType == 2) LookKind.AUDIO else LookKind.VIDEO
            if (actualKind != kind) continue
            val room = directoryRoom(live, actualKind)
            if (seen.add(room.roomId)) rooms += room
        }
        return LookDirectoryPage(rooms, hasMore)
    }

    private fun directoryRoom(live: JsonObject, kind: LookKind): LookRoom {
        val user = live.fieldObj("userInfo") ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val roomId = identifier(user.get("liveRoomNo")) ?: throw LiveException(LiveErrorCode.UNKNOWN)
        identifier(live.get("liveId")) ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val liveType = live.fieldInt("liveType", -1)
        if (liveType != 1 && liveType != 2) throw LiveException(LiveErrorCode.UNKNOWN)
        val actualKind = if (liveType == 2) LookKind.AUDIO else LookKind.VIDEO
        if (actualKind != kind) throw LiveException(LiveErrorCode.UNKNOWN)
        val streamElement = live.get("liveStreamType")
        val streamType = if (streamElement != null && streamElement.isJsonPrimitive) {
            runCatching { streamElement.asInt }.getOrNull()
        } else {
            null
        }
        return LookRoom(
            roomId = roomId,
            title = live.fieldStr("liveTitle"),
            nick = user.fieldStr("nickname"),
            avatar = picture(user.fieldStr("avatarUrl")),
            cover = picture(live.fieldStr("liveCoverUrl")),
            kind = actualKind,
            streamType = streamType,
            state = LookState.LIVE,
            popularity = nonNegative(live.get("popularity")),
            currentViewers = nonNegative(live.get("onlineNumber")),
            variants = parseVariants(live.fieldObj("liveUrl"))
        )
    }

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val safePage = page.coerceAtLeast(1)
        val (video, audio) = coroutineScope {
            val v = async { fetchDirectory(LookKind.VIDEO, safePage) }
            val a = async { fetchDirectory(LookKind.AUDIO, safePage) }
            v.await() to a.await()
        }
        val seen = HashSet<String>()
        val cards = ArrayList<LiveCard>()
        for (room in video.rooms + audio.rooms) {
            if (!seen.add(room.roomId)) continue
            cards += toCard(room)
        }
        return LivePage(cards, video.hasMore || audio.hasMore)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> = listOf(
        LiveAreaGroup(
            name = AREA_NAME,
            areas = LookKind.values().map { kind ->
                LiveAreaItem(id = kind.id, name = kind.label, group = AREA_NAME)
            }
        )
    )

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val kind = LookKind.values().firstOrNull { it.id == area.id }
            ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val result = fetchDirectory(kind, page.coerceAtLeast(1))
        return LivePage(result.rooms.map { toCard(it) }, result.hasMore)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        if (page > 1) return LivePage(emptyList(), false)
        val raw = keyword.trim()
        if (raw.isEmpty()) return LivePage(emptyList(), false)
        val directId = parseRoomId(raw)
        if (directId != null) {
            return try {
                LivePage(listOf(toCard(fetchDetail(directId))), false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        // 参考没有全站搜索接口，只对当前推荐快照按房间号/主播名/标题做本地过滤。
        val query = raw.lowercase()
        val (video, audio) = coroutineScope {
            val v = async { fetchDirectory(LookKind.VIDEO, 1) }
            val a = async { fetchDirectory(LookKind.AUDIO, 1) }
            v.await() to a.await()
        }
        val matched = (video.rooms + audio.rooms)
            .filter { room ->
                room.roomId.contains(query) ||
                    room.nick.lowercase().contains(query) ||
                    room.title.lowercase().contains(query)
            }
            .distinctBy { it.roomId }
            .take(PAGE_SIZE)
            .map { toCard(it) }
        return LivePage(matched, false)
    }

    /* ------------------------------------------------------------ 纯函数 */

    private fun watchUrl(roomId: String): String = "$ORIGIN/live?id=$roomId"

    private fun mediaHeaders(roomId: String): Map<String, String> = ExtractHttp.headers(
        referer = watchUrl(roomId),
        ua = "Mozilla/5.0",
        extra = mapOf("Origin" to ORIGIN)
    )

    private fun parseRoomId(input: String): String? {
        val raw = input.trim()
        if (ROOM_ID_RE.matches(raw)) return raw
        if (raw.length > 8192 || raw.any { it.code <= 0x20 || it.code == 0x7f }) return null
        val uri = runCatching { URI(LiveHttp.asUrl(raw)) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host?.lowercase() != "look.163.com") return null
        if (uri.userInfo != null || uri.rawFragment != null) return null
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size != 1 || segments[0].lowercase() != "live") return null
        val ids = queryValues(uri.rawQuery, "id")
        if (ids.size != 1) return null
        return ids[0].takeIf { ROOM_ID_RE.matches(it) }
    }

    private fun queryValues(rawQuery: String?, name: String): List<String> {
        if (rawQuery == null) return emptyList()
        val out = ArrayList<String>()
        for (part in rawQuery.split('&')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val key = runCatching { URLDecoder.decode(part.substring(0, idx), "UTF-8") }.getOrDefault(part.substring(0, idx))
            if (key != name) continue
            val value = runCatching { URLDecoder.decode(part.substring(idx + 1), "UTF-8") }
                .getOrDefault(part.substring(idx + 1))
            out += value
        }
        return out
    }

    private fun identifier(rawElement: com.google.gson.JsonElement?): String? {
        if (rawElement == null || rawElement.isJsonNull || !rawElement.isJsonPrimitive) return null
        val value = runCatching { rawElement.asString }.getOrNull() ?: return null
        val trimmed = value.trim()
        return trimmed.takeIf { IDENTIFIER_RE.matches(it) }
    }

    private fun nonNegative(rawElement: com.google.gson.JsonElement?): Long? {
        if (rawElement == null || rawElement.isJsonNull) return null
        if (!rawElement.isJsonPrimitive) throw LiveException(LiveErrorCode.UNKNOWN)
        val value = runCatching { rawElement.asLong }.getOrNull() ?: throw LiveException(LiveErrorCode.UNKNOWN)
        if (value < 0) throw LiveException(LiveErrorCode.UNKNOWN)
        return value
    }

    private fun picture(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrEmpty() || uri.userInfo != null || uri.port != -1 || uri.rawFragment != null) {
            return null
        }
        return if (scheme == "https") value else "https://" + value.substringAfter("://")
    }

    private fun parseVariants(raw: JsonObject?): List<LookVariant> {
        if (raw == null) return emptyList()
        val out = ArrayList<LookVariant>()
        for (entry in listOf("hls" to "hlsPullUrl", "flv" to "httpPullUrl")) {
            val protocol = entry.first
            val value = raw.fieldStr(entry.second).trim()
            if (value.isEmpty()) continue
            val url = mediaUri(value, protocol) ?: continue
            out += LookVariant(id = "$protocol:source", protocol = protocol, url = url)
        }
        return out
    }

    private fun mediaUri(raw: String, protocol: String): String? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null || uri.port != -1 || uri.rawFragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (!LIVE_HOST_RE.matches(host)) return null
        val path = uri.path ?: return null
        val validPath = if (protocol == "hls") HLS_PATH_RE.matches(path) else FLV_PATH_RE.matches(path)
        if (!validPath) return null
        if ((uri.query?.length ?: 0) > 2048) return null
        return if (scheme == "https") raw.trim() else "https://" + raw.trim().substringAfter("://")
    }
}
