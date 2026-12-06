package com.saki.videocut.enhance

/**
 * 微基准与补帧任务的互斥判断（纯逻辑，无 Android 依赖，可在 JVM 单测里直接用）。
 *
 * 微基准走 launchTask：开头会 job?.cancel() 取消当前任务，结束时又会 releaseSafe(0) 释放全部模型，
 * 所以补帧 / 其他任务进行中必须在 ViewModel 层直接拒绝，不能只靠按钮禁用。
 */
object EnhanceConcurrency {
    /** 补帧 / 增强任务正在跑 */
    const val REJECT_ENHANCE_RUNNING = "补帧任务进行中，无法运行基准测试"

    /** 其他任务（下载 / 剪辑 / 上一次微基准）正在跑 */
    const val REJECT_TASK_ACTIVE = "已有任务在进行，无法运行基准测试"

    /** 只有既没有补帧任务、也没有任何任务在跑时才允许启动微基准 */
    fun canStartBenchmark(enhanceRunning: Boolean, taskActive: Boolean): Boolean =
        !enhanceRunning && !taskActive

    /** 拒绝时给用户看的中文提示；允许启动时返回 null */
    fun benchmarkRejectReason(enhanceRunning: Boolean, taskActive: Boolean): String? = when {
        enhanceRunning -> REJECT_ENHANCE_RUNNING
        taskActive -> REJECT_TASK_ACTIVE
        else -> null
    }
}
