package com.saki.videocut.live

import com.saki.videocut.R
import com.saki.videocut.kernelhost.ExtractorKernelHost
import com.saki.videocut.live.source.LiveSourceRegistry
import com.saki.videocut.live.source.LiveTier

/**
 * 直播平台注册表（App 侧薄路由）。
 *
 * 真正的平台实现全部来自可热更新的 kernel：`ExtractorKernel.livePlatforms`。
 * 本文件只负责规范化 URL、按 matches 选平台、把错误码转成 UI 文案资源；不再包含任何接口地址。
 */
object LiveRegistry {

    private fun platforms(): List<LivePlatform> = ExtractorKernelHost.currentKernel().livePlatforms

    /** 按平台 key 找实现（直播广场 / 搜索用）；B 档平台没有实现时返回 null。 */
    fun platformFor(key: String): LivePlatform? = platforms().firstOrNull { it.key == key }

    fun canHandle(url: String): Boolean {
        val target = LiveHttp.normalize(url) ?: return false
        return platforms().any { it.matches(target) }
    }

    /** 只要线路：成功返回非空流列表；空列表或解析失败都抛 LiveException。 */
    suspend fun resolve(url: String, auth: LiveAuth = LiveAuth.NONE): List<LiveStream> {
        val session = load(url, auth)
        if (session.streams.isEmpty()) {
            throw LiveException(session.noteCode ?: LiveErrorCode.EMPTY)
        }
        return session.streams
    }

    /**
     * 解析房间 + 线路。
     * 按平台注册顺序尝试；平台解析抛 [LiveException] 时继续尝试后续匹配项（如通用直链兜底）。
     * 平台返回空线路但带 noteCode 时视为成功（斗鱼签名未接入时仍展示房间信息与提示）。
     */
    suspend fun load(url: String, auth: LiveAuth = LiveAuth.NONE): LiveSession {
        val target = LiveHttp.normalize(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        val candidates = platforms().filter { it.matches(target) }
        if (candidates.isEmpty()) throw unsupportedException(target)
        var last: LiveException? = null
        for (platform in candidates) {
            try {
                return platform.loadSession(target, auth)
            } catch (e: LiveException) {
                last = e
            }
        }
        throw last ?: LiveException(LiveErrorCode.EMPTY)
    }

    /**
     * 平台字符串 → 展示用字符串资源。
     * 优先按源清单登记的平台名；直链与未知平台保留原兜底。
     */
    fun platformLabelRes(platform: String): Int = LiveSourceRegistry.byKey(platform)?.nameRes ?: when (platform) {
        LiveHttp.PLATFORM_DIRECT -> R.string.live_platform_direct
        else -> R.string.live_platform_unknown
    }

    /**
     * 注册表里「只登记不解析」的平台（B 档）没有免登录播放地址。
     * 命中 B 档域名时给专门的浏览器提示，而不是笼统的「不支持」。
     */
    private fun unsupportedException(url: String): LiveException {
        val host = url.hostOrNull()
        val tierB = host != null && LiveSourceRegistry.all().any { source ->
            source.tier == LiveTier.B &&
                (source.homeUrl.hostOrNull() == host || source.roomUrlTemplate.hostOrNull() == host)
        }
        return LiveException(if (tierB) LiveErrorCode.TIER_B else LiveErrorCode.UNSUPPORTED)
    }

    private fun String.hostOrNull(): String? =
        runCatching { java.net.URI(this).host?.lowercase() }.getOrNull()
}
