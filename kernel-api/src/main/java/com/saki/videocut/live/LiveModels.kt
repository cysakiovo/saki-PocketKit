package com.saki.videocut.live

/** 一个可选的直播平台能力；UI 按能力决定是否显示列表 / 分区 / 搜索 / 播放入口。 */
enum class LiveCapability {
    RECOMMEND,
    AREA,
    SEARCH,
    PLAY,
    LOGIN
}

/**
 * 一次直播请求的登录凭据。
 *
 * 目前只承载 B 站 SESSDATA（由既有扫码登录写入 App 状态）；只允许 B 站解析器使用，
 * 只通过 BiliHttp 的 host 白名单与 https-only 拦截器发送，绝不打印。
 */
data class LiveAuth(val sessdata: String? = null) {
    val sessdataOrNull: String? get() = sessdata?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        val NONE = LiveAuth()
    }
}

data class LiveQuality(
    val id: String,
    val label: String = ""
) {
    val isAll: Boolean get() = id.isEmpty()

    companion object {
        /** 阶段 0：一次取回全部清晰度/线路；具体清晰度按 id 过滤留给阶段 1。 */
        val ALL = LiveQuality(id = "", label = "")
    }
}

/** 直播间卡片（广场 / 分区 / 搜索结果）。 */
data class LiveCard(
    val platform: String,
    val roomId: String,
    val title: String,
    val anchor: String,
    val sourceUrl: String,
    val coverUrl: String? = null,
    val avatarUrl: String? = null,
    val area: String? = null,
    val online: Long? = null
)

/** 房间信息。 */
data class LiveRoom(
    val platform: String,
    val roomId: String,
    val title: String,
    val anchor: String,
    val sourceUrl: String,
    val coverUrl: String? = null,
    val area: String? = null,
    val online: Long? = null,
    val isLiving: Boolean = true,
    val nativeQualities: List<String> = emptyList()
)

/** 一条可播放的直播流。 */
data class LiveStream(
    val url: String,
    val mimeType: String,
    val quality: String,
    val headers: Map<String, String> = emptyMap()
) {
    val isHls: Boolean
        get() = mimeType.contains("mpegurl", ignoreCase = true) ||
            url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    val isFlv: Boolean
        get() = mimeType.contains("flv", ignoreCase = true) ||
            url.substringBefore('?').endsWith(".flv", ignoreCase = true)
}

/**
 * 一次解析结果。
 *
 * @param streams 可播放线路，可能为空（未开播 / 需要登录 / 斗鱼签名未接入）
 * @param noteCode 没有线路时的原因码；App 映射为字符串资源后展示
 */
data class LiveSession(
    val room: LiveRoom,
    val streams: List<LiveStream>,
    val noteCode: LiveErrorCode? = null
)

/** 默认起播线路下标：虎牙优先 FLV（HLS 实测 403），其它平台优先 HLS。 */
fun LiveSession.autoStartIndex(): Int {
    if (streams.isEmpty()) return 0
    val preferFlv = room.platform == LiveHttp.PLATFORM_HUYA
    val target = if (preferFlv) streams.indexOfFirst { it.isFlv } else streams.indexOfFirst { it.isHls }
    return if (target >= 0) target else 0
}

data class LiveAreaItem(
    val id: String,
    val name: String,
    val group: String = "",
    val parentId: String = ""
)

/** 一组分区；[name] 为空表示不显示分组标题。 */
data class LiveAreaGroup(
    val name: String,
    val areas: List<LiveAreaItem>
)

/** 一页直播列表 / 搜索结果。 */
data class LivePage(
    val cards: List<LiveCard>,
    val hasMore: Boolean
)
