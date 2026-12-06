package com.saki.videocut.enhance

/**
 * C3：CPU 推理调优的纯逻辑（线程规划 / 大小核异构判定 / fp16 误差阈值）。
 *
 * 规则与 app/src/main/cpp/enhance_core.cpp 里的同名实现逐条对齐：
 * planThreads / isHeterogeneous / fp16WithinTolerance，两边常量必须一起改。
 * 纯 JVM、无 Android 依赖，可直接单测。
 */
object EnhanceTuning {

    /** 线程数下限：低于 1 没有意义。 */
    const val MIN_THREADS = 1

    /** 线程数上限：ncnn 线程池超过 8 之后收益递减，且会挤占解码 / 编码线程。 */
    const val MAX_THREADS = 8

    /** 取不到大核数（接口返回 <= 0）时的回落值，与 1.1.0 之前固定 4 的行为一致。 */
    const val FALLBACK_THREADS = 4

    /**
     * fp16 输出的平均绝对误差阈值（0..255 量纲）。
     * 依据：fp16 尾数 10 bit，单次乘加相对误差约 1e-3；Real-ESRGAN x4v3 约 20 层，
     * 累积后 8 bit 量化像素的平均偏差预期在 1 个灰阶以内，留 2 倍余量。
     */
    const val FP16_MEAN_ABS_TOL = 2.0

    /**
     * fp16 输出的最大绝对误差阈值（0..255 量纲）。
     * 依据：单个像素允许的最大偏差，按 8 bit 满量程的 1/16 取 16；
     * 超过说明某层在半精度下已经失真，必须回退 fp32。
     */
    const val FP16_MAX_ABS_TOL = 16.0

    /** fp16 默认关闭：默认输出必须与改动前逐像素一致。 */
    const val FP16_DEFAULT = false

    /** 线程选项里的「自动」（native 侧 <= 0 即自动）。 */
    const val THREADS_AUTO = 0

    /** 手动线程选项列表的防御上限（真实设备核数远小于此，只防脏数据把列表撑爆）。 */
    const val MAX_THREAD_OPTIONS = 64

    /**
     * 自动线程规划：按物理大核数决定，夹在 [MIN_THREADS, MAX_THREADS]。
     *
     * 1. physicalBigCores <= 0（接口不可用）→ FALLBACK_THREADS（4）；
     * 2. logicalCores > 0 且 base > logicalCores → base = logicalCores；
     * 3. 夹到 [1, 8]。
     */
    fun planThreads(physicalBigCores: Int, logicalCores: Int): Int {
        var base = if (physicalBigCores > 0) physicalBigCores else FALLBACK_THREADS
        if (logicalCores > 0 && base > logicalCores) base = logicalCores
        return base.coerceIn(MIN_THREADS, MAX_THREADS)
    }

    /** 大小核异构判定：物理大核与小核都存在才算异构，只有异构才值得 set_cpu_powersave(2)。 */
    fun isHeterogeneous(physicalBigCores: Int, physicalLittleCores: Int): Boolean =
        physicalBigCores > 0 && physicalLittleCores > 0

    /**
     * fp16 与 fp32 输出的误差是否在阈值内。
     * NaN 或负数一律判为超阈值（宁可回退 fp32）。
     */
    fun fp16WithinTolerance(meanAbsDiff: Double, maxAbsDiff: Double): Boolean {
        if (meanAbsDiff.isNaN() || maxAbsDiff.isNaN()) return false
        if (meanAbsDiff < 0.0 || maxAbsDiff < 0.0) return false
        return meanAbsDiff <= FP16_MEAN_ABS_TOL && maxAbsDiff <= FP16_MAX_ABS_TOL
    }

    /** 手动线程选项：1..N，N = 检测到的核数；检测不到（<= 0）时给 FALLBACK_THREADS 个选项。 */
    fun threadOptions(detectedCores: Int): List<Int> {
        val n = if (detectedCores > 0) {
            detectedCores.coerceAtMost(MAX_THREAD_OPTIONS)
        } else {
            FALLBACK_THREADS
        }
        return (MIN_THREADS..n).toList()
    }

    /** 归一化持久化 / UI 传来的线程选择：<= 0 → 自动；否则夹到 1..N。 */
    fun normalizeThreadChoice(choice: Int, detectedCores: Int): Int {
        if (choice <= THREADS_AUTO) return THREADS_AUTO
        val n = if (detectedCores > 0) {
            detectedCores.coerceAtMost(MAX_THREAD_OPTIONS)
        } else {
            FALLBACK_THREADS
        }
        return choice.coerceIn(MIN_THREADS, maxOf(n, MIN_THREADS))
    }

    /** 线程选项的显示文本。 */
    fun threadChoiceLabel(choice: Int): String =
        if (choice <= THREADS_AUTO) "自动" else choice.toString()

    /** fp16 是否真正生效：必须用户开启、CPU 支持、且本次没有触发误差回退。 */
    fun fp16Effective(requested: Boolean, supported: Boolean, fallbackTriggered: Boolean): Boolean =
        requested && supported && !fallbackTriggered
}
