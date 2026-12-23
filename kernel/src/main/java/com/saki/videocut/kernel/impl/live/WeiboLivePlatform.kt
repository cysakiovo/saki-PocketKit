// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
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
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldLong
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URI

/**
 * 微博直播（weibo.com/l/wblive/...）。
 *
 * Ported/adapted from pure_live lib/shared/platforms/weibo/weibo_api.dart,
 * weibo_site.dart and weibo_link.dart @ 21a333f (AGPL-3.0).
 *
 * 匿名公开接口：
 * - 推荐位 /l/!/2/wblive/pc_recommend/list.json?count=100&uid=
 * - 房间信息 /l/!/2/wblive/room/show_pc_live.json?live_id=
 * 无登录、无签名。限制场（watch_limit 非 0 / play_switch=0）不取流；直播 ID 是
 * 一次直播标识（1022:232132... 或 1042152:<32 hex>），不是主播 UID。
 */
object WeiboLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_WEIBO

    override val capabilities: Set<LiveCapability> = setOf(
        LiveCapability.RECOMMEND,
        LiveCapability.SEARCH,
        LiveCapability.PLAY
    )

    private const val ORIGIN = "https://weibo.com"
    private const val DIRECTORY_URL = "$ORIGIN/l/!/2/wblive/pc_recommend/list.json?count=100&uid="
    private const val DETAIL_URL = "$ORIGIN/l/!/2/wblive/room/show_pc_live.json?live_id="
    private const val REFERER = "https://weibo.com/l/wblive/"
    private const val API_UA = "Mozilla/5.0"
    private const val PLAY_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val QUALITY_LABEL = "原画"
    private const val QUALITY_ID = "original"
    private const val PAGE_SIZE = 30

    private const val ACCESS_PUBLIC = 0
    private const val ACCESS_RESTRICTED = 1
    private const val ACCESS_DISABLED = 2

    private const val STATE_LIVE = 1
    private const val STATE_REPLAY = 3
    private const val STATE_OFFLINE = 5

    private val LIVE_ID_RE = Regex("^(?:1022:232132[0-9]{16}|1042152:[0-9a-f]{32})$")
    private val SHOW_PATH_RE = Regex("^/l/wblive/[pm]/show/([^/]+)/?$")

    private data class WeiboCard(
        val liveId: String,
        val ownerId: Long,
        val nickname: String,
        val cover: String?
    )

    private data class WeiboMedia(val url: String, val mime: String)

    private data class WeiboDetail(
        val liveId: String,
        val ownerId: Long,
        val title: String,
        val nickname: String,
        val cover: String?,
        val avatar: String?,
        val access: Int,
        val state: Int,
        val media: List<WeiboMedia>
    )

    override fun matches(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "weibo.com")

    private fun apiHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = REFERER, ua = API_UA)

    private fun playHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = REFERER, ua = PLAY_UA)

    /* ------------------------------------------------------------ 网络请求 */

    private suspend fun getData(url: String): JsonObject {
        val root = LiveHttp.json(url, apiHeaders())
        return successData(root)
    }

    private fun successData(root: JsonObject): JsonObject {
        val code = root.fieldInt("code", -1)
        val error = root.fieldInt("error_code", -1)
        if (code != 100000 || error != 0) throw LiveException(LiveErrorCode.UNKNOWN, code)
        return root.fieldObj("data") ?: throw LiveException(LiveErrorCode.UNKNOWN)
    }

    private suspend fun fetchDirectory(): List<WeiboCard> {
        val data = getData(DIRECTORY_URL)
        val rows = data.fieldArr("data") ?: return emptyList()
        val seen = HashSet<String>()
        val cards = ArrayList<WeiboCard>()
        for (i in 0 until rows.size()) {
            val item = rows.objAt(i) ?: continue
            val liveId = item.fieldStr("liveid").trim().takeIf { LIVE_ID_RE.matches(it) } ?: continue
            val ownerId = item.fieldLong("uid")?.takeIf { it in 1L..9007199254740991L } ?: continue
            if (!seen.add(liveId)) continue
            val nickname = item.fieldStr("nickname")
            cards += WeiboCard(liveId, ownerId, nickname, imageOf(item.fieldStr("cover")))
        }
        return cards
    }

    private suspend fun fetchDetail(input: String, expectedOwnerId: Long? = null): WeiboDetail {
        val liveId = liveIdFromInput(input) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        if (expectedOwnerId != null && expectedOwnerId !in 1L..9007199254740991L) {
            throw LiveException(LiveErrorCode.URL_INVALID)
        }
        val data = getData(DETAIL_URL + encodeUrl(liveId))
        val returnedId = data.fieldStr("liveId").trim()
        if (!LIVE_ID_RE.matches(returnedId)) throw LiveException(LiveErrorCode.UNKNOWN)
        if (returnedId != liveId) throw LiveException(LiveErrorCode.ROOM_MISSING)
        val user = data.fieldObj("user") ?: throw LiveException(LiveErrorCode.UNKNOWN)
        val ownerId = user.fieldLong("uid")?.takeIf { it in 1L..9007199254740991L }
            ?: throw LiveException(LiveErrorCode.UNKNOWN)
        if (expectedOwnerId != null && ownerId != expectedOwnerId) {
            throw LiveException(LiveErrorCode.ROOM_MISSING)
        }
        val status = data.fieldInt("status", -1)
        val limit = data.fieldInt("watch_limit", -1).takeIf { it >= 0 } ?: -1
        val paid = data.fieldInt("pay_live_status", -1)
        val enabled = data.fieldInt("play_switch", -1)
        if (limit < 0 || (paid != 0 && paid != 1) || (enabled != 0 && enabled != 1)) {
            throw LiveException(LiveErrorCode.UNKNOWN)
        }
        val access = when {
            enabled == 0 -> ACCESS_DISABLED
            limit != 0 -> ACCESS_RESTRICTED
            else -> ACCESS_PUBLIC
        }
        val state = when (status) {
            STATE_LIVE -> STATE_LIVE
            STATE_REPLAY -> STATE_REPLAY
            STATE_OFFLINE -> STATE_OFFLINE
            else -> 0
        }
        val media = ArrayList<WeiboMedia>()
        val seen = HashSet<String>()
        if (state == STATE_LIVE) {
            val flv = data.fieldStr("live_origin_flv_url")
            if (flv.isNotEmpty()) {
                validUrl(flv)?.let { url ->
                    if (seen.add(url)) media += WeiboMedia(url, mimeOf(url, LiveHttp.FLV_MIME))
                }
            }
            val hls = data.fieldStr("live_origin_hls_url")
            if (hls.isNotEmpty()) {
                validUrl(hls)?.let { url ->
                    if (seen.add(url)) media += WeiboMedia(url, mimeOf(url, LiveHttp.HLS_MIME))
                }
            }
        }
        return WeiboDetail(
            liveId = liveId,
            ownerId = ownerId,
            title = data.fieldStr("title"),
            nickname = user.fieldStr("screenName"),
            cover = imageOf(data.fieldStr("cover")),
            avatar = imageOf(user.fieldStr("profileImageUrl")),
            access = access,
            state = state,
            media = media
        )
    }

    /* ------------------------------------------------------------ 房间与线路 */

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom =
        toRoom(fetchDetail(url))

    override suspend fun loadSession(url: String, auth: LiveAuth): LiveSession {
        val detail = fetchDetail(url)
        val streams = streamsOf(detail)
        val note = when {
            detail.state == STATE_LIVE -> when {
                detail.access == ACCESS_DISABLED -> LiveErrorCode.REGION_BLOCKED
                detail.access == ACCESS_RESTRICTED -> LiveErrorCode.NEED_LOGIN
                streams.isEmpty() -> LiveErrorCode.EMPTY
                else -> null
            }
            detail.state == STATE_REPLAY || detail.state == STATE_OFFLINE -> LiveErrorCode.OFFLINE
            else -> LiveErrorCode.UNKNOWN
        }
        return LiveSession(toRoom(detail), streams, note)
    }

    override suspend fun qualities(room: LiveRoom, auth: LiveAuth): List<LiveQuality> =
        room.nativeQualities.map { LiveQuality(id = QUALITY_ID, label = it) }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        if (!quality.isAll && quality.id != QUALITY_ID && quality.label != QUALITY_LABEL &&
            quality.id != QUALITY_LABEL
        ) {
            return emptyList()
        }
        return streamsOf(fetchDetail(room.roomId))
    }

    private fun streamsOf(detail: WeiboDetail): List<LiveStream> {
        if (detail.state != STATE_LIVE || detail.access != ACCESS_PUBLIC) return emptyList()
        return detail.media.map { media ->
            LiveStream(
                url = media.url,
                mimeType = media.mime,
                quality = QUALITY_LABEL,
                headers = playHeaders()
            )
        }
    }

    private fun toRoom(detail: WeiboDetail): LiveRoom = LiveRoom(
        platform = key,
        roomId = detail.liveId,
        title = detail.title.ifBlank { detail.nickname },
        anchor = detail.nickname,
        sourceUrl = watchUrl(detail.liveId),
        coverUrl = detail.cover,
        isLiving = detail.state == STATE_LIVE,
        nativeQualities = if (detail.state == STATE_LIVE && detail.access == ACCESS_PUBLIC &&
            detail.media.isNotEmpty()
        ) listOf(QUALITY_LABEL) else emptyList()
    )

    private fun toCard(card: WeiboCard): LiveCard = LiveCard(
        platform = key,
        roomId = card.liveId,
        title = card.nickname,
        anchor = card.nickname,
        sourceUrl = watchUrl(card.liveId),
        coverUrl = card.cover
    )

    /* ------------------------------------------------------------ 推荐 / 搜索 */

    override suspend fun recommend(page: Int, auth: LiveAuth): LivePage {
        if (page > 1) return LivePage(emptyList(), false)
        return LivePage(fetchDirectory().map { toCard(it) }, false)
    }

    override suspend fun search(keyword: String, page: Int, auth: LiveAuth): LivePage {
        if (page > 1) return LivePage(emptyList(), false)
        val raw = keyword.trim()
        if (raw.isEmpty()) return LivePage(emptyList(), false)
        val directId = liveIdFromInput(raw)
        if (directId != null) {
            return try {
                LivePage(listOf(toRoom(fetchDetail(directId))).map {
                    LiveCard(
                        platform = it.platform,
                        roomId = it.roomId,
                        title = it.title,
                        anchor = it.anchor,
                        sourceUrl = it.sourceUrl,
                        coverUrl = it.coverUrl,
                        avatarUrl = it.coverUrl
                    )
                }, false)
            } catch (e: LiveException) {
                if (e.code == LiveErrorCode.ROOM_MISSING) LivePage(emptyList(), false) else throw e
            }
        }
        // 参考只过滤当前公开推荐快照，不是全站搜索。
        val query = raw.lowercase()
        val cards = fetchDirectory()
            .filter { it.nickname.lowercase().contains(query) }
            .take(PAGE_SIZE)
            .map { toCard(it) }
        return LivePage(cards, false)
    }

    /* ------------------------------------------------------------ 纯函数 */

    fun roomUrl(liveId: String): String = watchUrl(liveId)

    private fun watchUrl(liveId: String): String = "https://weibo.com/l/wblive/p/show/$liveId"

    /** 直播 ID 本身或 https://weibo.com/l/wblive/p/show/{id}（含 %3A 转义）。 */
    fun liveIdFromInput(input: String): String? {
        val raw = input.trim()
        if (LIVE_ID_RE.matches(raw)) return raw
        if (raw.any { it.isWhitespace() || it == '\\' }) return null
        val uri = runCatching { URI(LiveHttp.asUrl(raw)) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "weibo.com" && host != "www.weibo.com") return null
        if (uri.userInfo != null) return null
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return null
        val match = SHOW_PATH_RE.matchEntire(uri.rawPath.orEmpty()) ?: return null
        val id = match.groupValues[1].replace(Regex("(?i)%3a"), ":")
        return id.takeIf { LIVE_ID_RE.matches(it) }
    }

    private fun validUrl(raw: String): String? {
        if (raw.isEmpty() || raw.trim() != raw) return null
        if (raw.any { it.isWhitespace() || it == '\\' }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrEmpty() || uri.userInfo != null || uri.rawFragment != null) return null
        return raw
    }

    private fun imageOf(raw: String): String? = raw.takeIf { it.isNotBlank() }?.let { validUrl(it) }

    /** 实测 live_origin_hls_url 也可能给 .flv，媒体类型按 URL 实际后缀判定。 */
    private fun mimeOf(url: String, declared: String): String {
        val path = runCatching { URI(url).path }.getOrNull()?.lowercase().orEmpty()
        return when {
            path.endsWith(".flv") -> LiveHttp.FLV_MIME
            path.endsWith(".m3u8") -> LiveHttp.HLS_MIME
            else -> declared
        }
    }
}
