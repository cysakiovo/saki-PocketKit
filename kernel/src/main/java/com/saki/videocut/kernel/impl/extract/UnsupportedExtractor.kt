package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage

/**
 * 已知但无法用纯 HTTP 解析的平台：只做链接识别，给出明确的中文原因。
 *
 * 必须注册在链尾（GenericExtractor / WebViewExtractor 之后）：
 * AppViewModel 会按顺序尝试所有命中的解析器，全部失败时抛出最后一个异常，
 * 放最后才能保证用户看到的是这里写好的提示，而不是前面解析器的底层报错。
 *
 * 实测依据（2026-12-05，本机 curl，见 作者调研笔记）：
 *  - 微信视频号：channels.weixin.qq.com 只有助手壳页，/web/pages/feed 返回 errCode 10012，
 *    finder.video.qq.com 的 stodownload 返回 400；分享链接需微信客户端与登录态。
 *  - 抖音精选（青桃）：qingtao.cn 已变成域名停放页，qta.com TCP 不通；字节系签名风控同抖音。
 *  - 番茄短剧：fanqienovel.com 无短剧 Web 接口，App 侧 shortplay 接口 404。
 *  - 红果短剧：SSR 能拿到 main_url，但 audio init 段带 CENC（enca/sinf/schm/tenc），
 *    需 player_access_key 解密，裸下载无法播放。
 */
object UnsupportedExtractor : Extractor {

    private data class Rule(val hosts: List<String>, val reason: String)

    private val rules = listOf(
        Rule(
            listOf("channels.weixin.qq.com", "finder.video.qq.com"),
            "微信视频号只能在微信里播放，没有公开的网页播放接口，App 暂时无法解析"
        ),
        Rule(
            listOf("qingtao.cn", "qta.cn", "qta.com"),
            "抖音精选（青桃）需要字节系签名与登录态，App 暂时无法解析"
        ),
        Rule(
            listOf("fanqienovel.com", "reading.snssdk.com", "novel.snssdk.com"),
            "番茄短剧没有公开的网页播放接口，App 暂时无法解析"
        ),
        Rule(
            listOf("hongguoduanju.com"),
            "红果短剧的视频是加密（DRM）流，App 暂时无法解析"
        )
    )

    private val urlRegex = Regex("""https?://([A-Za-z0-9.\-]+)""")

    private fun ruleOf(text: String): Rule? {
        val host = urlRegex.find(text)?.groupValues?.getOrNull(1)?.lowercase() ?: return null
        return rules.firstOrNull { rule -> rule.hosts.any { h -> host == h || host.endsWith(".$h") } }
    }

    override val platform: Platform = Platform.GENERIC

    override fun matches(text: String): Boolean = ruleOf(text) != null

    override suspend fun resolve(text: String): SourceRef {
        val rule = ruleOf(text) ?: throw ExtractException("这个链接不属于已知平台")
        throw ExtractException(rule.reason)
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo =
        throw ExtractException("该平台暂不支持解析")

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult =
        throw ExtractException("该平台暂不支持解析")
}
