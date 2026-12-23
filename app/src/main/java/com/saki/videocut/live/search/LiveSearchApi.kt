package com.saki.videocut.live.search

import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveCapability
import com.saki.videocut.live.LiveErrorCode
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveRegistry

/**
 * 直播间检索（App 侧薄路由）。
 *
 * 是否支持检索 / 分区由 kernel 平台声明的 capabilities 决定；网络逻辑在平台实现里。
 * 各端点的实测结论见 docs/handoff/H-live-search.md。
 */
object LiveSearchApi {

    fun supports(platform: String): Boolean =
        LiveRegistry.platformFor(platform)?.capabilities?.contains(LiveCapability.SEARCH) == true

    fun supportsAreas(platform: String): Boolean =
        LiveRegistry.platformFor(platform)?.capabilities?.contains(LiveCapability.AREA) == true

    suspend fun loadAreas(platform: String, auth: LiveAuth = LiveAuth.NONE): List<LiveAreaGroup> {
        val impl = LiveRegistry.platformFor(platform) ?: throw LiveException(LiveErrorCode.SEARCH_UNSUPPORTED)
        if (LiveCapability.AREA !in impl.capabilities) throw LiveException(LiveErrorCode.SEARCH_UNSUPPORTED)
        return impl.areas(auth)
    }

    suspend fun search(
        platform: String,
        target: LiveSearchTarget,
        page: Int,
        auth: LiveAuth = LiveAuth.NONE
    ): LiveSearchPage {
        val impl = LiveRegistry.platformFor(platform) ?: throw LiveException(LiveErrorCode.SEARCH_UNSUPPORTED)
        val safePage = page.coerceAtLeast(1)
        return when (target) {
            is LiveSearchTarget.Keyword -> {
                if (LiveCapability.SEARCH !in impl.capabilities) throw LiveException(LiveErrorCode.SEARCH_UNSUPPORTED)
                impl.search(target.keyword, safePage, auth)
            }
            is LiveSearchTarget.Area -> {
                if (LiveCapability.AREA !in impl.capabilities) throw LiveException(LiveErrorCode.SEARCH_UNSUPPORTED)
                impl.areaRooms(target.item, safePage, auth)
            }
        }
    }
}
