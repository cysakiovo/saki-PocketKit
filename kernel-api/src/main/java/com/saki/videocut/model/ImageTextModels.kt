package com.saki.videocut.model

import androidx.compose.runtime.Immutable

/**
 * 图文帖中的一张图片。
 * [url] 可以是 http / https / 协议相对地址；App 侧统一按 https → 无 Referer → http 兜底加载。
 */
@Immutable
data class ImageTextImage(
    val url: String,
    val width: Int = 0,
    val height: Int = 0
)

/**
 * 一条图文帖（小红书笔记 / 微博图文 / 抖音图文 / 快手图集 / B 站动态 / 知乎回答或文章 / 通用网页）。
 *
 * 与视频模型分离：没有分P、清晰度或播放地址；App 用独立图文页展示并保存图片。
 * [headers] 只允许放展示图片需要的不敏感请求头（User-Agent / Referer / Accept-Language），
 * 不得包含 Cookie、Authorization 等凭据（App 下载时也会只挑白名单头）。
 */
@Immutable
data class ImageTextPost(
    val platform: Platform,
    /** 平台内稳定 id，用于历史去重（如笔记 id / 微博 mid / 动态 id / 文章 id） */
    val sourceId: String,
    /** 规范化后的原帖页面地址 */
    val sourceUrl: String,
    val title: String,
    /** 纯文本正文（已去 HTML、已反转义；保留段落换行） */
    val content: String,
    val author: String,
    val avatarUrl: String = "",
    val images: List<ImageTextImage>,
    /** 发布时间（Unix 秒），0 表示未知 */
    val publishedAt: Long = 0L,
    val headers: Map<String, String> = emptyMap()
) {
    val displayId: String get() = sourceId.ifBlank { sourceUrl }
}
