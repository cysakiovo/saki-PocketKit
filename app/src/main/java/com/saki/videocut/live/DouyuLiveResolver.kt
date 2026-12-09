package com.saki.videocut.live

import com.google.gson.JsonObject
import com.saki.videocut.R
import com.saki.videocut.extract.ExtractHttp

/**
 * 斗鱼直播解析。
 *
 * 房间信息走 /betard/<rid>（需 Referer: https://www.douyu.com/<rid>），能拿到标题 / 主播 / 开播状态 / 清晰度档位。
 *
 * 播放地址的现状：/lapi/live/getH5PlayV1/<rid> 需要平台风控签名（did + tt + auth + enc_data，
 * auth 由 getEncryption 下发的 key 参与计算），实测拿不到合法 auth 时返回 -9 时间戳错误 / 502。
 * 因此 v1 只做房间信息 + 清晰度展示，不提供可播放地址，UI 会展示 live_error_douyu_sign 提示。
 * parseH5PlayV1() 已经把返回结构的解析写好并用离线样本覆盖，签名方案一旦落地直接接上即可。
 */
object DouyuLiveResolver : LiveSessionResolver {

    private const val API_ROOM = "https://www.douyu.com/betard/"

    override fun canHandle(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "douyu.com")

    override suspend fun resolve(url: String): List<LiveStream> {
        val session = loadSession(url)
        if (session.streams.isEmpty()) throw LiveException(session.noteRes ?: R.string.live_error_douyu_sign)
        return session.streams
    }

    override suspend fun loadSession(url: String): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(R.string.live_error_url_invalid)
        val headers = ExtractHttp.headers(referer = "https://www.douyu.com/" + roomId)
        val root = LiveHttp.json(API_ROOM + roomId, headers)
        return LiveSession(parseBetard(root, roomId, url), emptyList(), R.string.live_error_douyu_sign)
    }

    /** 纯函数：链接 → 房间号；topic 页会把房间号放在 rid 查询参数里 */
    fun roomIdFromUrl(url: String): String? {
        val u = LiveHttp.asUrl(url)
        val fromQuery = ExtractHttp.queryParam(u, "rid")
        if (fromQuery != null && fromQuery.isNotEmpty() && fromQuery.all { it.isDigit() }) return fromQuery
        return LiveHttp.pathId(u)
    }

    /** 纯函数：betard 的 JSON → LiveRoom（show_status=1 表示在播） */
    fun parseBetard(root: JsonObject, roomId: String, sourceUrl: String): LiveRoom {
        val room = root.fieldObj("room") ?: throw LiveException(R.string.live_error_room_missing)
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
     * 成功返回形如 { "error":0, "data":{ "rtmp_url":"https://hls3a.douyucdn.cn/live",
     * "rtmp_live":"12345rxxx_mixed.m3u8?wsAuth=...", "multirates":[...] } }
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
