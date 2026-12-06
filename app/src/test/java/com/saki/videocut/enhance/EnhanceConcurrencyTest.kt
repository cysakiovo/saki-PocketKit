package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 微基准与补帧任务的互斥判断 */
class EnhanceConcurrencyTest {

    @Test
    fun idleCanStart() {
        assertTrue(EnhanceConcurrency.canStartBenchmark(false, false))
        assertNull(EnhanceConcurrency.benchmarkRejectReason(false, false))
    }

    @Test
    fun enhanceRunningRejects() {
        assertFalse(EnhanceConcurrency.canStartBenchmark(true, false))
        assertEquals(
            EnhanceConcurrency.REJECT_ENHANCE_RUNNING,
            EnhanceConcurrency.benchmarkRejectReason(true, false)
        )
    }

    @Test
    fun taskActiveRejects() {
        assertFalse(EnhanceConcurrency.canStartBenchmark(false, true))
        assertEquals(
            EnhanceConcurrency.REJECT_TASK_ACTIVE,
            EnhanceConcurrency.benchmarkRejectReason(false, true)
        )
    }

    @Test
    fun bothActiveRejectsWithEnhanceReason() {
        assertFalse(EnhanceConcurrency.canStartBenchmark(true, true))
        assertEquals(
            EnhanceConcurrency.REJECT_ENHANCE_RUNNING,
            EnhanceConcurrency.benchmarkRejectReason(true, true)
        )
    }

    @Test
    fun rejectReasonIsChineseHint() {
        assertTrue(EnhanceConcurrency.REJECT_ENHANCE_RUNNING.contains("无法运行基准测试"))
        assertTrue(EnhanceConcurrency.REJECT_TASK_ACTIVE.contains("无法运行基准测试"))
    }
}
