package com.saki.videocut.live

import com.saki.videocut.live.source.LiveSourceRegistry

/**
 * 直播广场列表（App 侧薄封装）。
 * 平台清单仍由 [LiveSourceRegistry] 提供（显示名 / 图标 / 分档），网络逻辑全部委托给 kernel 的 LivePlatform。
 */
object LiveCatalog {

    val platforms get() = LiveSourceRegistry.all()

    fun sourceUrl(platform: String, roomId: String): String = LiveSourceRegistry.roomUrl(platform, roomId)

    /** 拉取某平台第 page 页（从 1 开始）的推荐结果，包含降级说明 [LivePage.noteCode]。 */
    suspend fun loadPage(platform: String, page: Int, auth: LiveAuth = LiveAuth.NONE): LivePage {
        val source = LiveSourceRegistry.require(platform)
        if (!source.playable) throw LiveException(LiveErrorCode.UNSUPPORTED)
        val impl = LiveRegistry.platformFor(platform) ?: throw LiveException(LiveErrorCode.UNSUPPORTED)
        if (LiveCapability.RECOMMEND !in impl.capabilities) throw LiveException(LiveErrorCode.UNSUPPORTED)
        return impl.recommend(page.coerceAtLeast(1), auth)
    }

    /** 拉取某平台第 page 页（从 1 开始）的直播卡片，失败抛 [LiveException]。 */
    suspend fun load(platform: String, page: Int, auth: LiveAuth = LiveAuth.NONE): List<LiveCard> =
        loadPage(platform, page, auth).cards

    /** 平台是否提供站内推荐列表（能力由 kernel 实现声明，缺 RECOMMEND 的平台不显示列表入口）。 */
    fun supportsRecommend(platform: String): Boolean =
        LiveRegistry.platformFor(platform)?.capabilities?.contains(LiveCapability.RECOMMEND) == true
}
