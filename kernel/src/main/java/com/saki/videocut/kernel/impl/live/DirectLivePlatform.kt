package com.saki.videocut.kernel.impl.live

import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveCapability
import com.saki.videocut.live.LiveErrorCode
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LivePlatform
import com.saki.videocut.live.LiveQuality
import com.saki.videocut.live.LiveRoom
import com.saki.videocut.live.LiveStream

/**
 * 通用直链透传：https://xxx/live.m3u8、https://xxx/live.flv 直接交给播放器。
 * 必须注册在平台实现之后，否则平台的 .m3u8 会被当直链直连（多半 403）。
 */
object DirectLivePlatform : LivePlatform {

    override val key: String = LiveHttp.PLATFORM_DIRECT

    override val capabilities: Set<LiveCapability> = setOf(LiveCapability.PLAY)

    override fun matches(url: String): Boolean {
        val clean = LiveHttp.asUrl(url).substringBefore('?').substringBefore('#')
        return clean.endsWith(".m3u8", ignoreCase = true) || clean.endsWith(".flv", ignoreCase = true)
    }

    override suspend fun room(url: String, auth: LiveAuth): LiveRoom {
        val target = LiveHttp.normalize(url) ?: throw LiveException(LiveErrorCode.URL_INVALID)
        return LiveRoom(
            platform = LiveHttp.PLATFORM_DIRECT,
            roomId = "",
            title = target,
            anchor = "",
            sourceUrl = target,
            isLiving = true
        )
    }

    override suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth): List<LiveStream> {
        val target = room.sourceUrl
        val isHls = target.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
        return listOf(
            LiveStream(
                url = target,
                mimeType = if (isHls) LiveHttp.HLS_MIME else LiveHttp.FLV_MIME,
                quality = "",
                headers = ExtractHttp.headers()
            )
        )
    }
}
