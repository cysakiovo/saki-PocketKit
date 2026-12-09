package com.saki.videocut.egg

import com.saki.videocut.R

/**
 * S3：彩蛋取词。
 *
 * 纯函数，不碰 Context、不持单例，只把场景映射成字符串资源 id，
 * 真机取文案走 [eggText]；这样 JVM 单测能覆盖映射完整性。
 */
object EggLines {

    /** 场景 → 文案资源 id。when 全覆盖，新增场景时编译期就会报漏。 */
    fun textRes(scene: EggScene): Int = when (scene) {
        EggScene.COMPRESS_PROGRESS -> R.string.egg_compress_progress
        EggScene.LOADING -> R.string.egg_loading
        EggScene.FRAME_RATE_SETTING -> R.string.egg_frame_rate_setting
        EggScene.PARSE_FAIL_A -> R.string.egg_parse_fail_a
        EggScene.PARSE_FAIL_B -> R.string.egg_parse_fail_b
        EggScene.PASTE_EMPTY -> R.string.egg_paste_empty
        EggScene.LINK_TOO_LONG -> R.string.egg_link_too_long
        EggScene.BATCH_RUNNING -> R.string.egg_batch_running
        EggScene.FAVORITES_EMPTY -> R.string.egg_favorites_empty
        EggScene.VIDEO_LIST_EMPTY -> R.string.egg_video_list_empty
        EggScene.VIDEO_NOT_FOUND -> R.string.egg_video_not_found
        EggScene.LIVE_MODE_ENTER -> R.string.egg_live_mode_enter
    }

    /** 场景 → 资源名（egg_ + key）。只用于自检与日志，不是用户可见文案。 */
    fun resName(scene: EggScene): String = "egg_" + scene.key

    /**
     * 两行文案：第一行梗，第二行真实原因。
     *
     * 错误类场景（[EggScene.hasReason] 为 true）必须走这里，真实原因不能被梗盖掉；
     * reason 为空白时直接返回梗，避免留下空行。
     */
    fun withReason(egg: String, reason: String): String {
        return if (reason.isBlank()) egg else egg + "\n" + reason
    }
}
