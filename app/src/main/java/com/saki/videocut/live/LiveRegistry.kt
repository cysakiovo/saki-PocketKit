package com.saki.videocut.live

import com.saki.videocut.R

/**
 * 解析器注册表：按注册顺序尝试，第一个成功的胜出。
 * 顺序有讲究——平台解析器必须在通用直链之前，否则平台 .m3u8 会被当直链直连（多半 403）。
 */
object LiveRegistry {

    private val resolvers: List<LiveResolver> = listOf(
        BiliLiveResolver,
        DouyuLiveResolver,
        HuyaLiveResolver,
        GenericDirectResolver
    )

    fun resolvers(): List<LiveResolver> = resolvers

    fun canHandle(url: String): Boolean = resolvers.any { it.canHandle(url) }

    /** 只要线路：按顺序试，第一个返回非空列表的胜出，全都失败时抛最后一个 LiveException */
    suspend fun resolve(url: String): List<LiveStream> {
        val target = LiveHttp.normalize(url) ?: throw LiveException(R.string.live_error_url_invalid)
        val candidates = resolvers.filter { it.canHandle(target) }
        if (candidates.isEmpty()) throw LiveException(R.string.live_error_unsupported)
        var last: LiveException? = null
        for (resolver in candidates) {
            try {
                val streams = resolver.resolve(target)
                if (streams.isNotEmpty()) return streams
            } catch (e: LiveException) {
                last = e
            }
        }
        throw last ?: LiveException(R.string.live_error_empty)
    }

    /** 房间信息 + 线路，发现页用这个 */
    suspend fun load(url: String): LiveSession {
        val target = LiveHttp.normalize(url) ?: throw LiveException(R.string.live_error_url_invalid)
        val candidates = resolvers.filter { it.canHandle(target) }
        if (candidates.isEmpty()) throw LiveException(R.string.live_error_unsupported)
        var last: LiveException? = null
        for (resolver in candidates) {
            try {
                val sessionResolver = resolver as? LiveSessionResolver
                if (sessionResolver != null) return sessionResolver.loadSession(target)
                val session = LiveSession(
                    room = LiveRoom(
                        platform = LiveHttp.PLATFORM_DIRECT,
                        roomId = "",
                        title = target,
                        anchor = "",
                        sourceUrl = target
                    ),
                    streams = resolver.resolve(target)
                )
                return session
            } catch (e: LiveException) {
                last = e
            }
        }
        throw last ?: LiveException(R.string.live_error_empty)
    }

    /** 平台字符串 → 展示用字符串资源 */
    fun platformLabelRes(platform: String): Int = when (platform) {
        LiveHttp.PLATFORM_BILIBILI -> R.string.live_platform_bilibili
        LiveHttp.PLATFORM_DOUYU -> R.string.live_platform_douyu
        LiveHttp.PLATFORM_HUYA -> R.string.live_platform_huya
        LiveHttp.PLATFORM_DIRECT -> R.string.live_platform_direct
        else -> R.string.live_platform_unknown
    }
}
