package com.saki.videocut.live

import com.saki.videocut.R
import com.saki.videocut.extract.ExtractHttp

/**
 * 通用直链透传：形如 https://xxx/live.m3u8、https://xxx/live.flv 的地址直接交给播放器。
 * 只认后缀，不做任何平台适配（没有房间信息可用，卡片里用 URL 当标题）。
 */
object GenericDirectResolver : LiveSessionResolver {

    override fun canHandle(url: String): Boolean {
        val clean = LiveHttp.asUrl(url).substringBefore('?').substringBefore('#')
        return clean.endsWith(".m3u8", ignoreCase = true) || clean.endsWith(".flv", ignoreCase = true)
    }

    override suspend fun resolve(url: String): List<LiveStream> = loadSession(url).streams

    override suspend fun loadSession(url: String): LiveSession {
        val target = LiveHttp.normalize(url) ?: throw LiveException(R.string.live_error_url_invalid)
        val isHls = target.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
        val stream = LiveStream(
            url = target,
            mimeType = if (isHls) LiveHttp.HLS_MIME else LiveHttp.FLV_MIME,
            quality = "",
            headers = ExtractHttp.headers()
        )
        val room = LiveRoom(
            platform = LiveHttp.PLATFORM_DIRECT,
            roomId = "",
            title = target,
            anchor = "",
            sourceUrl = target,
            isLiving = true
        )
        return LiveSession(room, listOf(stream))
    }
}
