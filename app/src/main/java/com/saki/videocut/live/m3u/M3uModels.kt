package com.saki.videocut.live.m3u

/** M3U 订阅里的一个频道。 */
data class M3uChannel(
    val name: String,
    val url: String,
    val group: String = "",
    val logo: String? = null,
    val userAgent: String? = null,
    val referer: String? = null
)

/** 一次导入的订阅源（网络地址或本地 content URI）。 */
data class M3uPlaylist(
    val id: String,
    val name: String,
    val source: String,
    val userAgent: String? = null,
    val referer: String? = null,
    val channels: List<M3uChannel> = emptyList(),
    val createdAt: Long = 0L
)

/** 解析失败（不是 M3U / 为空 / 全是 HLS 媒体片段）。 */
class M3uParseException(val reason: Kind) : Exception(reason.name) {
    enum class Kind { EMPTY, HLS_MEDIA_PLAYLIST, NO_CHANNEL }
}
