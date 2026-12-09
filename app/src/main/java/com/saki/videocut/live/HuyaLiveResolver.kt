package com.saki.videocut.live

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.saki.videocut.R
import com.saki.videocut.extract.ExtractHttp

/**
 * 虎牙直播解析。
 *
 * 接口：https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=<数字房间号>&showSecret=1
 * 坑 1：UA 必须是 iPhone 微信内置浏览器（LiveHttp.HUYA_UA），普通桌面 UA 拿到的是空壳。
 * 坑 2：roomid 只认数字 profileRoom（如 441195），把语聊 vanity 名塞进去会返回 422。
 * 坑 3：接口给的 HLS 线路实测 403（CDN 侧 MCP_VCLOUD_LIVE 不放），FLV 线路 302 后 200 可拉流，
 *       所以这里 FLV 排前面，HLS 只当备选。
 */
object HuyaLiveResolver : LiveSessionResolver {

    private const val API_PROFILE = "https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid="

    override fun canHandle(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "huya.com")

    override suspend fun resolve(url: String): List<LiveStream> {
        val session = loadSession(url)
        if (session.streams.isEmpty()) throw LiveException(session.noteRes ?: R.string.live_error_room_missing)
        return session.streams
    }

    override suspend fun loadSession(url: String): LiveSession {
        val roomId = roomIdFromUrl(url) ?: throw LiveException(R.string.live_error_huya_numeric)
        val headers = liveHeaders()
        val root = LiveHttp.json(API_PROFILE + roomId + "&showSecret=1", headers)
        return parseProfileRoom(root, roomId, url)
    }

    private fun liveHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER, ua = LiveHttp.HUYA_UA)

    /** 纯函数：链接 → 数字房间号；huya.com/<nick> 这种非数字页面返回 null */
    fun roomIdFromUrl(url: String): String? = LiveHttp.pathId(url)

    /** 纯函数：profileRoom 的 JSON → 房间信息 + 线路。status != 200 说明房间号错或不存在 */
    fun parseProfileRoom(root: JsonObject, roomId: String, sourceUrl: String): LiveSession {
        val status = root.fieldInt("status", 0)
        if (status != 200) throw LiveException(R.string.live_error_room_missing, status)
        val data = root.fieldObj("data") ?: throw LiveException(R.string.live_error_room_missing)
        val liveData = data.fieldObj("liveData")
        val profileInfo = data.fieldObj("profileInfo")
        val living = data.fieldStr("liveStatus") == "ON" || data.fieldStr("realLiveStatus") == "ON"
        val room = LiveRoom(
            platform = LiveHttp.PLATFORM_HUYA,
            roomId = roomId,
            title = liveData.fieldStr("roomName").ifBlank { liveData.fieldStr("introduction") },
            anchor = profileInfo.fieldStr("nick"),
            sourceUrl = sourceUrl,
            coverUrl = liveData.fieldStr("avatar180").ifBlank { profileInfo.fieldStr("avatar180") }.ifBlank { null },
            area = liveData.fieldStr("sGameFullName").ifBlank { null },
            online = liveData.fieldLong("lTotalCount"),
            isLiving = living,
            nativeQualities = rateNames(data)
        )
        return LiveSession(room, parseStreams(data), null)
    }

    /** 纯函数：profileRoom.data → 线路列表（FLV 在前、HLS 在后，去重） */
    fun parseStreams(data: JsonObject): List<LiveStream> {
        val stream = data.fieldObj("stream") ?: return emptyList()
        val bestRate = rateNames(data).firstOrNull() ?: ""
        val out = ArrayList<LiveStream>()
        out += linesOf(stream.fieldObj("flv")?.fieldArr("multiLine"), LiveHttp.FLV_MIME, bestRate)
        out += linesOf(stream.fieldObj("hls")?.fieldArr("multiLine"), LiveHttp.HLS_MIME, bestRate)
        return out.distinctBy { it.url }
    }

    /** 纯函数：data.stream 里的清晰度档位名字（rateArray，iBitRate=0 是原画） */
    fun rateNames(data: JsonObject): List<String> {
        val out = ArrayList<String>()
        val stream = data.fieldObj("stream") ?: return out
        val keys = listOf("flv", "hls")
        for (key in keys) {
            val arr = stream.fieldObj(key)?.fieldArr("rateArray") ?: continue
            for (i in 0 until arr.size()) {
                val name = arr.objAt(i)?.fieldStr("sDisplayName") ?: continue
                if (name.isNotBlank() && name !in out) out += name
            }
        }
        return out
    }

    private fun linesOf(arr: JsonArray?, mime: String, rate: String): List<LiveStream> {
        if (arr == null) return emptyList()
        val out = ArrayList<LiveStream>()
        for (i in 0 until arr.size()) {
            val line = arr.objAt(i) ?: continue
            val url = line.fieldStr("url")
            if (!url.startsWith("http")) continue
            val cdn = line.fieldStr("cdnType")
            val label = listOf(rate, cdn).filter { it.isNotBlank() }.joinToString(" · ")
            out += LiveStream(
                url = url,
                mimeType = mime,
                quality = label,
                headers = ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER)
            )
        }
        return out
    }
}
