package com.saki.videocut.extract

import com.saki.videocut.model.ImageTextPost
import com.saki.videocut.model.Platform

/** 图文解析的错误码；[NOT_IMAGE_TEXT] 只表示这个链接不是图文（例如视频帖），App 应回退视频解析。 */
object ImageTextError {
    const val NOT_IMAGE_TEXT = 4601
}

/**
 * 图文帖解析器。
 *
 * 约定：
 *  - [matches] 不发网络请求，支持分享文案、短链和裸域名；
 *  - [fetch] 必须返回至少一张图片的帖子；链接属于该平台但不是图文（视频 / 直播等）时抛
 *    `ExtractException(..., ImageTextError.NOT_IMAGE_TEXT)`，让 App 继续走视频解析；
 *  - 真正的网络 / 风控 / 登录问题抛普通 [ExtractException]（中文用户可读原因），不要用 NOT_IMAGE_TEXT 掩盖；
 *  - 只使用公开页面/接口，不绕过登录、验证码、付费或访问限制；
 *  - 返回值里的 [ImageTextPost.headers] 只放 User-Agent / Referer 等不敏感头，绝不能放 Cookie / Authorization；
 *  - 不写日志、不打印图片 URL 中的签名参数。
 */
interface ImageTextExtractor {
    val platform: Platform
    fun matches(text: String): Boolean
    suspend fun fetch(text: String): ImageTextPost
}

/**
 * 可选内核能力：当前内核（内置或热更新）提供的图文解析器。
 *
 * 独立于 [ExtractorKernel]，旧内核没有这个接口时 App 退化为只有视频解析。
 * [imageTextExtractors] 是命中后优先尝试的专用解析器；[imageTextFallback] 只在视频解析失败后兜底。
 */
interface ImageTextKernel {
    val imageTextExtractors: List<ImageTextExtractor>
    val imageTextFallback: ImageTextExtractor?
}
