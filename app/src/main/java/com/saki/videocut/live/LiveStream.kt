package com.saki.videocut.live

/**
 * 一条可播放的直播流。
 *
 * @param url 已拼好的直链（B 站的地址由 host + base_url + extra 三段拼成）
 * @param mimeType 建议的容器类型：HLS 用 application/vnd.apple.mpegurl，FLV 用 video/x-flv
 * @param quality 清晰度标签。优先用平台接口返回的文案（运行时数据，不是硬编码），拿不到时是空串
 * @param headers 播放器请求时必须带上的请求头（Referer / UA），平台防盗链必需
 */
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
 * 房间信息，给发现页卡片用。platform 取 LiveHttp 里的平台常量。
 *
 * @param isLiving 平台自己报告的直播状态（部分平台下播后仍能解析出房间信息）
 * @param nativeQualities 平台告称支持的清晰度名字（斗鱼的 multirates、虎牙的 rateArray）
 */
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

/**
 * 一次解析结果。
 *
 * @param streams 可播放线路，可能为空（斗鱼 v1 拿不到带签名的播放地址）
 * @param noteRes 没有线路时的可读原因（字符串资源 id），由 UI 用 stringResource 展示
 */
data class LiveSession(
    val room: LiveRoom,
    val streams: List<LiveStream>,
    val noteRes: Int? = null
)

/**
 * 默认起播线路下标。
 * 虎牙的 HLS 线路实测 403（CDN 侧只放 FLV），所以优先 FLV；其它平台优先 HLS（更稳、能自适应码率）。
 */
fun LiveSession.autoStartIndex(): Int {
    if (streams.isEmpty()) return 0
    val preferFlv = room.platform == LiveHttp.PLATFORM_HUYA
    val target = if (preferFlv) streams.indexOfFirst { it.isFlv } else streams.indexOfFirst { it.isHls }
    return if (target >= 0) target else 0
}
