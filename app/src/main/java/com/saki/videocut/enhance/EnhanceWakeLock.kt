package com.saki.videocut.enhance

/**
 * 补帧任务持有 PARTIAL_WAKE_LOCK 的保底超时（纯逻辑，无 Android 依赖，可在 JVM 单测里直接用）。
 *
 * WakeLock 只在 run 周期内持有，正常路径由 finally 释放；这里的超时只是忘记释放时的兜底。
 */
object EnhanceWakeLock {
    /** 保底超时在源视频时长之外再留的余量：30 分钟 */
    const val EXTRA_MS = 30L * 60L * 1000L

    /** 源视频时长（毫秒，取不到时传 0 或负数）换算成 WakeLock 保底超时 */
    fun timeoutMs(durationMs: Long): Long = (if (durationMs > 0L) durationMs else 0L) + EXTRA_MS
}
