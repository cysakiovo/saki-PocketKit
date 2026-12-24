package com.saki.videocut.live

import com.saki.videocut.R

/**
 * 内核错误码 → 应用字符串资源。
 *
 * kernel 不能引用 Android 资源，所以只抛 [LiveErrorCode]；这里集中映射成四语言文案，
 * UI 继续通过 `LiveException.reasonRes` / `LiveSession.noteRes` 取资源 id。
 */
internal fun liveErrorRes(code: LiveErrorCode): Int = when (code) {
    LiveErrorCode.URL_INVALID -> R.string.live_error_url_invalid
    LiveErrorCode.UNSUPPORTED -> R.string.live_error_unsupported
    LiveErrorCode.TIER_B -> R.string.live_error_tier_b
    LiveErrorCode.NETWORK -> R.string.live_error_network
    LiveErrorCode.ROOM_MISSING -> R.string.live_error_room_missing
    LiveErrorCode.OFFLINE -> R.string.live_error_offline
    LiveErrorCode.EMPTY -> R.string.live_error_empty
    LiveErrorCode.BILI_API -> R.string.live_error_bili_api
    LiveErrorCode.HUYA_NUMERIC -> R.string.live_error_huya_numeric
    LiveErrorCode.DOUYU_SIGN -> R.string.live_error_douyu_sign
    LiveErrorCode.SIGN_REQUIRED -> R.string.live_error_sign
    LiveErrorCode.PLATFORM_CHANGED -> R.string.live_error_platform_changed
    LiveErrorCode.NEED_LOGIN -> R.string.live_error_need_login
    LiveErrorCode.REGION_BLOCKED -> R.string.live_error_region_blocked
    LiveErrorCode.DRM -> R.string.live_error_drm
    LiveErrorCode.SEARCH_GENERIC -> R.string.live_search_error_generic
    LiveErrorCode.SEARCH_BUSY -> R.string.live_search_error_busy
    LiveErrorCode.RATE_LIMITED -> R.string.live_error_rate_limited
    LiveErrorCode.SEARCH_UNSUPPORTED -> R.string.live_search_unsupported
    LiveErrorCode.PLAZA_LOAD_FAILED -> R.string.live_plaza_error_load
    LiveErrorCode.UNKNOWN -> R.string.live_error_network
}

/** 解析 / 播放失败的可读文案资源 id（沿用旧 UI 调用点）。 */
val LiveException.reasonRes: Int
    get() = liveErrorRes(code)

/** 没有线路时的原因（如斗鱼需要签名），由 UI 用 stringResource 展示。 */
val LiveSession.noteRes: Int?
    get() = noteCode?.let { liveErrorRes(it) }
