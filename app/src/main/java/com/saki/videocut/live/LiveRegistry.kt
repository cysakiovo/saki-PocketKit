package com.saki.videocut.live

import com.saki.videocut.R
import com.saki.videocut.live.source.LiveSourceRegistry
import com.saki.videocut.live.source.LiveTier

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
        if (candidates.isEmpty()) throw unsupportedException(target)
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
        if (candidates.isEmpty()) throw unsupportedException(target)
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

    /**
     * 平台字符串 → 展示用字符串资源。
     *
     * 优先按 [LiveSourceRegistry] 里登记的平台名走（新增平台只改注册表即可）；
     * 直链房间与完全未知的字符串保留原有的兜底文案。
     */
    fun platformLabelRes(platform: String): Int = LiveSourceRegistry.byKey(platform)?.nameRes ?: when (platform) {
        LiveHttp.PLATFORM_DIRECT -> R.string.live_platform_direct
        else -> R.string.live_platform_unknown
    }

    /**
     * 注册表里「只登记不解析」的平台（B 档）没有免登录播放地址。
     *
     * 这里按 URL 的 host 认一下：命中就抛专门的提示，让播放页说清「去浏览器打开」，
     * 而不是笼统的「暂不支持这个平台」。识别失败（URL 非法等）时仍走兜底文案。
     */
    private fun unsupportedException(url: String): LiveException {
        val host = url.hostOrNull()
        val tierB = host != null && LiveSourceRegistry.all().any { source ->
            source.tier == LiveTier.B &&
                (source.homeUrl.hostOrNull() == host || source.roomUrlTemplate.hostOrNull() == host)
        }
        return LiveException(if (tierB) R.string.live_error_tier_b else R.string.live_error_unsupported)
    }

    private fun String.hostOrNull(): String? =
        runCatching { java.net.URI(this).host?.lowercase() }.getOrNull()
}
