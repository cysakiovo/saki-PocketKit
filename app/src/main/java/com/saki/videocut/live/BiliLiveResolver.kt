package com.saki.videocut.live

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.R
import com.saki.videocut.extract.ExtractHttp

/**
 * 哔哩哔哩直播解析。
 *
 * 三步走：
 * 1. room_init：短号 / 别名换真实房间号（返回 data.room_id 与 live_status）
 * 2. getRoomBaseInfo：房间标题 / 主播 / 分区 / 人气
 * 3. getRoomPlayInfo：播放地址。必须带桌面 UA + Referer: https://live.bilibili.com/，否则 403
 *
 * 播放地址拼接规则（实测）：finalUrl = url_info.host + codec.base_url + url_info.extra
 * 其中 base_url 自带问号结尾、extra 以 expires= 开头，三段直接相连，不要再插分隔符。
 */
object BiliLiveResolver : LiveSessionResolver {

    private const val API_INIT = "https://api.live.bilibili.com/room/v1/Room/room_init?id="
    private const val API_BASE =
        "https://api.live.bilibili.com/xlive/web-room/v1/index/getRoomBaseInfo?req_biz=web_room_componet&room_ids="
    private const val API_PLAY =
        "https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo?room_id="
    private const val PLAY_TAIL = "&protocol=0,1&format=0,1&codec=0&qn=10000&platform=web&ptype=8&dolby=5"

    override fun canHandle(url: String): Boolean =
        ExtractHttp.hostMatches(LiveHttp.asUrl(url), "bilibili.com")

    override suspend fun resolve(url: String): List<LiveStream> = loadSession(url).streams

    override suspend fun loadSession(url: String): LiveSession {
        val shortId = roomIdFromUrl(url) ?: throw LiveException(R.string.live_error_url_invalid)
        val headers = ExtractHttp.headers(referer = LiveHttp.BILI_REFERER)

        val roomId = parseRoomInit(LiveHttp.json(API_INIT + shortId, headers))
            ?: throw LiveException(R.string.live_error_room_missing)

        val base = LiveHttp.json(API_BASE + roomId, headers)
        val room = parseRoomBaseInfo(base, roomId, url)

        // 房间信息拿到了但播放地址失败（未开播 / 接口变动）时，不整页报错：返回房间 + 可读提示
        val play = try {
            LiveHttp.json(API_PLAY + roomId + PLAY_TAIL, headers)
        } catch (e: LiveException) {
            return LiveSession(room, emptyList(), e.reasonRes)
        }
        val streams = parsePlayInfoObj(play)
        return LiveSession(room, streams, if (streams.isEmpty()) R.string.live_error_empty else null)
    }

    /** 纯函数：链接 → 房间号（live.bilibili.com/5440、/h5/5440、/blanc/5440 都能取到） */
    fun roomIdFromUrl(url: String): String? {
        val afterHost = url.substringAfter("://", url)
        val path = afterHost.substringBefore('?').substringBefore('#').substringAfter('/', "")
        val segments = path.split('/').filter { it.isNotBlank() }
        // 取最后一个纯数字段：/5440、/h5/5440、/blanc/26256209 都能落到房间号
        segments.lastOrNull { segment -> segment.all { it.isDigit() } }?.let { return it }
        for (i in segments.indices.reversed()) {
            val digits = segments[i].filter { it.isDigit() }
            if (digits.isNotEmpty()) return digits
        }
        return null
    }

    /** 纯函数：room_init 的 JSON → 真实房间号 */
    fun parseRoomInit(root: JsonObject): String? {
        if (root.fieldInt("code", -1) != 0) return null
        val data = root.fieldObj("data") ?: return null
        val roomId = data.fieldLong("room_id") ?: return null
        return if (roomId > 0L) roomId.toString() else null
    }

    /** 纯函数：getRoomBaseInfo 的 JSON → LiveRoom；live_status 1=直播中 2=轮播 0=未开播 */
    fun parseRoomBaseInfo(root: JsonObject, roomId: String, sourceUrl: String): LiveRoom {
        if (root.fieldInt("code", -1) != 0) throw LiveException(R.string.live_error_room_missing)
        val item = root.fieldObj("data")?.fieldObj("by_room_ids")?.fieldObj(roomId)
            ?: throw LiveException(R.string.live_error_room_missing)
        val status = item.fieldInt("live_status", 0)
        return LiveRoom(
            platform = LiveHttp.PLATFORM_BILIBILI,
            roomId = roomId,
            title = item.fieldStr("title"),
            anchor = item.fieldStr("uname"),
            sourceUrl = sourceUrl,
            coverUrl = item.fieldStr("cover").ifBlank { null },
            area = item.fieldStr("area_name").ifBlank { null },
            online = item.fieldLong("online"),
            isLiving = status == 1
        )
    }

    /** 纯函数：getRoomPlayInfo 的 JSON 文本 → 可播放流（HLS 在前，FLV 在后，去重） */
    fun parsePlayInfo(text: String): List<LiveStream> {
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw LiveException(R.string.live_error_bili_api)
        if (root.fieldInt("code", -1) != 0) {
            throw LiveException(R.string.live_error_bili_api, root.fieldInt("code", -1))
        }
        return streamsOf(root)
    }

    private fun parsePlayInfoObj(root: JsonObject): List<LiveStream> {
        if (root.fieldInt("code", -1) != 0) return emptyList()
        return streamsOf(root)
    }

    private fun streamsOf(root: JsonObject): List<LiveStream> {
        val playurl = root.fieldObj("data")
            ?.fieldObj("playurl_info")
            ?.fieldObj("playurl") ?: return emptyList()

        val qnDesc = HashMap<Int, String>()
        val descArr = playurl.fieldArr("g_qn_desc")
        if (descArr != null) {
            for (i in 0 until descArr.size()) {
                val item = descArr.objAt(i) ?: continue
                qnDesc[item.fieldInt("qn", 0)] = item.fieldStr("desc")
            }
        }

        val out = ArrayList<LiveStream>()
        val streamArr = playurl.fieldArr("stream") ?: return emptyList()
        for (i in 0 until streamArr.size()) {
            val stream = streamArr.objAt(i) ?: continue
            val protocol = stream.fieldStr("protocol_name")
            val formatArr = stream.fieldArr("format") ?: continue
            for (f in 0 until formatArr.size()) {
                val format = formatArr.objAt(f) ?: continue
                val formatName = format.fieldStr("format_name")
                val mime = if (formatName == "ts" || protocol == "http_hls") LiveHttp.HLS_MIME else LiveHttp.FLV_MIME
                val codecArr = format.fieldArr("codec") ?: continue
                for (c in 0 until codecArr.size()) {
                    val codec = codecArr.objAt(c) ?: continue
                    val baseUrl = codec.fieldStr("base_url")
                    if (baseUrl.isEmpty()) continue
                    val qn = codec.fieldInt("current_qn", 0)
                    val quality = qnDesc[qn]?.takeIf { it.isNotBlank() } ?: qn.toString()
                    val urlArr = codec.fieldArr("url_info") ?: continue
                    for (u in 0 until urlArr.size()) {
                        val info = urlArr.objAt(u) ?: continue
                        val host = info.fieldStr("host")
                        if (host.isEmpty()) continue
                        out += LiveStream(
                            url = host + baseUrl + info.fieldStr("extra"),
                            mimeType = mime,
                            quality = quality,
                            headers = ExtractHttp.headers(referer = LiveHttp.BILI_REFERER)
                        )
                    }
                }
            }
        }
        val sorted = out.sortedBy { if (it.isHls) 0 else 1 }
        return sorted.distinctBy { it.url }
    }
}
