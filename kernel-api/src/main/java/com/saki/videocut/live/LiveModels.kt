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
 * - [sessdata]：B 站 SESSDATA（扫码登录 / 手动录入），只交给 BiliHttp 的 host 白名单拦截器；
 * - [cookies]：其它平台的 Cookie 请求头原文，按平台 key 存放，由各平台实现只发往自己的域名。
 *
 * 两类凭据都只存本机，不打印、不写日志。平台实现必须在发出前避免换行注入，
 * 且不得把某个平台的 Cookie 发到别的域名。
 */
data class LiveAuth(
    val sessdata: String? = null,
    val cookies: Map<String, String> = emptyMap()
) {
    val sessdataOrNull: String? get() = sessdata?.trim()?.takeIf { it.isNotEmpty() }

    /** 某平台的 Cookie 原文；空值 / 含控制字符时返回 null，避免请求头注入。 */
    fun cookieFor(platform: String): String? {
        val raw = cookies[platform]?.trim() ?: return null
        if (raw.isEmpty() || raw.length > 16384) return null
        if (raw.any { it == '\r' || it == '\n' || it.code < 0x20 || it.code > 0x7e }) return null
        return raw
    }

    /** 把该平台的 Cookie 合并进请求头；已有 Cookie 时以调用方为准，不覆盖。 */
    fun headersFor(platform: String, headers: Map<String, String>): Map<String, String> {
        val cookie = cookieFor(platform) ?: return headers
        if (headers.keys.any { it.equals("Cookie", ignoreCase = true) }) return headers
        return headers + ("Cookie" to cookie)
    }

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
