package com.saki.videocut.live

import androidx.annotation.StringRes

/**
 * 直播解析 / 播放失败。
 *
 * Kotlin 里不允许硬编码中文，所以异常只携带字符串资源 id，UI 层统一
 * stringResource(reasonRes) 展示；cause 留给日志排查。
 */
class LiveException(
    @StringRes val reasonRes: Int,
    val code: Int = -1,
    cause: Throwable? = null
) : Exception(cause?.message, cause)
