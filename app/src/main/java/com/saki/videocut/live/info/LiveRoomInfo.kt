package com.saki.videocut.live.info

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.saki.videocut.R
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveRoom
import com.saki.videocut.live.source.LiveSourceRegistry

/**
 * 直播播放页下半部信息区的展示数据。
 *
 * 设计约束（用户需求 1）：
 * 1. 取不到的字段一律为 null，UI 层统一显示 "--"（R.string.live_info_value_missing），绝不编造数字；
 * 2. 平台标识保留原始 platform 字符串，label 由 [platformLabelRes] 映射
 *    —— 不用 LiveSourceRegistry.require，因为它对未知 key 会回落第一个内置源，会把直链房间标成 B 站；
 * 3. 截图/头像这类远程资源的 Referer 由 [platformReferer] 决定，取不到就不带。
 */
@Immutable
data class LiveRoomInfo(
    val platform: String,
    val title: String? = null,
    val anchor: String? = null,
    val avatarUrl: String? = null,
    val online: Long? = null,
    val area: String? = null,
    val quality: String? = null,
    val isLiving: Boolean? = null
) {
    /**
     * 把平台接口新拉到的数据合并进来：新值优先，新值为 null 时保留本地已知值。
     * 任何一侧缺失都不会把已有信息抹成 "--"。
     */
    fun merge(fresh: LiveRoomInfo?): LiveRoomInfo {
        if (fresh == null) return this
        return LiveRoomInfo(
            platform = platform.ifBlank { fresh.platform },
            title = fresh.title ?: title,
            anchor = fresh.anchor ?: anchor,
            avatarUrl = fresh.avatarUrl ?: avatarUrl,
            online = fresh.online ?: online,
            area = fresh.area ?: area,
            quality = fresh.quality ?: quality,
            isLiving = fresh.isLiving ?: isLiving
        )
    }

    companion object {
        /** 用本地已知的房间信息做底稿：没有任何网络请求，纯数据映射。 */
        fun fromRoom(room: LiveRoom, quality: String?): LiveRoomInfo = LiveRoomInfo(
            platform = room.platform,
            title = room.title.takeUnless { it.isBlank() },
            anchor = room.anchor.takeUnless { it.isBlank() },
            avatarUrl = null,
            online = room.online,
            area = room.area?.takeUnless { it.isBlank() },
            quality = quality?.takeUnless { it.isBlank() },
            isLiving = room.isLiving
        )
    }
}

/** 平台文字标识：按注册表登记的平台名走，直链与未知平台给兜底文案。 */
@StringRes
fun platformLabelRes(platform: String): Int = LiveSourceRegistry.byKey(platform)?.nameRes ?: when (platform) {
    LiveHttp.PLATFORM_DIRECT -> R.string.live_platform_direct
    else -> R.string.live_platform_unknown
}

/** 头像 / 封面这类远程图片按平台带 Referer，否则部分 CDN 会 403；直链房间不带。 */
fun platformReferer(platform: String): String? = when (platform) {
    LiveHttp.PLATFORM_BILIBILI -> LiveHttp.BILI_REFERER
    LiveHttp.PLATFORM_DOUYU -> LiveHttp.DOUYU_REFERER
    LiveHttp.PLATFORM_HUYA -> LiveHttp.HUYA_REFERER
    // 其余平台用注册表里的平台首页做 Referer（微博图片、酷狗图片等都依赖它）
    else -> LiveSourceRegistry.byKey(platform)?.homeUrl?.takeIf { it.isNotBlank() }
}
