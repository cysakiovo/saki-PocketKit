package com.saki.videocut.egg

/**
 * S3：彩蛋场景。每个场景对应一条文案，文案在 strings_egg.xml。
 *
 * [key] 与资源名一一对应（egg_ + key），单测据此校验四语言是否齐全；
 * [hasReason] 为 true 的场景属于错误类，展示时必须同时给出真实原因，不能被梗盖掉。
 * 调用点由组装阶段接线，v1.8.0 只落枚举与取词函数。
 */
enum class EggScene(
    val key: String,
    val hasReason: Boolean = false,
) {
    COMPRESS_PROGRESS("compress_progress"),
    LOADING("loading"),
    FRAME_RATE_SETTING("frame_rate_setting"),
    PARSE_FAIL_A("parse_fail_a", hasReason = true),
    PARSE_FAIL_B("parse_fail_b", hasReason = true),
    PASTE_EMPTY("paste_empty"),
    LINK_TOO_LONG("link_too_long"),
    BATCH_RUNNING("batch_running"),
    FAVORITES_EMPTY("favorites_empty"),
    VIDEO_LIST_EMPTY("video_list_empty"),
    VIDEO_NOT_FOUND("video_not_found"),
    LIVE_MODE_ENTER("live_mode_enter"),
}
