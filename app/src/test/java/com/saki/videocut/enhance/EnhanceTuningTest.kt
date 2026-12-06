package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C3：CPU 推理调优纯逻辑单测（纯 JVM，无 Robolectric）。
 *
 * 规则必须与 app/src/main/cpp/enhance_core.cpp 的 planThreads / isHeterogeneous /
 * fp16WithinTolerance 以及 enhance_host_test.cpp 里的同名 check 逐条对齐：
 * 改常量或规则时两边一起改。
 */
class EnhanceTuningTest {

    // ---- 常量不变量（与 native 侧 kMinThreads / kMaxThreads / kFallbackThreads / 阈值一致）----

    @Test
    fun constantsMatchNativeContract() {
        assertEquals(1, EnhanceTuning.MIN_THREADS)
        assertEquals(8, EnhanceTuning.MAX_THREADS)
        assertEquals(4, EnhanceTuning.FALLBACK_THREADS)
        assertEquals(2.0, EnhanceTuning.FP16_MEAN_ABS_TOL, 0.0)
        assertEquals(16.0, EnhanceTuning.FP16_MAX_ABS_TOL, 0.0)
        assertEquals(0, EnhanceTuning.THREADS_AUTO)
        assertEquals(64, EnhanceTuning.MAX_THREAD_OPTIONS)
    }

    // ---- 线程规划 ----

    @Test
    fun planThreadsFallsBackWhenBigCoresUnavailable() {
        assertEquals(4, EnhanceTuning.planThreads(0, 0))
        assertEquals(4, EnhanceTuning.planThreads(-1, 0))
        assertEquals(4, EnhanceTuning.planThreads(0, 8))
    }

    @Test
    fun planThreadsUsesBigCoreCount() {
        assertEquals(1, EnhanceTuning.planThreads(1, 8))
        assertEquals(2, EnhanceTuning.planThreads(2, 8))
        assertEquals(4, EnhanceTuning.planThreads(4, 8))
        assertEquals(8, EnhanceTuning.planThreads(8, 8))
    }

    @Test
    fun planThreadsClampsToMaxThreads() {
        assertEquals(8, EnhanceTuning.planThreads(12, 16))
    }

    @Test
    fun planThreadsClampsToLogicalCores() {
        assertEquals(2, EnhanceTuning.planThreads(4, 2))
        assertEquals(2, EnhanceTuning.planThreads(0, 2))
        assertEquals(1, EnhanceTuning.planThreads(1, 0))
    }

    @Test
    fun planThreadsAlwaysWithinBounds() {
        for (big in -2..20) {
            for (logical in -2..20) {
                val n = EnhanceTuning.planThreads(big, logical)
                assertTrue("big=" + big + " logical=" + logical + " -> " + n, n >= EnhanceTuning.MIN_THREADS)
                assertTrue("big=" + big + " logical=" + logical + " -> " + n, n <= EnhanceTuning.MAX_THREADS)
            }
        }
    }

    // ---- 大小核异构判定 ----

    @Test
    fun isHeterogeneousRequiresBothClusters() {
        assertFalse(EnhanceTuning.isHeterogeneous(0, 0))
        assertFalse(EnhanceTuning.isHeterogeneous(0, 4))
        assertFalse(EnhanceTuning.isHeterogeneous(4, 0))
        assertFalse(EnhanceTuning.isHeterogeneous(-1, 4))
        assertTrue(EnhanceTuning.isHeterogeneous(4, 4))
        assertTrue(EnhanceTuning.isHeterogeneous(1, 7))
    }

    // ---- fp16 误差阈值判定 ----

    @Test
    fun fp16WithinToleranceAcceptsInsideThresholds() {
        assertTrue(EnhanceTuning.fp16WithinTolerance(0.0, 0.0))
        assertTrue(EnhanceTuning.fp16WithinTolerance(2.0, 16.0))
        assertTrue(EnhanceTuning.fp16WithinTolerance(0.5, 3.0))
    }

