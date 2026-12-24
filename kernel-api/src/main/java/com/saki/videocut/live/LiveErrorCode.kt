package com.saki.videocut.live

/**
 * 直播解析 / 播放失败的稳定错误码。
 *
 * kernel 拿不到应用资源，所有错误只携带这里的错误码；App 由 `LiveErrorMessages.kt`
 * 统一映射成四语言字符串资源。
 */
enum class LiveErrorCode {
    URL_INVALID,
    UNSUPPORTED,
    TIER_B,
    NETWORK,
    ROOM_MISSING,
    OFFLINE,
    EMPTY,
    BILI_API,
    HUYA_NUMERIC,
    DOUYU_SIGN,
    SIGN_REQUIRED,
    PLATFORM_CHANGED,
    NEED_LOGIN,
    REGION_BLOCKED,
    DRM,
    SEARCH_GENERIC,
    SEARCH_BUSY,
    SEARCH_UNSUPPORTED,
    PLAZA_LOAD_FAILED,
    UNKNOWN,
    /** OAuth / 平台 API 限流、配额耗尽或无权限，已降级到匿名路径。 */
    RATE_LIMITED
}

/**
 * 直播解析 / 播放失败。
 *
 * @param code 稳定错误码，由 UI 映射成文案
 * @param detail 平台原始错误码（如 B 站接口 code、HTTP 状态码），仅用于排查；可为 -1
 */
class LiveException(
    val code: LiveErrorCode,
    val detail: Int = -1,
    cause: Throwable? = null
) : Exception(cause?.message?.takeIf { it.isNotBlank() } ?: code.name, cause)
