// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonArray
import com.google.gson.JsonElement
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
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * 克拉直播（克拉克拉 Kilakila）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/kilakila/kilakila_site.dart、
 * kilakila_api.dart、kilakila_link.dart @ 21a333f (AGPL-3.0)。
 *
 * - 房间身份用主播 UID，不是单场 broadcast id；官网主页：
 *   https://live.hongrenshuo.com.cn/index/roomuser/uid/<uid>。
 * - 列表 `/pcLive/timeline?tag=0&type=<0|107>&genderType=0&pageNo=&pageSize=`，
 *   响应是 `{code, data:{body:{h:{code,success}, b:{...}}}}` 两层信封。
 * - 当前房间：`/LiveRoom/getRoomInfo?roomId=<broadcastId>`（同样带 h 头）；
 *   主播信息：`https://live.hongrenshuo.com.cn/Tg/personalH5?uid=<uid>`。
 * - 播放地址只认 `pull.live.hongrenshuo.com.cn/hrs/<broadcastId>.flv|.m3u8` 且带 auth_key；
 *   付费房（goldPrice != 0）不返回任何线路。
 * - 昵称搜索走官网 SSR：`/aboutus/serach/kw/<keyword>[/p/<page>]`，没有 JSON 搜索接口。
 *
 * 注：参考实现里 `_specific_parameter` 加密分享链接（KilakilaLink 的 AES/MD5 编解码）未移植；
 * 只支持明文 `/zhubo/<uid>`、`/index/roomuser/uid/<uid>`、`/room/<id>`、`detail?id=<id>`。
 */
object KilakilaLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_KILAKILA

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.AREA,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://live.kilakila.cn"
    private const val OWNER_ORIGIN = "https://live.hongrenshuo.com.cn"
    private const val MEDIA_HOST = "pull.live.hongrenshuo.com.cn"
    private const val PAGE_SIZE = 30
    private const val TYPE_HOT = 0
    private const val TYPE_NEWCOMERS = 107
    private const val STATE_LIVE = 4

    /** 官网接口与播放共用：Referer + 浏览器 UA。 */
    private val HEADERS = mapOf(
        "Referer" to "$ORIGIN/",
        "User-Agent" to "Mozilla/5.0"
    )

    private val ID_RE = Regex("^[1-9][0-9]{0,31}$")
    private val ANCHOR_NAME_RE = Regex("class=\"anchor-name\"[^>]*>\\s*([^<]+)")
    private val ANCHOR_AVATAR_RE = Regex(
        "class=\"anchorHeaderImg\"[^>]*>\\s*<img[^>]*?\\bsrc=\"([^\"]+)\"",
        RegexOption.IGNORE_CASE
    )

    private data class KilakilaSnapshot(
        val roomId: String,
        val userId: String,
        val title: String,
        val nick: String,
        val cover: String?,
        val avatar: String?,
        val status: Int,
        val goldPrice: Int,
        val media: Map<String, String>
    )

    private data class KilakilaOwner(
        val userId: String,
        val nick: String,
        val avatar: String?,
        val current: KilakilaSnapshot?
    )

    private data class Target(val ownerUid: String?, val broadcastId: String?)

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(
            LiveHttp.asUrl(url),
            "kilakila.cn",
            "kilakila.com",
            "hongdoufm.com",
            "hongrenshuo.com.cn"
        )

    /* ------------------------------------------------------------ 房间 / 线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val uid = resolveOwnerUid(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val profile = owner(uid)
        val current = profile.current ?: return offlineRoom(uid, profile)
        return toRoom(uid, detail(current.roomId, expectedUserId = uid))
    }

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val uid = resolveOwnerUid(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val profile = owner(uid)
        val current = profile.current
            ?: return LiveSession(offlineRoom(uid, profile), emptyList(), LiveErrorCode.OFFLINE)
        val snapshot = detail(current.roomId, expectedUserId = uid)
        val room = toRoom(uid, snapshot)
        val note = when {
            snapshot.goldPrice != 0 -> LiveErrorCode.DRM
            snapshot.status != STATE_LIVE -> LiveErrorCode.OFFLINE
            snapshot.media.isEmpty() -> LiveErrorCode.EMPTY
            else -> null
        }
        if (note != null) return LiveSession(room, emptyList(), note)
        return LiveSession(room, streamsFrom(snapshot, LiveQuality.ALL), null)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> {
        if (!room.isLiving) return emptyList()
        return room.nativeQualities.map { name ->
            val lower = name.lowercase()
            LiveQuality(id = lower, label = name)
        }
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val uid = uidOfRoom(room) ?: return emptyList()
        val profile = owner(uid)
        val current = profile.current ?: return emptyList()
        val snapshot = detail(current.roomId, expectedUserId = uid)
        return streamsFrom(snapshot, quality)
    }

    private fun streamsFrom(snapshot: KilakilaSnapshot, quality: LiveQuality): List<LiveStream> {
        if (snapshot.goldPrice != 0 || snapshot.status != STATE_LIVE) return emptyList()
        return snapshot.media.mapNotNull { (protocol, url) ->
            val label = protocol.uppercase()
            if (!quality.isAll && quality.id != protocol && quality.label != label) return@mapNotNull null
            LiveStream(url = url, mimeType = if (protocol == "hls") LiveHttp.HLS_MIME else LiveHttp.FLV_MIME, quality = label, headers = HEADERS)
        }
    }

    private fun toRoom(uid: String, snapshot: KilakilaSnapshot): LiveRoom {
        val playable = snapshot.status == STATE_LIVE && snapshot.goldPrice == 0
        return LiveRoom(
            platform = key,
            roomId = uid,
            title = snapshot.title,
            anchor = snapshot.nick,
            sourceUrl = ownerUrl(uid),
            coverUrl = snapshot.cover,
            avatarUrl = snapshot.avatar,
            isLiving = snapshot.status == STATE_LIVE,
            nativeQualities = if (playable) snapshot.media.keys.map { it.uppercase() } else emptyList()
        )
    }

    private fun offlineRoom(uid: String, owner: KilakilaOwner): LiveRoom = LiveRoom(
        platform = key,
        roomId = uid,
        title = owner.nick,
        anchor = owner.nick,
        sourceUrl = ownerUrl(uid),
        avatarUrl = owner.avatar,
        isLiving = false
    )

    /** 当前房间详情；`/LiveRoom/getRoomInfo` 直接返回 `{h, b}`。 */
    private suspend fun detail(roomId: String, expectedUserId: String? = null): KilakilaSnapshot {
        if (!ID_RE.matches(roomId)) throw LiveException(LiveErrorCode.URL_INVALID)
        val root = LiveHttp.json("$ORIGIN/LiveRoom/getRoomInfo?roomId=$roomId", HEADERS)
        val header = root.fieldObj("h") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val code = header.fieldInt("code", -1)
        if (code == 5966) throw LiveException(LiveErrorCode.OFFLINE, code)
        if (code != 200) throw LiveException(LiveErrorCode.PLATFORM_CHANGED, code)
        if (!isSuccess(header)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED, code)
        val room = root.fieldObj("b") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val owner = room.fieldObj("userInfo") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        return parseSnapshot(room, owner, expectedRoomId = roomId, expectedUserId = expectedUserId)
    }

    /** 主播公开主页 `Tg/personalH5`；code=1013 表示账号不存在。 */
    private suspend fun owner(userId: String): KilakilaOwner {
        if (!ID_RE.matches(userId)) throw LiveException(LiveErrorCode.URL_INVALID)
        val root = LiveHttp.json("$OWNER_ORIGIN/Tg/personalH5?uid=$userId", HEADERS)
        val code = root.fieldInt("code", -1)
        if (code == 1013) throw LiveException(LiveErrorCode.ROOM_MISSING, code)
        if (code != 200) throw LiveException(LiveErrorCode.PLATFORM_CHANGED, code)
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val user = data.fieldObj("userResp") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val nick = user.fieldStr("nickname").trim()
        if (nick.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val userIdText = user.fieldStr("id").trim()
        if (userIdText.isNotEmpty() && userIdText != userId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val card = data.fieldObj("liveCard") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        var current: KilakilaSnapshot? = null
        // 参考实现：空卡只有 roomSourceType / recommendSource 两个路由默认字段。
        val emptyCard = card.keySet().all { it == "roomSourceType" || it == "recommendSource" }
        if (emptyCard) {
            for (entry in card.entrySet()) {
                val value = intOf(entry.value)
                if (value == null || value < 0) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            }
        } else {
            if (card.fieldStr("uid").trim() != userId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            current = parseSnapshot(card, user, expectedUserId = userId)
        }
        return KilakilaOwner(
            userId = userId,
            nick = nick,
            avatar = secureUrl(user.fieldStr("headPortraitUrl")),
            current = current
        )
    }

    private fun parseSnapshot(
        room: JsonObject,
        owner: JsonObject,
        expectedRoomId: String? = null,
        expectedUserId: String? = null
    ): KilakilaSnapshot {
        val roomId = room.fieldStr("roomIdStr").trim()
        if (!ID_RE.matches(roomId)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (expectedRoomId != null && roomId != expectedRoomId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val userId = room.fieldStr("uid").trim()
        if (!ID_RE.matches(userId)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (expectedUserId != null && userId != expectedUserId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val ownerId = owner.fieldStr("id").trim()
        if (ownerId.isNotEmpty() && ownerId != userId) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val title = room.fieldStr("title").trim()
        val nick = owner.fieldStr("nickname").trim()
        if (title.isEmpty() || nick.isEmpty()) throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val status = intOf(room.get("status"))
        val price = intOf(room.get("goldPrice"))
        if (status == null || status < 0 || price == null || price < 0) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val media = LinkedHashMap<String, String>()
        // 参考实现：只有开播且非付费房才解析播放地址。
        if (status == STATE_LIVE && price == 0) {
            mediaUrl(room.fieldStr("flvPlayUrl"), roomId, "flv")?.let { media["flv"] = it }
            mediaUrl(room.fieldStr("hlsPlayUrl"), roomId, "hls")?.let { media["hls"] = it }
        }
        return KilakilaSnapshot(
            roomId = roomId,
            userId = userId,
            title = title,
            nick = nick,
            cover = secureUrl(room.fieldStr("backPic"))
                ?: secureUrl(room.fieldStr("defaultBackgroundPicUrl")),
            avatar = secureUrl(owner.fieldStr("headPortraitUrl")),
            status = status,
            goldPrice = price,
            media = media
        )
    }

    /** 只接受 pull.live.hongrenshuo.com.cn/hrs/<roomId>.flv|.m3u8 且带唯一 auth_key 的地址。 */
    private fun mediaUrl(raw: String, roomId: String, protocol: String): String? {
        if (protocol != "flv" && protocol != "hls") return null
        val text = raw.trim()
        if (text.isEmpty() || text.length > 8192) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        if (!uri.host.equals(MEDIA_HOST, ignoreCase = true)) return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != 443) return null
        val extension = if (protocol == "flv") "flv" else "m3u8"
        if (uri.path != "/hrs/$roomId.$extension") return null
        val pairs = (uri.rawQuery ?: "").split('&').filter { it.isNotEmpty() }
        val auth = pairs.filter { it.substringBefore('=') == "auth_key" }
        if (auth.size != 1) return null
        val key = auth.single().substringAfter('=', "")
        if (key.isEmpty() || key.length > 1024) return null
        return text
    }

    /* ------------------------------------------------------------ 广场 / 分区 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        val result = timeline(page.coerceAtLeast(1), TYPE_HOT)
        return LivePage(result.first.map { toCard(it) }, result.second)
    }

    override suspend fun areas(auth: LiveAuth): List<LiveAreaGroup> = listOf(
        LiveAreaGroup(
            name = "克拉",
            areas = listOf(
                LiveAreaItem(id = TYPE_HOT.toString(), name = "热门", group = "克拉", parentId = TYPE_HOT.toString()),
                LiveAreaItem(
                    id = TYPE_NEWCOMERS.toString(),
                    name = "新人",
                    group = "克拉",
                    parentId = TYPE_NEWCOMERS.toString()
                )
            )
        )
    )

    override suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth): LivePage {
        val type = when (area.id) {
            TYPE_HOT.toString() -> TYPE_HOT
            TYPE_NEWCOMERS.toString() -> TYPE_NEWCOMERS
            else -> return LivePage(emptyList(), false)
        }
        val result = timeline(page.coerceAtLeast(1), type)
        return LivePage(result.first.map { toCard(it) }, result.second)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        val input = keyword.trim()
        if (input.isEmpty()) return LivePage(emptyList(), false)
        val safePage = page.coerceAtLeast(1)
        if (safePage > 10000) return LivePage(emptyList(), false)

        val target = parseTarget(input)
        if (target != null) {
            if (safePage > 1) return LivePage(emptyList(), false)
            val uid = target.ownerUid ?: target.broadcastId?.let { detail(it).userId }
                ?: return LivePage(emptyList(), false)
            val profile = try {
                owner(uid)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) return LivePage(emptyList(), false)
                throw e
            }
            val current = profile.current
            val card = if (current != null) {
                toCard(current)
            } else {
                LiveCard(
                    platform = key,
                    roomId = uid,
                    title = profile.nick,
                    anchor = profile.nick,
                    sourceUrl = ownerUrl(uid),
                    avatarUrl = profile.avatar
                )
            }
            return LivePage(listOf(card), false)
        }
        if (input.contains("://")) return LivePage(emptyList(), false)

        val encoded = encodeUrl(input).replace("+", "%20")
        val url = buildString {
            append(ORIGIN).append("/aboutus/serach/kw/").append(encoded)
            if (safePage > 1) append("/p/").append(safePage)
        }
        val html = fetchText(url)
        val block = divBlock(html, "class=\"userList\"")
            ?: throw LiveException(LiveErrorCode.SEARCH_GENERIC)
        val anchors = Regex("<a[^>]*href=\"/zhubo/([1-9][0-9]{0,31})\"", RegexOption.IGNORE_CASE)
            .findAll(block).toList()
        val seen = HashSet<String>()
        val cards = ArrayList<LiveCard>()
        for ((index, anchor) in anchors.withIndex()) {
            val uid = anchor.groupValues[1]
            if (!seen.add(uid)) continue
            val chunk = block.substring(
                anchor.range.first,
                if (index + 1 < anchors.size) anchors[index + 1].range.first else block.length
            )
            val nick = ANCHOR_NAME_RE.find(chunk)?.groupValues?.get(1)?.let { unescapeHtml(it) }?.trim().orEmpty()
            if (nick.isEmpty()) continue
            val avatar = ANCHOR_AVATAR_RE.find(chunk)?.groupValues?.get(1)
            cards.add(
                LiveCard(
                    platform = key,
                    roomId = uid,
                    title = nick,
                    anchor = nick,
                    sourceUrl = ownerUrl(uid),
                    avatarUrl = avatar?.let { secureUrl(it) }
                )
            )
            if (cards.size >= 100) break
        }
        val hasMore = Regex("/p/${safePage + 1}[\"']").containsMatchIn(html)
        return LivePage(cards, hasMore)
    }

    /** `/pcLive/timeline`：type=0 热门、107 新人；分页由 isLastPage 决定。 */
    private suspend fun timeline(page: Int, type: Int): Pair<List<KilakilaSnapshot>, Boolean> {
        if (page < 1 || page > 100000) throw LiveException(LiveErrorCode.URL_INVALID)
        val body = wrapped(
            "/pcLive/timeline?tag=0&type=$type&genderType=0&pageNo=$page&pageSize=$PAGE_SIZE"
        )
        val b = body.fieldObj("b") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (b.fieldInt("pageNo", -1) != page || b.fieldInt("pageSize", -1) != PAGE_SIZE) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val lastElement = b.get("isLastPage") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        if (!lastElement.isJsonPrimitive || !lastElement.asJsonPrimitive.isBoolean) {
            throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        }
        val rows = b.fieldArr("data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val rooms = directoryRooms(rows, includeRisingStars = type == TYPE_NEWCOMERS)
        return rooms to !lastElement.asBoolean
    }

    private fun directoryRooms(rows: JsonArray, includeRisingStars: Boolean): List<KilakilaSnapshot> {
        val seen = HashSet<String>()
        val out = ArrayList<KilakilaSnapshot>()
        for (index in 0 until rows.size()) {
            val row = rows.objAt(index) ?: continue
            val dataType = intOf(row.get("dataType")) ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            if (dataType != 8 && !(includeRisingStars && dataType == 2)) continue
            val room = row.fieldObj("roomResq") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val owner = row.fieldObj("userResp") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
            val snapshot = parseSnapshot(room, owner)
            if (seen.add(snapshot.roomId)) out.add(snapshot)
        }
        return out
    }

    /** 两层信封 `{code, data:{body:{h:{code,success}, ...}}}`。 */
    private suspend fun wrapped(pathAndQuery: String): JsonObject {
        val root = LiveHttp.json(ORIGIN + pathAndQuery, HEADERS)
        val code = root.fieldInt("code", -1)
        if (code != 200) throw LiveException(LiveErrorCode.PLATFORM_CHANGED, code)
        val data = root.fieldObj("data") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val body = data.fieldObj("body") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val header = body.fieldObj("h") ?: throw LiveException(LiveErrorCode.PLATFORM_CHANGED)
        val headerCode = header.fieldInt("code", -1)
        if (headerCode != 200) throw LiveException(LiveErrorCode.PLATFORM_CHANGED, headerCode)
        if (!isSuccess(header)) throw LiveException(LiveErrorCode.PLATFORM_CHANGED, headerCode)
        return body
    }

    private fun toCard(snapshot: KilakilaSnapshot): LiveCard = LiveCard(
        platform = key,
        roomId = snapshot.userId,
        title = snapshot.title,
        anchor = snapshot.nick,
        sourceUrl = ownerUrl(snapshot.userId),
        coverUrl = snapshot.cover,
        avatarUrl = snapshot.avatar
    )

    /* ------------------------------------------------------------ URL / 解析工具 */

    fun ownerUrl(uid: String): String = "$OWNER_ORIGIN/index/roomuser/uid/$uid"

    /** 只处理明文链接；`_specific_parameter` 加密链接不在此列（见文件头说明）。 */
    private fun parseTarget(rawInput: String): Target? {
        val input = rawInput.trim()
        if (ID_RE.matches(input)) return Target(input, null)
        val uri = runCatching { URI(LiveHttp.asUrl(input)) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path.orEmpty()

        if (host == "live.hongrenshuo.com.cn") {
            if (scheme != "https" || !uri.query.isNullOrEmpty()) return null
            val parts = path.trim('/').split('/')
            if (parts.size == 4 && parts[0] == "index" && parts[1] == "roomuser" && parts[2] == "uid") {
                return if (ID_RE.matches(parts[3])) Target(parts[3], null) else null
            }
            return null
        }
        if (host == "live.kilakila.cn" || host == "www.hongdoufm.com") {
            val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
            if (segments.size == 2 && segments[0] == "zhubo" && ID_RE.matches(segments[1])) {
                if (!uri.query.isNullOrEmpty()) return null
                return Target(segments[1], null)
            }
            if (segments.size == 2 && segments[0] == "room" && ID_RE.matches(segments[1])) {
                if (!uri.query.isNullOrEmpty()) return null
                return Target(null, segments[1])
            }
            if (path == "/PcLive/index/detail" || path == "/PcLive/index/detail/") {
                if (ExtractHttp.queryParam(uri.toString(), "_specific_parameter") != null) return null
                val id = ExtractHttp.queryParam(uri.toString(), "id")?.trim() ?: return null
                if (ID_RE.matches(id)) return Target(null, id)
            }
            return null
        }
        return null
    }

    private suspend fun resolveOwnerUid(input: String): String? {
        val target = parseTarget(input) ?: return null
        if (target.ownerUid != null) return target.ownerUid
        val broadcastId = target.broadcastId ?: return null
        return detail(broadcastId).userId
    }

    private fun uidOfRoom(room: LiveRoom): String? =
        if (ID_RE.matches(room.roomId.trim())) room.roomId.trim() else parseTarget(room.sourceUrl)?.ownerUid

    private suspend fun fetchText(url: String): String = try {
        ExtractHttp.getText(url, HEADERS)
    } catch (e: CancellationException) {
        throw e
    } catch (e: LiveException) {
        throw e
    } catch (e: Throwable) {
        throw LiveException(LiveErrorCode.NETWORK, cause = e)
    }

    private fun isSuccess(header: JsonObject): Boolean {
        val element = header.get("success") ?: return false
        return element.isJsonPrimitive && element.asBoolean
    }

    private fun intOf(element: JsonElement?): Int? {
        if (element == null || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isNumber) return runCatching { primitive.asInt }.getOrNull()
        if (primitive.isString) return primitive.asString.trim().toIntOrNull()
        return null
    }

    /** 从 HTML 里按 `<div` / `</div>` 深度抠出包含 marker 的 div 块（不引第三方 HTML 解析器）。 */
    private fun divBlock(html: String, marker: String): String? {
        val markerAt = html.indexOf(marker)
        if (markerAt < 0) return null
        val open = html.lastIndexOf("<div", markerAt)
        if (open < 0) return null
        var depth = 0
        var index = open
        while (index < html.length) {
            val nextOpen = html.indexOf("<div", index, ignoreCase = true)
            val nextClose = html.indexOf("</div", index, ignoreCase = true)
            if (nextClose < 0) return null
            if (nextOpen in 0 until nextClose) {
                depth++
                index = nextOpen + 4
            } else {
                depth--
                index = nextClose + 5
                if (depth == 0) {
                    val end = html.indexOf('>', nextClose)
                    return html.substring(open, if (end >= 0) end + 1 else html.length)
                }
            }
        }
        return null
    }
}