    @Test
    fun fp16WithinToleranceRejectsBeyondThresholds() {
        assertFalse(EnhanceTuning.fp16WithinTolerance(2.01, 16.0))
        assertFalse(EnhanceTuning.fp16WithinTolerance(0.5, 16.01))
        assertFalse(EnhanceTuning.fp16WithinTolerance(3.0, 20.0))
    }

    @Test
    fun fp16WithinToleranceRejectsNaNAndNegative() {
        assertFalse(EnhanceTuning.fp16WithinTolerance(Double.NaN, 1.0))
        assertFalse(EnhanceTuning.fp16WithinTolerance(1.0, Double.NaN))
        assertFalse(EnhanceTuning.fp16WithinTolerance(-0.1, 1.0))
        assertFalse(EnhanceTuning.fp16WithinTolerance(1.0, -0.1))
    }

    // ---- 手动线程选项 ----

    @Test
    fun threadOptionsCoversOneToDetectedCores() {
        assertEquals((1..8).toList(), EnhanceTuning.threadOptions(8))
        assertEquals((1..4).toList(), EnhanceTuning.threadOptions(0))
        assertEquals((1..4).toList(), EnhanceTuning.threadOptions(-3))
    }

    @Test
    fun threadOptionsCapsAtMaxThreadOptions() {
        val opts = EnhanceTuning.threadOptions(200)
        assertEquals(EnhanceTuning.MAX_THREAD_OPTIONS, opts.size)
        assertEquals(1, opts.first())
        assertEquals(EnhanceTuning.MAX_THREAD_OPTIONS, opts.last())
    }

    @Test
    fun normalizeThreadChoiceMapsNonPositiveToAuto() {
        assertEquals(EnhanceTuning.THREADS_AUTO, EnhanceTuning.normalizeThreadChoice(0, 8))
        assertEquals(EnhanceTuning.THREADS_AUTO, EnhanceTuning.normalizeThreadChoice(-1, 8))
        assertEquals(EnhanceTuning.THREADS_AUTO, EnhanceTuning.normalizeThreadChoice(-100, 8))
    }

    @Test
    fun normalizeThreadChoiceClampsToDetectedCores() {
        assertEquals(3, EnhanceTuning.normalizeThreadChoice(3, 8))
        assertEquals(8, EnhanceTuning.normalizeThreadChoice(9, 8))
        assertEquals(3, EnhanceTuning.normalizeThreadChoice(3, 0))
        assertEquals(4, EnhanceTuning.normalizeThreadChoice(9, 0))
        assertEquals(64, EnhanceTuning.normalizeThreadChoice(100, 200))
    }

    @Test
    fun threadChoiceLabelAuto() {
        assertEquals("自动", EnhanceTuning.threadChoiceLabel(0))
        assertEquals("自动", EnhanceTuning.threadChoiceLabel(-5))
        assertEquals("4", EnhanceTuning.threadChoiceLabel(4))
    }

    // ---- fp16 是否真正生效 ----

    @Test
    fun fp16EffectiveRequiresRequestedSupportedAndNoFallback() {
        assertTrue(EnhanceTuning.fp16Effective(true, true, false))
        assertFalse(EnhanceTuning.fp16Effective(false, true, false))
        assertFalse(EnhanceTuning.fp16Effective(true, false, false))
        assertFalse(EnhanceTuning.fp16Effective(true, true, true))
        assertFalse(EnhanceTuning.fp16Effective(false, false, false))
        assertFalse(EnhanceTuning.fp16Effective(false, true, true))
        assertFalse(EnhanceTuning.fp16Effective(true, false, true))
        assertFalse(EnhanceTuning.fp16Effective(false, false, true))
    }

    @Test
    fun fp16IsOffByDefault() {
        assertFalse(EnhanceTuning.FP16_DEFAULT)
        assertFalse(EnhanceTuning.fp16Effective(EnhanceTuning.FP16_DEFAULT, true, false))
    }
}
