package com.saki.videocut.model

import androidx.compose.runtime.Immutable

/** 单个分P */
@Immutable
data class VideoPage(
    val cid: Long,
    val page: Int,
    val part: String,
    val durationSec: Int,
    /** 非 B 站平台的分P标识（cid 无意义时用），为空则回落到 cid */
    val key: String = ""
) {
    val stableKey: String get() = key.ifBlank { cid.toString() }
}

/** 视频的互动统计，取不到的项保持 0。 */
@Immutable
data class VideoStats(
    val views: Long = 0L,
    val danmaku: Long = 0L,
    val likes: Long = 0L,
    val coins: Long = 0L,
    val favorites: Long = 0L,
    val replies: Long = 0L,
    val shares: Long = 0L
) {
    val isEmpty: Boolean
        get() = views == 0L && danmaku == 0L && likes == 0L && coins == 0L &&
            favorites == 0L && replies == 0L && shares == 0L
}

@Immutable
data class VideoInfo(
    val bvid: String,
    val aid: Long,
    val title: String,
    val coverUrl: String,
    val durationSec: Int,
    val ownerName: String,
    val pages: List<VideoPage>,
    val platform: Platform = Platform.BILI,
    /** 平台内的稳定标识（B 站即 bvid / av 号），历史去重与重新解析用 */
    val sourceId: String = "",
    /** 规范化后的页面地址 */
    val sourceUrl: String = "",
    /** 拉封面、请求媒体时需要带的请求头 */
    val headers: Map<String, String> = emptyMap(),
    /** 视频简介，可能为空 */
    val desc: String = "",
    /** 发布时间（Unix 秒），0 表示未知 */
    val pubTime: Long = 0L,
    /** 播放量 / 弹幕量等互动统计 */
    val stats: VideoStats = VideoStats()
) {
    val displayId: String get() = sourceId.ifBlank { bvid.ifBlank { if (aid > 0) "av$aid" else "" } }
}

@Immutable
data class QualityOption(
    val qn: Int,
    val label: String,
    val needLogin: Boolean = false
)

/**
 * 一路清晰度对应的媒体流。
 * DASH：videoUrl + audioUrl 分开，需要本地合并成 MP4。
 * durl ：directUrl 已经是合并好的单文件。
 */
@Immutable
data class MediaStream(
    val qualityId: Int,
    val label: String,
    val codecId: Int = 7,
    val videoUrl: String? = null,
    val videoBackupUrls: List<String> = emptyList(),
    val audioUrl: String? = null,
    val audioBackupUrls: List<String> = emptyList(),
    val audioId: Int = 0,
    val videoBandwidth: Long = 0L,
    val audioBandwidth: Long = 0L,
    val directUrl: String? = null,
    val directBackupUrls: List<String> = emptyList(),
    val sizeBytes: Long = 0L,
    /** 下载 / 预览这一路流需要的请求头（Referer、UA、Cookie） */
    val headers: Map<String, String> = emptyMap(),
    /** mp4 / flv / m3u8，留空按 mp4 处理 */
    val container: String = ""
) {
    val isDash: Boolean get() = !videoUrl.isNullOrEmpty()

    /** bandwidth 单位是 bit/s，按时长估算体积 */
    fun estimatedBytes(durationSec: Int): Long =
        if (sizeBytes > 0) sizeBytes else (videoBandwidth + audioBandwidth) * durationSec / 8L
}

@Immutable
data class PlayResult(
    val currentQuality: Int,
    val qualityOptions: List<QualityOption>,
    val streams: List<MediaStream>
) {
    fun streamFor(qn: Int): MediaStream? =
        streams.firstOrNull { it.qualityId == qn } ?: streams.maxByOrNull { it.qualityId }
}
