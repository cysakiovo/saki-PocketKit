package com.saki.videocut.live.info

import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveRoom
import com.google.gson.JsonObject

/**
 * 直播房间信息拉取器：只读三个平台既有的房间信息接口，取标题 / 主播 / 头像 / 分区 / 观看人数 / 开播状态。
 *
 * 约定：
 * 1. 结果是「补充数据」，永远不覆盖本地已有的非空字段（见 [LiveRoomInfo.merge]）；
 * 2. 任何一步失败（网络、解析、平台不支持）都只降级为 [LiveRoomInfo.fromRoom]，不抛异常、不 crash；
 * 3. 所有 json 字段都用 [JsonObject] 安全访问，缺字段取 null，UI 层显示 "--"，不编造数值；
 * 4. 这里只读，不改任何 resolver（BiliLiveResolver / DouyuLiveResolver / HuyaLiveResolver）。
 */
object LiveRoomInfoLoader {

    private const val API_BILI_ROOM_BASE =
        "https://api.live.bilibili.com/xlive/web-room/v1/index/getRoomBaseInfo?req_biz=web_room_componet&room_ids="
    // getRoomBaseInfo 在多数房间里不返回 uface，头像要单独问一次主播信息接口
    private const val API_BILI_ANCHOR =
        "https://api.live.bilibili.com/live_user/v1/UserInfo/get_anchor_in_room?roomid="
    private const val API_DOUYU_ROOM = "https://www.douyu.com/betard/"
    private const val API_HUYA_PROFILE =
        "https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid="

    /**
     * 拉取房间信息，并把结果合并到 [LiveRoomInfo.fromRoom] 的底稿上。
     * 永远返回一个可用对象（最差情况就是底稿），调用方不需要 try/catch。
     */
    suspend fun load(room: LiveRoom, quality: String?): LiveRoomInfo {
        val base = LiveRoomInfo.fromRoom(room, quality)
        val fresh = runCatching { fetch(room) }.getOrNull()
        return base.merge(fresh)
    }

    private suspend fun fetch(room: LiveRoom): LiveRoomInfo? = when (room.platform) {
        LiveHttp.PLATFORM_BILIBILI -> fetchBilibili(room)
        LiveHttp.PLATFORM_DOUYU -> fetchDouyu(room)
        LiveHttp.PLATFORM_HUYA -> fetchHuya(room)
        else -> null
    }

    /** 房间号：优先 room.roomId，其次从 sourceUrl 里抠数字，都没有就不请求。 */
    private fun roomKey(room: LiveRoom): String =
        room.roomId.takeUnless { it.isBlank() } ?: LiveHttp.pathId(room.sourceUrl).orEmpty()

    private suspend fun fetchBilibili(room: LiveRoom): LiveRoomInfo? {
        val id = roomKey(room)
        if (id.isBlank()) return null
        val root = LiveHttp.json(API_BILI_ROOM_BASE + id, ExtractHttp.headers(referer = LiveHttp.BILI_REFERER))
        if (root.num("code") != 0L) return null
        val byRoom = root.obj("data").obj("by_room_ids")
        val item = byRoom?.get(id) as? JsonObject
            ?: byRoom?.entrySet()?.asSequence()?.mapNotNull { it.value as? JsonObject }?.firstOrNull()
        if (item == null) return null
        val anchorInfo = item.obj("anchor_info").obj("base_info")
        return LiveRoomInfo(
            platform = room.platform,
            title = item.text("title").orNull(),
            anchor = item.text("uname").orNull() ?: anchorInfo.text("uname").orNull(),
            avatarUrl = item.text("uface").orNull()
                ?: anchorInfo.text("face").orNull()
                ?: fetchBilibiliFace(id),
            online = item.num("online"),
            area = item.text("area_name").orNull(),
            quality = null,
            isLiving = item.num("live_status")?.let { it == 1L }
        )
    }

    /**
     * B 站头像兜底：getRoomBaseInfo 返回的 uface 常年为空，改问 get_anchor_in_room。
     * 返回 data.info.face（https://i0.hdslb.com/bfs/face/xxx.jpg），失败一律 null。
     */
    private suspend fun fetchBilibiliFace(roomId: String): String? = runCatching {
        val root = LiveHttp.json(API_BILI_ANCHOR + roomId, ExtractHttp.headers(referer = LiveHttp.BILI_REFERER))
        if (root.num("code") != 0L) return@runCatching null
        root.obj("data").obj("info").text("face").orNull()
    }.getOrNull()

    private suspend fun fetchDouyu(room: LiveRoom): LiveRoomInfo? {
        val id = roomKey(room)
        if (id.isBlank()) return null
        val root = LiveHttp.json(
            API_DOUYU_ROOM + id,
            ExtractHttp.headers(referer = LiveHttp.DOUYU_REFERER + id)
        )
        val detail = root.obj("room") ?: return null
        return LiveRoomInfo(
            platform = room.platform,
            title = detail.text("room_name").orNull(),
            anchor = detail.text("nickname").orNull(),
            avatarUrl = detail.text("avatar").orNull()
                ?: detail.text("owner_avatar").orNull()
                ?: detail.text("avatar_mid").orNull(),
            online = detail.num("online"),
            area = detail.text("game_name").orNull() ?: detail.text("cate_name").orNull(),
            quality = null,
            isLiving = detail.num("show_status")?.let { it == 1L }
        )
    }

    private suspend fun fetchHuya(room: LiveRoom): LiveRoomInfo? {
        val id = roomKey(room)
        if (id.isBlank()) return null
        val root = LiveHttp.json(
            API_HUYA_PROFILE + id + "&showSecret=1",
            ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER, ua = LiveHttp.HUYA_UA)
        )
        if (root.num("status") != 200L) return null
        val data = root.obj("data") ?: return null
        val liveData = data.obj("liveData")
        val profileInfo = data.obj("profileInfo")
        return LiveRoomInfo(
            platform = room.platform,
            title = liveData.text("roomName").orNull() ?: liveData.text("introduction").orNull(),
            anchor = profileInfo.text("nick").orNull() ?: liveData.text("nick").orNull(),
            avatarUrl = liveData.text("avatar180").orNull() ?: profileInfo.text("avatar180").orNull(),
            online = liveData.num("lTotalCount"),
            area = liveData.text("sGameFullName").orNull(),
            quality = null,
            isLiving = data.text("liveStatus").orNull()?.let { it.equals("ON", ignoreCase = true) }
        )
    }
}

/** 空串当「取不到」，交给 UI 显示 "--"。 */
private fun String.orNull(): String? = takeUnless { it.isBlank() }

/** 安全取子对象：字段缺失、类型不符、JsonNull 都给 null。 */
private fun JsonObject?.obj(name: String): JsonObject? {
    val element = this?.get(name) ?: return null
    return if (element.isJsonObject) element.asJsonObject else null
}

/** 安全取字符串：字段缺失 / JsonNull / 非原始值都给空串。 */
private fun JsonObject?.text(name: String): String {
    val element = this?.get(name) ?: return ""
    return if (element.isJsonPrimitive) element.asString else ""
}

/** 安全取整数：接口偶尔把数字写成 "12345" 或 "12345.0"，两种都认。 */
private fun JsonObject?.num(name: String): Long? {
    val element = this?.get(name) ?: return null
    if (!element.isJsonPrimitive) return null
    val raw = element.asString
    return raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
}
