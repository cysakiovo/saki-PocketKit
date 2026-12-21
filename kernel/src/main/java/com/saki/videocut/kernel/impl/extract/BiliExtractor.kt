package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.saki.videocut.bili.BiliApi
import com.saki.videocut.bili.BiliApiImpl
import com.saki.videocut.bili.BiliException
import com.saki.videocut.bili.BiliParser
import com.saki.videocut.bili.ParsedRef
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage

/** B 站解析器：把已有的 BiliApi 包进通用接口。 */
object BiliExtractor : Extractor {

    override val platform = Platform.BILI

    private val api: BiliApi = BiliApiImpl

    override fun matches(text: String): Boolean {
        if (BiliParser.parseInput(text) != null) return true
        val url = ExtractHttp.firstUrl(text) ?: return false
        return ExtractHttp.hostMatches(url, "bilibili.com", "b23.tv", "bili2233.cn")
    }

    override suspend fun resolve(text: String): SourceRef {
        val parsed = wrap { api.resolve(text) }
        val id = parsed.bvid ?: parsed.aid?.let { "av$it" }
            ?: throw ExtractException("没能从链接里认出 B 站视频号")
        val url = parsed.bvid?.let { "https://www.bilibili.com/video/$it" }
            ?: "https://www.bilibili.com/video/av${parsed.aid}"
        return SourceRef(Platform.BILI, id, parsed.page, text, url)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo = wrap { api.fetchVideoInfo(ref.toParsed()) }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult =
        wrap { api.fetchPlay(ref.toParsed(), page.cid, quality, token) }

    private fun SourceRef.toParsed(): ParsedRef =
        if (id.startsWith("av")) {
            ParsedRef(bvid = null, aid = id.removePrefix("av").toLongOrNull(), page = page, rawInput = rawInput)
        } else {
            ParsedRef(bvid = id, aid = null, page = page, rawInput = rawInput)
        }

    private inline fun <T> wrap(block: () -> T): T = try {
        block()
    } catch (e: BiliException) {
        throw ExtractException(e.message ?: "B 站接口出错", e.code)
    }
}
