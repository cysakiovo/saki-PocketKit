package com.saki.videocut.imagetext

import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.extract.ImageTextExtractor
import com.saki.videocut.extract.ImageTextKernel
import com.saki.videocut.kernelhost.ExtractorKernelHost
import com.saki.videocut.model.ImageTextPost

/**
 * App 侧图文解析入口：解析器全部来自当前生效内核（内置或热更新），App 不内置平台逻辑。
 *
 * - 专用图文解析器：命中后先于视频尝试；返回 NOT_IMAGE_TEXT 时回退视频解析；
 * - 通用兜底解析器：只在整个视频解析失败后尝试，避免抢走普通视频链接。
 * 旧内核没有 [ImageTextKernel] 时两个列表为空，退回原有视频解析。
 */
object ImageTextHub {

    private fun kernel(): ImageTextKernel? =
        ExtractorKernelHost.currentKernel() as? ImageTextKernel

    private fun dedicated(): List<ImageTextExtractor> = kernel()?.imageTextExtractors.orEmpty()

    private fun fallback(): ImageTextExtractor? = kernel()?.imageTextFallback

    /** 是否有专用图文解析器认领该链接（不发网络请求）。 */
    fun hasDedicated(text: String): Boolean = detect(text) != null

    fun detect(text: String): ImageTextExtractor? =
        dedicated().firstOrNull { runCatching { it.matches(text) }.getOrDefault(false) }

    /** 专用解析器解析；没有命中返回 null；网络/解析错误照常抛 [ExtractException]。 */
    suspend fun fetchDedicated(text: String): ImageTextPost? =
        detect(text)?.fetch(text)

    /** 视频解析失败后的通用网页兜底；失败返回 null（由调用方保留视频解析原始错误）。 */
    suspend fun fetchFallback(text: String): ImageTextPost? {
        val extractor = fallback() ?: return null
        return try {
            extractor.fetch(text)
        } catch (e: ExtractException) {
            null
        }
    }

    /** 这个异常是否只是“不是图文（是视频/直播）”，可回退视频解析。 */
    fun isNotImageText(e: Throwable): Boolean =
        e is ExtractException && e.code == ImageTextError.NOT_IMAGE_TEXT
}
