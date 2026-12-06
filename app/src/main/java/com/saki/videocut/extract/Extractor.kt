package com.saki.videocut.extract

import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage

/** 解析目标：某个平台某条视频的某一页。 */
data class SourceRef(
    val platform: Platform,
    /** 平台内的稳定标识：B 站为 BV 号或 av123，抖音为 aweme_id 等 */
    val id: String,
    val page: Int = 1,
    val rawInput: String = "",
    /** 规范化后的页面地址，用作 Referer / 兜底重新解析 */
    val url: String = "",
    val extra: Map<String, String> = emptyMap()
)

class ExtractException(message: String, val code: Int = -1) : Exception(message)

/**
 * 平台无关的解析器。
 * 约定：
 *  - matches 不发网络请求，短链也算命中；
 *  - fetchInfo 负责标题、封面、时长、分P；
 *  - fetchPlay 负责清晰度列表与各档媒体流，headers 写进 MediaStream；
 *  - 失败统一抛 ExtractException，message 直接给用户看。
 */
interface Extractor {
    val platform: Platform

    fun matches(text: String): Boolean

    /** 展开短链、抽取 id；失败抛 ExtractException */
    suspend fun resolve(text: String): SourceRef

    suspend fun fetchInfo(ref: SourceRef): VideoInfo

    /**
     * @param quality 平台原生清晰度 id，0 表示默认最高
     * @param token 登录凭据（B 站为 SESSDATA），可为空
     */
    suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int = 0, token: String? = null): PlayResult
}

data class Resolved(val extractor: Extractor, val ref: SourceRef)
